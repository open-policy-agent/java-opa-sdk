package io.github.open_policy_agent.opa.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class GzipChunkEncoderTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** The JSON a gzip-compressed request body holds. */
  static String gunzip(byte[] body) {
    try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static byte[] event(String id, String payload) {
    return ("{\"decision_id\":\"" + id + "\",\"path\":\"authz/allow\",\"input\":{\"note\":\"" + payload + "\"},\"result\":true}")
        .getBytes(StandardCharsets.UTF_8);
  }

  /** Events with a payload of random hex, which compresses only to about half its size. */
  private static List<byte[]> randomEvents(int count, int maxPayload, long seed) {
    final Random random = new Random(seed);
    final List<byte[]> events = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      final byte[] payload = new byte[random.nextInt(maxPayload / 2 + 1)];
      random.nextBytes(payload);
      events.add(event("d" + i, HexFormat.of().formatHex(payload)));
    }
    return events;
  }

  private static List<byte[]> similarEvents(int count) {
    final List<byte[]> events = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      events.add(event("d" + i, "the same note in every decision"));
    }
    return events;
  }

  private static List<GzipChunkEncoder.Chunk> encodeAll(GzipChunkEncoder encoder, List<byte[]> events) {
    final List<GzipChunkEncoder.Chunk> chunks = new ArrayList<>();
    int start = 0;
    while (start < events.size()) {
      final GzipChunkEncoder.Chunk chunk = encoder.next(events, start);
      assertNotNull(chunk, "event " + start + " fits the limit on its own");
      chunks.add(chunk);
      start = chunk.end();
    }
    return chunks;
  }

  @Test
  void everyChunkFitsTheLimitAndHoldsItsEventsInOrder() {
    final long limit = 1024;
    final List<byte[]> events = randomEvents(400, 700, 42);
    final List<GzipChunkEncoder.Chunk> chunks = encodeAll(new GzipChunkEncoder(limit), events);

    int expected = 0;
    for (GzipChunkEncoder.Chunk chunk : chunks) {
      assertTrue(chunk.body().length <= limit, "chunk of " + chunk.body().length + " bytes");
      assertEquals(expected, chunk.start());
      final JsonNode array = MAPPER.readTree(gunzip(chunk.body()));
      assertEquals(chunk.end() - chunk.start(), array.size());
      for (JsonNode event : array) {
        assertEquals("d" + expected++, event.path("decision_id").asString());
      }
    }
    assertEquals(events.size(), expected);
  }

  @Test
  void theLimitIsMeasuredAfterCompression() {
    final long limit = 1024;
    final List<byte[]> events = similarEvents(200);
    final List<GzipChunkEncoder.Chunk> chunks = encodeAll(new GzipChunkEncoder(limit), events);

    final int largest = chunks.stream().mapToInt(c -> gunzip(c.body()).length()).max().orElseThrow();
    assertTrue(largest > 4 * limit, "the largest chunk holds " + largest + " uncompressed bytes");
  }

  @Test
  void chunksFillMostOfTheLimitOnceTheEstimateHasSettled() {
    final long limit = 4096;
    final GzipChunkEncoder encoder = new GzipChunkEncoder(limit);
    encodeAll(encoder, randomEvents(500, 300, 7)); // the first upload tunes the estimate

    final List<GzipChunkEncoder.Chunk> chunks = encodeAll(encoder, randomEvents(500, 300, 8));
    for (GzipChunkEncoder.Chunk chunk : chunks.subList(0, chunks.size() - 1)) {
      assertTrue(chunk.body().length >= limit / 2, "chunk of " + chunk.body().length + " bytes");
    }
  }

  @Test
  void anEventThatExceedsTheLimitOnItsOwnIsReportedAndEndsTheChunkBeforeIt() {
    final byte[] payload = new byte[1000];
    new Random(1).nextBytes(payload);
    final List<byte[]> events = new ArrayList<>(similarEvents(3));
    events.add(event("big", HexFormat.of().formatHex(payload)));
    events.addAll(similarEvents(2));
    final int big = 3;
    final GzipChunkEncoder encoder = new GzipChunkEncoder(256);

    int start = 0;
    while (start < big) {
      final GzipChunkEncoder.Chunk chunk = encoder.next(events, start);
      assertTrue(chunk.end() <= big, "a chunk took the oversized event along");
      start = chunk.end();
    }
    assertNull(encoder.next(events, big));
    assertEquals(events.size(), encoder.next(events, big + 1).end());
  }

  @Test
  void theSmallestLimitStillFitsAMinimalEvent() {
    final List<byte[]> events = List.of("{\"decision_id\":\"1\"}".getBytes(StandardCharsets.UTF_8));
    final GzipChunkEncoder.Chunk chunk = new GzipChunkEncoder(GzipChunkEncoder.MIN_LIMIT).next(events, 0);

    assertNotNull(chunk);
    assertEquals("[{\"decision_id\":\"1\"}]", gunzip(chunk.body()));
  }
}
