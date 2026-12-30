# Bounded local development

Use [dev_session.py](dev_session.py) for related compilation/unit checks, with the existing Windows resource guard and [development-policy.json](development-policy.json). Keep a source checkout, Gradle project cache and incremental outputs at stable paths until the bounded session ends. SDK/JDK/dependency caches remain managed separately. Release preparation continues to use the release workflow.

If another task holds the guard lock, the runner waits up to 90 seconds for admission. For longer shared builds, pass `--wait-for-slot` to allow up to 15 minutes instead. The selected limit also applies when retiring the archived receipt. The build time limit stays unchanged. An admitted operation never restarts automatically. Interrupted jobs and configuration drift still require reconciliation.

## Run related checks

For lint or Guava dependency changes, include `:checkDebugToolDependencies` and the `.private/check-tool-dependencies.gradle` init script. It checks the selected lint tools against the buildscript lock and affected Android library and test paths against `GUAVA_VERSION`.

Write one task-owned manifest. `source` is an absolute repository path; each operation selects a full committed source SHA. Parameters are non-secret development inputs. For a change headed to release, include release-scoped Detekt alongside the first focused JVM tests in one Gradle invocation, before preview builds or hosted dispatch. Use the same release analysis script as hosted preflight. Example structure:

```json
{
  "source": "D:/Data/Crypto/zec-private/source",
  "seconds": 1700,
  "idle_seconds": 300,
  "operations": [{
    "source": "FULL_40_CHARACTER_COMMIT_SHA",
    "seconds": 600,
    "config": {
      "tasks": [":detektAll", ":ui-lib:testZcashmainnetFossDebugUnitTest"],
      "tests": ["co.electriccoin.zcash.ui.common.model.RecipientAddressPolicyTest"],
      "init_scripts": [".private/release-analysis.gradle", ".private/tor-ui-abi.gradle", ".private/robolectric-ci.gradle"]
    }
  }]
}
```

Run with the managed Python interpreter (or `python3` where configured):

```text
python3 -B .private/dev_session.py TASK/inputs.json --evidence TASK/checks
```

The evidence directory must be new. For multiplatform reports, request `:receive-ui-lib:testAndroidHostTest` or the `jvmTest` task of the affected configuration, crash, preference or spackle module. See `JVM_SUITES` in the runner for task paths. Debug build tasks, unit tests and `:detektAll` analysis are accepted. The helper cannot assemble or sign production releases. `tests` filters apply to each explicitly requested JVM test task, directly after its task name; analysis and assembly tasks receive none. The runner serializes tests paired with mainnet FOSS debug assembly to limit peak memory. Focused tests in one module without assembly can use two workers. For production Detekt scope, include `.private/release-analysis.gradle`. Optional `jdk`, `sdk` and `gradle_home` paths select existing reviewed installations. `--policy` selects a reviewed guard override; the project default caps memory at 8 GiB and transient storage at 18 GiB. Admission still checks host headroom.

For checks added while editing, set an absolute task-owned `inbox`. Atomically rename a complete operation JSON to `0001.json`, `0002.json`, etc., counting initial operations too. Pin a new commit for each source change. `finish.json` ends an idle session; the idle and total deadlines also end it. One controller owns each session.

Each operation records source, configuration, tool bindings and task outcomes. Accepted builds retain JUnit reports only from requested tasks. Check Gradle outcomes for reused results. A failure ends the session. Keep the original log and fresh timing data. On a failed JVM task, the local receipt can include up to eight assertion or error messages from new or changed reports under `test_failures`. These are private diagnostic hints. Failed runs retain no XML and provide no passing evidence. Correct the failure before starting another session. Verify and archive completed receipts locally before retiring their shared ledger entry.

For a synthetic UI preview, add `.private/style-comparison/include.gradle` to `init_scripts`, put `:app:assembleZcashmainnetFossDebug` last in `tasks`, and set `"export_preview": true` in that operation's config. Run the focused release tests and Detekt first in this same invocation when their inputs permit. Use a fresh output directory. Before [capture](UI-REVIEW.md), require accepted operation and verified guard receipts, matching source and configuration, and the numbered APK's SHA-256 matching `preview_sha256`. Allow up to 300 MiB for that APK. Retire it after the last capture. This debug host is for inspection only.

For screen behavior, start with JVM ViewModel and mapper tests using the real state-building code, mocked I/O and virtual coroutine time. Exercise saved/loading, success, error, retry, cancellation and navigation where the screen supports them. Keep the decoder and resolver real when testing a provider boundary. Use representative catalog entries together, including coexisting aliases and exact IDs, changed or missing entries and genuine ambiguity. Mocking the resolver's answer cannot validate its mapping. Keep sanitized public contract fixtures beside the affected tests and record which live response shape informed them.

The existing session's `tests` filter can select `*VMTest` and `*MapperTest` for a broader screen-state pass without emulator startup. Add the affected adapter/use-case classes to cover the data path into those screens. The complete `ui-lib` release JVM suite runs in [release_checks.sh](release_checks.sh); controller preflight tests cover the release machinery. The [coverage inventory](core-coverage.md#fast-screen-and-provider-checks) records what these checks establish and the remaining gaps. Render changed layouts through the existing capture path after the state checks pass.

For catalog identity, units or detail recovery changes, select `*SwapCatalog*Test`, `*SwapDetailVMTest` and `*TransactionDetailVMTest` in that JVM task. These cases cover the full selectable catalog with fixed public metadata, synthetic amounts, real mapping/state code and mocked external I/O. They make no live API requests. Add the existing affected recipient, quote and status classes when changing their shared boundaries.

The [frozen catalog fixture](../ui-lib/src/test/resources/swap-catalog.json) contains only public asset IDs, symbols, networks, decimals and contracts. `SwapCatalogContractTest` requires it to match every curated wallet pair and validates each entry against the production market identity map. A changed catalog or identity requires reviewing the fixture against authoritative metadata and the existing live catalog drift check; preserve both the decoder cases and the fixture's independence from the runtime map. The [coverage inventory](core-coverage.md#fast-screen-and-provider-checks) distinguishes the per-asset matrix from representative status and precision cases. Keep live source freshness, routing and settlement acceptance separate.

For an explicit dependency-checksum bootstrap, set `config.write_verification_metadata` to `["sha256"]`. The controller passes Gradle's generation flag before startup, copies the resulting `gradle/verification-metadata.xml` into that operation's evidence directory with its SHA-256, and restores the checkout's original metadata bytes or original absence before the next operation. Metadata input and export are capped at 4 MiB. Review the exported XML and provenance before committing it. Normal validation omits this option and uses strict verification from the committed metadata. Generated checksums record the resolved bytes; independently establish publisher provenance for critical artifacts. For verification failures, use `-Dorg.gradle.dependency.verification.console=verbose` or retain Gradle's HTML report before teardown. See [Gradle dependency verification](https://docs.gradle.org/current/userguide/securing_dependencies.html).

For a cold CI metadata proposal, manually dispatch the existing `toolchain-review.yml` with `metadata_proposal=true`. Its default remains the strict configuration/resource-tool smoke. The opt-in mode runs Gradle's `dependencies` reports across retained projects and a representative library resource compilation (including host-specific AAPT2) with `--write-verification-metadata sha256 --refresh-dependencies`; it performs no app assembly, test, signing or acceptance task. The three-day artifact contains proposed XML (at most 4 MiB), source/run/hash/exit identities, a resolution-failure line count, up to 64 KiB of failure lines and the final 64 KiB of the log. Check the exit code and resolution diagnostics, review the XML diff and publisher provenance, then apply reviewed additions and rerun strict validation. Gradle may omit detached configurations created only during task execution; this proposal does not establish complete build coverage or acceptance. See [Gradle's generation and review limits](https://docs.gradle.org/current/userguide/dependency_verification.html).

All checkout/build/guest scratch is removed when its guard ends. There is no long-lived daemon or cross-session workspace store. On pause, finish the session and retain only named offline artifacts/evidence; the next session recreates missing state.

## Kotlin plugin resolution

Plugin classpaths have their own repositories. Root, `buildSrc`, convention-build and bridge settings route the exact `org.jetbrains.kotlin` implementation group to Maven Central. Plugin marker groups retain the Portal and their existing checksum pins. Keep these scopes distinct when changing repositories; marker POMs can differ between publishers.

The emulator and quote bridge use [gradle_resolution.py](gradle_resolution.py). On a known Kotlin configuration miss, it checks exact committed coordinates, confirms POM availability and verifies the pinned POM or Gradle module metadata from Central, then refreshes the original command once. Healthy commands run Gradle once. Task, checksum, lock, unknown-coordinate, offline and mixed transport failures retain their failure. Keep dependency verification, command options and immutable artifact bindings intact.

The [production release checks](release_checks.sh) stage the pinned SDK 28 and 34 Robolectric test JARs and the native test runtime before Gradle starts. A public transport failure may use the [Maven Central mirror listed by Apache](https://maven.apache.org/repository/) with the same SHA-256 pins. A digest mismatch stops the job. Robolectric reads the staged SDK JARs offline. Gradle resolves only the exact staged native module from that temporary repository and independently verifies it in strict mode. Keep the stage pins in sync with the reviewed Robolectric and Android test configuration.

Hosted preflight and the production and testnet APK producers retry their original strict Gradle command after 30 seconds when Maven Central returns HTTP 429 for a single checksum-pinned Kotlin metadata coordinate during classpath configuration before any task starts. Each command allows up to three retries, one per distinct coordinate. A repeated coordinate or an independent error stops recovery. The emulator and quote bridge use the same rate-limit policy and retain their separate missing-metadata recovery. Preserve lockfiles, repositories, verification pins, and the original Gradle arguments. Keep other errors in the failing stage's diagnostics.

The quote bridge can report a pinned Kotlin rate limit under an unrelated dependency whose repository was disabled. Confirm that the HTTP 429 belongs to that dependency's nested repository cause. An independent sibling failure leaves the original result unchanged. For a controller whose canonical verification metadata predates the bridge pin, the bridge command can also retry the exact Central POM for `org.jetbrains.kotlin:kotlin-gradle-plugin:2.2.10` under the `UiBridge` root classpath failure. Central and the managed cache yielded SHA-256 `2efac5be4709583777b2505ea2603ba8e1d7bcf9fa633f2ed7054d6511b1c4a5` for that POM, and the POM matched the published SHA-1 sidecar. The guard uses the exact URL to admit a retry. Gradle still resolves and verifies dependencies under its original command and verification metadata.

For this boundary, dispatch `toolchain-review.yml` with `resolution_probe=true`. It runs the normal root configuration/resource check, standalone included-build/bridge configuration and a loopback Maven fixture. The root composite uses the checked-in verification file; standalone checks establish configuration only. The fixture records whether Gradle retains a miss or re-fetches it, rejects an invalid checksum, and removes its server and disposable state. It assembles no app APK and uses no signing or wallet credentials. [Gradle cache semantics](https://docs.gradle.org/current/userguide/dependency_caching.html) explain why repository identities and missing entries matter. Diagnose a failed probe before another run.

## Reuse artifacts and guest state

Use [prepared_apks.py](prepared_apks.py) for verified original/prepared APK identities and [UI review](UI-REVIEW.md) for capture-specific setup. For a prepared receipt retained by its registered consumer, set `CODEX_EMULATOR_PREPARED_RECEIPT` to its absolute path and `CODEX_EMULATOR_PREPARED_SHA256` to its verified digest. The runner checks the entire manifest binding, original/prepared hashes, payload preservation, ABI and test-signing compatibility before reuse. Keep the manifest unchanged while reusing that receipt; changed configuration needs fresh preparation. Keep the current candidate and required baseline until their final capture/acceptance consumer ends, then retire the binaries and preserve immutable evidence separately.

Use one existing `EmulatorSession` for compatible scenes/actions. Keep clean-wallet, recovery, network and identity boundaries explicit. Close guest/private ADB at session end or pause. The [two-worker runner](emulator-batch.md) remains available for independent required scenarios; shared state is not a reason to combine dependent or incompatible wallets.

The shared guard remains authoritative for job limits, ownership and teardown. App-managed tool services outside its process tree require their owning tool's supported release mechanism. Preserve and report unassigned services; a process name or timestamp alone does not establish ownership.
