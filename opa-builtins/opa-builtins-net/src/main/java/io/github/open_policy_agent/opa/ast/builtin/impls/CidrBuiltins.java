package io.github.open_policy_agent.opa.ast.builtin.impls;

import inet.ipaddr.AddressStringException;
import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;
import inet.ipaddr.IPAddressStringParameters;
import inet.ipaddr.ipv4.IPv4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import io.github.open_policy_agent.opa.ast.types.RegoArray;
import io.github.open_policy_agent.opa.ast.types.RegoBoolean;
import io.github.open_policy_agent.opa.ast.types.RegoInt32;
import io.github.open_policy_agent.opa.ast.types.RegoObject;
import io.github.open_policy_agent.opa.ast.types.RegoSet;
import io.github.open_policy_agent.opa.ast.types.RegoString;
import io.github.open_policy_agent.opa.ast.types.RegoValue;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Comparator;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import io.github.open_policy_agent.opa.ast.builtin.BuiltinError;
import io.github.open_policy_agent.opa.ast.builtin.BuiltinProvider;
import io.github.open_policy_agent.opa.ast.builtin.OpaBuiltin;
import io.github.open_policy_agent.opa.ast.builtin.OpaDynamic;
import io.github.open_policy_agent.opa.ast.builtin.OpaType;
import io.github.open_policy_agent.opa.rego.EvaluationContext;

import static io.github.open_policy_agent.opa.ast.builtin.impls.utils.ArgHelper.getArg;

public class CidrBuiltins implements BuiltinProvider {

  /**
   * By default the parser accepts the empty string and resolves it to the loopback address, so
   * net.cidr_contains("", "127.0.0.1") would answer true. Go's net.ParseCIDR/ParseIP reject it.
   */
  private static final IPAddressStringParameters ADDRESS_PARAMS =
      new IPAddressStringParameters.Builder().allowEmpty(false).toParams();

  /** Build a parser for `str` that rejects the inputs Go rejects. */
  private static IPAddressString addressString(String str) {
    return new IPAddressString(str, ADDRESS_PARAMS);
  }

  @Override
  public Map<String, BiFunction<EvaluationContext, RegoValue[], RegoValue>> builtins() {
    CidrBuiltins instance = new CidrBuiltins();
    // @formatter:off
    return Map.of(
        "net.cidr_contains", instance::contains,
        "net.cidr_contains_matches", instance::containsMatches,
        "net.cidr_expand", instance::expand,
        "net.cidr_intersects", instance::intersects,
        "net.cidr_is_valid", instance::isValid,
        "net.cidr_merge", instance::merge,
        "net.lookup_ip_addr", instance::lookupIpAddr);
    // @formatter:on
  }

  /** Parse a CIDR operand, which like Go's net.ParseCIDR needs an explicit prefix. */
  private IPAddress parseCidr(String str, String builtinName) throws AddressStringException {
    final IPAddressString addrStr = addressString(str);
    if (!addrStr.isValid() || addrStr.getNetworkPrefixLength() == null) {
      throw new BuiltinError(builtinName + ": invalid CIDR address: " + str);
    }
    return addrStr.toAddress();
  }

  /** Parse a CIDR to its network, so host bits are ignored as in Go's net.ParseCIDR. */
  private IPAddress parseNetwork(String str, String builtinName) throws AddressStringException {
    return parseCidr(str, builtinName).toPrefixBlock();
  }

  /** Parse an IP address or CIDR, throwing a BuiltinError with the builtin name on failure. */
  private IPAddress parseAddressOrThrow(String str, String builtinName)
      throws AddressStringException {
    IPAddressString addrStr = addressString(str);
    if (!addrStr.isValid()) {
      throw new BuiltinError(
          builtinName + ": not a valid textual representation of an IP address or CIDR: " + str);
    }
    return addrStr.toAddress();
  }

  @OpaBuiltin(
      name = "net.cidr_contains",
      description = "Checks if a CIDR or IP address is contained within another CIDR",
      categories = {"network"},
      args = {
        @OpaType(type = "string", name = "cidr", description = "CIDR to check against"),
        @OpaType(type = "string", name = "cidr_or_ip", description = "CIDR or IP to check")
      },
      result =
          @OpaType(
              type = "boolean",
              name = "result",
              description = "`true` if `cidr_or_ip` is contained within `cidr`"))
  public RegoValue contains(EvaluationContext ctx, RegoValue[] args) {
    return contains(args, "net.cidr_contains");
  }

  private RegoValue contains(RegoValue[] args, String builtinName) {
    try {
      String cidrStr = getArg(args, 0, RegoString.class).getValue();
      String cidrOrIpStr = getArg(args, 1, RegoString.class).getValue();

      // Parse the first CIDR
      IPAddress cidrAddr = parseNetwork(cidrStr, builtinName);

      // Try parsing as a plain IP first (no CIDR notation)
      // In Go, net.ParseIP only accepts plain IPs without /prefix
      if (!cidrOrIpStr.contains("/")) {
        IPAddress ip = parseAddressOrThrow(cidrOrIpStr, builtinName);
        return RegoBoolean.of(cidrAddr.contains(ip));
      }

      // It has CIDR notation, parse as CIDR
      IPAddress checkAddr = parseAddressOrThrow(cidrOrIpStr, builtinName).toPrefixBlock();

      // Check if cidrAddr contains both the start and end of checkAddr's range
      boolean containsStart = cidrAddr.contains(checkAddr.getLower());
      if (!containsStart) {
        return RegoBoolean.FALSE;
      }

      return RegoBoolean.of(cidrAddr.contains(checkAddr.getUpper()));

    } catch (AddressStringException e) {
      throw new BuiltinError(builtinName + ": " + e.getMessage());
    }
  }

  @OpaBuiltin(
      name = "net.cidr_intersects",
      description = "Checks if two CIDRs intersect",
      categories = {"network"},
      args = {
        @OpaType(type = "string", name = "cidr1", description = "first CIDR"),
        @OpaType(type = "string", name = "cidr2", description = "second CIDR")
      },
      result =
          @OpaType(
              type = "boolean",
              name = "result",
              description = "`true` if `cidr1` intersects with `cidr2`"))
  public RegoValue intersects(EvaluationContext ctx, RegoValue[] args) {
    try {
      String cidr1Str = getArg(args, 0, RegoString.class).getValue();
      String cidr2Str = getArg(args, 1, RegoString.class).getValue();

      IPAddress addr1 = parseNetwork(cidr1Str, "net.cidr_intersects");
      IPAddress addr2 = parseNetwork(cidr2Str, "net.cidr_intersects");

      // Two CIDRs intersect if either contains the other's starting IP
      boolean intersects = addr1.contains(addr2.getLower()) || addr2.contains(addr1.getLower());

      return RegoBoolean.of(intersects);
    } catch (AddressStringException e) {
      throw new BuiltinError("net.cidr_intersects: " + e.getMessage());
    }
  }

  @OpaBuiltin(
      name = "net.cidr_contains_matches",
      description =
          "Returns matches for all pairs from two collections where the first contains the second",
      categories = {"network"},
      args = {
        @OpaType(
            type = "any",
            name = "cidrs",
            description = "CIDRs to check against",
            dynamic = @OpaDynamic(type = "any")),
        @OpaType(
            type = "any",
            name = "cidrs",
            description = "CIDRs to check",
            dynamic = @OpaDynamic(type = "any"))
      },
      result =
          @OpaType(
              type = "set",
              name = "matches",
              description =
                  "set of [index1, index2] arrays where cidrs[index1] contains cidrs[index2]",
              dynamic = @OpaDynamic(type = "array")))
  public RegoValue containsMatches(EvaluationContext ctx, RegoValue[] args) {

    Set<RegoValue> resultSet = ctx.sortSets ? new LinkedHashSet<>() : new HashSet<>();

    // Process operand 1
    List<CidrMatch> cidrs1 = processCidrOperand(args[0], 1);
    List<CidrMatch> cidrs2 = processCidrOperand(args[1], 2);

    for (CidrMatch match1 : cidrs1) {
      for (CidrMatch match2 : cidrs2) {
        // Check if cidr1 contains cidr2
        RegoValue containsResult = contains(new RegoValue[] {match1.cidr, match2.cidr}, "net.cidr_contains_matches");
        if (containsResult instanceof RegoBoolean && ((RegoBoolean) containsResult).getValue()) {
          // Add [index1, index2] to result
          resultSet.add(new RegoArray(Arrays.asList(match1.index, match2.index)));
        }
      }
    }

    return new RegoSet(ctx.sortSets, resultSet);
  }

  private List<CidrMatch> processCidrOperand(RegoValue operand, int operandNum) {
    List<CidrMatch> result = new ArrayList<>();

    if (operand instanceof RegoString) {
      result.add(new CidrMatch((RegoString) operand, operand));
    } else if (operand instanceof RegoArray) {
      RegoArray arr = (RegoArray) operand;
      for (int i = 0; i < arr.getValue().size(); i++) {
        RegoValue elem = arr.getValue().get(i);
        RegoString cidr = getCidrFromElement(elem, operandNum);
        result.add(new CidrMatch(cidr, RegoInt32.of(i)));
      }
    } else if (operand instanceof RegoSet) {
      RegoSet set = (RegoSet) operand;
      for (RegoValue elem : set.getValue()) {
        RegoString cidr = getCidrFromElement(elem, operandNum);
        result.add(new CidrMatch(cidr, elem));
      }
    } else if (operand instanceof RegoObject) {
      RegoObject obj = (RegoObject) operand;
      for (Map.Entry<RegoValue, RegoValue> entry : obj.getProperties().entrySet()) {
        RegoString cidr = getCidrFromElement(entry.getValue(), operandNum);
        result.add(new CidrMatch(cidr, entry.getKey()));
      }
    }

    return result;
  }

  private RegoString getCidrFromElement(RegoValue elem, int operandNum) {
    if (elem instanceof RegoString) {
      return (RegoString) elem;
    } else if (elem instanceof RegoArray) {
      RegoArray arr = (RegoArray) elem;
      if (arr.getValue().isEmpty()) {
        throw new BuiltinError(
            "net.cidr_contains_matches: operand "
                + operandNum
                + ": element must be string or non-empty array");
      }
      RegoValue first = arr.getValue().get(0);
      if (!(first instanceof RegoString)) {
        throw new BuiltinError(
            "net.cidr_contains_matches: operand "
                + operandNum
                + ": element must be string or non-empty array");
      }
      return (RegoString) first;
    } else {
      throw new BuiltinError(
          "net.cidr_contains_matches: operand "
              + operandNum
              + ": element must be string or non-empty array");
    }
  }

  @OpaBuiltin(
      name = "net.cidr_expand",
      description = "Expands a CIDR to the set of all IP addresses it contains",
      categories = {"network"},
      args = {@OpaType(type = "string", name = "cidr", description = "CIDR to expand")},
      result =
          @OpaType(
              type = "set",
              name = "hosts",
              description = "set of IP addresses the CIDR `cidr` expands to",
              dynamic = @OpaDynamic(type = "string")))
  public RegoValue expand(EvaluationContext ctx, RegoValue[] args) {
    try {
      String cidrStr = getArg(args, 0, RegoString.class).getValue();
      IPAddressString addrStr = addressString(cidrStr);
      if (!addrStr.isValid()) {
        // Match Go's net.ParseCIDR wording rather than the parser's own diagnostic.
        throw new BuiltinError("net.cidr_expand: invalid CIDR address: " + cidrStr);
      }
      IPAddress addr = addrStr.toAddress();

      // Normalize to the network block (like Go's ip.Mask(ipNet.Mask))
      IPAddress network = addr.toPrefixBlock();

      Set<RegoValue> resultSet = new HashSet<>();

      // Iterate through all addresses in the CIDR range
      for (IPAddress ip : network.getIterable()) {
        // Remove prefix length to get just the IP address string
        resultSet.add(new RegoString(ip.withoutPrefixLength().toNormalizedString()));
      }

      return new RegoSet(ctx.sortSets, resultSet);
    } catch (AddressStringException e) {
      throw new BuiltinError("net.cidr_expand: " + e.getMessage());
    }
  }

  @OpaBuiltin(
      name = "net.cidr_is_valid",
      description = "Checks if a string is a valid CIDR notation",
      categories = {"network"},
      args = {@OpaType(type = "string", name = "cidr", description = "CIDR to validate")},
      result =
          @OpaType(
              type = "boolean",
              name = "result",
              description = "`true` if `cidr` is a valid CIDR"))
  public RegoValue isValid(EvaluationContext ctx, RegoValue[] args) {
    try {
      String cidrStr = getArg(args, 0, RegoString.class).getValue();
      IPAddressString addrStr = addressString(cidrStr);

      if (!addrStr.isValid()) {
        return RegoBoolean.FALSE;
      }

      // Go's net.ParseCIDR requires the prefix, so a bare address such as "192.168.1.2" is not
      // valid CIDR notation even though it parses as an IP.
      if (addrStr.getNetworkPrefixLength() == null) {
        return RegoBoolean.FALSE;
      }

      addrStr.toAddress();
      return RegoBoolean.TRUE;

    } catch (Exception e) {
      return RegoBoolean.FALSE;
    }
  }

  @OpaBuiltin(
      name = "net.cidr_merge",
      description =
          "Merges IP addresses and subnets into the smallest possible list of CIDRs, removing duplicates and merging adjacent subnets",
      categories = {"network"},
      args = {
        @OpaType(
            type = "any",
            name = "addrs",
            description = "CIDRs or IP addresses",
            dynamic = @OpaDynamic(type = "any"))
      },
      result =
          @OpaType(
              type = "set",
              name = "output",
              description =
                  "smallest possible set of CIDRs obtained after merging the provided list of IP addresses and subnets in `addrs`",
              dynamic = @OpaDynamic(type = "string")))
  public RegoValue merge(EvaluationContext ctx, RegoValue[] args) {
    try {
      List<IPAddress> addresses =
          extractStringCollection(args[0], "net.cidr_merge").stream()
              .map(
                  str -> {
                    try {
                      return parseIPOrCidr(str);
                    } catch (AddressStringException e) {
                      throw new RuntimeException(e);
                    }
                  })
              .collect(Collectors.toList());

      if (addresses.isEmpty()) {
        return new RegoSet(ctx.sortSets, new HashSet<>());
      }

      // mergeToPrefixBlocks cannot mix address versions, so merge each version separately and
      // union the results. Go's implementation likewise merges v4 and v6 independently.
      Set<RegoValue> resultSet = new HashSet<>();
      for (boolean ipv6 : new boolean[] {false, true}) {
        List<IPAddress> versionAddresses =
            addresses.stream().filter(a -> a.isIPv6() == ipv6).collect(Collectors.toList());
        if (versionAddresses.isEmpty()) {
          continue;
        }
        versionAddresses.sort(Comparator.naturalOrder());
        IPAddress[] merged =
            versionAddresses
                .get(0)
                .mergeToPrefixBlocks(versionAddresses.toArray(new IPAddress[0]));
        for (IPAddress addr : merged) {
          resultSet.add(new RegoString(addr.toCanonicalString()));
        }
      }

      return new RegoSet(ctx.sortSets, resultSet);

    } catch (RuntimeException e) {
      if (e.getCause() instanceof AddressStringException) {
        throw new BuiltinError("net.cidr_merge: " + e.getCause().getMessage());
      }
      throw e;
    }
  }

  /** Extract strings from an array or set collection. */
  private List<String> extractStringCollection(RegoValue input, String builtinName) {
    List<String> result = new ArrayList<>();

    if (input instanceof RegoArray) {
      for (RegoValue elem : ((RegoArray) input).getValue()) {
        if (!(elem instanceof RegoString)) {
          throw new BuiltinError(builtinName + ": element must be string");
        }
        result.add(((RegoString) elem).getValue());
      }
    } else if (input instanceof RegoSet) {
      for (RegoValue elem : ((RegoSet) input).getValue()) {
        if (!(elem instanceof RegoString)) {
          throw new BuiltinError(builtinName + ": element must be string");
        }
        result.add(((RegoString) elem).getValue());
      }
    } else {
      throw new BuiltinError(builtinName + ": operand must be an array or set");
    }

    return result;
  }

  private IPAddress parseIPOrCidr(String str) throws AddressStringException {
    IPAddressString addrStr = addressString(str);
    IPAddress addr = addrStr.toAddress();
    boolean prefixed = addr.getNetworkPrefixLength() != null;
    if (prefixed) {
      addr = addr.toPrefixBlock();
    }

    // Go treats an IPv4-mapped IPv6 address (::ffff:a.b.c.d) as IPv4: it merges with IPv4
    // networks and prints in dotted form, so ::ffff:10.0.0.0/104 is 10.0.0.0/8. A prefix shorter
    // than /96 masks away the ::ffff marker, so such a block stays IPv6.
    if (addr.isIPv6() && addr.toIPv6().isIPv4Mapped()) {
      addr = addr.toIPv6().getEmbeddedIPv4Address();
    }

    if (prefixed) {
      return addr;
    }

    // A bare address carries no prefix. Go applies net.IP.DefaultMask(), the classful default,
    // so 192.0.2.112 widens to 192.0.2.0/24 rather than a /32. DefaultMask is undefined for
    // IPv6, which is why a bare IPv6 address is an error instead.
    if (addr.isIPv6()) {
      // Thrown directly rather than as an AddressStringException, whose message would be
      // decorated with the address and an "IP Address error" prefix. The evaluator prepends the
      // builtin name, so it is not repeated here.
      throw new BuiltinError("IPv6 invalid: needs prefix length");
    }

    return addr.setPrefixLength(defaultClassfulPrefix(addr.toIPv4()), false).toPrefixBlock();
  }

  /** Go's net.IP.DefaultMask: /8 for class A, /16 for class B, /24 otherwise. */
  private int defaultClassfulPrefix(IPv4Address addr) {
    int firstOctet = addr.getSegment(0).getSegmentValue();
    if (firstOctet < 0x80) {
      return 8;
    }
    if (firstOctet < 0xC0) {
      return 16;
    }
    return 24;
  }

  @OpaBuiltin(
      name = "net.lookup_ip_addr",
      description = "Returns the set of IP addresses that a domain name resolves to",
      categories = {"network"},
      args = {@OpaType(type = "string", name = "name", description = "domain name to resolve")},
      result =
          @OpaType(
              type = "set",
              name = "addrs",
              description = "IP addresses (v4 and v6) that `name` resolves to",
              dynamic = @OpaDynamic(type = "string")))
  public RegoValue lookupIpAddr(EvaluationContext ctx, RegoValue[] args) {
    try {
      String hostname = getArg(args, 0, RegoString.class).getValue();

      // Check if it's already an IP address
      IPAddressString addrStr = addressString(hostname);
      if (addrStr.isIPAddress()) {
        // If it's an IP, just return it as-is
        Set<RegoValue> resultSet = new HashSet<>();
        resultSet.add(new RegoString(hostname));
        return new RegoSet(ctx.sortSets, resultSet);
      }

      // Otherwise, perform DNS lookup
      InetAddress[] addresses = InetAddress.getAllByName(hostname);
      Set<RegoValue> resultSet = new HashSet<>();

      for (InetAddress addr : addresses) {
        // InetAddress.getHostAddress renders IPv6 uncompressed (0:0:0:0:0:0:0:1); Go returns the
        // canonical RFC 5952 form (::1), which is what policies compare against.
        resultSet.add(
            new RegoString(addressString(addr.getHostAddress()).getAddress().toCanonicalString()));
      }

      return new RegoSet(ctx.sortSets, resultSet);

    } catch (UnknownHostException e) {
      throw new BuiltinError("net.lookup_ip_addr: " + e.getMessage());
    }
  }

  private static class CidrMatch {
    RegoString cidr;
    RegoValue index;

    CidrMatch(RegoString cidr, RegoValue index) {
      this.cidr = cidr;
      this.index = index;
    }
  }
}
