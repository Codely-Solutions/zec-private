"""Unfunded, disposable mainnet observation on a hosted debug emulator."""
import hashlib
import os
from pathlib import Path
import re
import tempfile
import zipfile

from emulator_session import EmulatorSession, prepare_image

PACKAGE = 'com.personal.zecprivate.foss.debug'
RUNNER = PACKAGE + '.test/co.electriccoin.zcash.test.ZcashUiTestRunner'
CLASS = 'co.electriccoin.zcash.app.MainnetObservation'


def verify(output, stage):
    steps = re.findall(rb'^INSTRUMENTATION_STATUS: observation=(foreground|wallet|engine|scanned_\d+|rotated|unfunded)\r?$',
                       output, re.M)
    print(stage, ' '.join(step.decode() for step in steps), flush=True)
    if len(steps) != 6 or steps[:3] != [b'foreground', b'wallet', b'engine'] or (
            steps[4:] != [b'rotated', b'unfunded'] or not steps[3].startswith(b'scanned_')
            or b'OK (1 test)' not in output or not output.rstrip().endswith(b'INSTRUMENTATION_CODE: -1')):
        raise RuntimeError('Incomplete mainnet observation')
    height = int(steps[3][8:])
    if height <= 3685000:
        raise RuntimeError('No post-activation scan')
    return height


def decoder_result(output):
    results = re.findall(rb'^INSTRUMENTATION_STATUS: observation=decode_([567])_(ok|error_[A-Za-z0-9]{1,80})\r?$',
                         output, re.M)
    markers = re.findall(rb'^INSTRUMENTATION_STATUS: observation=(foreground|wallet|engine|scanned_[0-9]+|rotated|unfunded|backend|method|(?:asset|invoke|identity)_[567]|failure_[A-Za-z0-9]{1,80})\r?$', output, re.M)
    print('decode stages', markers, flush=True)
    print('public formats', results, flush=True)
    if results != [(str(n).encode(), b'ok') for n in (5, 6, 7)]:
        raise RuntimeError('Full decoding incomplete')


def verify_restarted_history(output):
    versions = re.findall(rb'^INSTRUMENTATION_STATUS: observation=absent_([567])\r?$', output, re.M)
    if versions != [b'5', b'6', b'7']:
        raise RuntimeError('Incomplete post-restart wallet history check')


def main():
    if os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted' or os.environ.get('GITHUB_REF') != 'refs/heads/main':
        raise RuntimeError('Requires an isolated hosted main job')
    with tempfile.TemporaryDirectory(dir=os.environ['RUNNER_TEMP']) as temp:
        root = Path(temp)
        os.environ['CODEX_GUARD_OUTPUT'] = temp
        image = prepare_image(root / 'image-input', environ={})
        os.environ['CODEX_EMULATOR_IMAGE'] = str(image)
        with EmulatorSession(root / 'session', guest_memory=3072) as guest:
            for prefix in ('', 'androidTest/'):
                apk, = Path('app/build/outputs/apk', prefix, 'zcashmainnetFoss/debug').glob('*.apk')
                print(apk.name, hashlib.sha256(apk.read_bytes()).hexdigest(), flush=True)
                guest.adb('install', '-t', str(apk.resolve()), timeout=90)
            decode = os.environ.get('OBSERVE_DECODER', 'false')
            if decode == 'true':
                with zipfile.ZipFile(apk) as tests:
                    for version in (5, 6, 7):
                        for suffix in ('', '.id'):
                            if tests.getinfo(f'assets/nu8-{version}{suffix}').file_size == 0:
                                raise RuntimeError('Empty fixture')
            for stage in ('cross', 'restart'):
                if stage == 'restart':
                    guest.adb('shell', 'am', 'force-stop', PACKAGE)
                result = guest.adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', CLASS,
                                   '-e', 'stage', stage, '-e', 'decode', decode, RUNNER, timeout=645, check=False)
                if decode == 'true':
                    if stage == 'cross':
                        try:
                            decoder_result(result.stdout)
                            decoded = True
                        except RuntimeError:
                            # Even a partial decode can write wallet state. Check it after restart.
                            decoded = False
                    else:
                        verify_restarted_history(result.stdout)
                height = verify(result.stdout, stage)
                result.check_returncode()
                if stage == 'cross':
                    original = height
                elif height < original:
                    raise RuntimeError('Scan regressed on restart')
            if decode == 'true' and not decoded:
                raise RuntimeError('Full decoding incomplete')


if __name__ == '__main__':
    main()
