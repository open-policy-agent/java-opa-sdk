package io.github.open_policy_agent.opa.bundle;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * Verification keys given as private keys, which OPA accepts ({@code parseVerificationKey} in
 * {@code v1/bundle/verify.go}) and verifies with their public half, and ECDSA signatures sized by
 * the key's curve.
 */
class JwsVerifierTest {

  private static final byte[] INPUT = "header.payload".getBytes(StandardCharsets.UTF_8);

  @Test
  void verifiesWithAPkcs8RsaPrivateKey() throws Exception {
    KeyPair pair = generate("RSA", null);
    String pem = pem("PRIVATE KEY", pair.getPrivate().getEncoded());

    assertVerifies("RS256", pem, sign("SHA256withRSA", pair.getPrivate()));
    assertVerifies("PS256", pem, sign("RSASSA-PSS-256", pair.getPrivate()));
  }

  @Test
  void verifiesWithAPkcs1RsaPrivateKey() throws Exception {
    KeyPair pair = generate("RSA", null);
    byte[] pkcs8 = pair.getPrivate().getEncoded();
    // A 2048-bit PKCS #8 key wraps its PKCS #1 RSAPrivateKey in an OCTET STRING at a fixed offset.
    assertEquals(0x04, pkcs8[22]);
    byte[] pkcs1 = java.util.Arrays.copyOfRange(pkcs8, 26, pkcs8.length);

    assertVerifies("RS256", pem("RSA PRIVATE KEY", pkcs1), sign("SHA256withRSA", pair.getPrivate()));
  }

  @Test
  void verifiesWithAPkcs8EcPrivateKey() throws Exception {
    KeyPair pair = generate("EC", "secp256r1");

    assertVerifies(
        "ES256",
        pem("PRIVATE KEY", pair.getPrivate().getEncoded()),
        sign("SHA256withECDSAinP1363Format", pair.getPrivate()));
  }

  /** A SEC 1 key naming its curve; the public point is computed from the scalar, as Go does. */
  @Test
  void verifiesWithASec1EcPrivateKey() throws Exception {
    KeyPair pair = generate("EC", "secp384r1");
    byte[] scalar = unsigned(((ECPrivateKey) pair.getPrivate()).getS(), 48);
    byte[] secp384r1 = {0x06, 0x05, 0x2B, (byte) 0x81, 0x04, 0x00, 0x22};
    byte[] sec1 =
        der(0x30, concat(new byte[] {0x02, 0x01, 0x01}, der(0x04, scalar), der(0xA0, secp384r1)));

    assertVerifies("ES384", pem("EC PRIVATE KEY", sec1), sign("SHA384withECDSAinP1363Format", pair.getPrivate()));
  }

  @Test
  void aSignatureFromAnotherKeyStillFails() throws Exception {
    KeyPair pair = generate("EC", "secp256r1");
    KeyPair other = generate("EC", "secp256r1");

    assertThrows(
        BundleVerificationException.class,
        () ->
            JwsVerifier.verify(
                "ES256",
                new KeyConfig().setKey(pem("PRIVATE KEY", pair.getPrivate().getEncoded())),
                INPUT,
                sign("SHA256withECDSAinP1363Format", other.getPrivate())));
  }

  /** Go's crypto/rsa (1.24+) refuses RSA keys under 1024 bits, which can be factored. */
  @Test
  void rejectsRsaKeysUnder1024Bits() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(512);
    KeyPair pair = generator.generateKeyPair();

    BundleVerificationException ex =
        assertThrows(
            BundleVerificationException.class,
            () ->
                JwsVerifier.verify(
                    "RS256",
                    new KeyConfig().setKey(pem("PUBLIC KEY", pair.getPublic().getEncoded())),
                    INPUT,
                    sign("SHA256withRSA", pair.getPrivate())));
    assertEquals(true, ex.getMessage().contains("512-bit RSA key"), ex.getMessage());
  }

  /** A malformed private key fails as a key error, not with an exception from deep in the parser. */
  @Test
  void rejectsAPrivateKeyWithAnEmptyInteger() {
    byte[] empty = {0x30, 0x05, 0x02, 0x01, 0x00, 0x02, 0x00};

    assertThrows(
        BundleVerificationException.class,
        () -> JwsVerifier.verify("RS256", new KeyConfig().setKey(pem("RSA PRIVATE KEY", empty)), INPUT, new byte[256]));
  }

  /** Go sizes an ECDSA signature by the key's curve, not by the algorithm's hash. */
  @Test
  void sizesEcdsaSignaturesByTheKeysCurve() throws Exception {
    KeyPair pair = generate("EC", "secp384r1");

    assertVerifies(
        "ES256",
        pem("PUBLIC KEY", pair.getPublic().getEncoded()),
        sign("SHA256withECDSAinP1363Format", pair.getPrivate()));
  }

  private static void assertVerifies(String algorithm, String pem, byte[] signature) {
    assertDoesNotThrow(() -> JwsVerifier.verify(algorithm, new KeyConfig().setKey(pem), INPUT, signature));
  }

  private static KeyPair generate(String algorithm, String curve) throws GeneralSecurityException {
    KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
    if (curve == null) {
      generator.initialize(2048);
    } else {
      generator.initialize(new ECGenParameterSpec(curve));
    }
    return generator.generateKeyPair();
  }

  private static byte[] sign(String algorithm, PrivateKey key) throws GeneralSecurityException {
    Signature signer;
    if (algorithm.equals("RSASSA-PSS-256")) {
      signer = Signature.getInstance("RSASSA-PSS");
      signer.setParameter(
          new java.security.spec.PSSParameterSpec(
              "SHA-256", "MGF1", java.security.spec.MGF1ParameterSpec.SHA256, 32, 1));
    } else {
      signer = Signature.getInstance(algorithm);
    }
    signer.initSign(key);
    signer.update(INPUT);
    return signer.sign();
  }

  private static String pem(String type, byte[] der) {
    String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
    return "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n";
  }

  private static byte[] unsigned(BigInteger value, int length) {
    byte[] raw = value.toByteArray();
    byte[] out = new byte[length];
    int copy = Math.min(raw.length, length);
    System.arraycopy(raw, raw.length - copy, out, length - copy, copy);
    return out;
  }

  /** A DER element with a short-form length, which every structure here fits. */
  private static byte[] der(int tag, byte[] contents) {
    return concat(new byte[] {(byte) tag, (byte) contents.length}, contents);
  }

  private static byte[] concat(byte[]... parts) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] part : parts) {
      out.write(part, 0, part.length);
    }
    return out.toByteArray();
  }
}
