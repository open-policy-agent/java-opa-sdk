package io.github.open_policy_agent.opa.ast.builtin.impls;

import static io.github.open_policy_agent.opa.ast.builtin.impls.utils.ArgHelper.getArg;

import io.github.open_policy_agent.opa.ast.builtin.OpaBuiltin;
import io.github.open_policy_agent.opa.ast.builtin.OpaType;
import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import io.github.open_policy_agent.opa.rego.EvaluationContext;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

public class UrlQueryBuiltins {

  private static final char[] HEX = "0123456789ABCDEF".toCharArray();

  public static Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {

    UrlQueryBuiltins instance = new UrlQueryBuiltins();

    return Map.of(
        "urlquery.encode", instance::encode,
        "urlquery.decode", instance::decode,
        "urlquery.encode_object", instance::encodeObject,
        "urlquery.decode_object", instance::decodeObject);
  }

  @OpaBuiltin(name = "urlquery.encode", description = "URL-encoding serialization of the input string.", categories = {
      "encoding" }, args = {
          @OpaType(type = "string", name = "x", description = "string to encode") }, result = @OpaType(type = "string", name = "y", description = "URL-encoded string"))
  public RegoString encode(EvaluationContext ctx, RegoValue[] args) {

    RegoString input = getArg(args, 0, RegoString.class);

    return new RegoString(queryEscape(input.getValue()));
  }

  @OpaBuiltin(name = "urlquery.decode", description = "URL-decodes the input query string.", categories = {
      "encoding" }, args = {
          @OpaType(type = "string", name = "x", description = "string to decode") }, result = @OpaType(type = "string", name = "y", description = "decoded string"))
  public RegoString decode(EvaluationContext ctx, RegoValue[] args) {
    RegoString input = getArg(args, 0, RegoString.class);

    return new RegoString(queryUnescape(input.getValue()));
  }

  private static String queryEscape(String input) {

    byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
    StringBuilder result = new StringBuilder();

    for (byte b : bytes) {

      int c = b & 0xff;

      if ((c >= 'a' && c <= 'z')
          || (c >= 'A' && c <= 'Z')
          || (c >= '0' && c <= '9')
          || c == '-'
          || c == '_'
          || c == '.'
          || c == '~') {

        result.append((char) c);

      } else if (c == ' ') {

        result.append('+');

      } else {

        result.append('%');
        result.append(HEX[c >> 4]);
        result.append(HEX[c & 0x0f]);
      }
    }

    return result.toString();
  }

  private static String queryUnescape(String input) {
    ByteArrayOutputStream result = new ByteArrayOutputStream();

    int i = 0;
    while (i < input.length()) {
      char c = input.charAt(i);

      if (c == '+') {
        result.write(' ');
        i++;
      } else if (c == '%') {
        if (i + 2 >= input.length()) {
          throw new IllegalArgumentException("invalid URL escape");
        }

        int high = Character.digit(input.charAt(i + 1), 16);
        int low = Character.digit(input.charAt(i + 2), 16);

        if (high == -1 || low == -1) {
          throw new IllegalArgumentException("invalid URL escape");
        }

        result.write((high << 4) | low);
        i += 3;
      } else {
        int codePoint = input.codePointAt(i);
        result.writeBytes(
            new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8));

        i += Character.charCount(codePoint);
      }
    }

    return result.toString(StandardCharsets.UTF_8);
  }

  private static void addQueryPair(List<String> pairs, String key, RegoValue value) {
    if (!(value instanceof RegoString)) {
      throw new IllegalArgumentException("values must be string, array[string], or set[string]");
    }

    pairs.add(queryEscape(key) + "=" + queryEscape(((RegoString) value).getValue()));
  }

  @OpaBuiltin(name = "urlquery.encode_object", description = "URL-encodes an object into a query string.", categories = {
      "encoding" }, args = {
          @OpaType(type = "object", name = "x", description = "object to encode") }, result = @OpaType(type = "string", name = "y", description = "encoded query string"))
  public RegoString encodeObject(EvaluationContext ctx, RegoValue[] args) {

    RegoObject input = getArg(args, 0, RegoObject.class);

    List<String> keys = new ArrayList<>();

    for (RegoValue key : input.getProperties().keySet()) {
      keys.add(((RegoString) key).getValue());
    }

    keys.sort(Comparator.naturalOrder());

    List<String> pairs = new ArrayList<>();

    for (String key : keys) {

      RegoValue value = input.getProperty(key);

      if (value instanceof RegoArray) {
        for (RegoValue item : ((RegoArray) value).getValues()) {
          addQueryPair(pairs, key, item);
        }
      } else if (value instanceof RegoSet) {
        List<String> setValues = new ArrayList<>();

        for (RegoValue item : ((RegoSet) value).getValue()) {
          if (!(item instanceof RegoString)) {
            throw new IllegalArgumentException(
                "values must be string, array[string], or set[string]");
          }
          setValues.add(((RegoString) item).getValue());
        }

        setValues.sort(Comparator.naturalOrder());

        for (String item : setValues) {
          pairs.add(queryEscape(key) + "=" + queryEscape(item));
        }
      } else {
        addQueryPair(pairs, key, value);
      }
    }

    return new RegoString(String.join("&", pairs));
  }

  @OpaBuiltin(name = "urlquery.decode_object", description = "Decodes a URL query string into an object.", categories = {
      "encoding" }, args = {
          @OpaType(type = "string", name = "x", description = "query string to decode") }, result = @OpaType(type = "object", name = "y", description = "decoded query object"))
  public RegoObject decodeObject(EvaluationContext ctx, RegoValue[] args) {

    RegoString input = getArg(args, 0, RegoString.class);

    RegoObject result = new RegoObject();

    if (input.getValue().isEmpty()) {
      return result;
    }

    String[] pairs = input.getValue().split("&");

    for (String pair : pairs) {
      if (pair.isEmpty()) {
        continue;
      }

      if (pair.indexOf(';') >= 0) {
        throw new IllegalArgumentException("invalid semicolon in URL query");
      }

      int separator = pair.indexOf('=');

      String key;
      String value;

      if (separator == -1) {
        key = queryUnescape(pair);
        value = "";
      } else {
        key = queryUnescape(pair.substring(0, separator));
        value = queryUnescape(pair.substring(separator + 1));
      }

      RegoArray values = (RegoArray) result.getProperty(key);

      if (values == null) {
        values = new RegoArray();
        result.setProperty(key, values);
      }

      values.addValue(new RegoString(value));
    }

    return result;
  }
}
