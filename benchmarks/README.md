# benchmarks

JMH microbenchmarks for the Java OPA SDK. This module measures the evaluator hot path, how evaluation
and bundle data parsing scale with the size of `data`, and builtin invocation overhead. It is
internal tooling: it is **not** published to Maven Central and is excluded from the SDK artifacts.

## Running

Run the whole suite:

```bash
./gradlew :benchmarks:jmh
```

Run a subset with a regex filter (matched against the fully-qualified benchmark name):

```bash
# a single class
./gradlew :benchmarks:jmh -Pjmh.include="EvaluatorBenchmark"

# a single method
./gradlew :benchmarks:jmh -Pjmh.include="EvaluatorBenchmark.singleEval"

# evaluation scaling only, skipping data parsing
./gradlew :benchmarks:jmh -Pjmh.include="InventoryBenchmark.eval"
```

Results are printed to the console and written as JSON to
`benchmarks/build/results/jmh/results.json`.

The defaults (see `build.gradle.kts`) are 3 warmup iterations, 5 measurement iterations, and 2
forks — a balance between run time (~a few minutes for the full suite) and stability. For publishable
numbers, raise the fork count and iterations by editing the `jmh { }` block. For a quick smoke check,
narrow the run with `-Pjmh.include=...` and shrink the iterations:

```bash
./gradlew :benchmarks:jmh -Pjmh.fork=1 -Pjmh.warmupIterations=1 -Pjmh.iterations=1 -Pjmh.time=1s
```

The overridable properties are `jmh.include`, `jmh.fork`, `jmh.warmupIterations`, `jmh.iterations`,
and `jmh.time` (warmup/measurement iteration duration).

## What is measured

| Class | Benchmark(s) | What it captures |
| --- | --- | --- |
| `EvaluatorBenchmark` | `bundleLoad` | Reading a bundle directory and parsing `plan.json` + `data.json` into a store. |
| | `planPrepare` | Warming a `PreparedQuery` (pre-computing plan data) from a built engine. |
| | `singleEval` | Single-evaluation **latency** against a warmed prepared query (`avgt`). |
| | `steadyStateEval` | Steady-state evaluation **throughput** against a warmed prepared query (`thrpt`). |
| `InventoryBenchmark` | `eval` | Evaluation latency against `data` of 100, 1,000, and 10,000 resources. Cost should grow linearly; a steeper curve points at a quadratic hot path. |
| | `parseData` | Parsing a bundle's `data.json` of each size through the active `BundleParser` (`opa-jackson`). |
| `BuiltinBenchmark` | `cryptoSha256` | Hash builtin invocation overhead. |
| | `regexMatch` | Regex builtin invocation overhead (includes pattern compilation). |
| | `stringContains` | String builtin invocation overhead. |

### A note on the builtin benchmarks

`crypto.sha256` and `regex.match` come straight from their `opa-builtins` provider classes, and
`contains` is resolved through `BuiltinRegistry`. The functions are invoked directly (not through a
full policy evaluation) so the numbers isolate the builtin implementation plus argument handling.

## Fixtures

Reproducible inputs live under `src/jmh/resources/fixtures/`. Each bundle directory contains the
files a `FileSystemBundleLoader` consumes:

- `plan.json` — the compiled IR, produced by `opa build -t plan`.
- `data.json` — base documents merged into the store.
- `.manifest` — bundle metadata.
- `input.json` — a representative evaluation input (read by the benchmarks, not by OPA).
- the `.rego` source the plan was compiled from (kept for reference).

The `rbac` fixture is a small role-based access control policy: users hold roles, roles grant
actions on resources, and a request is allowed when the user's roles cover it (or the user is an
admin). It is small enough that it mostly measures per-evaluation overhead.

The `inventory` fixture iterates over a list of resources several times, building sets and objects
and calling string builtins, so costs that grow with data show up there. It has no checked-in
`data.json`: `InventoryBenchmark` generates the document at each size under test.

### Regenerating a compiled plan

If you change a fixture's `.rego` or `data.json`, recompile its `plan.json` with the OPA CLI:

```bash
cd benchmarks/src/jmh/resources/fixtures/rbac
opa build -t plan -e rbac/allow . -o /tmp/bundle.tar.gz
tar -xzf /tmp/bundle.tar.gz -C /tmp plan.json .manifest
cp /tmp/plan.json /tmp/.manifest .
```

Adjust the directory and the `-e` entrypoint for other fixtures (`inventory/decision` for
`inventory`). Use the OPA version pinned in `tools/generate-compliance-tests/go.mod`, so the plans
match what the compliance fixtures are generated with.

## Interpreting results

JMH reports one row per benchmark:

```
Benchmark                        Mode  Cnt   Score   Error  Units
EvaluatorBenchmark.singleEval    avgt   10   2.649 ± 0.044  us/op
```

- **Mode** — `avgt` is average time per operation (lower is better); `thrpt` is operations per unit
  time (higher is better).
- **Score ± Error** — the mean and the 99.9% confidence interval across all iterations of all forks.
  A wide error relative to the score means the measurement is noisy; add forks/iterations or quiet
  the machine before trusting it.
- **Units** — as configured per benchmark (`us/op`, `ns/op`, `ops/s`).

To catch regressions, compare a `results.json` from a baseline commit against one from your change.
Only compare runs taken on the same machine with the same JMH settings — absolute numbers are not
portable across hardware, JDKs, or Blackhole modes.

For trustworthy numbers: close other applications, disable turbo/power-management where possible, and
prefer more forks over more iterations to average out per-JVM effects. The JMH banner about
"experimental Compiler Blackholes" is informational; just keep the mode consistent across the runs
you compare.
