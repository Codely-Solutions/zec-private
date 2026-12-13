#!/usr/bin/env bash
# Check a hosted Android guest with an optional verified testnet pair.
set -euo pipefail
provision_stage=emulator_runtime
report_failed_provisioning() {
  if [[ -n "${ZEC_HOSTED_CORE_DIR:-}" && -n "$provision_stage" ]]; then
    printf 'Hosted wallet provisioning stopped at %s, claim state no-POST\n' "$provision_stage"
  fi
}
trap report_failed_provisioning ERR
test -c /dev/kvm
sudo setfacl -m "u:$(id -un):rw" /dev/kvm
if [[ ! -x "$ANDROID_HOME/emulator/emulator" ]]; then
  timeout 180 "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install emulator
fi
"$ANDROID_HOME/emulator/emulator" -accel-check
sed -n '/^Pkg.Revision/p' "$ANDROID_HOME/emulator/source.properties"
scratch=$(mktemp -d "$RUNNER_TEMP/zec-hosted-probe.XXXXXX")
namespace="zec-probe-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
created=false
stop_owned_processes() {
  local pids signal
  for signal in TERM KILL; do
    pids=$(sudo ip netns pids "$namespace")
    [[ -n "$pids" ]] || return 0
    echo "Stopping remaining processes in the probe namespace ($signal)."
    printf '%s\n' "$pids" | xargs -r ps -o pid=,stat=,comm= -p || true
    printf '%s\n' "$pids" | xargs -r sudo kill "-$signal" || true
    sleep 1
  done
  [[ -z "$(sudo ip netns pids "$namespace")" ]]
}
cleanup() {
  if "$created"; then
    stop_owned_processes || true
    sudo ip netns del "$namespace"
  fi
  case "$scratch" in "$RUNNER_TEMP"/zec-hosted-probe.*) rm -rf -- "$scratch" ;; *) exit 1 ;; esac
}
trap cleanup EXIT
provision_stage=emulator_image
image=$(PYTHONPATH=.private python3 -B -c 'import sys; from emulator_session import prepare_image; print(prepare_image(sys.argv[1], environ={}))' "$scratch/image-input" | tail -n1)
test -f "$image/system.img"
transport=${ZEC_HOSTED_TRANSPORT_PROBE:-false}
preclaim=${ZEC_HOSTED_PRECLAIM_PROBE:-false}
quotes=${ZEC_HOSTED_QUOTE_DIR:-}
core=${ZEC_HOSTED_CORE_DIR:-}
execution=()
if [[ "$transport" == true || "$preclaim" == true || -n "$quotes" || -n "$core" ]]; then
  # Live work uses an ephemeral hosted VM and the maintained app Tor scenarios.
  [[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]
  [[ "$transport" != true || -n "${ZEC_HOSTED_FIXTURE_DIR:-}" ]]
  [[ "$transport" != true || -z "$quotes" ]]
  [[ "$preclaim" != true || ( -z "$quotes" && -n "${ZEC_HOSTED_FIXTURE_DIR:-}" ) ]]
  [[ -z "$core" || ( "$transport" == false && "$preclaim" == false && -z "$quotes" && -n "${ZEC_HOSTED_FIXTURE_DIR:-}" ) ]]
else
  sudo ip netns add "$namespace"
  created=true
  sudo ip netns exec "$namespace" ip link set lo up
  test -z "$(sudo ip -n "$namespace" route show default)"
  test -z "$(sudo ip -n "$namespace" -6 route show default)"
  execution=(sudo ip netns exec "$namespace" runuser -u "$(id -un)" --)
fi
provision_stage=
"${execution[@]}" env \
  ANDROID_HOME="$ANDROID_HOME" JAVA_HOME="${JAVA_HOME:-/usr}" CODEX_GUARD_OUTPUT="$scratch" CODEX_EMULATOR_IMAGE="$image" \
  ZEC_HOSTED_FIXTURE_DIR="${ZEC_HOSTED_FIXTURE_DIR:-}" ZEC_HOSTED_TRANSPORT_PROBE="$transport" \
  ZEC_HOSTED_PRECLAIM_PROBE="$preclaim" \
  ZEC_HOSTED_QUOTE_DIR="$quotes" ZEC_HOSTED_CORE_DIR="$core" \
  PYTHONPATH=.private python3 -B - <<'PY'
from contextlib import ExitStack
import os
from pathlib import Path
from emulator_session import EmulatorSession, SDK

root = Path(os.environ['CODEX_GUARD_OUTPUT'])
transport = os.environ['ZEC_HOSTED_TRANSPORT_PROBE'] == 'true'
preclaim = os.environ['ZEC_HOSTED_PRECLAIM_PROBE'] == 'true'
core = os.environ['ZEC_HOSTED_CORE_DIR']
with ExitStack() as guest:
    try:
        session = guest.enter_context(
            EmulatorSession(root / 'session', guest_memory=3072 if transport or preclaim or core else 1536)
        )
        assert session.adb('shell', 'getprop', 'ro.product.cpu.abi').stdout.strip() == b'x86_64'
        assert session.adb('shell', 'getprop', 'ro.build.version.sdk').stdout.strip() == b'35'
    except Exception:
        if core:
            print('Hosted wallet provisioning stopped at emulator_boot, claim state no-POST', flush=True)
        raise
    quotes = os.environ['ZEC_HOSTED_QUOTE_DIR']
    if quotes:
        from hosted_quote_probe import run as run_quotes
        run_quotes(session, root, Path(quotes))
    fixture = os.environ['ZEC_HOSTED_FIXTURE_DIR']
    if core:
        def run_wallet():
            entered = False

            def on_lifecycle_entry():
                nonlocal entered
                entered = True
                print('Hosted wallet lifecycle entered', flush=True)

            try:
                from hosted_core import run as run_core
                run_core(session, root, Path(fixture), Path(core), Path(os.environ['ZEC_CORE_RESULT']),
                         on_lifecycle_entry=on_lifecycle_entry)
            except Exception:
                if not entered:
                    print('Hosted wallet provisioning stopped at wallet_input_preparation, claim state no-POST',
                          flush=True)
                raise

        run_wallet()
    elif fixture:
        import json
        import shutil
        from core_testnet_driver import run, verify_instrumentation_pair
        from hosted_core import egress_diagnostics, instrumentation_diagnostics

        source = Path(fixture)
        binding = json.loads((source / 'fixture-binding.json').read_text())
        version = binding['version_code']
        app, test = [Path(shutil.copyfile(source / name, root / name))
                     for name in ('baseline-ui.apk', 'baseline-androidTest.apk')]
        # The private registry contains the original matching debug-signed pair.
        # A single-pair probe installs those bytes directly.
        if transport or preclaim:
            manifest = dict(input_fingerprint=None, runtime_input_fingerprint=None, build_input_fingerprint=None,
                baseline_source_sha=binding['source_sha'], build_source_sha=binding['source_sha'],
                baseline_version_code=version, candidate_version_code=version,
                baseline_apk_sha256=binding['candidate_apk_sha256'], candidate_apk_sha256=binding['candidate_apk_sha256'],
                baseline_instrumentation_apk_sha256=binding['instrumentation_apk_sha256'],
                instrumentation_apk_sha256=binding['instrumentation_apk_sha256'],
                upgradeBaselineInstrumentation=dict(source_sha=binding['source_sha'],
                                                    apk_sha256=binding['instrumentation_apk_sha256']))
            try:
                run(session.adb, root, (app, test), manifest, transport_only=True,
                    preclaim_only=preclaim and not transport, preclaim_check=preclaim,
                    repeat_cold_start=os.environ.get('ZEC_REPEAT_COLD_START') == 'true')
            except Exception:
                result_path = root / 'core-testnet-result.json'
                if result_path.is_file():
                    result = json.loads(result_path.read_text())
                    print('Hosted core stage:', result['last_stage'], result['failure']['type'], flush=True)
                    egress_diagnostics(result)
                instrumentation_diagnostics(root)
                print('Hosted emulator process exit code:', session.process.poll(), flush=True)
                # QEMU host diagnostics only. Android app logs and guest files stay private.
                lines = (root / 'session' / 'emulator.log').read_text(errors='replace').splitlines()
                for line in lines:
                    if any(word in line.lower() for word in ('gpu emulation', 'segmentation fault',
                                                             'fatal error', 'crash report')):
                        print(line[:240], flush=True)
                raise
            outcome = 'Native Tor interruption and recovery' if transport else 'Pre-claim app Tor readiness'
            print(outcome + ' passed with zero faucet claims or valid transaction submissions.')
        else:
            session.adb('install', '-r', str(app), timeout=90)
            session.adb('install', '-r', '-t', str(test), timeout=90)
            verify_instrumentation_pair(session.adb, version, binding['instrumentation_apk_sha256'])
            print('Installed verified x86_64 testnet app and instrumentation. No wallet or funds created.')
assert session.cleanup == {'emulatorExited': True, 'privatePortsClosed': True}
print('API 35 x86_64 guest stopped and closed all owned ports.')
PY
if "$created"; then
  stop_owned_processes
  sudo ip netns del "$namespace"
  created=false
  echo 'Verified that the probe namespace has no remaining processes.'
fi
