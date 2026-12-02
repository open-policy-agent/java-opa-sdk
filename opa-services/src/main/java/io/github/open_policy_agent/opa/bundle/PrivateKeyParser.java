package io.github.open_policy_agent.opa.bundle;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;

/**
 * The public half of a private key in a verification key's PEM block.
 *
 * <p>OPA accepts {@code RSA PRIVATE KEY}, {@code PRIVATE KEY} and {@code EC PRIVATE KEY} blocks as a
 * key's {@code key} ({@code parseVerificationKey} in {@code v1/bundle/verify.go}) and verifies with
 * their public half. The JDK cannot derive that from a private key spec, so this reads the DER
 * itself: an RSA key carries its modulus and public exponent, and an EC public point is computed
 * from the private scalar, as Go's {@code ecdsa.ParseRawPrivateKey} does, rather than taken from the
 * optional copy a SEC 1 key may embed.
 */
final class PrivateKeyParser {

  private static final String RSA_ENCRYPTION = "1.2.840.113549.1.1.1";
  private static final String EC_PUBLIC_KEY = "1.2.840.10045.2.1";

  private PrivateKeyParser() {}

  /** The public key for a PEM block of type {@code type} holding {@code der}. */
  static PublicKey publicKeyOf(String type, byte[] der) throws GeneralSecurityException {
    switch (type) {
      case "RSA PRIVATE KEY":
        return rsaPublicKey(der);
      case "EC PRIVATE KEY":
        return ecPublicKey(der, null);
      default: // "PRIVATE KEY", PKCS #8
        Der info = new Der(der).sequence();
        info.integer(); // version
        Der algorithm = info.sequence();
        String oid = algorithm.oid();
        byte[] key = info.octetString();
        if (RSA_ENCRYPTION.equals(oid)) {
          return rsaPublicKey(key);
        }
        if (EC_PUBLIC_KEY.equals(oid)) {
          return ecPublicKey(key, algorithm.hasMore() ? algorithm.oid() : null);
        }
        throw new BundleVerificationException(
            "unsupported private key algorithm " + oid + " in verification key (expected RSA or EC)");
    }
  }

  /** PKCS #1 {@code RSAPrivateKey}: version, modulus, public exponent, then the private fields. */
  private static PublicKey rsaPublicKey(byte[] der) throws GeneralSecurityException {
    Der key = new Der(der).sequence();
    key.integer(); // version
    BigInteger modulus = key.integer();
    BigInteger publicExponent = key.integer();
    return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, publicExponent));
  }

  /**
   * SEC 1 {@code ECPrivateKey}: version 1, the private scalar, then the curve as an optional
   * {@code [0]} field. A PKCS #8 wrapper's curve takes precedence, as in Go.
   */
  private static PublicKey ecPublicKey(byte[] der, String wrapperCurve) throws GeneralSecurityException {
    Der key = new Der(der).sequence();
    if (!BigInteger.ONE.equals(key.integer())) {
      throw new BundleVerificationException("unknown EC private key version in verification key");
    }
    BigInteger scalar = new BigInteger(1, key.octetString());
    String curve = wrapperCurve;
    if (curve == null && key.hasMore() && key.peekTag() == 0xA0) {
      curve = key.explicit(0xA0).oid();
    }
    if (curve == null) {
      throw new BundleVerificationException("EC private key in verification key does not name its curve");
    }
    AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
    try {
      parameters.init(new ECGenParameterSpec(curve));
    } catch (GeneralSecurityException e) {
      throw new BundleVerificationException("unsupported elliptic curve " + curve + " in verification key", e);
    }
    ECParameterSpec spec = parameters.getParameterSpec(ECParameterSpec.class);
    if (scalar.signum() <= 0 || scalar.compareTo(spec.getOrder()) >= 0) {
      throw new BundleVerificationException("invalid EC private key in verification key");
    }
    ECPoint point = multiply(spec, scalar);
    return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, spec));
  }

  /** {@code k} times the curve's generator, by double-and-add in affine coordinates. */
  private static ECPoint multiply(ECParameterSpec spec, BigInteger k) {
    BigInteger p = ((ECFieldFp) spec.getCurve().getField()).getP();
    BigInteger a = spec.getCurve().getA();
    ECPoint result = ECPoint.POINT_INFINITY;
    for (int i = k.bitLength() - 1; i >= 0; i--) {
      result = add(result, result, a, p);
      if (k.testBit(i)) {
        result = add(result, spec.getGenerator(), a, p);
      }
    }
    return result;
  }

  private static ECPoint add(ECPoint first, ECPoint second, BigInteger a, BigInteger p) {
    if (first.equals(ECPoint.POINT_INFINITY)) {
      return second;
    }
    if (second.equals(ECPoint.POINT_INFINITY)) {
      return first;
    }
    BigInteger x1 = first.getAffineX();
    BigInteger y1 = first.getAffineY();
    BigInteger x2 = second.getAffineX();
    BigInteger y2 = second.getAffineY();
    BigInteger slope;
    if (x1.equals(x2)) {
      if (y1.add(y2).mod(p).signum() == 0) {
        return ECPoint.POINT_INFINITY;
      }
      slope = x1.pow(2).multiply(BigInteger.valueOf(3)).add(a).multiply(y1.shiftLeft(1).modInverse(p)).mod(p);
    } else {
      slope = y2.subtract(y1).multiply(x2.subtract(x1).modInverse(p)).mod(p);
    }
    BigInteger x3 = slope.pow(2).subtract(x1).subtract(x2).mod(p);
    BigInteger y3 = slope.multiply(x1.subtract(x3)).subtract(y1).mod(p);
    return new ECPoint(x3, y3);
  }

  /** Just enough DER to walk the key structures: definite lengths, one element at a time. */
  private static final class Der {
    private final byte[] bytes;
    private int position;
    private final int end;

    Der(byte[] bytes) {
      this(bytes, 0, bytes.length);
    }

    private Der(byte[] bytes, int start, int end) {
      this.bytes = bytes;
      this.position = start;
      this.end = end;
    }

    boolean hasMore() {
      return position < end;
    }

    int peekTag() {
      return bytes[position] & 0xFF;
    }

    Der sequence() {
      return explicit(0x30);
    }

    /** The contents of the next element, which must have tag {@code tag}, as a reader. */
    Der explicit(int tag) {
      int[] span = next(tag);
      return new Der(bytes, span[0], span[1]);
    }

    BigInteger integer() {
      int[] span = next(0x02);
      if (span[0] == span[1]) {
        throw malformed(); // DER has no zero-length INTEGER
      }
      return new BigInteger(Arrays.copyOfRange(bytes, span[0], span[1]));
    }

    byte[] octetString() {
      int[] span = next(0x04);
      return Arrays.copyOfRange(bytes, span[0], span[1]);
    }

    String oid() {
      int[] span = next(0x06);
      StringBuilder out = new StringBuilder();
      long value = 0;
      boolean first = true;
      for (int i = span[0]; i < span[1]; i++) {
        value = (value << 7) | (bytes[i] & 0x7F);
        if ((bytes[i] & 0x80) == 0) {
          if (first) {
            int arc = (int) Math.min(value / 40, 2);
            out.append(arc).append('.').append(value - 40L * arc);
            first = false;
          } else {
            out.append('.').append(value);
          }
          value = 0;
        }
      }
      return out.toString();
    }

    /** Read the next element's header, returning the start and end of its contents. */
    private int[] next(int tag) {
      if (position + 2 > end || (bytes[position] & 0xFF) != tag) {
        throw malformed();
      }
      position++;
      int length = bytes[position++] & 0xFF;
      if (length >= 0x80) {
        int octets = length & 0x7F;
        if (octets == 0 || octets > 4 || position + octets > end) {
          throw malformed();
        }
        length = 0;
        for (int i = 0; i < octets; i++) {
          length = (length << 8) | (bytes[position++] & 0xFF);
        }
      }
      if (length < 0 || position + length > end) {
        throw malformed();
      }
      int[] span = {position, position + length};
      position += length;
      return span;
    }

    private static BundleVerificationException malformed() {
      return new BundleVerificationException("malformed private key in verification key PEM");
    }
  }
}
