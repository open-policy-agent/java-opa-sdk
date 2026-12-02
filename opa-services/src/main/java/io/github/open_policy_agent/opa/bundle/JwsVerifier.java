package io.github.open_policy_agent.opa.bundle;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Verifies the compact JWS in a bundle's {@code .signatures.json} against a configured key.
 *
 * <p>Implemented directly on the JDK's crypto providers rather than a JOSE library, so that
 * {@code opa-services} stays dependency-light. Covers exactly the algorithms OPA supports for
 * bundle signing ({@code RS*}, {@code PS*}, {@code ES*}, {@code HS*}).
 */
final class JwsVerifier {

  private static final Pattern PEM_BLOCK =
      Pattern.compile(
          "-----BEGIN ([A-Z0-9 ]+?)-----\\s*([A-Za-z0-9+/=\\r\\n\\s]+?)\\s*-----END \\1-----");

  /** Parsed keys by their PEM text; bounded, since a discovered configuration can replace keys. */
  private static final Map<String, PublicKey> PARSED_KEYS = Collections.synchronizedMap(new KeyCache());

  private static final int MIN_RSA_BITS = 1024;

  private JwsVerifier() {}

  /** A least-recently-used map of parsed keys. */
  private static final class KeyCache extends LinkedHashMap<String, PublicKey> {
    private static final long serialVersionUID = 1L;
    private static final int CAPACITY = 64;

    KeyCache() {
      super(16, 0.75f, true);
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<String, PublicKey> eldest) {
      return size() > CAPACITY;
    }
  }

  /**
   * Verify {@code signingInput} against {@code signature} using {@code keyConfig}.
   *
   * @param algorithm the JWS algorithm to use — the key's configured algorithm, which OPA treats as
   *     authoritative over the JWS {@code alg} header
   * @throws BundleVerificationException if the algorithm is unsupported, the key cannot be parsed,
   *     or the signature does not verify
   */
  static void verify(
      String algorithm, KeyConfig keyConfig, byte[] signingInput, byte[] signature) {
    // The exact names Go's keys.IsSupportedAlgorithm accepts: no case folding, no other digest sizes.
    String alg = algorithm == null ? "" : algorithm;
    String keyData = keyConfig.getKey();
    if (keyData == null || keyData.isEmpty()) {
      throw new BundleVerificationException(
          "verification key has no 'key' value configured (bundle signing requires a public key or"
              + " shared secret; 'private_key' is not used for verification)");
    }

    boolean verified;
    try {
      switch (alg) {
        case "HS256":
        case "HS384":
        case "HS512":
          verified = verifyHmac(alg, keyData, signingInput, signature);
          break;
        case "RS256":
        case "RS384":
        case "RS512":
          verified = verifyJdk(rsaAlgorithm(alg), null, keyData, signingInput, signature);
          break;
        case "PS256":
        case "PS384":
        case "PS512":
          verified = verifyJdk("RSASSA-PSS", pssParams(alg), keyData, signingInput, signature);
          break;
        case "ES256":
        case "ES384":
        case "ES512":
          verified = verifyEcdsa(alg, keyData, signingInput, signature);
          break;
        default:
          throw new BundleVerificationException("unsupported signature algorithm: " + algorithm);
      }
    } catch (GeneralSecurityException e) {
      throw new BundleVerificationException(
          "failed to verify bundle signature: " + e.getMessage(), e);
    }

    if (!verified) {
      throw new BundleVerificationException(
          "bundle signature verification failed: the signature is not valid for the configured key");
    }
  }

  private static boolean verifyHmac(
      String alg, String secret, byte[] signingInput, byte[] signature)
      throws GeneralSecurityException {
    String macAlg = hmacAlgorithm(alg);
    Mac mac = Mac.getInstance(macAlg);
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), macAlg));
    // Constant-time compare: MessageDigest.isEqual is the JDK's timing-safe primitive.
    return MessageDigest.isEqual(mac.doFinal(signingInput), signature);
  }

  private static boolean verifyJdk(
      String jcaAlgorithm,
      PSSParameterSpec params,
      String keyData,
      byte[] signingInput,
      byte[] signature)
      throws GeneralSecurityException {
    Signature verifier = Signature.getInstance(jcaAlgorithm);
    if (params != null) {
      verifier.setParameter(params);
    }
    PublicKey key = publicKey(keyData);
    // Go's crypto/rsa (1.24+) refuses to verify with an RSA key under 1024 bits, which can be factored.
    if (key instanceof RSAPublicKey && ((RSAPublicKey) key).getModulus().bitLength() < MIN_RSA_BITS) {
      throw new BundleVerificationException(
          "verification key is a " + ((RSAPublicKey) key).getModulus().bitLength()
              + "-bit RSA key; at least " + MIN_RSA_BITS + " bits are required");
    }
    verifier.initVerify(key);
    verifier.update(signingInput);
    return verifier.verify(signature);
  }

  /**
   * ECDSA JWS signatures are the raw {@code R || S} pair (RFC 7518 section 3.4), while the JDK's
   * {@code Signature} expects a DER {@code SEQUENCE}. Convert before verifying.
   */
  private static boolean verifyEcdsa(
      String alg, String keyData, byte[] signingInput, byte[] signature)
      throws GeneralSecurityException {
    PublicKey key = publicKey(keyData);
    if (!(key instanceof ECPublicKey)) {
      throw new BundleVerificationException(
          "algorithm " + alg + " requires an EC public key, got " + key.getAlgorithm());
    }
    // Sized by the key's curve rather than the algorithm, as Go's dsig.UnpackECDSASignature does.
    int coordinateLength = (((ECPublicKey) key).getParams().getCurve().getField().getFieldSize() + 7) / 8;
    int expectedLength = 2 * coordinateLength;
    if (signature.length != expectedLength) {
      // A wrong length is a malformed signature, not a crypto failure; reject before the JDK
      // produces a less specific error.
      return false;
    }
    Signature verifier = Signature.getInstance(ecdsaAlgorithm(alg));
    verifier.initVerify(key);
    verifier.update(signingInput);
    return verifier.verify(toDerSignature(signature));
  }

  /** Wrap a raw {@code R || S} pair into the DER {@code SEQUENCE { INTEGER r, INTEGER s }}. */
  private static byte[] toDerSignature(byte[] raw) {
    int half = raw.length / 2;
    byte[] r = new byte[half];
    byte[] s = new byte[half];
    System.arraycopy(raw, 0, r, 0, half);
    System.arraycopy(raw, half, s, 0, half);
    byte[] rDer = derInteger(new BigInteger(1, r));
    byte[] sDer = derInteger(new BigInteger(1, s));
    int contentLength = rDer.length + sDer.length;

    // A SEQUENCE body over 127 bytes needs the long-form length encoding. Two P-521 integers can
    // reach ~140 bytes, so both forms are reachable in practice.
    byte[] header = contentLength < 128
        ? new byte[] {0x30, (byte) contentLength}
        : new byte[] {0x30, (byte) 0x81, (byte) contentLength};
    byte[] out = new byte[header.length + contentLength];
    System.arraycopy(header, 0, out, 0, header.length);
    System.arraycopy(rDer, 0, out, header.length, rDer.length);
    System.arraycopy(sDer, 0, out, header.length + rDer.length, sDer.length);
    return out;
  }

  private static byte[] derInteger(BigInteger value) {
    byte[] bytes = value.toByteArray(); // already minimal two's-complement, sign bit handled
    byte[] out = new byte[bytes.length + 2];
    out[0] = 0x02;
    out[1] = (byte) bytes.length;
    System.arraycopy(bytes, 0, out, 2, bytes.length);
    return out;
  }

  /** The JCA name for an {@code HS*} algorithm, spelled out rather than built from the JWS name. */
  private static String hmacAlgorithm(String alg) {
    switch (alg) {
      case "HS256":
        return "HmacSHA256";
      case "HS384":
        return "HmacSHA384";
      default:
        return "HmacSHA512";
    }
  }

  private static String rsaAlgorithm(String alg) {
    switch (alg) {
      case "RS256":
        return "SHA256withRSA";
      case "RS384":
        return "SHA384withRSA";
      default:
        return "SHA512withRSA";
    }
  }

  private static String ecdsaAlgorithm(String alg) {
    switch (alg) {
      case "ES256":
        return "SHA256withECDSA";
      case "ES384":
        return "SHA384withECDSA";
      default:
        return "SHA512withECDSA";
    }
  }

  private static PSSParameterSpec pssParams(String alg) {
    int bits = "PS256".equals(alg) ? 256 : "PS384".equals(alg) ? 384 : 512;
    String digest = "SHA-" + bits;
    return new PSSParameterSpec(digest, "MGF1", new MGF1ParameterSpec(digest), bits / 8, 1);
  }

  /**
   * The key to verify with for a PEM block, parsed once per distinct key rather than on every
   * activation: an EC private key's public point, in particular, is computed from its scalar.
   */
  private static PublicKey publicKey(String keyData) throws GeneralSecurityException {
    PublicKey cached = PARSED_KEYS.get(keyData);
    if (cached == null) {
      cached = parsePublicKey(keyData);
      PARSED_KEYS.put(keyData, cached);
    }
    return cached;
  }

  /**
   * Parse a PEM public key, certificate or private key into the key to verify with.
   *
   * <p>Accepts the block types OPA's {@code parseVerificationKey} accepts: {@code PUBLIC KEY}
   * (PKIX/SPKI), {@code RSA PUBLIC KEY} (PKCS#1), {@code CERTIFICATE} (the certificate's subject
   * public key is used), and the private keys {@code RSA PRIVATE KEY} (PKCS#1), {@code PRIVATE KEY}
   * (PKCS#8) and {@code EC PRIVATE KEY} (SEC 1), whose public half is used.
   */
  private static PublicKey parsePublicKey(String keyData) throws GeneralSecurityException {
    Matcher m = PEM_BLOCK.matcher(keyData);
    if (!m.find()) {
      throw new BundleVerificationException(
          "failed to parse PEM block containing the verification key");
    }
    String type = m.group(1);
    byte[] der;
    try {
      der = Base64.getMimeDecoder().decode(m.group(2));
    } catch (IllegalArgumentException e) {
      throw new BundleVerificationException(
          "verification key is not valid base64 inside its PEM block", e);
    }

    switch (type) {
      case "PUBLIC KEY":
        return publicKeyFromSpki(der);
      case "RSA PUBLIC KEY":
        return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(wrapPkcs1(der)));
      case "CERTIFICATE":
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate cert =
            (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
        return cert.getPublicKey();
      case "RSA PRIVATE KEY":
      case "PRIVATE KEY":
      case "EC PRIVATE KEY":
        // OPA verifies with the public half of a private key, too.
        return PrivateKeyParser.publicKeyOf(type, der);
      default:
        throw new BundleVerificationException(
            "unsupported PEM block type for a verification key: " + type
                + " (expected PUBLIC KEY, RSA PUBLIC KEY, CERTIFICATE, or a private key)");
    }
  }

  /**
   * Build a key from a SubjectPublicKeyInfo, trying each algorithm the JDK might need — the DER
   * carries its own OID, but {@link KeyFactory} still has to be asked for a specific algorithm.
   */
  private static PublicKey publicKeyFromSpki(byte[] der) throws GeneralSecurityException {
    X509EncodedKeySpec spec = new X509EncodedKeySpec(der);
    GeneralSecurityException last = null;
    for (String algorithm : new String[] {"RSA", "EC", "RSASSA-PSS"}) {
      try {
        return KeyFactory.getInstance(algorithm).generatePublic(spec);
      } catch (GeneralSecurityException e) {
        last = e;
      }
    }
    throw new BundleVerificationException(
        "unsupported public key in verification key PEM (expected RSA or EC)", last);
  }

  /**
   * Wrap a PKCS#1 {@code RSAPublicKey} in the SubjectPublicKeyInfo envelope that {@link
   * X509EncodedKeySpec} requires. The AlgorithmIdentifier is the fixed 15-byte {@code
   * rsaEncryption} + {@code NULL} sequence.
   */
  private static byte[] wrapPkcs1(byte[] pkcs1) {
    byte[] algorithmId = {
      0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d,
      0x01, 0x01, 0x01, 0x05, 0x00
    };
    byte[] bitString = derTagged((byte) 0x03, prefixUnusedBits(pkcs1));
    byte[] body = new byte[algorithmId.length + bitString.length];
    System.arraycopy(algorithmId, 0, body, 0, algorithmId.length);
    System.arraycopy(bitString, 0, body, algorithmId.length, bitString.length);
    return derTagged((byte) 0x30, body);
  }

  /** Prepend the BIT STRING "unused bits" octet, always zero for whole-byte content. */
  private static byte[] prefixUnusedBits(byte[] content) {
    byte[] out = new byte[content.length + 1];
    System.arraycopy(content, 0, out, 1, content.length);
    return out;
  }

  /** Wrap {@code content} in a DER TLV with the given tag, using definite-length encoding. */
  private static byte[] derTagged(byte tag, byte[] content) {
    byte[] length = derLength(content.length);
    byte[] out = new byte[1 + length.length + content.length];
    out[0] = tag;
    System.arraycopy(length, 0, out, 1, length.length);
    System.arraycopy(content, 0, out, 1 + length.length, content.length);
    return out;
  }

  private static byte[] derLength(int length) {
    if (length < 128) {
      return new byte[] {(byte) length};
    }
    int byteCount = 0;
    for (int v = length; v != 0; v >>>= 8) {
      byteCount++;
    }
    byte[] out = new byte[byteCount + 1];
    out[0] = (byte) (0x80 | byteCount);
    for (int i = byteCount; i >= 1; i--) {
      out[i] = (byte) (length & 0xFF);
      length >>>= 8;
    }
    return out;
  }
}
