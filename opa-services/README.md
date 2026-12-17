# opa-services

Full OPA runtime with plugin support for bundle management, decision logging, status reporting, and service discovery.

## Overview

The services module provides the `Opa` class, which wraps the core evaluator with a complete plugin system. It handles automatic bundle downloading and activation, decision audit logging, status reporting, and dynamic configuration via discovery.

## Usage

### Configuration File

```java
import io.github.open_policy_agent.opa.Opa;

Opa opa = new Opa.Builder()
    .withConfigFile("opa-config.yaml")
    .withDefaultEntrypoint("example/allow")
    .build();

Opa.DecisionResult result = opa.makeDecision("{\"user\": \"alice\"}");

boolean allowed = result.getResult().asBoolean();
String decisionId = result.getId();
```

### Programmatic Configuration

```java
import io.github.open_policy_agent.opa.Opa;
import io.github.open_policy_agent.opa.config.Config;

Config config = new Config()
    .addService(new Config.ServiceConfig()
        .setName("local")
        .setUrl("file://"))
    .addBundle("authz", new Config.BundleConfig()
        .setService("local")
        .setResource("/path/to/bundle.tar.gz"))
    .setDecisionLogs(new Config.DecisionLogsConfig()
        .setConsole(true));

Opa opa = new Opa.Builder()
    .withConfig(config)
    .withDefaultEntrypoint("example/allow")
    .build();
```

### Minimal Configuration

For local evaluation without remote services:

```java
Config config = new Config()
    .addService(new Config.ServiceConfig()
        .setName("local")
        .setUrl("file://"))
    .addBundle("authz", new Config.BundleConfig()
        .setService("local")
        .setResource("/path/to/bundle.tar.gz"));

Opa opa = new Opa.Builder()
    .withConfig(config)
    .withDefaultEntrypoint("example/allow")
    .build();
```

### With Remote Services

```yaml
# opa-config.yaml
services:
  acmecorp:
    url: https://example.com/control-plane-api/v1
    credentials:
      bearer:
        token: "my-secret-token"

bundles:
  authz:
    service: acmecorp
    resource: /bundles/authz.tar.gz
    polling:
      min_delay_seconds: 60
      max_delay_seconds: 120

decision_logs:
  service: acmecorp

status:
  service: acmecorp
```

### TLS and mTLS

Services support two related TLS blocks, mirroring Go-OPA:

- `services.<name>.tls` — trust roots used to verify the server certificate.
- `services.<name>.credentials.client_tls` — client certificate and key presented during the TLS handshake (mTLS).

Both apply to all HTTP traffic for the service: bundle downloads, decision-log uploads, status reports, and discovery.

```yaml
services:
  acmecorp:
    url: https://policy.example.com
    tls:
      ca_cert: /etc/ssl/corp-ca.pem
      system_ca_required: true
    credentials:
      client_tls:
        cert: /etc/ssl/client.pem
        private_key: /etc/ssl/client-key.pem
        cert_reread_interval_seconds: 3600
```

| Field | Description |
|-------|-------------|
| `tls.ca_cert` | Path to a PEM file containing one or more trust roots for verifying the server. |
| `tls.truststore.{path,password,type}` | Java-native JKS / PKCS#12 truststore (alternative to `ca_cert`). Mutually exclusive with `ca_cert`. |
| `tls.system_ca_required` | When `true`, the JVM's default trust store is also trusted in addition to `ca_cert` / `truststore`. |
| `credentials.client_tls.cert` | Path to a PEM file with the client certificate (and any intermediates). |
| `credentials.client_tls.private_key` | Path to an unencrypted PKCS#8 PEM file with the client private key. |
| `credentials.client_tls.cert_reread_interval_seconds` | If set, the cert and key are reloaded from disk on this interval to support runtime rotation. |
| `credentials.client_tls.keystore.{path,password,key_password,type}` | JKS / PKCS#12 keystore alternative (path is mutually exclusive with `cert` / `private_key`; supports password-protected keys). |

Only **unencrypted PKCS#8** PEM private keys are accepted by the file-based loader (the JDK has no first-class support for legacy PKCS#1 / SEC1 / encrypted PEMs without third-party crypto). Convert PKCS#1 keys with:

```sh
openssl pkcs8 -topk8 -nocrypt -in key.pem -out key-pkcs8.pem
```

For encrypted or password-protected keys, use a **JKS / PKCS#12 keystore** instead:

```yaml
services:
  acmecorp:
    url: https://policy.example.com
    tls:
      truststore:
        path: /etc/ssl/truststore.jks
        password: ${TRUSTSTORE_PASSWORD}
        type: JKS
    credentials:
      client_tls:
        keystore:
          path: /etc/ssl/client.p12
          password: ${KEYSTORE_PASSWORD}
          key_password: ${KEY_PASSWORD}
```

Programmatic equivalent (file-based mTLS):

```java
Config config = new Config()
    .addService(new Config.ServiceConfig()
        .setName("acmecorp")
        .setUrl("https://policy.example.com")
        .setTls(new Config.TlsConfig()
            .setCaCert("/etc/ssl/corp-ca.pem")
            .setSystemCaRequired(true))
        .setCredentials(new Config.CredentialsConfig()
            .setClientTls(new Config.ClientTlsConfig()
                .setCert("/etc/ssl/client.pem")
                .setPrivateKey("/etc/ssl/client-key.pem")
                .setCertRereadIntervalSeconds(3600))));
```

Programmatic equivalent (in-memory keystore from a secret manager — no files on disk):

```java
KeyStore clientStore = loadFromVault();
KeyStore trustStore  = loadCaTrust();

Config.ServiceConfig service = new Config.ServiceConfig()
    .setName("acmecorp")
    .setUrl("https://policy.example.com")
    .setTls(new Config.TlsConfig()
        .setTruststore(new Config.TruststoreConfig().setKeyStore(trustStore)))
    .setCredentials(new Config.CredentialsConfig()
        .setClientTls(new Config.ClientTlsConfig()
            .setKeystore(new Config.KeystoreConfig()
                .setKeyStore(clientStore)
                .setKeyPassword("vault-issued-key-pw"))));
```

For keystores that cannot be expressed any other way (HSM-backed keys, custom `KeyManager` chains), supply a fully constructed `SSLContext` directly. When set, file-based and keystore TLS fields are rejected during validation:

```java
SSLContext sslContext = buildSslContextFromHsm();

Config.ServiceConfig service = new Config.ServiceConfig()
    .setName("acmecorp")
    .setUrl("https://policy.example.com")
    .setSslContext(sslContext);
```

### Environment-variable interpolation

Any string in YAML / JSON config may reference an environment variable with `${VAR}`. The SDK substitutes references at load time, matching Go-OPA's behaviour, so secrets stay out of committed config files:

```yaml
services:
  acmecorp:
    url: https://policy.example.com
    credentials:
      bearer:
        token: ${OPA_BEARER_TOKEN}
    tls:
      truststore:
        path: /etc/ssl/truststore.jks
        password: ${TRUSTSTORE_PASSWORD}
```

Missing variables produce a `ConfigurationException` at startup — silent empty substitution would mask credential and TLS misconfiguration. Escape with a leading backslash to keep a literal `${VAR}` in the config (`\${VAR}`).

### Lifecycle Management

```java
Opa opa = new Opa.Builder()
    .withConfigFile("opa-config.yaml")
    .withDefaultEntrypoint("example/allow")
    .withWaitForPlugins(false) // don't block on build
    .build();

// Check readiness
while (!opa.ready()) {
    Thread.sleep(100);
}

// Use the instance...

// Clean shutdown
opa.close();
```

## Plugins

| Plugin | Description |
|--------|-------------|
| **ServicePlugin** | Manages HTTP clients for remote service communication |
| **BundlePlugin** | Downloads and activates OPA policy/data bundles |
| **DecisionLogPlugin** | Logs decisions to console or uploads to a remote service |
| **StatusPlugin** | Reports instance status (bundle revisions, plugin health, labels) |
| **DiscoveryPlugin** | Downloads configuration bundles for dynamic configuration updates |

### Custom Plugins

```java
import io.github.open_policy_agent.opa.plugins.Plugin;
import io.github.open_policy_agent.opa.plugins.PluginManager;

Plugin myPlugin = new Plugin() {
    @Override
    public Set<String> validate(PluginManager manager) {
        return Collections.emptySet();
    }

    @Override
    public Plugin initialize(PluginManager manager) {
        return this;
    }

    @Override
    public void start() {
        // Plugin startup logic
    }

    @Override
    public void stop() {
        // Cleanup
    }
};

Opa opa = new Opa.Builder()
    .withConfigFile("opa-config.yaml")
    .withDefaultEntrypoint("example/allow")
    .withPlugin("my-plugin", myPlugin)
    .build();
```

### Decision Log Masking

Decision events can be redacted before they are buffered, uploaded, or written to the console. The
`decision_logs.mask_decision` path (default `system/log/mask`) is evaluated with the decision event
as its input, and the rules it returns are applied to the event:

```rego
package system.log

import rego.v1

# Shorthand form: remove the field.
mask contains "/input/password" if {
	input.input.password
}

# Structured form: remove or upsert a value.
mask contains {"op": "upsert", "path": "/result/token", "value": "**REDACTED**"} if {
	input.result.token
}
```

Rule paths must be slash-prefixed and start with `input`, `result`, or `nd_builtin_cache` — the
decision's input, its result, and the non-deterministic builtin cache, as they appear in the event.
Removed paths are recorded in the event's `erased` array, upserted paths in `masked`. Paths that are
undefined in the event are skipped.

Rules are applied in the order the policy returns them, so when two of them touch the same path the
last one decides what the event ends up holding — a `remove` followed by an `upsert` leaves the field
in place with the masked value, while the reverse order drops it. Both rules still record themselves,
so the path can appear in `erased` and `masked` at once. A `mask contains ...` rule builds a set, and
a set has no authored order: OPA orders its elements by type and then value, which puts the shorthand
string form ahead of the structured object form. Return an array from a complete rule
(`mask := [...]`) when the order has to be explicit.

Removing an element of an array shortens that array, and removing a whole event field (`/input`)
takes the field off the event entirely. One case diverges from OPA's Go implementation: removing an
element of an array-valued event field — `/input/1` where the decision's input is itself an array —
shortens the array here, where Go skips the rule, because Go cannot write the shortened slice back
through the event's field pointer. Mask a nested path or the whole field to stay on behavior both
implementations share.

Because this SDK evaluates compiled IR plans, **the mask policy has to be built as an entrypoint**:

```bash
opa build -t plan -e authz/allow -e system/log/mask -o bundle.tar.gz policies/
```

If no plan for the configured path is present, masking is skipped — and if `mask_decision` was set
to something other than the default, that is logged as a warning, since it means events are being
logged unmasked. If the mask policy fails to evaluate, or returns a rule the SDK cannot parse, the
error is logged and the event is dropped rather than logged unmasked (matching OPA's Go
implementation).

### Decision Log Dropping

The `decision_logs.drop_decision` path (default `system/log/drop`) is evaluated with the decision
event as its input, before any masking. An event it returns `true` for is discarded: it is not
buffered, uploaded, or written to the console.

```rego
package system.log

import rego.v1

drop if input.path == "health/live"
```

As in OPA, only the boolean `true` drops an event; an undefined rule, `false`, or any other value
keeps it. The drop policy has to be built as an entrypoint too (`-e system/log/drop`), and the same
rules as for masking apply when it is missing: a path other than the default is logged as a warning.
If the drop policy fails to evaluate, the error is logged and the event is dropped, matching OPA's Go
implementation.

### Decision log upload delays

Decision logs are uploaded after a random delay between `decision_logs.reporting.min_delay_seconds`
(default `300`) and `decision_logs.reporting.max_delay_seconds` (default `600`). If you set one of
them, you must set both.

```yaml
decision_logs:
  service: acmecorp
  reporting:
    min_delay_seconds: 10
    max_delay_seconds: 30
```

The top-level `decision_logs.min_delay_seconds` and `decision_logs.max_delay_seconds` are
deprecated. They are only used when `reporting` does not set both delays.

### Decision log delivery

An upload counts as delivered when the service answers with a 2xx status. As in OPA, events are sent
as gzip-compressed JSON arrays (`Content-Encoding: gzip`), in chunks of at most
`decision_logs.reporting.upload_size_limit_bytes` (default `32768`) after compression. A limit below
`90` or above `4294967296` is raised or lowered to that bound, with a warning. An event that exceeds
the limit on its own is sent without its `nd_builtin_cache`, or dropped with an error if it still
does not fit.

A chunk the service does not accept, because of a transport error or any other status, stays in the
buffer with every event after it and is sent again with the next upload, ahead of newer events. The
buffer holds at most `decision_logs.reporting.buffer_size_limit_events` events (default `10000`, must
be higher than 0); beyond that, the oldest are dropped. Reaching the limit starts an upload in the
background, and after a failed upload that does not happen again for a second.

When the instance is closed, the plugin uploads what is still buffered and waits for the service to
answer, for at most the service's `response_header_timeout_seconds`. Events that cannot be delivered
by then are lost: unlike OPA, nothing is written to disk, so the retry is in memory only.

## Status Reports

The status plugin reports the instance labels, the state of each plugin, and the status of every
bundle and of discovery. The labels are the configured `labels` plus `id` (the instance id) and
`version` (the SDK version), which configured labels cannot override. Decision log events carry the same
labels. The instance id is also kept as the top-level `id` of status reports. `bundles.<name>` and `discovery` use the fields of the bundle status:

| Field | Description |
|-------|-------------|
| `name` | Bundle name, or `discovery`. |
| `active_revision` | Revision from the manifest of the active bundle. Omitted if the bundle has none. |
| `type` | `snapshot`. |
| `size` | Size in bytes of the active bundle. |
| `last_request` | Time of the last download attempt. |
| `last_successful_request` | Time of the last attempt the server answered without an error. |
| `last_successful_download` | Time a bundle was last downloaded. |
| `last_successful_activation` | Time a bundle was last activated. |
| `code`, `message`, `http_code` | Set after a failed download or activation: `bundle_error`, the error text, and the HTTP status if the server answered. Cleared by the next success. |
| `metrics` | Bundles only. Timers of the latest poll in nanoseconds: `timer_bundle_request_ns` (time until the server answered or the file was read; also set when the server answers with an error or the request fails, but not when nothing was sent, such as an unknown service) and `timer_rego_load_bundles_ns` (reading the response body and loading the bundle into the store, also set when that fails). The load timer is absent when no bundle was loaded, after an unchanged poll, an HTTP error or a transport failure. A new poll keeps the previous timers until the server answers. |

Timestamps are RFC 3339 in UTC. A timestamp that has not happened yet is `0001-01-01T00:00:00Z`, so
a bundle that has never downloaded successfully is still listed, with its error. For discovery,
`message` also lists the keys the boot configuration overrode, as described under
[Discovery](#discovery); a poll that finds nothing new clears it, like any other `message`.

A bundle whose activation failed keeps its previous `active_revision`, `size` and
`last_successful_activation`, and is downloaded again on the next poll instead of being treated as
unchanged.

Bundle entries also keep `revision` and `active` from earlier versions. `errors` and the parse and
compile timers are not reported, because bundles arrive as compiled plans. Neither are the top-level
`metrics` and the `metrics` of discovery, which OPA does not report either.

A bundle that fails to load, including one with compile errors, is a failed download. Its `message`
is the load error and the `last_successful_*` times stay as they were. A failed HTTP request has the
message `server replied with <status text>`, for example `server replied with Not Found`, and
`http_code` holds the number.

Each plugin is reported as an object with a `state` (`NOT_READY`, `OK`, `ERROR` or `WARN`), for example `"plugins": {"discovery": {"state": "OK"}}`.
The bundle plugin is keyed `bundle`.

## Discovery

The discovery feature helps you centrally manage the configuration of bundle downloading, status
reporting and decision logging. When it is enabled, the SDK downloads a _discovery bundle_ from a
remote service and reads the rest of the configuration from the `data.json` inside it. The bundle,
decision log and status plugins start with the resulting configuration. If the first download
fails, `Opa.Builder#build` throws.

If discovery is enabled, other features like bundle downloading and status reporting **can** still
be configured manually. **In case of conflicts, the boot configuration overrides the discovered
configuration.**

You can enable discovery with a configuration file similar to the example below. The initial
configuration provided to the SDK is referred to as the "boot configuration".

```yaml
services:
  acmecorp:
    url: https://example.com/control-plane-api/v1
    credentials:
      bearer:
        token: "bGFza2RqZmxha3NkamZsa2Fqc2Rsa2ZqYWtsc2RqZmtramRmYWxkc2tm"

discovery:
  service: acmecorp
  resource: /configuration/example/discovery.tar.gz
```

Using the boot configuration above, the SDK fetches the discovery bundle from:

```
https://example.com/control-plane-api/v1/configuration/example/discovery.tar.gz
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
services[discovery.service].url          discovery.resource
```

The `discovery.resource` field defaults to `bundles/<discovery.name>`. If only one service is
defined, there is no need to set `discovery.service`.

The subsequent configuration is read from `data` in the discovery bundle. This can be overridden by
specifying `discovery.decision`:

```yaml
discovery:
  service: acmecorp
  resource: /configuration/example/discovery.tar.gz
  decision: example/discovery
```

The SDK then reads the configuration from `data.example.discovery`. If the discovery bundle contains
the following `data.json`:

```json
{
  "example": {
    "discovery": {
      "bundles": {
        "main": {
          "service": "acmecorp",
          "resource": "acmecorp/httpauthz"
        }
      },
      "default_decision": "acmecorp/httpauthz/allow"
    }
  }
}
```

the subsequent configuration is:

```json
{
  "bundles": {
    "main": {
      "service": "acmecorp",
      "resource": "acmecorp/httpauthz"
    }
  },
  "default_decision": "acmecorp/httpauthz/allow"
}
```

If the path is undefined, the load fails. A failure on the first load makes `Opa.Builder#build`
throw; on a later update the previous configuration is kept.

The subsequent configuration does not have to specify `services` or include a reference to a service
in the `bundles`, `status` or `decision_logs` sections. If either the `services` or the references
to services are missing, the SDK defaults them to the values from the boot configuration.

`${VAR}` references in the discovered configuration are replaced with the value of the environment
variable. Unlike in the boot configuration, a reference to an undefined variable is left as written.

### Configuration

| Key | Type | Required | Description |
|-----|------|----------|-------------|
| `discovery.resource` | `string` | Yes, unless `discovery.name` is set | Resource path to use to download the bundle from the configured service. Defaults to `<discovery.prefix>/<discovery.name>`, that is `bundles/<discovery.name>`. |
| `discovery.service` | `string` | No | Name of the service to use to contact the remote server. If omitted, the configuration must contain exactly one service. |
| `discovery.decision` | `string` | No | The path of the configuration in the discovery bundle's data, for example `example/discovery`. Defaults to `discovery.name`, and if that is unset, to `data`. |
| `discovery.prefix` | `string` | No | Deprecated: use `discovery.resource` instead. Directory of the default resource, which is `<discovery.prefix>/<discovery.name>`. Defaults to `bundles`. |
| `discovery.name` | `string` | No | Deprecated: use `discovery.resource` and `discovery.decision` instead. Name of the discovery configuration to download. If `discovery.decision` is unset, it defaults to this value. |
| `discovery.polling.min_delay_seconds` | `int64` | No (default: `60`) | Minimum amount of time to wait between configuration downloads. |
| `discovery.polling.max_delay_seconds` | `int64` | No (default: `120`) | Maximum amount of time to wait between configuration downloads. |
| `discovery.signing.keyid` | `string` | No | Name of the key in the boot configuration's `keys` to verify the discovery bundle's signature with. If unset, the key is chosen by the JWS `kid` header. |
| `discovery.signing.scope` | `string` | No | Required `scope` claim of the signature. Takes precedence over the key's `scope`. |
| `discovery.signing.exclude_files` | `array` | No | Discovery bundle paths to skip during verification. |

A `discovery.signing` block, even an empty one, makes a signature mandatory for the discovery bundle
and requires top-level `keys` in the boot configuration. See
[Signed discovery bundles](../README.md#signed-discovery-bundles).

### Limitations

In practice, discovery services do not change frequently. These configuration sections are treated
as immutable to avoid accidental configuration errors rendering the SDK unable to discover a new
configuration. If the discovered configuration changes the `discovery` section, those changes are
ignored. If the discovered configuration changes the discovery service, an error is logged and the
configuration is not applied. If the discovered configuration changes the `labels` section, only
labels that are additional compared to the boot configuration are used; all other changes are
ignored.

Maps are merged key by key. For any other value, including arrays, the boot configuration's value
replaces the discovered one. The keys that were replaced are reported in the `message` of the discovery status (see
[Status Reports](#status-reports)): "Keys in the discovered configuration overridden by boot
configuration: ...".

The following are not supported:

- Rego files in the discovery bundle. A bundle that contains them is rejected.
- `discovery.persist`. Unsupported keys in the `discovery` section are ignored and a warning is
  logged.
- Services that are only defined in the discovered configuration. Services must be defined in the
  boot configuration, because the HTTP clients are created before discovery runs.
- Reconfiguring running plugins. The discovered configuration is applied at startup; later changes
  to the discovery bundle do not reconfigure plugins that are already running.

## Decision Options

For fine-grained control over individual decisions:

```java
Opa.DecisionOptions options = new Opa.DecisionOptions()
    .setInput(inputJson)
    .setPath("example/allow")
    .setDecisionID("custom-id")
    .showMetrics()
    .setProfiler(new Profiler());

Opa.DecisionResult result = opa.makeDecision(options);
```

## Hot Reload

The Opa runtime handles policy and data hot-reloading automatically. When the bundle plugin polls and detects an updated bundle, it activates the new bundle in the store and the engine's compiled policy is refreshed transparently. No application code changes are needed.

- **Data changes**: visible immediately on the next `makeDecision()` call (data is read live from the store on every evaluation).
- **Policy changes**: visible on the next `makeDecision()` call after the bundle plugin activates the new bundle. The plugin fires a `BundleActivationListener` callback that triggers `engine.refresh()`.

This matches upstream OPA behavior, where the Go SDK clears its query cache on bundle commit and reads data per-evaluation via store transactions.