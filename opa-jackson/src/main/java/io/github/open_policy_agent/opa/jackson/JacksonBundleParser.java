package io.github.open_policy_agent.opa.jackson;

import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.bundle.BundleParser;
import io.github.open_policy_agent.opa.bundle.Manifest;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Jackson-backed {@link BundleParser}.
 *
 * <p>Discovered via {@link java.util.ServiceLoader} — consumers don't need to instantiate this
 * class directly.
 */
public class JacksonBundleParser implements BundleParser {

  private static final ObjectMapper MAPPER =
      JsonMapper.builder().addModule(new RegoValueModule()).build();
  private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

  @Override
  public RegoObject parseData(InputStream in) throws IOException {
    return MAPPER.readValue(in, RegoObject.class);
  }

  @Override
  public Manifest parseManifest(InputStream in) throws IOException {
    try {
      // Jackson 3 reports malformed JSON with the unchecked JacksonException; the SPI promises IOException.
      final Map<String, Object> properties = MAPPER.readValue(in, MAP_TYPE);
      return Manifest.fromMap(properties == null ? Map.of() : properties);
    } catch (JacksonException | IllegalArgumentException e) {
      throw new IOException("Invalid bundle manifest: " + e.getMessage(), e);
    }
  }
}
