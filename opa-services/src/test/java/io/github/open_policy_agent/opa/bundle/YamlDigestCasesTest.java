package io.github.open_policy_agent.opa.bundle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Hashes each YAML document in {@code yaml-digest-cases.txt} as a {@code data.yaml} and checks the
 * digest against the one OPA signs it with. The file is generated from OPA by {@code
 * tools/generate-compliance-tests/signing}; where OPA cannot read a document, this must not either.
 */
class YamlDigestCasesTest {

  private static final String CASES = "/bundle/signing/yaml-digest-cases.txt";

  /**
   * Documents OPA reads that this SDK rejects, failing verification rather than hashing them
   * differently. go-yaml, like libyaml, takes a tab after a mapping key's {@code :} as whitespace;
   * snakeyaml-engine only takes spaces there.
   */
  private static final Set<String> REJECTED = Set.of("\"a:\\tb\\n\"");

  static Stream<Arguments> cases() throws IOException {
    List<Arguments> cases = new ArrayList<>();
    try (InputStream in = YamlDigestCasesTest.class.getResourceAsStream(CASES);
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        if (!line.startsWith("#")) {
          String[] fields = line.split("\t", 3);
          cases.add(Arguments.of(fields[0], fields[1], fields[2]));
        }
      }
    }
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void hashesYamlAsOpaSignsIt(String quotedDocument, String expected, String opaReading) {
    byte[] document =
        JsonMapper.shared().readValue(quotedDocument, String.class).getBytes(StandardCharsets.UTF_8);

    // OPA rewrites explicit !!timestamp scalars in RFC 3339 form, which GoYaml rejects instead.
    if (expected.equals("ERR") || quotedDocument.contains("!!timestamp") || REJECTED.contains(quotedDocument)) {
      assertThrows(
          BundleVerificationException.class,
          () -> SignatureHasher.hash("data.yaml", document, "SHA-256"),
          () -> "OPA: " + opaReading);
    } else {
      assertEquals(
          expected,
          SignatureHasher.toHex(SignatureHasher.hash("data.yaml", document, "SHA-256")),
          () -> "OPA reads it as " + opaReading);
    }
  }
}
