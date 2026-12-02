package io.github.open_policy_agent.opa.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.open_policy_agent.opa.bundle.KeyConfig;
import io.github.open_policy_agent.opa.bundle.SigningConfig;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Parsing of the bundle-signing configuration: the top-level {@code keys} block and {@code bundles[_].signing}. */
class SigningConfigTest {

  // The mapper Opa reads YAML configuration with.
  private static final ObjectMapper YAML = YAMLMapper.shared();

  @Test
  void parsesKeysAndSigningFromYaml() throws Exception {
    String yaml =
        "keys:\n"
            + "  global_key:\n"
            + "    key: |\n"
            + "      -----BEGIN PUBLIC KEY-----\n"
            + "      abc\n"
            + "      -----END PUBLIC KEY-----\n"
            + "    algorithm: ES256\n"
            + "    scope: read\n"
            + "bundles:\n"
            + "  authz:\n"
            + "    service: acmecorp\n"
            + "    resource: bundles/authz.tar.gz\n"
            + "    signing:\n"
            + "      keyid: global_key\n"
            + "      scope: write\n"
            + "      exclude_files:\n"
            + "        - README.md\n"
            + "        - '*.txt'\n";

    Config config = YAML.readValue(yaml, Config.class);

    KeyConfig key = config.getKeys().get("global_key");
    assertNotNull(key);
    assertEquals("ES256", key.getAlgorithm());
    assertEquals("read", key.getScope());
    assertTrue(key.getKey().contains("BEGIN PUBLIC KEY"));

    SigningConfig signing = config.getBundles().get("authz").getSigning();
    assertNotNull(signing);
    assertEquals("global_key", signing.getKeyid());
    assertEquals("write", signing.getScope());
    assertEquals(List.of("README.md", "*.txt"), signing.getExcludeFiles());
  }

  /** A key with no {@code algorithm} defaults to RS256, matching Go-OPA. */
  @Test
  void keyAlgorithmDefaultsToRs256() throws Exception {
    Config config = YAML.readValue("keys:\n  k:\n    key: secret\n", Config.class);

    assertEquals("RS256", config.getKeys().get("k").getAlgorithm());
  }

  /** Go treats an empty algorithm as unset, so a bare or empty {@code algorithm:} also means RS256. */
  @ParameterizedTest
  @ValueSource(strings = {"    algorithm:\n", "    algorithm: \"\"\n"})
  void emptyKeyAlgorithmDefaultsToRs256(String algorithmLine) throws Exception {
    Config config = YAML.readValue("keys:\n  k:\n    key: secret\n" + algorithmLine, Config.class);

    assertEquals("RS256", config.getKeys().get("k").getAlgorithm());
  }

  /** An empty {@code signing} block is meaningful — it still requires the bundle to be signed. */
  @Test
  void parsesEmptySigningBlock() throws Exception {
    String yaml =
        "bundles:\n"
            + "  authz:\n"
            + "    service: acmecorp\n"
            + "    signing: {}\n";

    SigningConfig signing = YAML.readValue(yaml, Config.class).getBundles().get("authz").getSigning();

    assertNotNull(signing);
    assertNull(signing.getKeyid());
    assertNull(signing.getExcludeFiles());
  }

  /** No {@code signing} block means verification is off, which must stay distinguishable from an empty one. */
  @Test
  void bundleWithoutSigningBlockHasNullSigning() throws Exception {
    String yaml = "bundles:\n  authz:\n    service: acmecorp\n";

    assertNull(YAML.readValue(yaml, Config.class).getBundles().get("authz").getSigning());
  }

  @Test
  void parsesPrivateKeyFieldForGoOpaCompatibility() throws Exception {
    Config config =
        YAML.readValue("keys:\n  k:\n    private_key: pem-here\n    algorithm: RS512\n", Config.class);

    assertEquals("pem-here", config.getKeys().get("k").getPrivateKey());
    assertEquals("RS512", config.getKeys().get("k").getAlgorithm());
  }

  @Test
  void buildsSigningConfigProgrammatically() {
    Config config =
        new Config()
            .addKey("k", new KeyConfig().setKey("pem").setAlgorithm("ES384").setScope("s"))
            .addBundle(
                "b",
                new Config.BundleConfig()
                    .setService("svc")
                    .setSigning(new SigningConfig().setKeyid("k").setExcludeFiles(List.of("x"))));

    assertEquals("ES384", config.getKeys().get("k").getAlgorithm());
    assertEquals("k", config.getBundles().get("b").getSigning().getKeyid());
  }

  /** Secrets must not leak into logs via {@code toString}. */
  @Test
  void toStringRedactsKeyMaterial() {
    String rendered =
        new KeyConfig().setKey("super-secret-pem").setPrivateKey("super-secret-private").toString();

    assertFalse(rendered.contains("super-secret-pem"), rendered);
    assertFalse(rendered.contains("super-secret-private"), rendered);
    assertTrue(rendered.contains("redacted"), rendered);
  }
}
