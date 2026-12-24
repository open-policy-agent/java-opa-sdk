# Change Log

All notable changes to this project will be documented in this file. This
project adheres to [Semantic Versioning](http://semver.org/).

## Unreleased

### Breaking Changes

- The builtin methods that used Go-style names are renamed to camelCase: `ArithmeticBuiltins.abs_f`, `ceil_f`, `floor_f` and
  `round_f` to `abs`, `ceil`, `floor` and `round`, and `JsonBuiltins.is_valid`, `marshal_with_options`, `match_schema` and
  `verify_schema` to `isValid`, `marshalWithOptions`, `matchSchema` and `verifySchema`. The Rego builtin names are unchanged.
  Checkstyle's `MethodName` check now fails the build ([#87](https://github.com/open-policy-agent/java-opa-sdk/issues/87)) authored by @sspaink
- `SimpleMetrics` timers add up every `start()`/`stop()` interval, as OPA's do, instead of keeping only the last one, so a
  timer used more than once reports the total time. `stop()` without a running `start()` does nothing, `value()` no longer
  goes negative while a timer is running, and timers are safe to share between threads
  ([#56](https://github.com/open-policy-agent/java-opa-sdk/issues/56), [#334](https://github.com/open-policy-agent/java-opa-sdk/issues/334)) authored by @c879873067877881111
- `BuiltinRegistry.AllBuiltIns` is renamed to `ALL_BUILTINS`, and the `TypeMarker` constant on each IR type (`AnyType`,
  `StringType`, ...) to `TYPE_MARKER`, following Java naming conventions. Every Checkstyle check now fails the build, not
  just indentation and method names ([#353](https://github.com/open-policy-agent/java-opa-sdk/pull/353)) authored by @sspaink
- `RegoString.equals` is false for every `RegoInt32`, `RegoBigInt` and `RegoDecimal`, and those types are false for a `RegoString`. A string such as `"1"` used to equal the number `1` when a `RegoString` was compared with a `RegoBigInt` or `RegoDecimal` (and in scans of arrays and sets), which let a request that sends a string pass a numeric check; callers that relied on that must convert explicitly ([#385](https://github.com/open-policy-agent/java-opa-sdk/pull/385)) authored by @kroekle

### Runtime, SDK, Tooling

- Implement `strings.split_n`, which returns the first `n` parts of a split string, or the last `abs(n)` parts when `n` is
  negative. As in OPA, `n` may be written as a whole number with a fraction, such as `2.0`, but not with an exponent
  ([#366](https://github.com/open-policy-agent/java-opa-sdk/pull/366)) authored by @sspaink
- The evaluator allocates far less per statement. It no longer creates an iterator each time it runs a block, wraps a plan's
  string constants once instead of on every read, and builds builtin arguments without a stream. `RegoInt32` and the frame's
  data-reference flags are no longer boxed, and `RegoInt32.of(int)` is added and `of(Integer)` is deprecated in its favor. On the inventory benchmark
  this cuts allocation per evaluation by about 85% and evaluation time by 25 to 33% ([#348](https://github.com/open-policy-agent/java-opa-sdk/pull/348)) authored by @sspaink
- A scan whose key nothing uses, which is how OPA plans `some x in xs`, no longer makes an index value for every element.
  `sprintf` appends the characters of its format as characters instead of one-character strings, and integer statements
  share small values. On the inventory benchmark this cuts allocation per evaluation by about 70% on top of [#348](https://github.com/open-policy-agent/java-opa-sdk/pull/348),
  with evaluation time about the same ([#349](https://github.com/open-policy-agent/java-opa-sdk/pull/349)) authored by @sspaink
- The status plugin supports OPA's `status.trigger`. With `periodic`, the default, it now also reports every plugin
  status update straight away, as OPA does, so a bundle becoming ready or failing no longer waits for the next scheduled
  report; the schedule is unchanged. With `manual`, it reports only when `StatusPlugin.trigger()` is called ([#356](https://github.com/open-policy-agent/java-opa-sdk/pull/356)) authored by @sspaink
- The evaluator skips block statements that change nothing, such as the pair of nested blocks OPA plans for every
  `some x in xs`, unless a tracer or profiler is attached, and looks a present key up in an object once instead of three
  times. This cuts evaluation time by about 30% on both the rbac and inventory benchmarks ([#354](https://github.com/open-policy-agent/java-opa-sdk/pull/354)) authored by @sspaink
- `Opa.Builder.build()` stops the plugins it initialized when it fails, so a failed build no longer leaves their scheduler threads (`opa-status-scheduler` and the like) running. The original exception is rethrown unchanged ([#357](https://github.com/open-policy-agent/java-opa-sdk/pull/357)) authored by @kroekle
- Indexing an array with anything but a whole number inside it is now undefined, as in OPA, instead of throwing or returning the wrong element. A key written as `1e0` in JSON input still finds the element, because the parser drops the text ([#377](https://github.com/open-policy-agent/java-opa-sdk/pull/377)) authored by @kroekle
- Integer arguments and array indexes are read as OPA reads them: whole numbers such as `1.0` or a division result, up to 64 bits. `object.get` returns its default instead of a wrapped or truncated element for a path index such as `4294967296` or `1.5`, the three-argument `in` matches a `1.0` key, and `substring` and `array.slice` accept `1.0` and bounds beyond an int ([#378](https://github.com/open-policy-agent/java-opa-sdk/pull/378)) authored by @kroekle
- A string no longer equals a number, as in OPA. `1 in ["1"]`, `input.s in [1, 1.5]`, a filter such as `[x | some x in nums; input.s == x]` and a number then a string written to the same object key no longer treat `"1"` as `1`, whichever operand comes first. `RegoString.equals` and the number types no longer parse each other, so a request that sends a string where a number is expected can no longer pass a numeric check ([#385](https://github.com/open-policy-agent/java-opa-sdk/pull/385)) authored by @kroekle
- `to_number` rejects a string whose exponent is too small for OPA, such as `"1e-1000001"`, with OPA's `invalid number: number too big` error. It used to return a number that was slow to use in later calculations ([#382](https://github.com/open-policy-agent/java-opa-sdk/issues/382)) authored by @wildwolf07

## 0.10.0

This release verifies signed bundles and discovery bundles, and adds `http.send`, Rego template
strings and `glob.quote_meta`, bringing the builtin surface to 163. Decision logs now apply the
`drop_decision` policy and are uploaded gzip-compressed, and value ordering, number text and
`print()` output now match OPA. See the breaking changes for the typed `Bundle.manifest`, signed
tarballs and renamed tracing and metrics methods.

### Breaking Changes

- `Bundle.manifest` is now a typed, immutable `Manifest` instead of `Map<String, Object>`, and `BundleParser#parseManifest` and
  `ProtoBundleDecoder#decodeManifest` return it. Replace `manifest.get("revision")` with `getRevision()` and wrap existing maps
  with `Manifest.fromMap(...)` ([#69](https://github.com/open-policy-agent/java-opa-sdk/issues/69)) authored by @CD57
- `TarballBundleLoader` rejects a tarball that carries a `.signatures.json` when no verification key is configured, as
  OPA's bundle reader does, rather than loading it unchecked. Call `skipSignatureVerification()` to load such a bundle
  without checking its signature, as `opa eval` and the CLI's `eval` command do ([#39](https://github.com/open-policy-agent/java-opa-sdk/issues/39)) authored by @sspaink
- `QueryTracer.TraceEvent` is renamed to `traceEvent` and `NoOpMetrics.Instance()` to `instance()`, following Java naming
  conventions. Custom `QueryTracer` implementations need to rename the method ([#308](https://github.com/open-policy-agent/java-opa-sdk/pull/308)) authored by @williamjennings00
- Remove the empty `BuiltinContext` class. Builtins get the nd builtin cache and metrics from `EvaluationContext`
  ([#335](https://github.com/open-policy-agent/java-opa-sdk/pull/335)) authored by @sspaink

### Runtime, SDK, Tooling

- Implement `http.send` in a new `opa-builtins-http` module, included in `opa-builtins` and built on the JDK `HttpClient`.
  It follows OPA's `topdown/http.go`: request validation, `raise_error`, timeouts, retries, redirects, TLS options,
  per-query response caching and the `nd_builtin_cache`. `tls_server_name`, `tls_insecure_skip_verify: true`, reserved
  headers such as `Host` and `unix://` URLs fail with an error, and as there is no inter-query cache, `cache` and
  `force_cache` keep a response for the query only ([#140](https://github.com/open-policy-agent/java-opa-sdk/issues/140)) authored by sakshichitnis27
- Implement `internal.template_string`, which OPA's compiler uses for template strings (`$"hello {input.name}"`), so
  policies that use them now evaluate. As in OPA, an undefined expression renders as `<undefined>` and one with more
  than one value is an eval conflict error ([#340](https://github.com/open-policy-agent/java-opa-sdk/pull/340)) authored by @kroekle
- Implement `glob.quote_meta`, which escapes the metacharacters in a glob pattern. `glob.match` is not implemented yet
  ([#317](https://github.com/open-policy-agent/java-opa-sdk/pull/317)) authored by @williamjennings00
- Malformed manifest field types (for example a numeric `revision`) now fail at bundle load instead of surfacing later as
  untyped data ([#69](https://github.com/open-policy-agent/java-opa-sdk/issues/69)) authored by @CD57
- Status reports and decision logs omit `revision` when it is empty, matching OPA's `omitempty`, and decision provenance lists
  every bundle in the store with an empty revision when none is recorded ([#69](https://github.com/open-policy-agent/java-opa-sdk/issues/69)) authored by @CD57
- Apply the `decision_logs.drop_decision` policy (default `system/log/drop`), which was read from the config but never
  evaluated: an event it returns `true` for is not buffered, uploaded or printed. As in OPA, the policy sees the event
  before masking, and an event is dropped when the policy fails to evaluate ([#74](https://github.com/open-policy-agent/java-opa-sdk/issues/74)) authored by @sspaink
- Loading a bundle now fails if a plan entrypoint lies outside the manifest roots, so a bundle can only serve
  decisions under the roots it owns. OPA enforces the same ownership by checking the package of each Rego module.
  Loading also fails if the manifest roots overlap each other, with OPA's `manifest has overlapped roots` error
  ([#63](https://github.com/open-policy-agent/java-opa-sdk/issues/63)) authored by @sspaink
- Verify signed bundles. A `bundles[_].signing` block, with keys in the top-level `keys` block, makes a signature
  mandatory: the JWS in `.signatures.json` is verified, every file is checked against its signed digest, and activation
  fails if anything does not match. Supports `RS*`/`PS*`/`ES*`/`HS*`, `signing.scope` and `signing.exclude_files`, and
  follows OPA v1.22's rules for finding the signatures file and hashing `data.yaml` and `data.yml`. A bundle that
  carries a `.signatures.json` when no key is configured is rejected rather than loaded unchecked ([#39](https://github.com/open-policy-agent/java-opa-sdk/issues/39)) authored by @sspaink
- Verify signed discovery bundles with `discovery.signing`. The discovery bundle is checked against the boot
  configuration's keys, and, as in OPA, a discovered configuration may not redefine a key the boot configuration set
  ([#39](https://github.com/open-policy-agent/java-opa-sdk/issues/39)) authored by @sspaink
- As in OPA, top-level `keys` without a `signing` block verify a signature when one is present but do not require one,
  and the bundle and discovery plugins log OPA's startup warning for such bundles. `data.yaml` and `data.yml` are hashed
  as OPA reads them, which `yaml-digest-cases.txt`, generated from OPA, checks case by case ([#39](https://github.com/open-policy-agent/java-opa-sdk/issues/39)) authored by @sspaink
- Decision logs are uploaded gzip-compressed with `Content-Encoding: gzip`, as OPA does, and `upload_size_limit_bytes`
  now caps the compressed size of each chunk. As in OPA, the limit is clamped to between 90 bytes and 4 GiB (a
  configured `0` used to mean the default), and an event too large on its own is sent without its `nd_builtin_cache`,
  or dropped with an error, instead of being sent over the limit ([#79](https://github.com/open-policy-agent/java-opa-sdk/issues/79)) authored by @sspaink
- Strings, objects and sets are now ordered as in OPA: strings by code point (so `"｡"` sorts before `"😀"`), objects by their sorted keys and
  values (`{"n": 9}` before `{"n": 10}`), and sets by their sorted elements (`{1, 2, 3}` before `{5}`). This changes `sort`, `<`, `>`, `min` and
  `max` on such values. Objects and sets with the same contents now also compare equal whatever their insertion order, which `equal`, `neq` and
  the check for conflicting rule values rely on ([#343](https://github.com/open-policy-agent/java-opa-sdk/pull/343)) authored by @kroekle
- `json.marshal`, `json.marshal_with_options` and `yaml.marshal` write a number object key as the number: `{2.5: 1}` gives `{"2.5":1}`; previously the fraction was dropped (`{"2":1}`) ([#346](https://github.com/open-policy-agent/java-opa-sdk/pull/346)) authored by @kroekle
- Numbers written with a fraction or exponent in a policy, or parsed by `to_number`, keep their text as OPA does: `json.marshal([1.0, 2.50, 1e3])` gives `[1.0,2.50,1e3]`, and the same
  holds for template strings, `print` and numbers nested in `sprintf("%v")`. Arithmetic and `yaml.marshal` print the plain number, as in OPA. Numbers parsed from JSON input, bundle data and `json.unmarshal`
  still print as plain numbers, and so do results returned to Java callers ([#344](https://github.com/open-policy-agent/java-opa-sdk/pull/344)) authored by @kroekle
- `print()` formats values as OPA does: strings inside arrays, objects and sets are quoted and escaped, objects print as
  `{"key": "val"}`, and sets as `{"a", "b"}`, or `set()` when empty. A string printed on its own is still unquoted
  ([#341](https://github.com/open-policy-agent/java-opa-sdk/pull/341)) authored by @kroekle
- A negated lookup such as `not data.x[k].y` now succeeds when `data.x[k]` exists but has no `y`, as in OPA. It used to
  fail, because a block left by a `break` was counted as completed rather than undefined ([#338](https://github.com/open-policy-agent/java-opa-sdk/pull/338)) authored by @sspaink

### Miscellaneous

- Downgrade BouncyCastle from 1.87 to 1.86 ([#321](https://github.com/open-policy-agent/java-opa-sdk/pull/321)) authored by @sspaink
- Bump OPA to v1.23.0 in the compliance-test generator and regenerate the fixtures ([#332](https://github.com/open-policy-agent/java-opa-sdk/pull/332))
- Add a JMH benchmark suite in a new, unpublished `benchmarks` module ([#337](https://github.com/open-policy-agent/java-opa-sdk/pull/337)) authored by @sspaink
- Enforce Google Java Style indentation with Checkstyle ([#329](https://github.com/open-policy-agent/java-opa-sdk/pull/329))
- Other dependency updates by @dependabot

## 0.9.0

This release is mostly performance work on hot paths (`time.parse_*`, per-statement evaluator
overhead, string handling) plus a fix for `div` and `%` with fractional divisors. The builtin
surface is unchanged at 160.

### Runtime, SDK, Tooling

- Fix `div` (`/`) and `rem` (`%`) truncating the divisor toward zero when checking for division by
  zero, so `1 / 0.5` is `2` instead of a "divide by zero" error. `rem` now also rejects
  non-integer operands before checking for a zero divisor, as OPA does ([#301](https://github.com/open-policy-agent/java-opa-sdk/pull/301)) authored by @philipaconrad
- `time.parse_ns` and `time.parse_rfc3339_ns` keep the converted layout and its formatters for reuse
  instead of rebuilding them on every call, which makes `time.parse_ns` with a plain layout about 6
  times faster in a microbenchmark. The usual RFC3339 shape (`2024-03-05T10:20:30.123Z`) is read
  directly, with any other input left to the formatter, which makes `time.parse_rfc3339_ns` about 14
  times faster ([#304](https://github.com/open-policy-agent/java-opa-sdk/pull/304)) authored by @kroekle
- The evaluator no longer reads the clock and calls the tracer and profiler hooks for every
  statement when no tracer, profiler or statement profiler is attached, which makes evaluation
  noticeably faster on loop-heavy policies. What an attached hook receives is unchanged ([#302](https://github.com/open-policy-agent/java-opa-sdk/pull/302)) authored by @kroekle
- Checking decoded strings for unpaired surrogates (added in 0.8.0) now copies them out in blocks and checks the copy,
  which brings the cost for large inputs, such as `count` over 500 strings of 10,000 characters, from milliseconds back to
  about a tenth of that ([#312](https://github.com/open-policy-agent/java-opa-sdk/pull/312)) authored by @kroekle
- `lower` and `upper` map ASCII strings directly instead of one code point at a time, as they did before 0.8.0; other text keeps the per-code-point mapping ([#312](https://github.com/open-policy-agent/java-opa-sdk/pull/312)) authored by @kroekle

### Miscellaneous

- Downgrade Jackson from 3.3.0 to 3.1.8 ([#303](https://github.com/open-policy-agent/java-opa-sdk/pull/303)) authored by @kroekle
- Return `ClassAnnotations` from `AnnotationIntrospector` in the mapper ([#311](https://github.com/open-policy-agent/java-opa-sdk/pull/311))
- Other dependency updates by @dependabot

## 0.8.0

This release adds the `crypto.x509.parse_certificates` and
`crypto.x509.parse_and_verify_certificates` builtins, bringing the builtin surface to 160. It
also brings many builtins closer to OPA (value ordering, integer arguments, strings in code
points, time, `net.cidr_*`), adds a manual bundle trigger mode and a per-evaluation rule result
cache, and speeds up several hot paths.

### Runtime, SDK, Tooling

- Implement the `crypto.x509.parse_certificates` and
  `crypto.x509.parse_and_verify_certificates` builtins in `opa-builtins-crypto`,
  following Go's `crypto/x509` as OPA does. Chains whose signatures use NIST
  P-224 or ML-DSA, which Java 17 does not provide, are reported as not verified
  ([#129](https://github.com/open-policy-agent/java-opa-sdk/issues/129)) authored by @nikhilred2619
- `time.parse_ns` and `time.parse_rfc3339_ns` now return the exact int64 nanoseconds instead of a
  value rounded through a double, and accept 1 to 9 fractional digits as OPA does ([#280](https://github.com/open-policy-agent/java-opa-sdk/pull/280)) authored by @kroekle
- `abs`, `round`, `ceil` and `floor` now return integers beyond the `long` range, `abs` no longer
  fails on the minimum `long`, and `round` rounds halves away from zero as OPA does
  (`round(-2.5)` is `-3`). Decimals are still doubles, so inputs more precise than a double can
  differ from OPA ([#281](https://github.com/open-policy-agent/java-opa-sdk/pull/281)) authored by @kroekle
- `time.parse_duration_ns` now parses durations as OPA does: several parts (`1h30m`), fractions
  (`1.5h`), a sign, the `d`, `w` and `y` units, and `0`. Overflowing or malformed durations are
  undefined instead of wrapping around or failing with a Java exception ([#282](https://github.com/open-policy-agent/java-opa-sdk/pull/282)) authored by @kroekle
- `Engine.evaluate` now uses the engine's builtin registry for contexts built without one, so
  `Opa.makeDecision` no longer builds a registry per decision and custom builtins apply ([#279](https://github.com/open-policy-agent/java-opa-sdk/pull/279)) authored by @kroekle
- Add `PreparedQuery.Builder.withStrictBuiltinErrors()` to make a builtin error an evaluation
  error on a prepared query instead of an undefined result: `eval` then throws a
  `BuiltinError` or `TypeError` naming the builtin. The default is unchanged ([#283](https://github.com/open-policy-agent/java-opa-sdk/pull/283)) authored by @kroekle
- `regoj eval --metrics` prints counters and histograms instead of blank cells,
  and the value column is now headed `VALUE` instead of `TIME`
  ([#221](https://github.com/open-policy-agent/java-opa-sdk/issues/221))
- `net.cidr_contains`, `net.cidr_contains_matches` and `net.cidr_intersects` now reject a bare IP address where a CIDR is required, as OPA does. Only the second operand of `net.cidr_contains` and `net.cidr_contains_matches` may still be a bare IP ([#293](https://github.com/open-policy-agent/java-opa-sdk/pull/293)) authored by @kroekle
  `Opa.makeDecision` no longer builds a registry per decision and custom builtins apply
- `object.union_n` now merges into one result object instead of copying it for every element, so
  its cost grows linearly with the number of objects instead of quadratically ([#286](https://github.com/open-policy-agent/java-opa-sdk/pull/286)) authored by @kroekle
- Report the `timer_bundle_request_ns` and `timer_rego_load_bundles_ns` timers in the `metrics` of
  each bundle in status reports, as OPA does. They describe the latest poll only ([#285](https://github.com/open-policy-agent/java-opa-sdk/pull/285)) authored by @kroekle
- Number constants in a plan are parsed once and shared by every evaluation, and parsing a number
  no longer throws and swallows exceptions for decimals, so comparisons against decimal literals
  such as `x > 0.5` cost about the same as against integers ([#288](https://github.com/open-policy-agent/java-opa-sdk/pull/288)) authored by @kroekle
- `time.add_date` now normalizes overflowing days and months like OPA (`2023-01-31` plus one month is March 3, not February 28), and a year, month or day count that is not an integer is a type error instead of being truncated ([#291](https://github.com/open-policy-agent/java-opa-sdk/pull/291)) authored by @kroekle
- String builtins now count and cut strings in code points, as OPA does, instead of UTF-16 units:
  `count`, `strings.count` with an empty substring, `substring`, and the width and precision of
  `sprintf` (`%6s`, `%.2s`) give the same answers for emoji and other characters outside the basic
  plane. `upper` and `lower` map one code point at a time, so `upper("ß")` stays `ß` as in OPA.
  `trim`, `trim_left` and `trim_right` treat the cutset as code points, so an emoji in it no longer
  strips half of a different emoji, and the precision of `sprintf("%.2x", ...)` counts bytes ([#289](https://github.com/open-policy-agent/java-opa-sdk/pull/289)) authored by @kroekle
- Add a per-evaluation rule result cache: a rule whose only parameters are input and data runs once
  per evaluation and its result is reused, so a rule referenced from a loop is no longer evaluated
  again for every iteration. It is on by default, ignores values set with `with`, is skipped while
  a tracer, profiler or statement profiler is attached, and is turned off with
  `withoutRuleResultCache()` on `EvaluationContext.Builder` or `PreparedQuery.Builder`, or
  `setRuleResultCache(false)` on `Opa.DecisionOptions`. A side effect in a cached rule body, such
  as `print()`, now happens once per evaluation ([#299](https://github.com/open-policy-agent/java-opa-sdk/pull/299)) authored by @kroekle
- Hex-encode bytes with `HexFormat` instead of a per-byte `String.format` in `hex.encode`, the
  `crypto.md5`, `crypto.sha1`, `crypto.sha256` and `crypto.hmac.*` builtins, `uuid.parse` and
  `providers.aws.sign_req`. In a microbenchmark `hex.encode` of 10,000 characters went from about
  1.5 ms to 5 µs and a short `crypto.sha256` from about 5.4 µs to 0.19 µs ([#294](https://github.com/open-policy-agent/java-opa-sdk/pull/294)) authored by @kroekle
- Unpaired surrogates in strings and object keys converted from Java objects, `yaml.unmarshal` and JSON string values now become U+FFFD as OPA does. JSON text with a lone high surrogate followed by a non-escape character is still rejected by the parser ([#290](https://github.com/open-policy-agent/java-opa-sdk/pull/290)) authored by @kroekle
- `net.cidr_intersects` now compares the networks of CIDRs written with host bits set (`10.1.2.3/8` and `10.9.9.9/8` intersect), as OPA does ([#292](https://github.com/open-policy-agent/java-opa-sdk/pull/292)) authored by @kroekle
- Add a per-bundle `trigger` option to the bundle plugin, `periodic` by default or `manual` as in OPA. In manual mode nothing is fetched at start and bundles refresh on demand through `BundleDownloader.refresh()`; the initial activation, and so the bundles plugin status, completes on the first successful refresh. Configuring polling alongside a manual trigger, or an unknown trigger, fails validation ([#274](https://github.com/open-policy-agent/java-opa-sdk/pull/274)) authored by @sspaink
- Values of different types are now ordered as in Rego (null < boolean < number < string < array < object < set) instead of by type name, which changes `[] >= 0`, `sort`, `max`, `min` and the comparison operators on mixed types ([#273](https://github.com/open-policy-agent/java-opa-sdk/pull/273)) authored by @srenatus
- `substring`, `array.slice`, `format_int`, `regex.find_n` and `regex.find_all_string_submatch_n` now accept computed integers (`1 + 1`) as integer arguments instead of being undefined ([#271](https://github.com/open-policy-agent/java-opa-sdk/pull/271)) authored by @srenatus
- Match OPA on empty and malformed inputs: `max([])` and `min([])` are undefined, `indexof` and `indexof_n` with an empty needle are errors, and `json.is_valid("")` and `base64.is_valid` of malformed input are `false` ([#272](https://github.com/open-policy-agent/java-opa-sdk/pull/272)) authored by @srenatus
- `time.date`, `time.clock`, `time.weekday` and `time.diff` now accept small integer timestamps such as `0` ([#270](https://github.com/open-policy-agent/java-opa-sdk/pull/270)) authored by @srenatus
- `member_2` (`x in xs`) uses hash lookups for sets and specialised loops for arrays and objects instead of streams, and `RegoSet` is now `Iterable` ([#268](https://github.com/open-policy-agent/java-opa-sdk/pull/268)) authored by @philipaconrad

### Miscellaneous

- Bump OPA to v1.22.4 in the compliance-test generator and regenerate the fixtures ([#297](https://github.com/open-policy-agent/java-opa-sdk/pull/297))
- Downgrade protobuf-java from 4.36.2 to 4.35.1 ([#298](https://github.com/open-policy-agent/java-opa-sdk/pull/298)) authored by @kroekle
- Allow underscores in test method names in Checkstyle ([#275](https://github.com/open-policy-agent/java-opa-sdk/pull/275))
- Other dependency updates by @dependabot

## 0.7.0

This release brings the `opa-services` runtime closer to OPA (discovery, status, bundle
data, decision logs) and adds `units.parse` and `units.parse_bytes`, for 158 builtins.

### Breaking Changes

- The status report lists each plugin as an object (`plugins.<name>.state`) instead of a
  string, and the bundle plugin is keyed `bundle` instead of `bundles` ([#260](https://github.com/open-policy-agent/java-opa-sdk/pull/260)) authored by @kroekle
- Bundle data is replaced on reload and written at the data root, as in OPA, and manifest
  `roots` only declare ownership. Data outside the `roots` fails the load ([#257](https://github.com/open-policy-agent/java-opa-sdk/pull/257)) authored by @kroekle
- Discovery matches OPA: `name` also selects `data.<name>`, discovered config is merged under
  the boot config, and `decision`, `${VAR}` substitution and default `resource` and
  `service` are added ([#254](https://github.com/open-policy-agent/java-opa-sdk/pull/254)) authored by @kroekle
- Decision logs are scheduled from `decision_logs.reporting` delays and failed uploads are
  retried. Setting only one delay, or a buffer limit below 1, is now a validation error ([#258](https://github.com/open-policy-agent/java-opa-sdk/pull/258)) authored by @kroekle
- `opa-jackson` writes `Metrics.Timer` as nanoseconds, and `opa-gson` adds
  `MetricsTypeAdapterFactory` for the same output ([#253](https://github.com/open-policy-agent/java-opa-sdk/pull/253)) authored by @cvas22

### Runtime, SDK, Tooling

- Implement the `units.parse` and `units.parse_bytes` builtins ([#225](https://github.com/open-policy-agent/java-opa-sdk/pull/225)) authored by @Aayush10016
- Report discovery and bundle status with the fields of OPA's bundle status, and download
  again after a failed activation ([#256](https://github.com/open-policy-agent/java-opa-sdk/pull/256)) authored by @kroekle
- Report `id` and `version` in the `labels` of status reports and decision logs ([#259](https://github.com/open-policy-agent/java-opa-sdk/pull/259)) authored by @kroekle

### Miscellaneous

- Dependency updates; notably:
    - Bump tools.jackson:jackson-bom from 3.1.7 to 3.2.3 and Gradle from 9.8.0 to 9.8.1 ([#245](https://github.com/open-policy-agent/java-opa-sdk/pull/245)) authored by @dependabot
    - Bump github/codeql-action from 4.38.2 to 4.38.3 ([#246](https://github.com/open-policy-agent/java-opa-sdk/pull/246)) authored by @dependabot
    - Bump tools.jackson:jackson-bom from 3.2.3 to 3.2.4 ([#249](https://github.com/open-policy-agent/java-opa-sdk/pull/249)) authored by @dependabot
    - Bump actions/setup-java from 6.0.1 to 6.1.0 and github/codeql-action from 4.38.3 to 4.39.0 ([#250](https://github.com/open-policy-agent/java-opa-sdk/pull/250)) authored by @dependabot
    - Bump github.com/open-policy-agent/opa from 1.21.1 to 1.21.2 in the compliance-test generator ([#251](https://github.com/open-policy-agent/java-opa-sdk/pull/251)) authored by @dependabot

## 0.6.0

This release moves the SDK to Jackson 3, maps Java records natively in
`RegoMapper`, and brings `sprintf`, `strings.replace_n`, and `yaml.is_valid` in
line with OPA 1.21. The builtin surface is unchanged at 156.

### Breaking Changes

- `opa-jackson` and `opa-services` now use Jackson 3 (`tools.jackson.*`) instead
  of Jackson 2.x (`com.fasterxml.jackson.*`). Applications that put Jackson 2
  types in front of these modules, such as custom modules or annotations, must
  move to Jackson 3. The `opa-jackson` module registration file is now
  `META-INF/services/tools.jackson.databind.JacksonModule`
  ([#93](https://github.com/open-policy-agent/java-opa-sdk/pull/93)) authored by @sspaink
- `Metrics#all()` now returns keys using OPA's type-specific names,
  `timer_<name>_ns`, `counter_<name>`, and `histogram_<name>`, instead of the bare
  metric name. Callers that look up entries of `all()` by bare name must use the
  prefixed key, and a timer, counter, and histogram sharing a name no longer
  overwrite each other ([#239](https://github.com/open-policy-agent/java-opa-sdk/pull/239)) authored by @Aayush10016

### Runtime, SDK, Tooling

- Map Java records natively in `RegoMapper`, with no Jackson or Gson annotations
  required; annotations remain optional overrides. Only record components are
  mapped: any other public `getX()` method on a record is ignored (previously
  such methods were mapped, and a record with none mapped to `{}`). Records are
  deserialized through the canonical constructor unless a `@JsonCreator` is
  present ([#242](https://github.com/open-policy-agent/java-opa-sdk/pull/242)) authored by @kroekle
- Replace the abandoned `com.github.java-json-tools:json-patch` dependency with an
  inline RFC 6902 implementation for `json.patch`, covering edge cases the
  upstream fixtures leave out: moving into an own child, the append token on
  `remove` and `replace`, copy independence, escaped segments, and signed
  indices ([#93](https://github.com/open-policy-agent/java-opa-sdk/pull/93)) authored by @sspaink
- Format whole numbers written with a fraction or exponent (`100.0`, `1e2`) as
  floats in `sprintf`, matching OPA 1.21 ([#238](https://github.com/open-policy-agent/java-opa-sdk/pull/238)) authored by @sspaink
- Make `strings.replace_n` with an empty key insert the replacement at every
  position like Go's `strings.Replacer`, instead of looping forever
  ([#238](https://github.com/open-policy-agent/java-opa-sdk/pull/238)) authored by @sspaink
- Make `yaml.is_valid` read the whole stream, so invalid content after the first
  document is rejected ([#238](https://github.com/open-policy-agent/java-opa-sdk/pull/238)) authored by @sspaink

### Build and CI

- Track the project version as an input of `snapshotCapabilities` so the task
  re-runs after a version bump ([#231](https://github.com/open-policy-agent/java-opa-sdk/pull/231)) authored by @sspaink
- Use the `CHANGELOG.md` section for the tag as the GitHub release notes, and
  fail the release before publishing if the section is missing
  ([#232](https://github.com/open-policy-agent/java-opa-sdk/pull/232)) authored by @sspaink

### Docs, Website, Ecosystem

- Bump the README install snippets to 0.5.0 ([#233](https://github.com/open-policy-agent/java-opa-sdk/pull/233)) authored by @sspaink

### Miscellaneous

- Dependency updates; notably:
    - Pin the Jackson BOM to 3.1.7 ([#93](https://github.com/open-policy-agent/java-opa-sdk/pull/93))
    - Bump com.networknt:json-schema-validator from 2.0.7 to 2.0.8 and Guava from 33.7.1-jre to 33.7.2-jre ([#240](https://github.com/open-policy-agent/java-opa-sdk/pull/240))
    - Bump com.nimbusds:nimbus-jose-jwt from 10.9.1 to 10.10 and com.google.protobuf:protobuf-java and :protoc from 4.36.1 to 4.36.2 ([#234](https://github.com/open-policy-agent/java-opa-sdk/pull/234))
    - Bump Gradle from 9.7.1 to 9.8.0 ([#236](https://github.com/open-policy-agent/java-opa-sdk/pull/236))
    - Bump gradle/actions from 6.3.0 to 6.4.0 and github/codeql-action from 4.38.0 to 4.38.2 ([#235](https://github.com/open-policy-agent/java-opa-sdk/pull/235), [#237](https://github.com/open-policy-agent/java-opa-sdk/pull/237))
    - Bump github.com/open-policy-agent/opa from 1.20.2 to 1.21.1 in the compliance-test generator ([#238](https://github.com/open-policy-agent/java-opa-sdk/pull/238), [#241](https://github.com/open-policy-agent/java-opa-sdk/pull/241))

## 0.5.0

This release makes status reporting resilient to transient failures, fixes
`SimpleMetrics` counters and histograms, and brings coverage reports in line
with OPA by reporting compiled-but-unexecuted lines. The builtin surface is
unchanged at 156.

### Runtime, SDK, Tooling

- Retry failed status uploads with an exponential backoff, bounded by the new
  `status.max_retry_attempts` setting (default 3, `0` disables) and capped at
  `min_delay_seconds` so retries never overlap the next report. Server errors
  (5xx), `408`, and `429` are retried; other `4xx` responses are not ([#222](https://github.com/open-policy-agent/java-opa-sdk/pull/222)) authored by @sspaink
- Implement `SimpleMetrics.counter()` and `SimpleMetrics.histogram()`, which
  previously returned `null` and made every caller of those metric types throw a
  `NullPointerException`. Counters and histograms are now also reported by
  `all()`, so they reach `MetricsPrinter` and decision logs ([#216](https://github.com/open-policy-agent/java-opa-sdk/pull/216)) authored by @c879873067877881111
- Emit counters and histograms in decision log events under the names OPA Go
  publishes them as, `counter_<name>` and `histogram_<name>`. Neither exposes a
  Jackson-visible property, so the previous default serialization threw and
  `logDecision` dropped the entire decision event, not just the metric ([#216](https://github.com/open-policy-agent/java-opa-sdk/pull/216))
- Serialize `Metrics.Counter` and `Metrics.Histogram` via `MetricsModule`, which
  previously covered only `Metrics.Timer` ([#216](https://github.com/open-policy-agent/java-opa-sdk/pull/216))
- Saturate `SimpleMetrics` histogram stats at the `int` bounds instead of
  wrapping. `Histogram.Values` holds `int`s, but nanosecond timings pass
  `Integer.MAX_VALUE` after 2.147s, so a 3s sample reported `-1294967296` for
  every stat, and the sign flipped both ways ([#216](https://github.com/open-policy-agent/java-opa-sdk/pull/216))
- Report `not_covered` ranges for statements that were compiled into the plan
  but never executed, matching OPA's `v1/cover`. `CoverageReport.from` gains an
  overload taking the `Policy` directly; the existing signature is kept ([#220](https://github.com/open-policy-agent/java-opa-sdk/pull/220)) authored by @charlieegan3

### Docs, Website, Ecosystem

- Bump the README install snippets to 0.4.0 ([#218](https://github.com/open-policy-agent/java-opa-sdk/pull/218)) authored by @sspaink

### Miscellaneous

- Dependency updates; notably:
    - Bump org.bouncycastle:bcpkix-jdk18on from 1.85 to 1.86 ([#227](https://github.com/open-policy-agent/java-opa-sdk/pull/227))
    - Bump com.google.protobuf:protobuf-java and :protoc from 4.36.0 to 4.36.1 ([#223](https://github.com/open-policy-agent/java-opa-sdk/pull/223))
    - Bump org.slf4j:slf4j-api from 2.0.18 to 2.0.19 ([#223](https://github.com/open-policy-agent/java-opa-sdk/pull/223))
    - Bump actions/setup-java from 6.0.0 to 6.0.1, github/codeql-action from 4.37.8 to 4.38.0, and zizmorcore/zizmor-action from 0.6.2 to 0.6.4 ([#219](https://github.com/open-policy-agent/java-opa-sdk/pull/219), [#228](https://github.com/open-policy-agent/java-opa-sdk/pull/228))
    - Bump github.com/open-policy-agent/opa from 1.20.1 to 1.20.2 in the compliance-test generator ([#224](https://github.com/open-policy-agent/java-opa-sdk/pull/224))

### New Contributors

- @c879873067877881111 made their first contribution in [#216](https://github.com/open-policy-agent/java-opa-sdk/pull/216)

## 0.4.0

This release brings the builtin surface to 156, adding 46 builtins: the
`crypto`, `json`, `net`, `regex`, and `semver` families, plus `walk`, the
`graph` builtins, `uuid.*`, `uri.*`, `providers.aws.sign_req`, and
`io.jwt.verify_eddsa`. Coverage tracing becomes range-aware and can write
OPA-format reports to disk, decision logs gain `mask_decision` support, and
`capabilities.json` is now published at the repository root and attached to
every release.

### Breaking Changes

- `CoverageProfiler#getCoveredLines()` is now `getCoveredRanges()` and returns
  `Map<Integer, Set<Range>>` instead of `Map<Integer, Set<Integer>>` — coverage
  is tracked as source ranges rather than line numbers ([#201](https://github.com/open-policy-agent/java-opa-sdk/pull/201))
- `LocationStmt#setLocation` now takes end row/column (`setLocation(file, row, col, endRow, endCol)`)
  and returns `void`; the three-argument form remains as a default method that
  reuses the start position as the end ([#201](https://github.com/open-policy-agent/java-opa-sdk/pull/201))

### Runtime, SDK, Tooling

- Register the `crypto`, `semver`, `regex`, `net`, and `json` `BuiltinProvider`s and fix the parity gaps that surfaced once their builtins were reachable ([#192](https://github.com/open-policy-agent/java-opa-sdk/pull/192), [#193](https://github.com/open-policy-agent/java-opa-sdk/pull/193), [#194](https://github.com/open-policy-agent/java-opa-sdk/pull/194), [#195](https://github.com/open-policy-agent/java-opa-sdk/pull/195)) authored by @sspaink
- Implement the `walk` builtin ([#187](https://github.com/open-policy-agent/java-opa-sdk/pull/187)) authored by @sspaink
- Implement the `graph.reachable` and `graph.reachable_paths` builtins ([#197](https://github.com/open-policy-agent/java-opa-sdk/pull/197)) authored by @dangzitou
- Implement the `uuid.rfc4122` and `uuid.parse` builtins ([#155](https://github.com/open-policy-agent/java-opa-sdk/pull/155)) authored by @Aayush10016, with a follow-up to match `google/uuid` parsing leniency ([#196](https://github.com/open-policy-agent/java-opa-sdk/pull/196)) authored by @sspaink
- Implement the `uri.parse` and `uri.is_valid` builtins ([#156](https://github.com/open-policy-agent/java-opa-sdk/pull/156)) authored by @shanksmp, with a missing import fix ([#188](https://github.com/open-policy-agent/java-opa-sdk/pull/188)) authored by @sspaink and additional upstream cases covered ([#203](https://github.com/open-policy-agent/java-opa-sdk/pull/203)) authored by @charlieegan3
- Implement the `providers.aws.sign_req` builtin ([#151](https://github.com/open-policy-agent/java-opa-sdk/pull/151)) authored by @ume3445
- Implement the `io.jwt.verify_eddsa` builtin ([#153](https://github.com/open-policy-agent/java-opa-sdk/pull/153)) authored by @ume3445
- Encode composite object keys (arrays/sets/objects) as compact JSON to match Go-OPA, instead of leaking Java's collection formatting ([#187](https://github.com/open-policy-agent/java-opa-sdk/pull/187)) authored by @sspaink
- Match Go's time formatting across all JVM locales ([#202](https://github.com/open-policy-agent/java-opa-sdk/pull/202)) authored by @charlieegan3
- Apply the `decision_logs.mask_decision` policy to decision events before they are buffered, uploaded, or printed ([#186](https://github.com/open-policy-agent/java-opa-sdk/pull/186)) authored by @sspaink
- Send a q-weighted `Accept` header preferring the Rego IR format on bundle requests, and accept the IR media type in responses ([#204](https://github.com/open-policy-agent/java-opa-sdk/pull/204)) authored by @sspaink
- Make coverage tracing range-aware, following [open-policy-agent/opa#9007](https://github.com/open-policy-agent/opa/pull/9007) ([#201](https://github.com/open-policy-agent/java-opa-sdk/pull/201)) authored by @charlieegan3
- Add `CoverageRecorder` and `CoverageReportWriter` to save coverage reports to disk, intended for IDE integrations rather than production use ([#210](https://github.com/open-policy-agent/java-opa-sdk/pull/210)) authored by @charlieegan3
- Load and expose the plan's `unplanned_rules` data when present ([#209](https://github.com/open-policy-agent/java-opa-sdk/pull/209)) authored by @charlieegan3
- Serialize bundle polling through a poll chain that awaits the in-flight download future ([#169](https://github.com/open-policy-agent/java-opa-sdk/pull/169)) authored by @polachandu
- Remove dead code from `BundleDownloader` and make `eTag`/`lastModifiedTime` volatile ([#198](https://github.com/open-policy-agent/java-opa-sdk/pull/198)) authored by @polachandu

### Build and CI

- Publish `capabilities.json`, listing the builtins this SDK implements, at the repository root and as a release artifact. It is generated by `./gradlew :cli:generateCapabilities` and CI fails if it drifts from the registered builtins. One snapshot per release is kept in `capabilities/<version>.json`, so downstream tooling can report the release a builtin became available in; the 0.1.0, 0.2.0, and 0.3.0 snapshots were reconstructed from those tags ([#211](https://github.com/open-policy-agent/java-opa-sdk/pull/211)) authored by @sspaink
- Fail the compliance suite on fixtures whose builtin cannot be resolved, instead of skipping them silently, and run it for `opa-builtins` changes ([#190](https://github.com/open-policy-agent/java-opa-sdk/pull/190)) authored by @sspaink
- Bump OPA to v1.20.1 and regenerate the compliance fixtures ([#215](https://github.com/open-policy-agent/java-opa-sdk/pull/215)) authored by @sspaink
- Regenerate compliance fixtures that were missing end row/column data ([#208](https://github.com/open-policy-agent/java-opa-sdk/pull/208)) authored by @charlieegan3

### Docs, Website, Ecosystem

- Correct the builtin support table ([#191](https://github.com/open-policy-agent/java-opa-sdk/pull/191)) authored by @sspaink
- Bump the README install snippets to 0.3.0 ([#183](https://github.com/open-policy-agent/java-opa-sdk/pull/183)) authored by @sspaink

### Miscellaneous

- Dependency updates; notably:
    - Bump com.fasterxml.jackson (bom, databind, dataformat-yaml, datatype-jsr310) from 2.22.1 to 2.22.2 ([#205](https://github.com/open-policy-agent/java-opa-sdk/pull/205))
    - Bump com.google.protobuf:protobuf-java and :protoc from 4.29.3 to 4.36.0, and the protobuf Gradle plugin from 0.9.5 to 0.10.0 ([#184](https://github.com/open-policy-agent/java-opa-sdk/pull/184), [#212](https://github.com/open-policy-agent/java-opa-sdk/pull/212))
    - Bump com.google.guava:guava from 33.6.0-jre to 33.7.1-jre ([#212](https://github.com/open-policy-agent/java-opa-sdk/pull/212))
    - Bump com.networknt:json-schema-validator from 2.0.4 to 2.0.7 ([#212](https://github.com/open-policy-agent/java-opa-sdk/pull/212))
    - Bump org.json:json from 20260719 to 20260814 ([#205](https://github.com/open-policy-agent/java-opa-sdk/pull/205))
    - Bump JUnit (jupiter, jupiter-params, platform-launcher) to 6.1.3 ([#184](https://github.com/open-policy-agent/java-opa-sdk/pull/184), [#199](https://github.com/open-policy-agent/java-opa-sdk/pull/199))
    - Bump gradle-wrapper from 9.6.1 to 9.7.1 ([#199](https://github.com/open-policy-agent/java-opa-sdk/pull/199), [#212](https://github.com/open-policy-agent/java-opa-sdk/pull/212))
    - Bump actions/setup-java from 5.5.0 to 6.0.0, gradle/actions from 6.2.0 to 6.3.0, github/codeql-action from 4.37.1 to 4.37.7, and zizmorcore/zizmor-action from 0.6.1 to 0.6.2 ([#185](https://github.com/open-policy-agent/java-opa-sdk/pull/185), [#189](https://github.com/open-policy-agent/java-opa-sdk/pull/189), [#200](https://github.com/open-policy-agent/java-opa-sdk/pull/200), [#206](https://github.com/open-policy-agent/java-opa-sdk/pull/206), [#213](https://github.com/open-policy-agent/java-opa-sdk/pull/213))
    - Bump google.golang.org/protobuf in the compliance-test generator ([#207](https://github.com/open-policy-agent/java-opa-sdk/pull/207))

### New Contributors

- @charlieegan3 made their first contribution in [#202](https://github.com/open-policy-agent/java-opa-sdk/pull/202)
- @dangzitou made their first contribution in [#197](https://github.com/open-policy-agent/java-opa-sdk/pull/197)

## 0.3.0

This release raises the minimum Java version to 17, adds the `opa-proto` module
for proto-format plan bundles, and expands builtin coverage (`opa.runtime`,
`array.flatten`, `yaml.is_valid`, `internal.member_2`/`internal.member_3`).
The service plugins gain dynamic entrypoint evaluation, a configurable status
resource path, jittered upload intervals, and plugin auto-discovery in status
reports, alongside a hardened bundle downloader, a bump to OPA v1.19.0 for
compliance fixtures, and a much stricter CI pipeline.

### Breaking Changes

- The minimum supported Java version is now **17** (was 11) ([#47](https://github.com/open-policy-agent/java-opa-sdk/pull/47))
- Renamed the statement type enum from `Stmt.STMT_TYPE` to `Stmt.StmtType`; removed the duplicate per-statement `StmtType` string constants (such as `ArrayAppendStmt.StmtType`) and the unused `MakeObjectStmt#getStmtType()` helper — statement type names now come from `Stmt.StmtType#getTypeName()` ([#95](https://github.com/open-policy-agent/java-opa-sdk/pull/95))
- Renamed `Metrics#Clear` to `Metrics#clear` ([#70](https://github.com/open-policy-agent/java-opa-sdk/pull/70))
- Fixed a typo in the decision log config accessors: `getDropDedcision`/`setDropDedcision` are now `getDropDecision`/`setDropDecision` ([#94](https://github.com/open-policy-agent/java-opa-sdk/pull/94))

### Runtime, SDK, Tooling

- Support proto-format plan bundles via the new `opa-proto` module (`opa build --format=proto`) ([#110](https://github.com/open-policy-agent/java-opa-sdk/pull/110)) authored by @sspaink
- Support dynamic entrypoint evaluation via `DecisionOptions` ([#174](https://github.com/open-policy-agent/java-opa-sdk/pull/174)) authored by @babayanv
- Implement the `opa.runtime` builtin ([#177](https://github.com/open-policy-agent/java-opa-sdk/pull/177)) authored by @arimu1
- Implement the `internal.member_2` and `internal.member_3` builtins ([#176](https://github.com/open-policy-agent/java-opa-sdk/pull/176)) authored by @arimu1
- Add the `yaml.is_valid` builtin ([#150](https://github.com/open-policy-agent/java-opa-sdk/pull/150)) authored by @Aayush10016
- Implement the `array.flatten` builtin ([#148](https://github.com/open-policy-agent/java-opa-sdk/pull/148)) authored by @ume3445
- Add a configurable resource path for status uploads ([#170](https://github.com/open-policy-agent/java-opa-sdk/pull/170)) authored by @arimu1
- Jitter the `StatusPlugin` report interval between min/max delay ([#159](https://github.com/open-policy-agent/java-opa-sdk/pull/159)) authored by @arimu1
- Jitter the `DecisionLogPlugin` upload interval between min/max delay ([#158](https://github.com/open-policy-agent/java-opa-sdk/pull/158)) authored by @arimu1
- Auto-discover plugins in the status report ([#111](https://github.com/open-policy-agent/java-opa-sdk/pull/111)) authored by @Develop-KIM
- Harden the bundle downloader against security vulnerabilities ([#71](https://github.com/open-policy-agent/java-opa-sdk/pull/71)) authored by @polachandu
- Fix missing/incorrect `@OpaBuiltin` annotations for `union` and `object.union` ([#157](https://github.com/open-policy-agent/java-opa-sdk/pull/157)) authored by @ML-dev-crypto
- Bump OPA to v1.19.0 and regenerate the compliance fixtures ([#181](https://github.com/open-policy-agent/java-opa-sdk/pull/181)) authored by @sspaink
- Bump OPA to v1.18.2 and keep the compliance fixtures in sync ([#121](https://github.com/open-policy-agent/java-opa-sdk/pull/121)) authored by @sspaink

### Build and CI

- Test each module on Java 17 and 21 ([#105](https://github.com/open-policy-agent/java-opa-sdk/pull/105)) authored by @sspaink
- Compile all modules on every PR ([#106](https://github.com/open-policy-agent/java-opa-sdk/pull/106)) authored by @sspaink
- Test and type-check Rego policy on PRs ([#107](https://github.com/open-policy-agent/java-opa-sdk/pull/107)) authored by @sspaink
- Add CodeQL static security analysis ([#104](https://github.com/open-policy-agent/java-opa-sdk/pull/104)) authored by @sspaink
- Add dependency review to PRs and dependency graph submission ([#103](https://github.com/open-policy-agent/java-opa-sdk/pull/103)) authored by @sspaink
- Add zizmor GitHub Actions security linting ([#102](https://github.com/open-policy-agent/java-opa-sdk/pull/102)) authored by @sspaink
- Bump Gradle from 8.14.4 to 9.6.0 ([#61](https://github.com/open-policy-agent/java-opa-sdk/pull/61)) authored by @sspaink
- Add `CODEOWNERS` to auto-request maintainer reviews ([#108](https://github.com/open-policy-agent/java-opa-sdk/pull/108)) authored by @sspaink
- Group Dependabot updates into one PR per ecosystem ([#168](https://github.com/open-policy-agent/java-opa-sdk/pull/168)) authored by @sspaink
- Expand wildcard imports to satisfy `AvoidStarImport` (79 violations) ([#171](https://github.com/open-policy-agent/java-opa-sdk/pull/171)) authored by @arimu1
- Mop up long-tail Checkstyle violations ([#100](https://github.com/open-policy-agent/java-opa-sdk/pull/100)) authored by @wipheg
- Add braces to single-line if/else statements (`NeedBraces`) ([#109](https://github.com/open-policy-agent/java-opa-sdk/pull/109)) authored by @Wassef-Chebbi

### Docs, Website, Ecosystem

- Add `AGENTS.md` and `CONTRIBUTING.md` ([#175](https://github.com/open-policy-agent/java-opa-sdk/pull/175)) authored by @sspaink
- Backfill the changelog with 0.1.0 and 0.2.0 release history ([#147](https://github.com/open-policy-agent/java-opa-sdk/pull/147)) authored by @sspaink

### Miscellaneous

- Dependency updates; notably:
    - Bump com.fasterxml.jackson:jackson-bom from 2.17.0 to 2.22.1 ([#97](https://github.com/open-policy-agent/java-opa-sdk/pull/97), [#164](https://github.com/open-policy-agent/java-opa-sdk/pull/164))
    - Bump com.fasterxml.jackson.core:jackson-databind from 2.21.3 to 2.22.1 ([#116](https://github.com/open-policy-agent/java-opa-sdk/pull/116))
    - Bump com.fasterxml.jackson.datatype:jackson-datatype-jsr310 from 2.17.0 to 2.22.1 ([#154](https://github.com/open-policy-agent/java-opa-sdk/pull/154), [#161](https://github.com/open-policy-agent/java-opa-sdk/pull/161))
    - Bump com.fasterxml.jackson.dataformat:jackson-dataformat-yaml from 2.17.0 to 2.22.1 ([#119](https://github.com/open-policy-agent/java-opa-sdk/pull/119))
    - Bump com.google.code.gson:gson from 2.11.0 to 2.14.0 ([#122](https://github.com/open-policy-agent/java-opa-sdk/pull/122))
    - Bump com.google.guava:guava from 33.4.5-jre to 33.6.0-jre ([#123](https://github.com/open-policy-agent/java-opa-sdk/pull/123))
    - Bump org.bouncycastle:bcpkix-jdk18on from 1.82 to 1.85 ([#125](https://github.com/open-policy-agent/java-opa-sdk/pull/125), [#162](https://github.com/open-policy-agent/java-opa-sdk/pull/162))
    - Bump org.semver4j:semver4j from 5.4.1 to 6.0.0 ([#40](https://github.com/open-policy-agent/java-opa-sdk/pull/40))
    - Bump org.apache.logging.log4j:log4j-core from 2.26.0 to 2.26.1 ([#117](https://github.com/open-policy-agent/java-opa-sdk/pull/117))
    - Bump org.junit.jupiter:junit-jupiter from 5.10.1 to 6.1.2 ([#23](https://github.com/open-policy-agent/java-opa-sdk/pull/23), [#98](https://github.com/open-policy-agent/java-opa-sdk/pull/98), [#160](https://github.com/open-policy-agent/java-opa-sdk/pull/160))
    - Bump org.junit.jupiter:junit-jupiter-params from 5.8.2 to 6.1.0 ([#50](https://github.com/open-policy-agent/java-opa-sdk/pull/50))
    - Bump org.junit.platform:junit-platform-launcher from 1.10.1 to 6.1.2 ([#124](https://github.com/open-policy-agent/java-opa-sdk/pull/124), [#163](https://github.com/open-policy-agent/java-opa-sdk/pull/163))
    - Bump com.vanniktech.maven.publish from 0.30.0 to 0.37.0 ([#96](https://github.com/open-policy-agent/java-opa-sdk/pull/96))
    - Bump org.gradle.toolchains.foojay-resolver-convention from 0.10.0 to 1.0.0 ([#99](https://github.com/open-policy-agent/java-opa-sdk/pull/99))
    - Bump gradle-wrapper from 9.6.0 to 9.6.1 ([#118](https://github.com/open-policy-agent/java-opa-sdk/pull/118))
    - Bump actions/checkout from 6 to 7 ([#49](https://github.com/open-policy-agent/java-opa-sdk/pull/49))
    - Bump actions/setup-java from 5.4.0 to 5.5.0 ([#115](https://github.com/open-policy-agent/java-opa-sdk/pull/115), [#167](https://github.com/open-policy-agent/java-opa-sdk/pull/167))
    - Bump actions/setup-go from 6.0.0 to 6.5.0 ([#126](https://github.com/open-policy-agent/java-opa-sdk/pull/126))
    - Grouped GitHub Actions and Gradle dependency updates ([#173](https://github.com/open-policy-agent/java-opa-sdk/pull/173), [#179](https://github.com/open-policy-agent/java-opa-sdk/pull/179), [#180](https://github.com/open-policy-agent/java-opa-sdk/pull/180))

### New Contributors

- @shanksmp made their first contribution in [#70](https://github.com/open-policy-agent/java-opa-sdk/pull/70)
- @DevAgumon made their first contribution in [#94](https://github.com/open-policy-agent/java-opa-sdk/pull/94)
- @Wassef-Chebbi made their first contribution in [#109](https://github.com/open-policy-agent/java-opa-sdk/pull/109)
- @wipheg made their first contribution in [#100](https://github.com/open-policy-agent/java-opa-sdk/pull/100)
- @polachandu made their first contribution in [#71](https://github.com/open-policy-agent/java-opa-sdk/pull/71)
- @Develop-KIM made their first contribution in [#111](https://github.com/open-policy-agent/java-opa-sdk/pull/111)
- @ume3445 made their first contribution in [#148](https://github.com/open-policy-agent/java-opa-sdk/pull/148)
- @ML-dev-crypto made their first contribution in [#157](https://github.com/open-policy-agent/java-opa-sdk/pull/157)
- @arimu1 made their first contribution in [#171](https://github.com/open-policy-agent/java-opa-sdk/pull/171)
- @babayanv made their first contribution in [#174](https://github.com/open-policy-agent/java-opa-sdk/pull/174)
- @Aayush10016 made their first contribution in [#150](https://github.com/open-policy-agent/java-opa-sdk/pull/150)

## 0.2.0

This release adds a CLI for testing policies, evaluation profiling with a
pretty printer, and mutual TLS (mTLS) support for the service clients,
alongside dependency updates.

### Runtime, SDK, Tooling

- CLI for testing ([#44](https://github.com/open-policy-agent/java-opa-sdk/pull/44)) authored by @kroekle
- Profiling/pretty printer ([#43](https://github.com/open-policy-agent/java-opa-sdk/pull/43)) authored by @johanfylling
- Add mTLS support ([#18](https://github.com/open-policy-agent/java-opa-sdk/pull/18)) authored by @sspaink

### Docs, Website, Ecosystem

- Add a link to the release artifacts in the README ([#32](https://github.com/open-policy-agent/java-opa-sdk/pull/32)) authored by @sspaink

### Miscellaneous

- prepare v0.2.0 release ([#48](https://github.com/open-policy-agent/java-opa-sdk/pull/48)) authored by @sspaink
- Dependency updates; notably:
    - Bump com.nimbusds:nimbus-jose-jwt from 10.5 to 10.9 ([#36](https://github.com/open-policy-agent/java-opa-sdk/pull/36))
    - Bump com.nimbusds:nimbus-jose-jwt from 10.9 to 10.9.1 ([#41](https://github.com/open-policy-agent/java-opa-sdk/pull/41))
    - Bump com.fasterxml.jackson.core:jackson-databind from 2.17.0 to 2.21.3 ([#38](https://github.com/open-policy-agent/java-opa-sdk/pull/38))
    - Bump org.assertj:assertj-core from 3.27.6 to 3.27.7 ([#37](https://github.com/open-policy-agent/java-opa-sdk/pull/37))
    - Bump org.json:json from 20250517 to 20260522 ([#42](https://github.com/open-policy-agent/java-opa-sdk/pull/42))
    - Bump com.github.seancfoley:ipaddress from 5.5.1 to 5.6.2 ([#46](https://github.com/open-policy-agent/java-opa-sdk/pull/46))
    - Bump gradle/actions from 4 to 6 ([#33](https://github.com/open-policy-agent/java-opa-sdk/pull/33))
    - Bump actions/setup-java from 4 to 5 ([#35](https://github.com/open-policy-agent/java-opa-sdk/pull/35))
    - Bump actions/checkout from 4 to 6 ([#34](https://github.com/open-policy-agent/java-opa-sdk/pull/34))

## 0.1.0

Initial release of the Java OPA SDK: a pure-Java evaluator for OPA's
intermediate representation (IR) with pluggable builtins, JSON
(de)serialization decoupled from the core, coverage reporting, and a Maven
Central publishing pipeline.

### Runtime, SDK, Tooling

- Coverage reporting ([#19](https://github.com/open-policy-agent/java-opa-sdk/pull/19)) authored by @johanfylling
- Refactor that decouples opa-evaluator from Jackson ([#21](https://github.com/open-policy-agent/java-opa-sdk/pull/21)) authored by @sspaink
- Remove Jackson annotations from IR statements ([#20](https://github.com/open-policy-agent/java-opa-sdk/pull/20)) authored by @sspaink
- Move builtins to the opa-builtins folder ([#12](https://github.com/open-policy-agent/java-opa-sdk/pull/12)) authored by @sspaink

### Build and CI

- Add release workflow ([#16](https://github.com/open-policy-agent/java-opa-sdk/pull/16)) authored by @sspaink
- Fix Maven Central publish: pin Jackson deps via jackson-bom ([#22](https://github.com/open-policy-agent/java-opa-sdk/pull/22)) authored by @sspaink
- Run `mvn validate` ([#31](https://github.com/open-policy-agent/java-opa-sdk/pull/31)) authored by @sspaink
- Add Checkstyle and PMD linter checks to the PR workflow ([#14](https://github.com/open-policy-agent/java-opa-sdk/pull/14)) authored by @sspaink
- Run unit tests in PR checks ([#13](https://github.com/open-policy-agent/java-opa-sdk/pull/13)) authored by @sspaink
- Add dependabot config ([#10](https://github.com/open-policy-agent/java-opa-sdk/pull/10)) authored by @sspaink
- Add a .gitignore file ([#1](https://github.com/open-policy-agent/java-opa-sdk/pull/1)) authored by @sspaink

### Miscellaneous

- Dependency updates; notably:
    - Bump org.slf4j:slf4j-api from 2.0.16 to 2.0.18 ([#30](https://github.com/open-policy-agent/java-opa-sdk/pull/30))
    - Bump org.mockito:mockito-core from 5.16.1 to 5.23.0 ([#24](https://github.com/open-policy-agent/java-opa-sdk/pull/24))
    - Bump org.apache.logging.log4j:log4j-slf4j2-impl from 2.24.3 to 2.26.0 ([#29](https://github.com/open-policy-agent/java-opa-sdk/pull/29))
    - Bump actions/setup-java from 4 to 5 ([#25](https://github.com/open-policy-agent/java-opa-sdk/pull/25))
    - Bump actions/checkout from 4 to 6 ([#26](https://github.com/open-policy-agent/java-opa-sdk/pull/26))
    - Bump gradle/actions from 4 to 6 ([#27](https://github.com/open-policy-agent/java-opa-sdk/pull/27))

### New Contributors

- @sspaink made their first contribution in [#1](https://github.com/open-policy-agent/java-opa-sdk/pull/1)
- @johanfylling made their first contribution in [#19](https://github.com/open-policy-agent/java-opa-sdk/pull/19)
- @dependabot made their first contribution in [#25](https://github.com/open-policy-agent/java-opa-sdk/pull/25)
