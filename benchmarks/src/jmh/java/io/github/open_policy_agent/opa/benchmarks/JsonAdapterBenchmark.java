package io.github.open_policy_agent.opa.benchmarks;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;

import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/**
 * Compares the two JSON adapters the SDK ships on the same inputs. {@code opa-jackson} wraps
 * Jackson and {@code opa-gson} wraps Gson; they cannot both register their {@code
 * AnnotationIntrospector} on one classpath (the evaluator rejects duplicate SPI providers), so this
 * benchmark exercises the underlying libraries directly rather than through the SDK modules.
 *
 * <p>Both directions of the hot path are measured on identical fixtures: parsing a JSON document
 * into an object tree (as the SDK does when reading {@code input}/{@code data.json}) and serializing
 * an object tree back to JSON (as the SDK does when writing a decision).
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class JsonAdapterBenchmark {

  private final ObjectMapper jackson = new ObjectMapper();
  private final Gson gson = new Gson();

  /** A representative JSON document (the rbac fixture data). */
  private String json;

  /** The same document parsed to an object tree, reused by the serialize benchmarks. */
  private Object tree;

  @Setup
  public void setup() throws Exception {
    json = Fixtures.read("rbac", "data.json");
    tree = jackson.readValue(json, Object.class);
  }

  @Benchmark
  public Object jacksonParse() throws Exception {
    return jackson.readValue(json, Object.class);
  }

  @Benchmark
  public Object gsonParse() {
    return gson.fromJson(json, Object.class);
  }

  @Benchmark
  public String jacksonSerialize() throws JsonProcessingException {
    return jackson.writeValueAsString(tree);
  }

  @Benchmark
  public String gsonSerialize() {
    return gson.toJson(tree);
  }
}
