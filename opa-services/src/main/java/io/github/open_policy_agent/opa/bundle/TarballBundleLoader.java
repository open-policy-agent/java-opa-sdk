package io.github.open_policy_agent.opa.bundle;

import io.github.open_policy_agent.opa.config.Config;
import io.github.open_policy_agent.opa.storage.Store;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

public class TarballBundleLoader implements BundleLoader {
  private static final long DEFAULT_MAX_DECOMPRESSED_SIZE =
      Config.BundleConfig.DEFAULT_MAX_SIZE_BYTES;

  private final Path path;
  private final byte[] data;
  private final String id;
  private final long maxDecompressedBytes;

  private SigningConfig signing;
  private Map<String, KeyConfig> keys;
  private boolean skipVerification;

  public TarballBundleLoader(String id, Path path) {
    this(id, path, DEFAULT_MAX_DECOMPRESSED_SIZE);
  }

  public TarballBundleLoader(String id, Path path, long maxDecompressedBytes) {
    this.path = path;
    this.data = null;
    this.id = id;
    this.maxDecompressedBytes = maxDecompressedBytes;
  }

  public TarballBundleLoader(String id, byte[] data) {
    this(id, data, DEFAULT_MAX_DECOMPRESSED_SIZE);
  }

  public TarballBundleLoader(String id, byte[] data, long maxDecompressedBytes) {
    this.path = null;
    this.data = data;
    this.id = id;
    this.maxDecompressedBytes = maxDecompressedBytes;
  }

  /**
   * Supply the signature verification material for this bundle.
   *
   * <p>Verification is enabled by either argument, mirroring how Go-OPA derives a bundle's
   * verification config (see {@link BundleVerifier#verifyBundle}):
   *
   * <ul>
   *   <li><strong>{@code signing} non-null</strong> — the bundle must be signed. A missing {@code
   *       .signatures.json} is a failure, as are a bad JWS, a scope mismatch, or any file whose
   *       digest does not match.
   *   <li><strong>{@code signing} null, {@code keys} non-empty</strong> — a signed bundle gets the
   *       same checks, with the key chosen by the JWS {@code kid} header (or the deprecated {@code
   *       keyid} claim), but an unsigned bundle loads: as in OPA, keys alone do not opt a bundle
   *       into verification.
   *   <li><strong>both absent</strong> — an unsigned bundle loads as before, but a bundle that
   *       <em>does</em> carry a {@code .signatures.json} is rejected rather than loaded unchecked
   *       (see {@link #createBundleFromStream}).
   * </ul>
   *
   * <p>On any failure nothing is written to the store and {@link BundleVerificationException} is
   * thrown.
   *
   * @param signing the bundle's {@code signing} block, or {@code null} if it has none
   * @param keys the top-level {@code keys} block, or {@code null} if none are configured
   */
  public TarballBundleLoader withSignatureVerification(
      SigningConfig signing, Map<String, KeyConfig> keys) {
    this.signing = signing;
    this.keys = keys;
    return this;
  }

  /**
   * Load the bundle without checking its signature, as OPA's {@code WithSkipBundleVerification}
   * does: {@code .signatures.json} is ignored, and any {@link #withSignatureVerification} settings
   * have no effect. {@code opa eval} loads bundles this way.
   */
  public TarballBundleLoader skipSignatureVerification() {
    this.skipVerification = true;
    return this;
  }

  /** Whether any verification material was supplied, so a signed bundle can be checked. */
  private boolean verificationConfigured() {
    return !skipVerification && BundleVerifier.verificationConfigured(signing, keys);
  }

  public Bundle load(Store store) {
    if (data != null) {
      return createBundleFromStream(id, new ByteArrayInputStream(data), store);
    }
    if (path == null) {
      throw new IllegalArgumentException("No bundle path or data provided");
    }
    if (!Files.exists(path)) {
      throw new IllegalArgumentException("The bundle does not exist: " + path);
    }
    if (!Files.isReadable(path)) {
      throw new IllegalArgumentException("The bundle is not readable: " + path);
    }
    try (var in = Files.newInputStream(path)) {
      byte[] magic = new byte[3];
      if (in.read(magic) != 3
          || magic[0] != (byte) 0x1F
          || magic[1] != (byte) 0x8B
          || magic[2] != (byte) 0x08) {
        throw new IllegalArgumentException("The bundle is not a tar.gz file: " + path);
      }
      return createBundleFromStream(id, Files.newInputStream(path), store);
    } catch (IOException e) {
      throw new IllegalArgumentException("Error reading the bundle: " + e.getMessage());
    }
  }

  private Bundle createBundleFromStream(String id, InputStream in, Store store) {
    BundleAssembler assembler = new BundleAssembler();
    // Buffer entries only when they might need verifying; otherwise they load inline as before.
    boolean buffering = verificationConfigured();

    // Plan and manifest bytes are buffered rather than loaded inline: tar entries arrive in
    // arbitrary order, and the mixed-format check needs to see the whole file set before deciding
    // which format to decode. Data and Rego files carry no format ambiguity, so they load inline —
    // except when verifying, where every entry must be buffered and digest-checked before any of it
    // reaches the store, and .signatures.json may arrive after the files it covers.
    byte[] planJson = null;
    byte[] planProto = null;
    byte[] manifestJson = null;
    byte[] manifestProto = null;
    byte[] signaturesJson = null;
    String signaturesPath = null;
    List<Entry> deferred = buffering ? new ArrayList<>() : null;

    try (GZIPInputStream gzipIn = new GZIPInputStream(in);
        TarArchiveInputStream tarIn = new TarArchiveInputStream(gzipIn, true)) {
      TarArchiveEntry entry;
      long totalDecompressedBytes = 0;
      while ((entry = tarIn.getNextEntry()) != null) {
        if (!isRegularFile(entry)) {
          continue;
        }
        String entryName =
            entry.getName().startsWith("/") ? entry.getName().substring(1) : entry.getName();
        if (entryName.equals(BundleFormat.PLAN_JSON)) {
          planJson = readWithLimit(tarIn, maxDecompressedBytes - totalDecompressedBytes);
          totalDecompressedBytes += planJson.length;
          recordForVerification(deferred, entryName, planJson);
        } else if (entryName.equals(BundleFormat.PLAN_PROTO)) {
          planProto = readWithLimit(tarIn, maxDecompressedBytes - totalDecompressedBytes);
          totalDecompressedBytes += planProto.length;
          recordForVerification(deferred, entryName, planProto);
        } else if (entryName.equals(BundleFormat.MANIFEST_PROTO)) {
          manifestProto = readWithLimit(tarIn, maxDecompressedBytes - totalDecompressedBytes);
          totalDecompressedBytes += manifestProto.length;
          recordForVerification(deferred, entryName, manifestProto);
        } else if (entryName.equals(BundleFormat.MANIFEST_JSON)) {
          manifestJson = readWithLimit(tarIn, maxDecompressedBytes - totalDecompressedBytes);
          totalDecompressedBytes += manifestJson.length;
          recordForVerification(deferred, entryName, manifestJson);
        } else if (SignatureHasher.isSignaturesFile(entryName)) {
          // Always consumed, never verified against itself, and never loaded into the bundle. As in
          // OPA, it is matched by base name under any directory, and a second one is an error
          // unless verification is skipped.
          if (skipVerification) {
            continue;
          }
          if (signaturesJson != null) {
            throw SignatureHasher.multipleSignaturesFiles(signaturesPath, entryName);
          }
          signaturesPath = entryName;
          signaturesJson = readWithLimit(tarIn, maxDecompressedBytes - totalDecompressedBytes);
          totalDecompressedBytes += signaturesJson.length;
        } else if (entryName.equals("data.json") || entryName.endsWith("/data.json")) {
          byte[] entryBytes = readWithLimit(tarIn, maxDecompressedBytes - totalDecompressedBytes);
          totalDecompressedBytes += entryBytes.length;
          if (buffering) {
            deferred.add(new Entry(entryName, entryBytes, EntryKind.DATA));
          } else {
            loadData(assembler, entryName, entryBytes);
          }
        } else if (entryName.endsWith(".rego")) {
          byte[] entryBytes = readWithLimit(tarIn, maxDecompressedBytes - totalDecompressedBytes);
          totalDecompressedBytes += entryBytes.length;
          if (buffering) {
            deferred.add(new Entry(entryName, entryBytes, EntryKind.REGO));
          } else {
            assembler.addRego(entryName, new String(entryBytes, StandardCharsets.UTF_8));
          }
        } else if (buffering) {
          // Files the loader itself ignores still carry a signed digest, so a signed bundle cannot
          // have e.g. its data.yaml or a WASM module swapped out unnoticed.
          byte[] entryBytes = readWithLimit(tarIn, maxDecompressedBytes - totalDecompressedBytes);
          totalDecompressedBytes += entryBytes.length;
          deferred.add(new Entry(entryName, entryBytes, EntryKind.OTHER));
        } else {
          long entrySize = Math.max(0, entry.getSize());
          totalDecompressedBytes += entrySize;
          if (totalDecompressedBytes > maxDecompressedBytes) {
            throw new IOException("Decompressed bundle size exceeds the configured limit");
          }
        }
      }

      // Every row of the verification matrix is decided in one shared place,
      // BundleVerifier.verifyBundle, so no loading path can drift from another. It throws unless
      // the bundle is trustworthy (or there was nothing to check), which is why nothing below has
      // reached the store yet.
      if (!skipVerification) {
        BundleVerifier.verifyBundle(signing, keys, signaturesJson, deferred == null ? List.of() : deferred);
      }

      if (deferred != null) {
        // Only now that every byte is accounted for do we build the bundle. Entries are dropped
        // from the list as they are consumed so their buffers become collectable during the load,
        // rather than being retained alongside the assembler's own copy until the method returns.
        for (Iterator<Entry> it = deferred.iterator(); it.hasNext(); ) {
          Entry e = it.next();
          if (e.kind == EntryKind.DATA) {
            loadData(assembler, e.name, e.content);
          } else if (e.kind == EntryKind.REGO) {
            assembler.addRego(e.name, new String(e.content, StandardCharsets.UTF_8));
          }
          it.remove();
        }
      }

      assembler.loadPlanAndManifest(
          bytesSource(planJson),
          bytesSource(planProto),
          bytesSource(manifestJson),
          bytesSource(manifestProto));

      return assembler.finish(id, store);
    } catch (IOException e) {
      throw new IllegalArgumentException("Error extracting bundle: " + e.getMessage(), e);
    }
  }

  /** Parse a {@code data.json} entry into the assembler under its directory prefix. */
  private static void loadData(BundleAssembler assembler, String entryName, byte[] entryBytes)
      throws IOException {
    int lastSlash = entryName.lastIndexOf('/');
    String dataPath = lastSlash < 0 ? "" : entryName.substring(0, lastSlash);
    assembler.loadData(dataPath, new ByteArrayInputStream(entryBytes));
  }

  /** Queue an already-buffered entry for digest verification, when verification is enabled. */
  private static void recordForVerification(List<Entry> deferred, String name, byte[] bytes) {
    if (deferred != null) {
      deferred.add(new Entry(name, bytes, EntryKind.OTHER));
    }
  }

  /** How a buffered entry should be loaded once its digest checks out. */
  private enum EntryKind {
    DATA,
    REGO,
    /** Verified but not loaded here — the plan and manifest are loaded from their own buffers. */
    OTHER
  }

  /** A buffered entry, which the verifier checks as is and the loader then consumes by kind. */
  private static final class Entry extends BundleVerifier.BundleEntry {
    private final EntryKind kind;

    Entry(String name, byte[] bytes, EntryKind kind) {
      super(name, bytes);
      this.kind = kind;
    }
  }

  /**
   * Whether a tar entry is a regular file. OPA's tarball loader reads only those ({@code
   * tar.TypeReg}, which Go's reader also uses for the old {@code TypeRegA}), and ignores links and
   * other special entries.
   */
  static boolean isRegularFile(TarArchiveEntry entry) {
    return !entry.isDirectory()
        && (entry.getLinkFlag() == TarConstants.LF_NORMAL || entry.getLinkFlag() == TarConstants.LF_OLDNORM);
  }

  /** An {@link InputStreamSource} over the buffered bytes, or {@code null} when the entry is absent. */
  private static InputStreamSource bytesSource(byte[] bytes) {
    return bytes != null ? () -> new ByteArrayInputStream(bytes) : null;
  }

  private static byte[] readWithLimit(InputStream in, long remaining) throws IOException {
    if (remaining <= 0) {
      throw new IOException(
          "Decompressed bundle size exceeds the configured limit");
    }
    int toRead = remaining >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) (remaining + 1);
    byte[] bytes = in.readNBytes(toRead);
    if (bytes.length > remaining) {
      throw new IOException(
          "Decompressed bundle size exceeds the configured limit");
    }
    return bytes;
  }
}
