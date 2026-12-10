package io.github.open_policy_agent.opa.ast.builtin.impls.utils;

import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoDecimal;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Renders values as Rego source text, matching Go OPA's {@code ast.Value.String()}: strings quoted
 * as by Go's {@code strconv.Quote}, sets and object keys in sorted order, and {@code set()} for an
 * empty set.
 */
public final class RegoValueFormatter {

  private RegoValueFormatter() {}

  public static String format(RegoValue value) {
    final StringBuilder sb = new StringBuilder();
    append(sb, value);
    return sb.toString();
  }

  private static void append(StringBuilder sb, RegoValue value) {
    if (value instanceof RegoString) {
      appendQuoted(sb, ((RegoString) value).getValue());
    } else if (value instanceof RegoArray) {
      appendDelimited(sb, "[", ((RegoArray) value).getValue(), "]");
    } else if (value instanceof RegoSet) {
      final RegoSet set = (RegoSet) value;
      if (set.length() == 0) {
        sb.append("set()");
      } else {
        appendDelimited(sb, "{", sorted(set.getValue()), "}");
      }
    } else if (value instanceof RegoObject) {
      final Map<RegoValue, RegoValue> properties = ((RegoObject) value).getProperties();
      sb.append('{');
      String sep = "";
      for (RegoValue key : sorted(properties.keySet())) {
        sb.append(sep);
        append(sb, key);
        sb.append(": ");
        append(sb, properties.get(key));
        sep = ", ";
      }
      sb.append('}');
    } else if (value instanceof RegoDecimal && Double.isFinite(((RegoDecimal) value).getValue()) && ((RegoDecimal) value).getSourceText() == null) {
      sb.append(BigDecimal.valueOf(((RegoDecimal) value).getValue()).stripTrailingZeros().toPlainString());
    } else {
      sb.append(value);
    }
  }

  private static void appendDelimited(StringBuilder sb, String open, Collection<RegoValue> values, String close) {
    sb.append(open);
    String sep = "";
    for (RegoValue v : values) {
      sb.append(sep);
      append(sb, v);
      sep = ", ";
    }
    sb.append(close);
  }

  private static List<RegoValue> sorted(Collection<RegoValue> values) {
    final List<RegoValue> list = new ArrayList<>(values);
    list.sort(RegoValue::compareTo);
    return list;
  }

  private static void appendQuoted(StringBuilder sb, String s) {
    sb.append('"');
    s.codePoints().forEach(cp -> appendEscaped(sb, cp));
    sb.append('"');
  }

  private static void appendEscaped(StringBuilder sb, int cp) {
    switch (cp) {
      case '"':
        sb.append("\\\"");
        break;
      case '\\':
        sb.append("\\\\");
        break;
      case 0x07:
        sb.append("\\a");
        break;
      case '\b':
        sb.append("\\b");
        break;
      case '\f':
        sb.append("\\f");
        break;
      case '\n':
        sb.append("\\n");
        break;
      case '\r':
        sb.append("\\r");
        break;
      case '\t':
        sb.append("\\t");
        break;
      case 0x0B:
        sb.append("\\v");
        break;
      default:
        if (isPrint(cp)) {
          sb.appendCodePoint(cp);
        } else if (cp < ' ' || cp == 0x7F) {
          sb.append(String.format("\\x%02x", cp));
        } else if (cp < 0x10000) {
          sb.append(String.format("\\u%04x", cp));
        } else {
          sb.append(String.format("\\U%08x", cp));
        }
    }
  }

  // Approximates Go's unicode.IsPrint: graphic characters plus the ASCII space only. Unassigned code points count as
  // printable, so output does not depend on how new the JDK's Unicode tables are.
  private static boolean isPrint(int cp) {
    if (cp == ' ') {
      return true;
    }
    switch (Character.getType(cp)) {
      case Character.CONTROL:
      case Character.FORMAT:
      case Character.SURROGATE:
      case Character.PRIVATE_USE:
      case Character.SPACE_SEPARATOR:
      case Character.LINE_SEPARATOR:
      case Character.PARAGRAPH_SEPARATOR:
        return false;
      default:
        return true;
    }
  }
}
