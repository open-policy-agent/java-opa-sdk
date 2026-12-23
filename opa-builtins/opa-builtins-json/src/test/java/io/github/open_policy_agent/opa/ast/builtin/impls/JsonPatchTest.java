package io.github.open_policy_agent.opa.ast.builtin.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoUndefined;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.ast.types.TypeUtils;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Covers the inline RFC 6902 engine behind json.patch where the upstream json-patch compliance
 * fixtures leave gaps. Expected values were taken from `opa eval` against OPA 1.19.0.
 */
class JsonPatchTest {

  private final JsonBuiltins builtins = new JsonBuiltins();
  private final EvaluationContext ctx = new EvaluationContext.Builder().build();

  private RegoValue json(String s) {
    return builtins.unmarshal(ctx, new RegoValue[] {new RegoString(s)});
  }

  private RegoValue patch(String doc, String patches) {
    return builtins.patch(ctx, new RegoValue[] {json(doc), json(patches)});
  }

  // RFC 6902 §4.4: "from" must not be a proper prefix of "path".
  @Test
  void moveIntoOwnChildIsUndefined() {
    assertSame(RegoUndefined.INSTANCE, patch("{\"a\":{\"b\":1}}", "[{\"op\":\"move\",\"from\":\"/a\",\"path\":\"/a/c\"}]"));
  }

  // The element is removed before it is re-added, so "-" is the end of the shortened array.
  @Test
  void moveArrayElementToEnd() {
    assertEquals(
        json("{\"a\":[{\"x\":2},{\"x\":1}]}"),
        patch("{\"a\":[{\"x\":1},{\"x\":2}]}", "[{\"op\":\"move\",\"from\":\"/a/0\",\"path\":\"/a/-\"}]"));
  }

  // "-" only names a position for add; there is no element there to remove or replace.
  @Test
  void removeAtAppendTokenIsUndefined() {
    assertSame(RegoUndefined.INSTANCE, patch("{\"a\":[1,2]}", "[{\"op\":\"remove\",\"path\":\"/a/-\"}]"));
  }

  @Test
  void replaceAtAppendTokenIsUndefined() {
    assertSame(RegoUndefined.INSTANCE, patch("{\"a\":[1,2]}", "[{\"op\":\"replace\",\"path\":\"/a/-\",\"value\":3}]"));
  }

  // A later op on the copy must not reach back into the source it was copied from.
  @Test
  void copyIsIndependentOfSource() {
    assertEquals(
        json("{\"a\":{\"b\":[1]},\"c\":{\"b\":[1,2]}}"),
        patch(
            "{\"a\":{\"b\":[1]}}",
            "[{\"op\":\"copy\",\"from\":\"/a\",\"path\":\"/c\"},{\"op\":\"add\",\"path\":\"/c/b/-\",\"value\":2}]"));
  }

  @Test
  void testOnMissingPathIsUndefined() {
    assertSame(RegoUndefined.INSTANCE, patch("{\"a\":1}", "[{\"op\":\"test\",\"path\":\"/missing\",\"value\":1}]"));
  }

  @Test
  void decodesEscapedPointerSegments() {
    assertEquals(
        json("{\"m~n\":3}"),
        patch(
            "{\"a/b\":1,\"m~n\":2}",
            "[{\"op\":\"remove\",\"path\":\"/a~1b\"},{\"op\":\"replace\",\"path\":\"/m~0n\",\"value\":3}]"));
  }

  // Go parses indices with strconv.Atoi, which accepts a leading "+".
  @Test
  void acceptsExplicitlySignedIndex() {
    assertEquals(json("{\"a\":[1,9,2]}"), patch("{\"a\":[1,2]}", "[{\"op\":\"add\",\"path\":\"/a/+1\",\"value\":9}]"));
  }

  // A failing op discards the whole patch rather than returning a partially applied document.
  @Test
  void failingOpDiscardsEarlierOps() {
    assertSame(
        RegoUndefined.INSTANCE,
        patch("{\"a\":1}", "[{\"op\":\"add\",\"path\":\"/b\",\"value\":2},{\"op\":\"remove\",\"path\":\"/missing\"}]"));
  }

  private RegoValue segmentPath(RegoValue segment) {
    return new RegoArray(List.of(new RegoString("a"), segment));
  }

  private RegoValue op(String name, RegoValue path, RegoValue value) {
    final RegoObject operation = new RegoObject();
    operation.setProp(new RegoString("op"), new RegoString(name));
    operation.setProp(new RegoString("path"), path);
    if (value != null) {
      operation.setProp(new RegoString("value"), value);
    }
    return new RegoArray(List.of(operation));
  }

  private RegoValue patchWith(RegoValue operations) {
    return builtins.patch(ctx, new RegoValue[] {json("{\"a\":[10,20,30]}"), operations});
  }

  // OPA 1.23.3 reads the index as a number's text, so a whole number written with a fraction is an index.
  @ParameterizedTest
  @ValueSource(strings = {"1.0", "1.00"})
  void aWholeNumberWrittenWithAFractionIsAnIndex(String text) {
    final RegoValue index = TypeUtils.parseStringToNumber(text);

    assertEquals(json("{\"a\":[10,99,30]}"), patchWith(op("replace", segmentPath(index), RegoInt32.of(99))));
    assertEquals(json("{\"a\":[10,99,20,30]}"), patchWith(op("add", segmentPath(index), RegoInt32.of(99))));
    assertEquals(json("{\"a\":[10,30]}"), patchWith(op("remove", segmentPath(index), null)));
    assertEquals(json("{\"a\":[10,20,30]}"), patchWith(op("test", segmentPath(index), RegoInt32.of(20))));
  }

  @Test
  void aDecimalSegmentOnAnObjectIsAKeyNotAnIndex() {
    final RegoValue index = TypeUtils.parseStringToNumber("1.0");

    assertEquals(
        json("{\"a\":{\"1.0\":99}}"),
        builtins.patch(ctx, new RegoValue[] {json("{\"a\":{}}"), op("add", segmentPath(index), RegoInt32.of(99))}));
    assertSame(
        RegoUndefined.INSTANCE,
        builtins.patch(ctx, new RegoValue[] {json("{\"a\":{\"1\":\"x\"}}"), op("replace", segmentPath(index), RegoInt32.of(99))}));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/a/0.0", "/a/01.0"})
  void aStringPathWithALeadingZeroIsNotAnIndex(String path) {
    assertSame(RegoUndefined.INSTANCE, patchWith(op("remove", new RegoString(path), null)));
  }

  @Test
  void aSegmentWithALeadingZeroIsAnIndexOnlyAsANumber() {
    assertEquals(json("{\"a\":[20,30]}"), patchWith(op("remove", segmentPath(new RegoDecimal(0.0)), null)));
    assertEquals(json("{\"a\":[20,30]}"), patchWith(op("remove", segmentPath(TypeUtils.parseStringToNumber("0.0")), null)));
    assertSame(RegoUndefined.INSTANCE, patchWith(op("remove", segmentPath(new RegoString("0.0")), null)));
  }
}
