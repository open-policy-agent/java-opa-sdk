package io.github.open_policy_agent.opa.bundle;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.open_policy_agent.opa.ir.policy.Policy;
import io.github.open_policy_agent.opa.storage.InMem;
import io.github.open_policy_agent.opa.storage.Store;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Data and plan entrypoints must lie within the manifest roots, and the roots must not overlap, or
 * the load fails, as in OPA. An object that is only a prefix of a root is allowed. JSON uses single
 * quotes for readability.
 */
class BundleRootsValidationTest {

  private static ByteArrayInputStream stream(String json) {
    return new ByteArrayInputStream(json.replace('\'', '"').getBytes(StandardCharsets.UTF_8));
  }

  /** Loads a bundle with the given manifest (null for none) and data files by path. */
  private static void load(String manifest, Map<String, String> dataFiles) throws IOException {
    final BundleAssembler assembler = new BundleAssembler();
    if (manifest != null) {
      assembler.loadManifest(stream(manifest));
    }
    for (Map.Entry<String, String> file : dataFiles.entrySet()) {
      assembler.loadData(file.getKey(), stream(file.getValue()));
    }
    assembler.finish("b", new InMem());
  }

  private static void assertRejected(String expected, String manifest, Map<String, String> dataFiles) {
    final IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> load(manifest, dataFiles));
    assertEquals(expected + " (hint: check bundle directory structure)", e.getMessage());
  }

  /** Loads bundle {@code id} into {@code store} with the given manifest and a plan with these entrypoints. */
  private static void loadPlan(Store store, String id, String manifest, String... entrypoints) throws IOException {
    final BundleAssembler assembler = new BundleAssembler();
    assembler.loadManifest(stream(manifest));
    final String plans =
        Arrays.stream(entrypoints).map(name -> "{'name':'" + name + "','blocks':[]}").collect(Collectors.joining(","));
    assembler.loadPlan(stream("{'static':{},'plans':{'plans':[" + plans + "]},'funcs':{'funcs':[]}}"));
    assembler.finish(id, store);
  }

  private static void assertPlanRejected(String expected, String manifest, String... entrypoints) {
    final IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> loadPlan(new InMem(), "b", manifest, entrypoints));
    assertEquals(expected, e.getMessage());
  }

  @Test
  void dataInsideTheRootsLoads() {
    assertDoesNotThrow(
        () ->
            load(
                "{'roots':['authz']}",
                Map.of("authz", "{'admins':[1]}", "authz/deeper", "{'x':1}")));
  }

  @Test
  void anObjectThatIsOnlyAPrefixOfARootIsAllowed() {
    assertDoesNotThrow(() -> load("{'roots':['a/b']}", Map.of("a/b", "{'y':1}")));
  }

  @Test
  void dataOutsideTheRootsFails() {
    assertRejected(
        "manifest roots [authz] do not permit data at path '/other'",
        "{'roots':['authz']}",
        Map.of("authz", "{'ok':1}", "other", "{'x':1}"));
  }

  @Test
  void aLeafAtAPrefixPathFails() {
    assertRejected(
        "manifest roots [a b] do not permit data at path '/c'",
        "{'roots':['a','b']}",
        Map.of("", "{'c':1}"));
  }

  @Test
  void emptyRootsWithDataFail() {
    assertRejected(
        "manifest roots [] do not permit data at path '/'", "{'roots':[]}", Map.of("", "{'x':1}"));
  }

  @Test
  void emptyRootsWithoutDataFailToo() {
    assertRejected("manifest roots [] do not permit data at path '/'", "{'roots':[]}", Map.of("", "{}"));
  }

  @Test
  void unrootedBundlesAreUnaffected() {
    final Map<String, String> files = Map.of("", "{'x':1}", "any/where", "{'y':1}");

    assertDoesNotThrow(() -> load(null, files));
    assertDoesNotThrow(() -> load("{'roots':['']}", files));
    assertDoesNotThrow(() -> load("{'revision':'r'}", Map.of("", "{'x':1}")));
  }

  @Test
  void overlappingRootsFail() {
    assertPlanRejected("manifest has overlapped roots: 'a/b' and 'a'", "{'roots':['a/b','a']}");
    assertPlanRejected("manifest has overlapped roots: 'a' and 'a'", "{'roots':['a','a']}");
    assertPlanRejected("manifest has overlapped roots: '' and 'a'", "{'roots':['','a']}");
  }

  @Test
  void rootsSharingOnlyPartOfASegmentDoNotOverlap() {
    assertDoesNotThrow(() -> loadPlan(new InMem(), "b", "{'roots':['a','another_root']}"));
  }

  @Test
  void planEntrypointsInsideTheRootsLoad() {
    assertDoesNotThrow(
        () -> loadPlan(new InMem(), "b", "{'roots':['authz']}", "authz/allow", "authz", "/authz/deny"));
  }

  @Test
  void aPlanEntrypointOutsideTheRootsFails() {
    assertPlanRejected(
        "manifest roots [a] do not permit 'b/allow' entrypoint in the plan", "{'roots':['a']}", "a/allow", "b/allow");
    assertPlanRejected(
        "manifest roots [authz] do not permit 'authzx/allow' entrypoint in the plan", "{'roots':['authz']}", "authzx/allow");
    assertPlanRejected(
        "manifest roots [authz/allow] do not permit 'authz' entrypoint in the plan", "{'roots':['authz/allow']}", "authz");
    assertPlanRejected("manifest roots [] do not permit 'a' entrypoint in the plan", "{'roots':[]}", "a");
  }

  @Test
  void escapedEntrypointSegmentsMatchUnescapedRoots() {
    // OPA percent-encodes entrypoints from annotations; one given on the command line stays raw.
    assertDoesNotThrow(() -> loadPlan(new InMem(), "b", "{'roots':['a/b c']}", "a/b%20c/allow"));
    assertDoesNotThrow(() -> loadPlan(new InMem(), "b", "{'roots':['a/100%']}", "a/100%/allow"));
  }

  @Test
  void unrootedPlansAcceptAnyEntrypoint() {
    assertDoesNotThrow(() -> loadPlan(new InMem(), "b", "{}", "any/where"));
    assertDoesNotThrow(() -> loadPlan(new InMem(), "b", "{'roots':['']}", "any/where"));
  }

  @Test
  void aBundleCannotPlanAnEntrypointUnderAnotherBundlesRoots() throws IOException {
    final Store store = new InMem();
    loadPlan(store, "b", "{'roots':['b']}", "b/allow");
    final Policy owner = store.getIrPolicyForEntrypoint("b/allow");

    assertThrows(IllegalArgumentException.class, () -> loadPlan(store, "a", "{'roots':['a']}", "b/allow"));
    assertSame(owner, store.getIrPolicyForEntrypoint("b/allow"));
  }
}
