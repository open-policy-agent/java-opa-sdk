package io.github.open_policy_agent.opa.bundle;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * Verifies the signature of a bundle tarball without loading it.
 *
 * <p>{@link TarballBundleLoader} verifies as part of loading, which is what most callers want. This
 * entry point exists for bundles that are consumed some other way — notably discovery bundles, whose
 * payload is an OPA configuration rather than policy and data, and which therefore must be checked
 * <em>before</em> anything in them is acted on.
 *
 * <p>Both paths share {@link BundleVerifier#verifyBundle}, so the verification rules cannot diverge
 * between them.
 */
public final class SignedTarball {

  private SignedTarball() {}

  /**
   * Verify a gzipped bundle tarball, throwing unless it is trustworthy.
   *
   * <p>Applies OPA's <a
   * href="https://www.openpolicyagent.org/docs/management-bundles#signature-verification">signature
   * verification matrix</a>: a bundle carrying a {@code .signatures.json} is rejected when no key is
   * configured, a {@code signing} block requires the bundle to be signed, and a signed bundle must
   * have a valid JWS whose file set and digests match the tarball exactly. Returns normally when
   * there is nothing to verify: an unsigned bundle with no {@code signing} block.
   *
   * @param tarball the raw {@code .tar.gz} bytes
   * @param signing the {@code signing} block for this bundle, or {@code null} if it has none
   * @param keys the top-level {@code keys} block, or {@code null} if none are configured
   * @param maxDecompressedBytes ceiling on the total decompressed size, to bound the buffering this
   *     performs on not-yet-trusted input
   * @throws BundleVerificationException if the bundle is not trustworthy
   * @throws IllegalArgumentException if the tarball cannot be read
   */
  public static void verify(
      byte[] tarball,
      SigningConfig signing,
      Map<String, KeyConfig> keys,
      long maxDecompressedBytes) {
    if (!BundleVerifier.verificationConfigured(signing, keys)) {
      // Nothing to verify against, but a bundle that ships signatures must still be rejected rather
      // than trusted; scan for that file alone and let verifyBundle decide.
      BundleVerifier.verifyBundle(signing, keys, findSignatures(tarball, maxDecompressedBytes), List.of());
      return;
    }

    byte[] signaturesJson = null;
    String signaturesPath = null;
    List<BundleVerifier.BundleEntry> entries = new ArrayList<>();
    try (InputStream in = new ByteArrayInputStream(tarball);
        GZIPInputStream gzipIn = new GZIPInputStream(in);
        TarArchiveInputStream tarIn = new TarArchiveInputStream(gzipIn, true)) {
      TarArchiveEntry entry;
      long total = 0;
      while ((entry = tarIn.getNextEntry()) != null) {
        if (!TarballBundleLoader.isRegularFile(entry)) {
          continue;
        }
        String name = normalize(entry.getName());
        byte[] content = readWithLimit(tarIn, maxDecompressedBytes - total);
        total += content.length;
        if (SignatureHasher.isSignaturesFile(name)) {
          if (signaturesJson != null) {
            throw SignatureHasher.multipleSignaturesFiles(signaturesPath, name);
          }
          signaturesPath = name;
          signaturesJson = content;
        } else {
          entries.add(new BundleVerifier.BundleEntry(name, content));
        }
      }
    } catch (IOException e) {
      throw new IllegalArgumentException("Error reading bundle for verification: " + e.getMessage(), e);
    }

    BundleVerifier.verifyBundle(signing, keys, signaturesJson, entries);
  }

  /**
   * Locate {@code .signatures.json} without retaining any other entry, for the case where no key is
   * configured and its mere presence is enough to reject the bundle. Every entry is scanned so a
   * second signatures file is reported as OPA reports it.
   */
  private static byte[] findSignatures(byte[] tarball, long maxDecompressedBytes) {
    byte[] signaturesJson = null;
    String signaturesPath = null;
    try (InputStream in = new ByteArrayInputStream(tarball);
        GZIPInputStream gzipIn = new GZIPInputStream(in);
        TarArchiveInputStream tarIn = new TarArchiveInputStream(gzipIn, true)) {
      TarArchiveEntry entry;
      while ((entry = tarIn.getNextEntry()) != null) {
        String name = normalize(entry.getName());
        if (TarballBundleLoader.isRegularFile(entry) && SignatureHasher.isSignaturesFile(name)) {
          if (signaturesJson != null) {
            throw SignatureHasher.multipleSignaturesFiles(signaturesPath, name);
          }
          signaturesPath = name;
          signaturesJson = readWithLimit(tarIn, maxDecompressedBytes);
        }
      }
    } catch (IOException e) {
      throw new IllegalArgumentException("Error reading bundle for verification: " + e.getMessage(), e);
    }
    return signaturesJson;
  }

  /** Strip a single leading {@code /}, matching Go's {@code TrimPrefix} on bundle paths. */
  private static String normalize(String name) {
    return name.startsWith("/") ? name.substring(1) : name;
  }

  private static byte[] readWithLimit(InputStream in, long remaining) throws IOException {
    if (remaining <= 0) {
      throw new IOException("Decompressed bundle size exceeds the configured limit");
    }
    int toRead = remaining >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) (remaining + 1);
    byte[] bytes = in.readNBytes(toRead);
    if (bytes.length > remaining) {
      throw new IOException("Decompressed bundle size exceeds the configured limit");
    }
    return bytes;
  }
}
