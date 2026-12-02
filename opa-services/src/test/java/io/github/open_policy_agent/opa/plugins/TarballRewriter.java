package io.github.open_policy_agent.opa.plugins;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

/** Test helper for editing a {@code .tar.gz} bundle in memory. */
final class TarballRewriter {

  private TarballRewriter() {}

  /** Copy {@code tarball}, replacing the content of {@code entryName}. */
  static byte[] replace(byte[] tarball, String entryName, String content) {
    return rewrite(tarball, entryName, content);
  }

  /** Copy {@code tarball}, dropping {@code entryName} entirely. */
  static byte[] remove(byte[] tarball, String entryName) {
    return rewrite(tarball, entryName, null);
  }

  private static byte[] rewrite(byte[] tarball, String entryName, String content) {
    ByteArrayOutputStream byteOut = new ByteArrayOutputStream();
    try (TarArchiveInputStream tarIn =
            new TarArchiveInputStream(new GZIPInputStream(new ByteArrayInputStream(tarball)), true);
        GZIPOutputStream gzipOut = new GZIPOutputStream(byteOut);
        TarArchiveOutputStream tarOut = new TarArchiveOutputStream(gzipOut)) {
      tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
      TarArchiveEntry entry;
      while ((entry = tarIn.getNextEntry()) != null) {
        byte[] bytes = tarIn.readAllBytes();
        if (entry.getName().equals(entryName)) {
          if (content == null) {
            continue;
          }
          bytes = content.getBytes(StandardCharsets.UTF_8);
        }
        TarArchiveEntry out = new TarArchiveEntry(entry.getName());
        out.setSize(bytes.length);
        tarOut.putArchiveEntry(out);
        tarOut.write(bytes);
        tarOut.closeArchiveEntry();
      }
      tarOut.finish();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return byteOut.toByteArray();
  }
}
