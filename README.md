# Java OPA SDK

[![Maven Central](https://img.shields.io/maven-central/v/io.github.open-policy-agent/opa-services.svg?label=Maven%20Central)](https://central.sonatype.com/namespace/io.github.open-policy-agent)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

A Java SDK for evaluating [Open Policy Agent](https://www.openpolicyagent.org/) (OPA) policies using the Intermediate Representation (IR) format.

## Features

- **Direct Policy Evaluation**: Lightweight API for evaluating OPA policies without the overhead of a full OPA server
- **IR Format Support**: Uses OPA's compiled Intermediate Representation for fast evaluation
- **Comprehensive Builtin Support**: 139+ standard OPA builtins implemented
- **High Performance**: `PreparedQuery` optimization for hot-path evaluations
- **Metrics & Tracing**: Built-in support for performance monitoring and debugging
- **Flexible APIs**: Choose between the lightweight Engine API or the full Opa runtime with plugin support
- **Signed Bundles**: Verifies OPA's signed bundle format (JWS over per-file digests) before activation

## Project Structure

| Module | Description | Javadoc |
|--------|-------------|---------|
| **[opa-evaluator](opa-evaluator/)** | Core OPA plan evaluator and Engine API for direct policy evaluation | [javadoc.io](https://javadoc.io/doc/io.github.open-policy-agent/opa-evaluator) |
| **[opa-builtins](opa-builtins/)** | Aggregator that brings in all extended builtin sub-modules | [javadoc.io](https://javadoc.io/doc/io.github.open-policy-agent/opa-builtins) |
| **[opa-jackson](opa-jackson/)** | Jackson-based IR deserialization (auto-discovered via ServiceLoader) | [javadoc.io](https://javadoc.io/doc/io.github.open-policy-agent/opa-jackson) |
| **[opa-gson](opa-gson/)** | Gson-based IR deserialization (alternative to opa-jackson) | [javadoc.io](https://javadoc.io/doc/io.github.open-policy-agent/opa-gson) |
| **[opa-services](opa-services/)** | Full OPA runtime with plugin support (bundles, decision logs, status, discovery) | [javadoc.io](https://javadoc.io/doc/io.github.open-policy-agent/opa-services) |
| **[opa-slf4j](opa-slf4j/)** | SLF4J adapter for the SDK's `Logger` interface | [javadoc.io](https://javadoc.io/doc/io.github.open-policy-agent/opa-slf4j) |

## Building IR Bundles

OPA policies must be compiled to the Intermediate Representation (IR) format before use with this SDK:

```bash
# Install OPA CLI
# macOS
brew install opa

# Compile a single policy file
opa build -t plan -e 'example/allow' example.rego

# Compile a directory of policies
opa build -t plan -e 'example/allow' -b ./policies
```

Key parameters:
- `-t plan`: Target format (use `plan` for IR generation)
- `-e`: Entrypoint (repeatable) for the policy (the query you want to evaluate)
- `-b`: Bundle directory containing `.rego` files and optional `data.json`

The resulting `bundle.tar.gz` file contains the compiled IR plan and any static data.

A pre-built example bundle is included at [`examples/bundle.tar.gz`](examples/), compiled from the policy and data in that directory. The example policy grants access if the user is `"admin"`, or if the action is `"read"` and the user is in the authorized readers list (defined in `data.json`).

## Installation

Artifacts are published to [Maven Central under `io.github.open-policy-agent`](https://central.sonatype.com/namespace/io.github.open-policy-agent).

Most applications should depend on the `opa-services` module, which transitively includes `opa-evaluator` and `opa-jackson`. Add `opa-builtins` if your policies use extended builtins (crypto, JWT, networking, etc.):

**Gradle**

```kotlin
implementation("io.github.open-policy-agent:opa-services:0.7.0")
runtimeOnly("io.github.open-policy-agent:opa-builtins:0.7.0")
```

**Maven**

```xml
<dependency>
    <groupId>io.github.open-policy-agent</groupId>
    <artifactId>opa-services</artifactId>
    <version>0.7.0</version>
</dependency>
<dependency>
    <groupId>io.github.open-policy-agent</groupId>
    <artifactId>opa-builtins</artifactId>
    <version>0.7.0</version>
    <scope>runtime</scope>
</dependency>
```

For lightweight evaluation without the plugin runtime, depend on `opa-evaluator` directly (you'll also need `opa-jackson` at runtime and `opa-builtins` if your policies use extended builtins):

**Gradle**

```kotlin
implementation("io.github.open-policy-agent:opa-evaluator:0.7.0")
runtimeOnly("io.github.open-policy-agent:opa-jackson:0.7.0")
runtimeOnly("io.github.open-policy-agent:opa-builtins:0.7.0")
```

**Maven**

```xml
<dependency>
    <groupId>io.github.open-policy-agent</groupId>
    <artifactId>opa-evaluator</artifactId>
    <version>0.7.0</version>
</dependency>
<dependency>
    <groupId>io.github.open-policy-agent</groupId>
    <artifactId>opa-jackson</artifactId>
    <version>0.7.0</version>
    <scope>runtime</scope>
</dependency>
<dependency>
    <groupId>io.github.open-policy-agent</groupId>
    <artifactId>opa-builtins</artifactId>
    <version>0.7.0</version>
    <scope>runtime</scope>
</dependency>
```

### Optional modules

- **`opa-gson`** — drop-in alternative to `opa-jackson` for projects already using Gson. Swap `opa-jackson` for `opa-gson` in the snippets above.
- **`opa-slf4j`** — routes the SDK's `Logger` interface through SLF4J. Add as a runtime dependency alongside your SLF4J binding of choice.

## Quick Start

### Engine API (Lightweight)

The Engine API provides direct policy evaluation without plugin infrastructure. Best for libraries, embedded evaluation, and cases where you manage bundles yourself.  
(when using FileSystemBundleLoader, the IR plan.json is expected to be in the given path)

```java
import io.github.open_policy_agent.opa.rego.Engine;
import io.github.open_policy_agent.opa.bundle.FileSystemBundleLoader;
import java.util.List;
import java.util.Map;

// Build the engine with the example policy bundle
Engine engine = new Engine.Builder()
    .withBundleLoader(new FileSystemBundleLoader("authz", Path.of("examples/policy")))
    .withEntrypoint("example/allow")
    .build();

// Prepare for evaluation (pre-computes lookups for better performance)
Engine.PreparedQuery query = engine.prepareForEvaluation().build();

// Evaluate with input - alice is an authorized reader
Map<String, Object> input = Map.of("user", "alice", "action", "read");
List<Object> results = query.eval(input);

@SuppressWarnings("unchecked")
boolean allowed = (Boolean) ((Map<String, Object>) results.get(0)).get("result"); // true
```

### Opa API (Full Runtime)
The Opa API provides a complete OPA runtime with plugin support. Best for production applications that need automatic bundle management, decision logging, and status reporting.
(bundle.tar.gz is expected to have the IR plan included)


#### Opa API with Programmatic Config

```java
import io.github.open_policy_agent.opa.Opa;
import io.github.open_policy_agent.opa.config.Config;

Config config = new Config()
    .addService(new Config.ServiceConfig()
        .setName("local")
        .setUrl("file://"))
    .addBundle("example", new Config.BundleConfig()
        .setService("local")
        .setResource("/path/to/bundle.tar.gz"))
    .setDecisionLogs(new Config.DecisionLogsConfig()
        .setConsole(true));

Opa opa = new Opa.Builder()
    .withConfig(config)
    .withDefaultEntrypoint("example/allow")
    .build();

// alice is an authorized reader
Opa.DecisionResult decision = opa.makeDecision("{\"user\": \"alice\", \"action\": \"read\"}");
boolean allowed = decision.getResult().asBoolean(); // true
```

#### Opa API with YAML Config


```java
import io.github.open_policy_agent.opa.Opa;

// Initialize with a YAML configuration file
Opa opa = new Opa.Builder()
    .withConfigFile("opa-config.yaml")
    .withDefaultEntrypoint("example/allow")
    .build();

// Evaluate a policy decision
Opa.DecisionResult decision = opa.makeDecision("{\"user\": \"bob\"}");
boolean allowed = decision.getResult().asBoolean();
```

Example `opa-config.yaml`:

```yaml
services:
  local:
    url: "file://"

bundles:
  authz:
    service: local
    resource: /path/to/bundle.tar.gz

decision_logs:
  console: true
```

## Configuration

The Opa API supports configuration through YAML or JSON files. This implementation closely follows the [OPA configuration specification](https://www.openpolicyagent.org/docs/latest/configuration/).

### Complete Configuration Example

```yaml
# Services define remote endpoints for bundles, decision logs, and status
services:
  acmecorp:
    url: https://example.com/control-plane-api/v1
    credentials:
      bearer:
        token: "my-secret-token"
    response_header_timeout_seconds: 10
    allow_insecure_tls: false

# Bundles configure policy and data distribution
bundles:
  authz:
    service: acmecorp
    resource: /bundles/http/example/authz.tar.gz
    polling:
      min_delay_seconds: 60
      max_delay_seconds: 120
    # Require the bundle to carry a valid .signatures.json (optional)
    signing:
      keyid: global_key
      scope: write

# Verification keys for signed bundles
keys:
  global_key:
    algorithm: RS256
    key: |
      -----BEGIN PUBLIC KEY-----
      MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA...
      -----END PUBLIC KEY-----

# Decision logs configure audit logging
decision_logs:
  service: acmecorp
  console: false
  reporting:
    min_delay_seconds: 300
    max_delay_seconds: 600

# Status configures status reporting
status:
  service: acmecorp
  console: false

# Discovery enables dynamic configuration updates
discovery:
  name: discovery
  service: acmecorp
  resource: /bundles/discovery.tar.gz

# Labels attach metadata to the OPA instance
labels:
  app: myapp
  environment: production

# Default decision path
default_decision: system/main

# Non-deterministic builtin cache
nd_builtin_cache: true
```

### Configuration Reference

#### Services

| Field | Type | Default | Description |
|-------|------|---------|-------------|
| `url` | string | - | Base URL of the service |
| `credentials.bearer.token` | string | - | Bearer token for authentication |
| `credentials.bearer.token_path` | path | - | File holding the bearer token, read on every request so a rotated token takes effect without a restart. Cannot be set together with `token` |
| `credentials.bearer.scheme` | string | `Bearer` | Authentication scheme sent in the `Authorization` header |
| `credentials.client_tls.cert` | path | - | PEM file path with the client certificate (mTLS) |
| `credentials.client_tls.private_key` | path | - | PKCS#8 PEM file path with the client private key |
| `credentials.client_tls.private_key_passphrase` | string | - | (Reserved — encrypted PEM keys not supported. Use a JKS / PKCS#12 keystore instead.) |
| `credentials.client_tls.cert_reread_interval_seconds` | int | - | Interval to reload the client cert/key from disk for rotation |
| `credentials.client_tls.keystore.path` | path | - | JKS / PKCS#12 keystore path holding the client cert + key |
| `credentials.client_tls.keystore.password` | string | - | Keystore password |
| `credentials.client_tls.keystore.key_password` | string | (defaults to `password`) | Password for the private key entry |
| `credentials.client_tls.keystore.type` | string | inferred from extension, else `PKCS12` | Keystore type (`JKS`, `PKCS12`) |
| `tls.ca_cert` | path | - | PEM file path with trust roots used to verify the server cert |
| `tls.system_ca_required` | boolean | false | Also trust the JVM default trust store in addition to `ca_cert` / `truststore` |
| `tls.truststore.path` | path | - | JKS / PKCS#12 truststore path used to verify the server cert |
| `tls.truststore.password` | string | - | Truststore password |
| `tls.truststore.type` | string | inferred from extension, else `PKCS12` | Truststore type (`JKS`, `PKCS12`) |
| `response_header_timeout_seconds` | int | 10 | HTTP response header timeout |
| `allow_insecure_tls` | boolean | false | Allow insecure TLS (dev only) |

Any string value may reference an environment variable with `${VAR}`; the SDK substitutes it during config load (matches Go-OPA). Use `\${VAR}` to keep a literal `${VAR}` in the file.

See [opa-services/README.md](opa-services/README.md#tls-and-mtls) for a full mTLS walkthrough, including JKS / PKCS#12 keystores and the programmatic `setSslContext` escape hatch for HSM-backed or rotated keys.

#### Bundles

| Field | Type | Default | Description |
|-------|------|---------|-------------|
| `service` | string | - | Name of the service to use |
| `resource` | string | - | Resource path for the bundle |
| `trigger` | string | `periodic` | `periodic` polls on a schedule; `manual` downloads only when `BundlePlugin.getBundle(name).refresh()` is called (`polling` is rejected) |
| `polling.min_delay_seconds` | int | 60 | Minimum delay between polls |
| `polling.max_delay_seconds` | int | 120 | Maximum delay between polls |
| `signing.keyid` | string | - | Name of the key in `keys` to verify the bundle signature with |
| `signing.scope` | string | - | Required `scope` claim; takes precedence over `keys[_].scope` |
| `signing.exclude_files` | list | - | Bundle paths to skip during verification (glob, `*` does not cross `/`) |

Adding a `signing` block makes a signature **mandatory** for that bundle: an unsigned bundle, a bad
signature, or any file whose digest does not match is rejected and not activated. Top-level `keys`
without a `signing` block verify a signature when the bundle carries one, but accept an unsigned
bundle, as in OPA. Note also that a bundle carrying a `.signatures.json` is rejected when nothing is
configured, rather than loaded unchecked — see [Bundle signing](#bundle-signing) below.

#### Keys

Verification keys for signed bundles, keyed by name.

| Field | Type | Default | Description |
|-------|------|---------|-------------|
| `key` | string | - | PEM public key or certificate; for `HS*`, the shared secret |
| `private_key` | string | - | Accepted for Go-OPA config compatibility; unused (signing is not supported) |
| `algorithm` | string | `RS256` | `RS256/384/512`, `PS256/384/512`, `ES256/384/512`, `HS256/384/512` |
| `scope` | string | - | Required `scope` claim, unless the bundle sets `signing.scope` |

A public key is not a secret, so it can sit in the config file as a block scalar (`key: |`). `${VAR}`
substitution happens on the config text before the YAML is parsed, as in Go-OPA, so it suits single-line
values such as an HMAC secret: a multi-line PEM taken from an environment variable breaks the YAML.

#### Decision Logs

| Field | Type | Default | Description |
|-------|------|---------|-------------|
| `service` | string | - | Service for log uploads |
| `console` | boolean | false | Enable console logging |
| `resource` | string | `/logs` | Resource path for uploads |
| `mask_decision` | string | `system/log/mask` | Policy path for masking (must be a plan entrypoint; see [masking](opa-services/README.md#decision-log-masking)) |
| `drop_decision` | string | `system/log/drop` | Policy path for dropping events (must be a plan entrypoint; see [dropping](opa-services/README.md#decision-log-dropping)) |

#### Status

| Field | Type | Default | Description |
|-------|------|---------|-------------|
| `service` | string | - | Service for status reports |
| `console` | boolean | false | Enable console output |
| `resource` | string | `/status` | Resource path for status uploads |
| `min_delay_seconds` | int | 30 | Minimum delay between reports |
| `max_delay_seconds` | int | 2x min | Maximum delay between reports |
| `max_retry_attempts` | int | 3 | Retries after a failed upload (0 disables) |
| `trigger` | string | `periodic` | `periodic` reports on every plugin status update and on a schedule; `manual` reports only when `StatusPlugin.trigger()` is called (`min_delay_seconds` and `max_delay_seconds` are rejected) |

A failed status upload is retried with an exponential backoff. Server errors (5xx), `408`, and
`429` are treated as transient; any other `4xx` is not retried, since resending the same report
would fail identically. The whole retry sequence is capped at `min_delay_seconds` (30 seconds with
`trigger: manual`), so retries never run into the next scheduled report. Status reports are
periodic snapshots, so a report that still fails after the last attempt is logged and dropped
rather than buffered — the next tick sends a fresh one.

As in OPA, the `periodic` trigger also reports every plugin status update straight away, such as
the bundle plugin becoming ready or failing, and the startup report is the status plugin's own
update. These reports do not move the schedule. Reports are sent one at a time, and updates made
while one waits to be sent share it. With `trigger: manual`, nothing is reported until
`StatusPlugin.trigger()` is called; its future completes once the report is sent, or exceptionally
with why it was not.

#### Discovery

| Field | Type | Default | Description |
|-------|------|---------|-------------|
| `name` | string | `discovery` | Plugin name |
| `service` | string | - | Service to use |
| `resource` | string | - | Resource path for discovery bundle |
| `polling.min_delay_seconds` | int | 60 | Minimum delay between polls |
| `polling.max_delay_seconds` | int | 120 | Maximum delay between polls |
| `signing.keyid` | string | - | Key in `keys` used to verify the discovery bundle signature |
| `signing.scope` | string | - | Required `scope` claim for the discovery bundle |
| `signing.exclude_files` | list | - | Discovery bundle paths to skip during verification |

### Configuration Loading

```java
// From YAML/JSON file
new Opa.Builder().withConfigFile("opa-config.yaml")

// From a Reader
new Opa.Builder().withConfig(new StringReader(yamlConfig))

// From a Config object
new Opa.Builder().withConfig(config)
```

## Bundle Signing

The SDK verifies OPA's [signed bundle format](https://www.openpolicyagent.org/docs/management-bundles#signing).
Sign a bundle with the OPA CLI:

```bash
opa build -b -t plan -e main/allow \
  --signing-key private_key.pem --signing-alg RS256 \
  -o bundle.tar.gz src/
```

Then configure the matching public key and point the bundle at it:

```yaml
bundles:
  authz:
    service: acmecorp
    resource: /bundles/authz.tar.gz
    signing:
      keyid: global_key

keys:
  global_key:
    algorithm: RS256
    key: |
      -----BEGIN PUBLIC KEY-----
      MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA...
      -----END PUBLIC KEY-----
```

Verification follows [OPA's matrix](https://www.openpolicyagent.org/docs/management-bundles#signature-verification):

| `.signatures.json` present | configuration | result |
|---|---|---|
| no  | neither `signing` nor `keys` | loads (nothing to check) |
| no  | `signing` block | **fail** — the bundle was required to be signed |
| no  | top-level `keys` only | loads, with a startup warning |
| yes | neither `signing` nor `keys` | **fail** — a bundle that ships signatures is never loaded unchecked |
| yes | `signing` block or `keys` | depends on the checks below |

Only a `bundles[_].signing` block (or `discovery.signing`) makes a signature mandatory, with or without
a `keyid`. As in OPA since v1.21.3
([GHSA-g2pf-6v5v-qcc8](https://github.com/open-policy-agent/opa/security/advisories/GHSA-g2pf-6v5v-qcc8)),
top-level `keys` on their own verify a signed bundle, picking the key from the JWS `kid` header (or the
deprecated `keyid` payload claim), but accept an unsigned one, and log a warning at startup. Since an
attacker who can tamper with bundle bytes can also delete `.signatures.json`, add a `signing` block to
every bundle that must be signed.

What verification enforces, per activation:

- The bundle contains a `.signatures.json` holding exactly one JWS, and that JWS verifies against
  the configured key. As in OPA v1.22.0+, the file is found by its name under any directory, and a
  bundle with more than one is rejected.
- Every file in the tarball matches the digest the signature attests to — including files the
  loader itself ignores, so nothing can be swapped in unnoticed.
- No file listed in the signature is missing, and no unlisted file is present.
- The signature's `scope` claim matches `signing.scope`, or the key's `scope` when that is unset.

Anything else fails the activation: the bundle is not written to the store, and the previously
activated bundle stays in effect.

Notes:

- **The key's `algorithm` decides how the signature is checked** — the JWS `alg` header is never
  trusted, so a bundle cannot downgrade its own verification.
- **`keyid` is optional.** Without it, the key is chosen by the JWS `kid` header (and then the
  deprecated `keyid` payload claim). With it, the configured value wins.
- **`exclude_files` skips verification entirely** for matching paths — their contents are not
  checked at all, so excluding a `.rego` or `data.json` file means trusting it unverified. Patterns
  follow Go's `filepath.Match`: `*` and `?` do not cross `/`, and there is no `**`.
- **Signing is not supported**, only verification. A `keys[_].private_key` is parsed for config
  compatibility with Go-OPA but unused.
- Verification buffers the whole decompressed bundle in memory, since every file must be checked
  before any of it is loaded. `bundles[_].max_size_bytes` bounds this.

### Signed discovery bundles

Discovery deserves verifying more than any single bundle does: a discovery bundle's payload *is* the
OPA configuration, so whoever serves it could otherwise rewrite `bundles[_].signing` or `keys` and
defeat bundle signing entirely.

```yaml
discovery:
  service: acmecorp
  resource: /bundles/discovery.tar.gz
  signing:
    keyid: global_key

keys:
  global_key:
    key: |
      -----BEGIN PUBLIC KEY-----
      MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA...
      -----END PUBLIC KEY-----
```

The same matrix and the same three checks apply. Two things are specific to discovery:

- **Boot keys are the trust anchor.** The discovery bundle is verified with the keys from the config
  OPA started with, never with keys from a previously discovered config — otherwise the thing being
  verified could move its own anchor.
- **A discovered config may not change a boot key.** Redefining a `keys` entry that the boot config
  already set is rejected (`updates to keys specified in the boot configuration are not allowed`,
  matching Go-OPA), since that is exactly how a compromised discovery service would install its own
  bundle-signing key. Adding new keys, or repeating a boot key verbatim, is fine. This holds whenever
  the boot config has `keys`, whether or not `discovery.signing` is set.

Programmatic use, without the plugin runtime:

```java
Map<String, KeyConfig> keys =
    Map.of("global_key", new KeyConfig().setAlgorithm("RS256").setKey(pemPublicKey));

Bundle bundle =
    new TarballBundleLoader("authz", tarballBytes)
        .withSignatureVerification(new SigningConfig().setKeyid("global_key"), keys)
        .load(store);   // throws BundleVerificationException if the bundle is not trustworthy
```

## API Comparison

| Feature | Engine API | Opa API |
|---------|-----------|---------|
| Use Case | Direct policy evaluation | Full OPA runtime |
| Complexity | Minimal | Full-featured |
| Plugin Support | No | Yes |
| Configuration | Code-based | YAML/JSON or code |
| Custom Builtins | Yes | Yes |
| Metrics | Yes | Yes |
| Bundle Management | Manual | Automatic |
| Decision Logging | No | Automatic |

### Engine API Builder Options

| Method | Description |
|--------|-------------|
| `withBundleLoader(BundleLoader)` | Load a compiled policy bundle (can be called multiple times) |
| `withStore(Store)` | Custom data store (default: in-memory) |
| `withEntrypoint(String)` | Default entrypoint to evaluate (e.g., `"example/allow"`) |
| `withCapabilities(Capabilities)` | Restrict available builtins |
| `withBuiltin(String, BiFunction)` | Register a custom builtin function |

### PreparedQuery Builder Options

| Method | Description |
|--------|-------------|
| `withEntrypoint(String)` | Override the default entrypoint |
| `withMetrics(Metrics)` | Enable performance metrics collection |
| `withProfiler(Profiler)` | Enable query profiling |
| `withTracer(QueryTracer)` | Enable query execution tracing |
| `withPrintHook(PrintHook)` | Capture output from `print()` statements (default: logger) |
| `withoutRuleResultCache()` | Run a rule body every time it is referenced (default: a rule whose only parameters are input and data runs once per evaluation and its result is reused) |
| `withStrictBuiltinErrors()` | Make a builtin error an evaluation error instead of undefined (default: off) |

The rule result cache applies only to the evaluation's own input and data, not to values set with `with`, and is skipped while a tracer, profiler, coverage or statement profiler is attached. `EvaluationContext.Builder` has the same `withoutRuleResultCache()` option for `Engine.evaluate`.

### Opa API Builder Options

| Method | Description |
|--------|-------------|
| `withConfigFile(String)` | Load configuration from a YAML or JSON file |
| `withConfig(Config)` | Provide a Config object directly |
| `withConfig(Reader)` | Load configuration from a Reader |
| `withDefaultEntrypoint(String)` | Default entrypoint path for `makeDecision()` calls |
| `withId(String)` | Instance ID for decision logs/status (default: UUID) |
| `withLogger(Logger)` | Custom logger (default: stdout) |
| `withPlugin(String, Plugin)` | Register a custom plugin |
| `withWaitForPlugins(boolean)` | Block until all plugins are ready (default: true) |

## Performance Optimization

For hot-path evaluations, use `PreparedQuery` to pre-compute expensive operations:

```java
// Prepare once
Engine.PreparedQuery query = engine.prepareForEvaluation()
    .withMetrics(metrics)
    .build();

// Evaluate many times
for (Object input : inputs) {
    List<Object> results = query.eval(input);
}
```

`PreparedQuery` optimizes by pre-looking up the plan, pre-computing frame capacity, and pre-building function lookup maps.

## Hot Reload

Both the Engine and Opa APIs support hot-reloading of policies and data, following the same semantics as upstream OPA:

| What changed | Engine API | Opa API | PreparedQuery |
|---|---|---|---|
| **Data** | Visible immediately (read live from store on each eval) | Visible immediately | Visible immediately |
| **Policy** | Call `engine.refresh()` | Automatic (on bundle activation) | Stale -- call `engine.prepareForEvaluation().build()` to re-prepare |

### Opa API (automatic)

The Opa runtime handles hot reload automatically. When the bundle plugin polls and activates a new bundle, the engine's policy is refreshed transparently. No application code changes are needed:

```java
Opa opa = new Opa.Builder()
    .withConfigFile("opa-config.yaml")
    .withDefaultEntrypoint("example/allow")
    .build();

// Policy updates are picked up automatically on the next makeDecision() call
// after the bundle plugin activates a new bundle.
Opa.DecisionResult result = opa.makeDecision(input);
```

### Engine API (manual)

When using the Engine directly, call `refresh()` after updating the store with new policies:

```java
// Initial setup
Engine engine = new Engine.Builder()
    .withStore(store)
    .withEntrypoint("example/allow")
    .build();

// ... later, after loading a new bundle into the store ...
engine.refresh();

// Next evaluation uses the new policy; data is already live
List<Object> results = engine.evaluate(ctx, input);
```

### PreparedQuery behavior

A `PreparedQuery` captures the compiled policy at preparation time. After `engine.refresh()`, existing PreparedQuery instances continue using the old policy (data remains live). To evaluate with the updated policy, create a new PreparedQuery:

```java
// Old PreparedQuery still uses old policy (data is live)
Engine.PreparedQuery oldPq = engine.prepareForEvaluation().build();

engine.refresh();

// Re-prepare to get the new policy
Engine.PreparedQuery newPq = engine.prepareForEvaluation().build();
```

## Custom Builtins

Register custom builtin functions to extend policy capabilities:

```java
import io.github.open_policy_agent.opa.ast.types.*;

Engine engine = new Engine.Builder()
    .withBundleLoader(new FileSystemBundleLoader("authz", Path.of("/policy")))
    .withEntrypoint("example/allow")
    .withBuiltin("custom.hash", (ctx, args) -> {
        RegoString input = (RegoString) args[0];
        String hash = computeHash(input.getValue());
        return new RegoString(hash);
    })
    .build();
```

Then reference it in your Rego policy:

```rego
package example

allow if {
    hash := custom.hash(input.password)
    hash == data.expected_hash
}
```

## Print Debugging

OPA's `print()` builtin is supported for debugging policy evaluation. By default, print output is written via the `Logger` interface. Configure a custom `PrintHook` to redirect output:

```java
import io.github.open_policy_agent.opa.rego.PrintHook;
import io.github.open_policy_agent.opa.logging.Logger;

// Use a Logger instance
Logger myLogger = new Logger.StandardLogger();
Engine.PreparedQuery query = engine.prepareForEvaluation()
    .withPrintHook(PrintHook.logger(myLogger))
    .build();

// Or use a custom hook directly
Engine.PreparedQuery query = engine.prepareForEvaluation()
    .withPrintHook(msg -> System.out.println("opa: " + msg))
    .build();
```

In your Rego policy, use `print()` to output values during evaluation:

```rego
package example

allow if {
    print("evaluating user:", input.user, "action:", input.action)
    input.user == "admin"
}
```

When evaluated, this prints: `evaluating user: alice action: read`

## Error Handling

All SDK exceptions extend `OpaException` and support contextual information via `.withContext()`:

```java
import io.github.open_policy_agent.opa.OpaException;
import io.github.open_policy_agent.opa.ir.PolicyNotFoundException;
import io.github.open_policy_agent.opa.ir.EvaluationException;

try {
    List<Object> results = query.eval(input);
} catch (PolicyNotFoundException e) {
    System.err.println("Policy not found: " + e.getMessage());
} catch (EvaluationException e) {
    System.err.println("Evaluation error: " + e.getMessage());
} catch (OpaException e) {
    System.err.println("OPA error: " + e.getMessage());
}
```

## Supported Builtins

This SDK implements 139+ of OPA's ~180 builtin functions:

| Category | Coverage | Status |
|----------|----------|--------|
| Numbers | 12/12 | 100% |
| Aggregates | 6/6 | 100% |
| Arrays | 3/3 | 100% |
| Sets | 5/5 | 100% |
| Objects | 7/7 | 100% |
| Strings | 24/25 | 96% |
| Regex | 8/8 | 100% |
| Types | 8/8 | 100% |
| Comparison | 6/6 | 100% |
| JSON | 9/9 | 100% |
| Time | 10/10 | 100% |
| JWT | 16/16 | 100% |
| Cryptography | 8/14 | 57% |
| Encoding | 10/19 | 53% |
| Net | 7/7 | 100% |
| Semantic Versions | 2/2 | 100% |
| Conversions | 1/3 | 33% |

For the full detailed list, see the [builtins README](opa-builtins/README.md).

### Number text

OPA keeps the text a number was written with (`1.0`, `2.50`, `1e3`) wherever the value is passed through or printed unchanged, for example by `json.marshal`. This SDK does the same for numbers
in a policy and for those `to_number` parses, in `json.marshal`, template strings, `print` and values nested in `sprintf`. It does not for numbers that arrive as parsed data: JSON input, bundle data and
`json.unmarshal` give the SDK a plain number, so `2.50` is printed as `2.5`. Results returned to Java callers are `Double` and `Integer`, which hold no text either.

## Releasing

Releases are automated via GitHub Actions. Pushing a tag triggers the [Publish Release](.github/workflows/post-tag.yaml) workflow which runs tests, publishes all modules to Maven Central, and creates a GitHub Release.

### Creating a release

1. Update the version in `gradle.properties`
2. Commit and push to `main`
3. Tag and push:
   ```bash
   git tag v0.1.0
   git push origin v0.1.0
   ```

The workflow will publish these artifacts to Maven Central:
- `io.github.open-policy-agent:opa-evaluator`
- `io.github.open-policy-agent:opa-jackson`
- `io.github.open-policy-agent:opa-gson`
- `io.github.open-policy-agent:opa-services`
- `io.github.open-policy-agent:opa-builtins`
- `io.github.open-policy-agent:opa-builtins-time`
- `io.github.open-policy-agent:opa-builtins-token`
- `io.github.open-policy-agent:opa-builtins-regex`
- `io.github.open-policy-agent:opa-builtins-semver`
- `io.github.open-policy-agent:opa-builtins-net`
- `io.github.open-policy-agent:opa-builtins-crypto`
- `io.github.open-policy-agent:opa-builtins-json`
- `io.github.open-policy-agent:opa-slf4j`

## License

Apache License 2.0
