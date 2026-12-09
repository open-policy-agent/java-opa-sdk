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
./gradlew :benchmarks:jmh -Pjmh.include="EvaluatorBenchmark.planPrepare"

# evaluation scaling only, skipping data parsing
./gradlew :benchmarks:jmh -Pjmh.include="InventoryBenchmark.eval"
```

Results are printed to the console and written as JSON to
`benchmarks/build/results/jmh/results.json`.

The defaults (see `build.gradle.kts`) are 3 warmup and 5 measurement iterations of 10 seconds each,
in 2 forks: about 2.5 minutes per benchmark, so **roughly half an hour for the full suite** (12
benchmark/parameter combinations). Narrow the run with `-Pjmh.include=...` while iterating, and for
publishable numbers raise the fork count and iterations by editing the `jmh { }` block. For a quick
smoke check, shrink the iterations too:

```bash
./gradlew :benchmarks:jmh -Pjmh.fork=1 -Pjmh.warmupIterations=1 -Pjmh.iterations=1 -Pjmh.time=1s
```

The overridable properties are `jmh.include`, `jmh.fork`, `jmh.warmupIterations`, `jmh.iterations`,
and `jmh.time` (warmup/measurement iteration duration).

To run outside Gradle, build the self-contained jar and pass JMH's own options (`-h` lists them):

```bash
./gradlew :benchmarks:jmhJar
java -jar benchmarks/build/libs/benchmarks-*-jmh.jar InventoryBenchmark -f 1 -wi 2 -i 3
```

## What is measured

| Class | Benchmark(s) | What it captures |
| --- | --- | --- |
| `EvaluatorBenchmark` | `bundleLoad` | Reading a bundle directory and parsing `plan.json` + `data.json` into a store. |
| | `planPrepare` | Warming a `PreparedQuery` (pre-computing plan data) from a built engine. |
| | `eval` | Average time to evaluate a warmed prepared query. |
| `InventoryBenchmark` | `eval` | Average evaluation time against `data` of 100, 1,000, and 10,000 resources. Cost should grow linearly; a steeper curve points at a quadratic hot path. |
| | `parseData` | Parsing a bundle's `data.json` of each size through the active `BundleParser` (`opa-jackson`). |
| `BuiltinBenchmark` | `cryptoSha256` | Hash builtin invocation overhead. |
| | `regexMatch` | Regex builtin invocation overhead (includes pattern compilation). |
| | `stringContains` | String builtin invocation overhead. |

### A note on the builtin benchmarks

All three functions are resolved through `BuiltinRegistry` (which returns each provider's function
unwrapped) and invoked directly, not through a full policy evaluation, so the numbers isolate the
builtin implementation plus argument handling. They do not include the evaluator's own dispatch cost
for a builtin call.

## Fixtures

Reproducible inputs live under `src/jmh/resources/fixtures/`. Each bundle directory contains the
files a `FileSystemBundleLoader` consumes:

- `plan.json` — the compiled IR, produced by `opa build -t plan`.
- `data.json` — base documents merged into the store (generated at run time for `inventory`).
- `.manifest` — bundle metadata.
- the `.rego` source the plan was compiled from, loaded with the bundle as in a real one.
- `input.json` — a representative evaluation input (read by the benchmark, not part of the bundle).

Each benchmark names the files its fixture's bundle is made of, and a missing one fails the run.
Setup also checks that the fixture evaluates to the expected decision, so a bundle that loads
incompletely, or an evaluator that gets the answer wrong, fails instead of being timed.

The `rbac` fixture is a small role-based access control policy: users hold roles, roles grant
actions on resources, and a request is allowed when the user's roles cover it (or the user is an
admin). It is small enough that it mostly measures per-evaluation overhead.

The `inventory` fixture iterates over a list of resources several times, building sets and objects
and calling string builtins, so costs that grow with data show up there. It has no checked-in
`data.json`: `InventoryBenchmark` generates the document at each size under test, and derives the
expected decision from it by applying each rule of `inventory.rego` directly. Change the policy and
`InventoryBenchmark.expectedDecision` together, and check the result against `opa eval`.

### Regenerating a compiled plan

If you change a fixture's `.rego`, recompile its `plan.json` with the OPA release pinned in
`tools/generate-compliance-tests/go.mod`, so the plans match what the compliance fixtures are
generated with:

```bash
cd benchmarks/src/jmh/resources/fixtures/rbac
tmp=$(mktemp -d)
opa build -t plan -e rbac/allow rbac.rego -o "$tmp/bundle.tar.gz"
tar -xzf "$tmp/bundle.tar.gz" -C "$tmp"
cp "$tmp/plan.json" "$tmp/.manifest" .
```

Use the `inventory` directory and the `inventory/decision` entrypoint for the other fixture. Build
from the `.rego` file rather than `.`, which would also load `input.json` and the old `plan.json` as
data. Extract the whole archive: `opa build` stores its members with a leading `/`, so naming
`plan.json` on the `tar` command line does not match them with macOS `tar`.

## Interpreting results

JMH reports one row per benchmark:

```
Benchmark                  Mode  Cnt  Score   Error  Units
EvaluatorBenchmark.eval    avgt   10  1.859 ± 0.044  us/op
```

- **Mode** — `avgt` is average time per operation (lower is better).
- **Score ± Error** — the mean and the 99.9% confidence interval across all iterations of all forks.
  A wide error relative to the score means the measurement is noisy; add forks/iterations or quiet
  the machine before trusting it.
- **Units** — as configured per benchmark (`us/op`, `ns/op`).

To catch regressions, compare a `results.json` from a baseline commit against one from your change.
Only compare runs taken on the same machine with the same JMH settings — absolute numbers are not
portable across hardware, JDKs, or Blackhole modes.

For trustworthy numbers: close other applications, disable turbo/power-management where possible, and
prefer more forks over more iterations to average out per-JVM effects. The JMH banner about
"experimental Compiler Blackholes" is informational; just keep the mode consistent across the runs
you compare.
