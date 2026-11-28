# AGENTS.md

Guidance for AI coding agents working in this repository.

## What this is

OpenHue KMP is a Kotlin Multiplatform client for the Philips Hue bridge CLIP v2 API, generated from
the [openhue-api](https://github.com/openhue/openhue-api) spec (`spec/openhue.yaml`, version in
`spec/SPEC_VERSION`). Targets: `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`, `macosArm64`.

It builds with the JetBrains Kotlin Toolchain (`./kotlin`, `project.yaml`, `module.yaml`), not
Gradle. There is no `build.gradle.kts`; do not add one.

## Build and test

```sh
./kotlin build
./kotlin test -m openhue -p jvm
./kotlin check                 # tests, generatedSources, abi, detekt
./kotlin check abi             # one check; -s <name> skips one
scripts/format.sh --check      # needs Docker; drop --check to rewrite
./kotlin test -m openhue -p jvm --include-classes='io.openhue.kmp.FixtureRoundTripTest'
./kotlin test -m codegen       # generator tests, including fullSpecBuilds
```

detekt has no baseline: fix a finding or `@Suppress` it at the site with a one-line reason.

Prerequisites: JDK 25 for the wrapper (the Toolchain rejects a `JAVA_HOME` of another major version
and then tries to download one), and the Android SDK with its license accepted. Running as root
makes `FileCredentialStoreTest.failedWriteKeepsOldContent` fail, because root ignores the read-only
directory the test creates; that is not a code bug.

Use `--include-test=<fqn>` for one test method. Apple targets build only on a Mac. From Linux, `scripts/mac-check.sh <kotlin args...>` runs
`./kotlin` on the Mac against a copy of the working tree. ABI baselines are updated there:
`scripts/mac-check.sh build -m openhue -m openhue-credentials -m openhue-entertainment -m openhue-mcp -m openhue-testing -v release`, then
`scripts/mac-check.sh do updateAbi`.

## Architecture

- `openhue` is the library. `openhue-credentials`, `openhue-testing` (`FakeHueBridge`),
  `openhue-entertainment` (streaming, with its own DTLS 1.2 PSK client in common code) and
  `openhue-mcp` build on it; `openhue-mcp-server` and `samples/cli` are JVM apps. `openhue-mcp`
  has no iOS targets because the MCP SDK server has none.
- Codegen pipeline: `SpecLoader` → `IrBuilder` (applies `naming-overrides.yaml`) → emitters in
  `codegen/src/.../emit/`. Models go to `io.openhue.kmp.model`, one `*Api` class per resource
  type goes to `io.openhue.kmp.api`, and `GeneratedHueClient` exposes each one as a property.
- The hand-written `HueClient` extends `GeneratedHueClient` and adds TLS pinning, HTTP config and
  events. Everything outside `src/generated/` is hand-written: `tls/`, `discovery/`, `events/`,
  `Pairing.kt`, `Connect.kt`, `HueHome.kt`.
- Source sets: `src` is common code, and `src@jvmAndAndroid`, `src@jvm`, `src@android` and
  `src@apple` hold the platform `actual`s (HTTP engine, TLS trust, mDNS, environment, and the UDP
  socket in `openhue-entertainment`).
- `naming-overrides.yaml` has three sections. `schemaNames` resolves name collisions,
  `freeForm` turns a property the bridge contradicts into `JsonObject`, and
  `endpointProperties` names each client property. `fullSpecBuilds` fails until every new
  collection path and collision has an entry.
- `FixtureRoundTripTest` decodes and re-encodes every recorded fixture in
  `openhue/testResources/fixtures/`. It fails on any field it loses unless
  `spec-defects.txt` lists that field. It also fails on an entry that no fixture needs.
- The `*-plugin/` modules are local Toolchain plugins. They provide `regenerate`,
  `generatedSources`, `abi`/`updateAbi`, `detekt` and `docs`. `codegen-plugin` also embeds
  `openhue/testResources/` as Kotlin constants, because tests cannot read files on the iOS
  simulator.

## Compiler constraints

- Library modules use `explicitApi: strict` and `-Xreturn-value-checker=full`. Warnings are errors
  on each leaf platform. Never set `allWarningsAsErrors` for the whole module: it breaks `publish`.
- JVM and Android tests run on a Kotlin 2.4 stdlib, so library code must not use 2.5-only stdlib
  APIs.
- The Kotlin and kotlinx.serialization versions live in `common.module-template.yaml`. The Kotlin
  version must move with the `kotlin` key in `libs.versions.toml`; serialization libraries come
  from `$kotlin.serialization.*` and need no catalog entry.
- detekt analyzes only JVM main sources and does not load compiler plugins. In `openhue`,
  generated `Foo.serializer()` calls stay unresolved; use `serializer<Foo>()` where detekt needs
  to resolve the surrounding call.

## Generated code

- `openhue/src/generated/` is generator output. Never edit it by hand.
- Change `codegen/` or `codegen/naming-overrides.yaml`, run `./kotlin do regenerate`, and commit
  the result with the generator change.
- Spec gaps are worked around in generator config, never in generated files. Record them in
  `docs/spec-defects.md` and `openhue/testResources/spec-defects.txt`.

## Tests

- Each test names, in a comment, the regression it catches.
- Expected values come from the spec, the design or recorded bridge JSON, never from running the
  code under test.
- Live tests run only with `OPENHUE_LIVE=1` (`eval "$(scripts/live-env.sh)"`). They must never
  make a visible change in a home: never switch a light on or change what a person can see.
- Never commit bridge ids, IP addresses, app keys or client keys. Fixtures are sanitized by
  `./kotlin run -m cli -- record`. Run `scripts/scan-secrets.sh` before any push; it must be
  clean.

## Spec bumps

Replacing `spec/openhue.yaml` is a multi-step change (`spec/SPEC_VERSION`, `Version.kt`, regenerate,
spec-defects, ABI baseline). Follow `CONTRIBUTING.md` → Generated code.

## Commits and pull requests

Conventional Commits (`feat:`, `fix:`, `docs:`, `test:`, `build:`, `ci:`, `refactor:`,
`chore:`). One change per commit, with regenerated code and `api/` baseline updates in the commit
that caused them. Add a `CHANGELOG.md` line under Unreleased for user-visible
changes.

Add no attribution to commits or pull requests: no `Co-Authored-By` or `Claude-Session` trailers, no
"Generated with Claude Code" footer, no "Requested by" line. Fill in only the headings of
`.github/pull_request_template.md`.

## Where things live

- Scope, non-goals and invariants: `CONTRIBUTING.md` → Scope
- Spec defects: `docs/spec-defects.md`
- Developer guide: `CONTRIBUTING.md`
