package io.github.open_policy_agent.opa.plugins;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/**
 * Packs serialized decision events into gzip-compressed JSON arrays of at most {@code limit} bytes,
 * the request bodies OPA's decision log plugin uploads.
 *
 * <p>The compressed size of a chunk is only known once it has been compressed, so, like OPA's
 * {@code chunkEncoder}, this keeps an estimate of how many uncompressed bytes fit the limit. A chunk
 * takes events up to the estimate and is compressed; when the result is too large it takes fewer
 * events and is compressed again. Every chunk returned has been measured, so none exceeds the limit.
 * A result that is too large lowers the estimate to the ratio it compressed at, and one below 90% of
 * the limit while more events were waiting raises it. The estimate carries over to the next upload.
 *
 * <p>Not thread-safe: the caller serializes uploads.
 */
final class GzipChunkEncoder {

  /** The smallest {@code upload_size_limit_bytes} OPA accepts: one minimal event plus gzip framing. */
  static final long MIN_LIMIT = 90;
  /** The largest {@code upload_size_limit_bytes} OPA accepts, about 4GB. */
  static final long MAX_LIMIT = 4294967296L;

  // OPA's encCompressedLimitThreshold: a chunk between 90% and 100% of the limit is a good fit.
  private static final double THRESHOLD = 0.9;

  /** The events {@code [start, end)} of a batch, compressed into one request body. */
  record Chunk(int start, int end, byte[] body) {}

  private final long limit;
  // Uncompressed bytes, brackets and commas included, expected to compress to at most the limit.
  private long target;

  GzipChunkEncoder(long limit) {
    this.limit = limit;
    this.target = limit;
  }

  long limit() {
    return limit;
  }

  /**
   * Compress the longest run of events starting at {@code start} that the estimate allows and that
   * fits the limit.
   *
   * @param events the serialized events of the batch, each a JSON object in UTF-8
   * @param start the index of the first event that has not been sent yet
   * @return the chunk, or null when the event at {@code start} exceeds the limit on its own
   */
  Chunk next(List<byte[]> events, int start) {
    int end = take(events, start, events.size(), target);
    byte[] body = gzip(events, start, end);
    while (body.length > limit) {
      // An event too large on its own says nothing about how the events around it compress.
      if (end - start == 1) {
        return null;
      }
      target = Math.max(1, estimate(uncompressedSize(events, start, end), body.length));
      // At least one event fewer, so this always ends.
      end = take(events, start, end - 1, target);
      body = gzip(events, start, end);
    }
    if (end < events.size() && body.length < limit * THRESHOLD) {
      target = Math.max(target, estimate(uncompressedSize(events, start, end), body.length));
    }
    return new Chunk(start, end, body);
  }

  /** The uncompressed size that should compress to about 90% of the limit, at this chunk's ratio. */
  private long estimate(long size, int compressed) {
    return (long) (size * (limit * THRESHOLD / compressed));
  }

  /** The end of the run from {@code start} whose uncompressed size stays within {@code budget}; at least one event. */
  private static int take(List<byte[]> events, int start, int max, long budget) {
    int end = start + 1;
    long size = 2 + events.get(start).length;
    while (end < max && size + events.get(end).length + 1 <= budget) {
      size += events.get(end).length + 1;
      end++;
    }
    return end;
  }

  private static long uncompressedSize(List<byte[]> events, int start, int end) {
    long size = 1 + (end - start);
    for (int i = start; i < end; i++) {
      size += events.get(i).length;
    }
    return size;
  }

  /** The JSON array of the events {@code [start, end)}, gzip-compressed at the default level, as Go's gzip.NewWriter does. */
  static byte[] gzip(List<byte[]> events, int start, int end) {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gz = new GZIPOutputStream(out, 8192)) {
      gz.write('[');
      for (int i = start; i < end; i++) {
        if (i > start) {
          gz.write(',');
        }
        gz.write(events.get(i));
      }
      gz.write(']');
    } catch (IOException e) {
      throw new UncheckedIOException(e); // in memory, so not expected
    }
    return out.toByteArray();
  }
}
