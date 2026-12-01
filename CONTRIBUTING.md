# Contributing to OpenHue KMP

Bug reports, fixes and improvements are welcome. Open an issue first for anything larger than a
small fix, so the approach can be agreed before you write code.

## Scope

Out of scope: CLIP v1, the Hue Remote (cloud) API, browser
targets (browsers cannot trust the Hue private CA), `x64` Apple targets and a Swift-facing API.

Changes that are never accepted:

- A trust-all TLS mode, or skipping the bridge-id check by default.
- One unknown value from a newer bridge failing a whole response.
- Hand edits to generated code.
- Generator naming noise (`LightGetAllOfDimming`, `GetLights200Response`, `Foo1`) in the public
  API.
- A key in a log line, an exception message or `toString`, or a credential store that falls back
  to weaker storage.

## Prerequisites

- JDK 25 as `JAVA_HOME`. The Toolchain compiles with JDK 25, targeting Java 17 bytecode, and rejects
  a `JAVA_HOME` of another major version before trying to download one.
- The Android SDK, with `ANDROID_HOME` set.
- A Mac with Xcode for the Apple targets (`iosArm64`, `iosSimulatorArm64`, `macosArm64`). Run
  `sudo xcodebuild -runFirstLaunch` once after installing or updating Xcode.
- Docker, for `scripts/format.sh`.

The project builds with the JetBrains [Kotlin Toolchain](https://kotlin-toolchain.org), not
Gradle. The `./kotlin` wrapper downloads the pinned Toolchain on first use. Set
`KOTLIN_CLI_NO_WELCOME_BANNER=1` to silence the first-run banner.

## Project layout

`openhue`, `openhue-credentials` and `openhue-testing` are the core. `openhue-entertainment`,
`openhue-mcp` and `openhue-syncbox` are experimental, optional modules: the first two depend only on
`openhue`, and `openhue-syncbox` on nothing in this repository. To detach one,
remove it from `scripts/library-modules.sh` (build, release, publishing and `mac-check.sh`) and
from `project.yaml`, and drop the dependents: `samples/cli` uses `openhue-entertainment` and
`openhue-syncbox`, and `openhue-mcp-server` uses `openhue-mcp`.

| Path | What it is |
|---|---|
| `openhue/` | The library (`io.openhue:openhue-kmp`): generated models and endpoints, `HueClient`, TLS trust, discovery, pairing, events, `HueHome`, `HueColor`, `lightPut` / `groupedLightPut`. |
| `openhue/src/generated/` | Generator output, committed. Never edit by hand. |
| `openhue/api/` | Public ABI baseline (`openhue.api` for the JVM, `openhue.klib.api` for the Apple klibs). |
| `openhue/testResources/` | Recorded bridge fixtures, synthetic TLS certificates and `spec-defects.txt`. |
| `openhue-credentials/` | Secure credential stores (`io.openhue:openhue-kmp-credentials`): Android Keystore, Apple Keychain, owner-only file on the JVM. |
| `openhue-entertainment/` | Entertainment API streaming (`io.openhue:openhue-kmp-entertainment`): HueStream frames, the stream session and a DTLS 1.2 PSK client in common code. Its JVM tests interoperate with a Bouncy Castle DTLS server. |
| `openhue-mcp/` | An MCP server over `HueClient` (`io.openhue:openhue-kmp-mcp`), on the MCP Kotlin SDK. JVM, Android and macOS only: the SDK's server has no iOS targets. |
| `openhue-syncbox/` | A client for the Hue HDMI Sync Box's local API (`io.openhue:openhue-kmp-syncbox`): registration, state, mode, input and area selection on JVM, Android, iOS and macOS. Registration, `state()` and execution updates are verified on HSB2 firmware `3.6.0`; `selectHueArea` and `withSyncPaused` area release remain unverified. |
| `openhue-mcp-server/` | The runnable MCP server (stdio, or Streamable HTTP on 127.0.0.1), shipped as an executable jar. |
| `openhue-testing/` | `FakeHueBridge` and `verifyCredentialStoreContract` (`io.openhue:openhue-kmp-testing`), with its own `api/` baseline. |
| `codegen/` | The generator (swagger-parser and KotlinPoet) and `naming-overrides.yaml`. |
| `codegen-plugin/` | Toolchain plugin: `regenerate`, the `generatedSources` check and embedded test data. |
| `abi-plugin/` | Toolchain plugin: the `abi` check and `updateAbi`. |
| `detekt-plugin/` | Toolchain plugin: the `detekt` check and `updateDetektBaseline`. |
| `docs-plugin/` | Toolchain plugin: the `docs` command (Dokka). |
| `config/detekt/` | detekt configuration. |
| `library.module-template.yaml` | Settings every published library module shares: explicit API, serialization, `minSdk`, per-platform `-Werror` and the `abi` check. |
| `libs.versions.toml` | Library versions. Kotlin and kotlinx.serialization versions live in `common.module-template.yaml`. |
| `samples/cli/` | A JVM command-line client, used for live bridge/Sync Box testing, fixture recording and streaming to an entertainment area. |
| `samples/android/` | An Android app that checks bridge TLS trust on a real device. |
| `spec/` | The vendored openhue-api spec and `SPEC_VERSION`. |
| `scripts/` | `library-modules.sh`, `mac-check.sh`, `live-env.sh`, `format.sh`, `scan-secrets.sh` and `gen-test-certs.sh`. |
| `docs/` | `spec-defects.md`: where real bridges differ from the spec. |

## Everyday commands

```sh
./kotlin build                          # all modules; Apple targets only on a Mac
./kotlin test -m openhue -p jvm         # one module, one platform
./kotlin check                          # everything CI checks
./kotlin run -m cli -- discover         # the CLI sample
./kotlin publish mavenLocal $(scripts/library-modules.sh)
```

On Linux, `build` skips the Apple targets without a warning. `scripts/mac-check.sh <kotlin args...>`
copies the working tree to a Mac over ssh (host `macbook`, or `MAC_HOST`) and runs `./kotlin` there:

```sh
scripts/mac-check.sh test -m openhue -p macosArm64
scripts/mac-check.sh check
```

It exits 3 with `XCODE_FIRST_LAUNCH_REQUIRED` until `sudo xcodebuild -runFirstLaunch` has run on
the Mac.

## What `./kotlin check` runs

| Check | What it verifies |
|---|---|
| `tests` | The test suites of every module, on every platform the host can build. |
| `generatedSources` | `openhue/src/generated/` matches what the generator produces from the spec. |
| `abi` | The public ABI matches each published module's `api/` directory. |
| `detekt` | Static analysis, with no baseline. |

Run one check with `./kotlin check <name>` and skip one with `-s <name>`.

## Code style

Code follows the Kotlin official style with a 120-column limit, as set in `.editorconfig`.
`scripts/format.sh` formats the sources with the IntelliJ headless formatter in Docker:

```sh
scripts/format.sh           # rewrite files in place
scripts/format.sh --check   # report unformatted files without changing them
```

The compiler runs with `-Xreturn-value-checker=full`, and the library modules treat warnings as
errors on every platform.

detekt runs with no baseline. Fix a finding, or, when the code is right as written, suppress it at
the site with `@Suppress("<Rule>")` and a one-line reason. Set `DETEKT_DEBUG=1` to pass `--debug`
to detekt.

## API docs

```sh
./kotlin do docs
```

Dokka writes one HTML reference per published library module to `build/dokka/html/<module>/`.

## Generated code

Generated code lives in `openhue/src/generated/` and is committed, so a spec bump shows up as a
reviewable diff. Never edit it by hand. Change `codegen/` or `codegen/naming-overrides.yaml`,
then regenerate:

```sh
./kotlin do regenerate
```

The `generatedSources` check fails when the committed output differs from the generator's.

To move to a new openhue-api release:

1. Replace `spec/openhue.yaml` with the `openhue.yaml` asset of the release
   (`https://github.com/openhue/openhue-api/releases/download/<version>/openhue.yaml`). To take
   openhue-api `main` before a release, run `npx @redocly/cli bundle src/main.yaml -o openhue.yaml`
   in a checkout at that commit (the release asset is that bundle) and use the version
   `<last release>+<short sha>`.
2. Write the version to `spec/SPEC_VERSION` and to `SPEC_VERSION` in
   `openhue/src/io/openhue/kmp/Version.kt`.
3. Run `./kotlin do regenerate`, then `./kotlin check`.
4. Update `docs/spec-defects.md` and `openhue/testResources/spec-defects.txt` for fields the new
   spec adds or still lacks.
5. Update the ABI baseline (below).

## ABI baseline

Any change to the public API changes the baseline in each published module's `api/` directory.
The klib half reads release klibs, which only build on a Mac:

```sh
scripts/mac-check.sh build $(scripts/library-modules.sh) -v release
scripts/mac-check.sh do updateAbi
```

A run whose arguments contain `updateAbi` syncs each published module's `api/` directory back from
the Mac.
Commit the baseline with the change that caused it.

## Live tests

Tests against a real bridge run only with `OPENHUE_LIVE=1` and the bridge variables.
`scripts/live-env.sh` reads them from `~/.config/openhue-kmp/bridge.json` (or
`OPENHUE_BRIDGE_JSON`), a JSON object with `host`, `bridgeId`, `appKey` and an optional `clientKey`.
You write it by hand. Without it, the script falls back to the credential store that
`./kotlin run -m cli -- pair` fills (`$XDG_CONFIG_HOME/openhue-kmp/credentials.json`) when that
holds exactly one bridge:

```sh
eval "$(scripts/live-env.sh)"
./kotlin test -m openhue -p jvm
OPENHUE_LIVE=1 scripts/mac-check.sh test -m openhue -p macosArm64
```

Each live test prints a `LIVE-<NAME>-OK` line. Live tests must never make a visible change in a
home: none of them switches a light on, and the event test only nudges the brightness of a light
that is off and restores it.

Streaming changes what the lights show, so it has no live test. Check it by hand against an
entertainment area in a room where that is fine: `./kotlin run -m cli -- stream "<area name>" 5`.
`live-env.sh` also exports `OPENHUE_CLIENT_KEY` when `bridge.json` holds a `clientKey`.

Android tests run on the host JVM, so TLS on a device is checked with `samples/android`. It needs
no app key. Install it, launch it with the bridge's address and id, and read logcat:

```sh
./kotlin run -m android -d <adb device id>
adb shell am start -S -n io.openhue.kmp.sample/.MainActivity --es host <bridge ip> --es bridgeId <bridge id>
adb logcat -s openhue-live
```

It prints `LIVE-ANDROID-OK` when the chain-only id lookup matches, a pinned client completes the
handshake, and a client pinned to a different bridge id is rejected during the handshake.

Never commit a bridge id, IP address, app key or client key. `./kotlin run -m cli -- record <outDir>`
writes sanitized fixtures for `openhue/testResources/fixtures/`.

## Writing tests

- Each test names, in a comment, the regression it catches that no other test does.
- Expected values come from the spec, the design or recorded bridge JSON, never from running the
  code under test.
- Unknown-value fixtures (a new enum value, a new resource type, a missing required field) are
  written from the spec.
- Generator behavior is tested in `codegen/test/` on small spec fragments, not by editing
  generated code.

## Secrets

Real bridge ids, IP addresses, MAC addresses and keys never go into the repository. Tests and
fixtures use the synthetic id `0017880000abcdef` and addresses from `192.0.2.0/24`.

`scripts/scan-secrets.sh` is the gate before any push. It reads your real values from
`~/.config/openhue-kmp/bridge.json` and scans the working tree, every ref, the stash and every
worktree for them, and for any real-looking Hue bridge id, MAC address or key. It prints where a
match is, never the match itself. In CI, where there is no `bridge.json`, run it with
`--no-bridge-json`.

In CI, pass keys only as secrets, and mask any value derived from one with
`echo "::add-mask::$value"` before it can reach a log. Once the repository is public, turn on
GitHub secret scanning with push protection.

## Updating dependencies

Library versions live in `libs.versions.toml`. The Kotlin and kotlinx.serialization versions live
in `common.module-template.yaml`. Renovate opens pull requests for both, and for the GitHub
Actions pins.

The project tracks Kotlin dev builds from the Toolchain's default bootstrap repository
(`https://packages.jetbrains.team/maven/p/kt/bootstrap`), so no environment override is needed. A
build that only exists on Kotlin's `dev` channel needs `KOTLIN_TOOLCHAIN_KT_BOOTSTRAP_REPOSITORY_URL`
pointed there, which every developer and CI run would have to set, so it is not used.

Update the Toolchain wrapper by hand, since it pins a checksum:

```sh
./kotlin update --dev
```

## Commits and pull requests

- Use [Conventional Commits](https://www.conventionalcommits.org): `feat:`, `fix:`, `docs:`,
  `test:`, `build:`, `ci:`, `refactor:`, `chore:`.
- Keep each commit to one change, with generated code and ABI updates in the commit that caused
  them.
- Before opening a pull request, run `./kotlin check` and `scripts/format.sh --check`, and add a
  line to `CHANGELOG.md` under Unreleased for any user-visible change.

## Known Toolchain issues

- `allWarningsAsErrors` set module-wide breaks `publish`, so it is set per leaf platform: shared
  metadata compiles get a `-no-endorsed-libs` warning, still passed on Toolchain `main`.
- Kotlin `-dev-` builds are not on Maven Central. Move to a stable release before the first
  Central release, or consumers cannot resolve the published POMs.
- JVM and Android tests run on the Toolchain's Kotlin 2.4 stdlib, so library code avoids
  2.5-only stdlib APIs.
- Tests cannot read files on the iOS simulator, so `codegen-plugin` embeds
  `openhue/testResources/` as Kotlin constants.
- On Linux, `build` skips Apple targets without a warning.
- The klib half of the `abi` check reads release klibs: run `build -v release` on the Mac first.
  It finds them under the internal `build/tasks/_<module>_compile<Target>Release` directories,
  since plugins can reference only JVM artifacts, so a Toolchain update can move them.
- Plugins see only a module's common settings, and `module.compileClasspath` leaves out sibling
  modules: detekt and Dokka take those jars through `localJars`. `kotlin.languageVersion` is
  `null` unless set, so detekt's `--language-version` is written in `detekt-plugin`.
- The Mac needs Xcode's first-launch setup before any Apple build.
- detekt analyzes only JVM main sources, and it does not load compiler plugins, so in `openhue`
  calls to generated `serializer()` functions stay unresolved and type-aware rules are weaker.
- Dokka renders Android and Apple platform types unresolved, and the published javadoc jars
  are empty; the HTML from `./kotlin do docs` is the reference.
