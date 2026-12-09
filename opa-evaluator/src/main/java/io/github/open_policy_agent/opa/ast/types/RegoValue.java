package io.github.open_policy_agent.opa.ast.types;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public interface RegoValue extends Comparable<RegoValue> {
  default int length() {
    throw new UnsupportedOperationException("length() not implemented for " + this.getClass().getName());
  }

  Object nativeValue();

  // This is used to simplify the names, used for compiling with expected error messaging
  String getTypeName();

  @Override
  default int compareTo(RegoValue other) {
    if (other == null) {
      return 1;
    }

    // Values of different types are ordered as in Rego:
    // null < boolean < number < string < array < object < set
    int rankComparison = Integer.compare(typeRank(this), typeRank(other));
    if (rankComparison != 0) {
      return rankComparison;
    }
    // Types outside that order are grouped by name
    int typeComparison = this.getTypeName().compareTo(other.getTypeName());
    if (typeComparison != 0) {
      return typeComparison;
    }

    // Same type name - delegate to type-specific comparison
    // Handle cross-type numeric comparisons (RegoBigInt vs RegoInt32, etc.)
    if (this instanceof RegoNumber && other instanceof RegoNumber) {
      RegoNumber a = (RegoNumber) this;
      RegoNumber b = (RegoNumber) other;
      if (a.isDecimal() || b.isDecimal()) {
        return Double.compare(a.getDecimalValue(), b.getDecimalValue());
      } else {
        return a.getBigIntValue().compareTo(b.getBigIntValue());
      }
    } else if (this instanceof RegoString && other instanceof RegoString) {
      return compareCodePoints(((RegoString) this).getValue(), ((RegoString) other).getValue());
    } else if (this instanceof RegoInt32 && other instanceof RegoInt32) {
      return Integer.compare(((RegoInt32) this).getValue(), ((RegoInt32) other).getValue());
    } else if (this instanceof RegoBigInt && other instanceof RegoBigInt) {
      return ((RegoBigInt) this).getValue().compareTo(((RegoBigInt) other).getValue());
    } else if (this instanceof RegoDecimal && other instanceof RegoDecimal) {
      return Double.compare(((RegoDecimal) this).getValue(), ((RegoDecimal) other).getValue());
    } else if (this instanceof RegoNumber && other instanceof RegoNumber) {
      return Double.compare(((RegoNumber) this).getDecimalValue(), ((RegoNumber) other).getDecimalValue());
    } else if (this instanceof RegoBoolean && other instanceof RegoBoolean) {
      return Boolean.compare(((RegoBoolean) this).getValue(), ((RegoBoolean) other).getValue());
    } else if (this instanceof RegoNull && other instanceof RegoNull) {
      return 0; // All nulls are equal
    } else if (this instanceof RegoArray && other instanceof RegoArray) {
      return compareLists(((RegoArray) this).getValue(), ((RegoArray) other).getValue());
    } else if (this instanceof RegoObject && other instanceof RegoObject) {
      return compareObjects((RegoObject) this, (RegoObject) other);
    } else if (this instanceof RegoSet && other instanceof RegoSet) {
      return compareSets((RegoSet) this, (RegoSet) other);
    }

    // Fallback to string representation comparison
    return this.toString().compareTo(other.toString());
  }

  // UTF-16 order puts surrogates below U+E000 to U+FFFF; moving them above gives code point order, as Go's byte-wise compare does.
  private static int compareCodePoints(String a, String b) {
    final int length = Math.min(a.length(), b.length());
    for (int i = 0; i < length; i++) {
      int ca = a.charAt(i);
      int cb = b.charAt(i);
      if (ca != cb) {
        if (ca >= 0xD800 && cb >= 0xD800) {
          ca += ca >= 0xE000 ? -0x800 : 0x2000;
          cb += cb >= 0xE000 ? -0x800 : 0x2000;
        }
        return ca - cb;
      }
    }
    return Integer.compare(a.length(), b.length());
  }

  // Element by element, then the size.
  private static int compareLists(List<RegoValue> a, List<RegoValue> b) {
    final int length = Math.min(a.size(), b.size());
    for (int i = 0; i < length; i++) {
      final int comparison = a.get(i).compareTo(b.get(i));
      if (comparison != 0) {
        return comparison;
      }
    }
    return Integer.compare(a.size(), b.size());
  }

  // Sorted keys and their values pairwise, then the size, as OPA compares objects.
  private static int compareObjects(RegoObject a, RegoObject b) {
    final List<Map.Entry<RegoValue, RegoValue>> aEntries = sortedEntries(a);
    final List<Map.Entry<RegoValue, RegoValue>> bEntries = sortedEntries(b);
    final int length = Math.min(aEntries.size(), bEntries.size());
    for (int i = 0; i < length; i++) {
      final int keyComparison = aEntries.get(i).getKey().compareTo(bEntries.get(i).getKey());
      if (keyComparison != 0) {
        return keyComparison;
      }
      final int valueComparison = aEntries.get(i).getValue().compareTo(bEntries.get(i).getValue());
      if (valueComparison != 0) {
        return valueComparison;
      }
    }
    return Integer.compare(aEntries.size(), bEntries.size());
  }

  private static List<Map.Entry<RegoValue, RegoValue>> sortedEntries(RegoObject object) {
    final List<Map.Entry<RegoValue, RegoValue>> entries = new ArrayList<>(object.getProperties().entrySet());
    entries.sort(Map.Entry.comparingByKey());
    return entries;
  }

  // Sorted elements, compared as lists, as OPA compares sets.
  private static int compareSets(RegoSet a, RegoSet b) {
    final List<RegoValue> aValues = new ArrayList<>(a.getValue());
    final List<RegoValue> bValues = new ArrayList<>(b.getValue());
    aValues.sort(null);
    bValues.sort(null);
    return compareLists(aValues, bValues);
  }

  private static int typeRank(RegoValue value) {
    if (value instanceof RegoNull) {
      return 0;
    } else if (value instanceof RegoBoolean) {
      return 1;
    } else if (value instanceof RegoNumber) {
      return 2;
    } else if (value instanceof RegoString) {
      return 3;
    } else if (value instanceof RegoArray) {
      return 4;
    } else if (value instanceof RegoObject) {
      return 5;
    } else if (value instanceof RegoSet) {
      return 6;
    }
    return -1;
  }
}
