"""Keep automated update proposals bounded and separate from signing."""
from pathlib import Path
import unittest
import re
import hashlib
import os
import subprocess
import tempfile
from unittest.mock import Mock, call, patch

import gradle_resolution as resolution

ROOT=Path(__file__).resolve().parents[1]

class ToolchainPolicyTests(unittest.TestCase):
    def test_release_staging_keeps_native_runtime_pins_and_strict_exact_scope(self):
        release = (ROOT/'.private/release_checks.sh').read_text()
        stage = (ROOT/'.private/stage_robolectric_release.sh').read_text()
        resolver = (ROOT/'.private/robolectric-ci.gradle').read_text()
        verification = resolution.ET.parse(ROOT/'gradle/verification-metadata.xml')
        component = verification.find(".//{*}component[@group='org.robolectric']"
                                      "[@name='nativeruntime-dist-compat'][@version='1.0.19']")
        self.assertEqual(len(component.findall('.//{*}sha256')), 2)
        for digest in component.findall('.//{*}sha256'):
            self.assertIn(digest.get('value'), stage)
        self.assertLess(release.index('stage_robolectric_release.sh'), release.index('./gradlew'))
        self.assertIn('--dependency-verification strict', release)
        self.assertIn('repositories.exclusiveContent', resolver)
        self.assertIn("includeVersion('org.robolectric', 'nativeruntime-dist-compat', '1.0.19')", resolver)
        self.assertIn("systemProperty 'robolectric.offline', 'true'", resolver)

    def test_redirect_uses_only_the_pinned_mirror_and_verifies_the_bytes(self):
        stage = (ROOT/'.private/stage_robolectric_release.sh').read_text()
        self.assertNotIn('--location', stage)
        fetch, marker, _ = stage.partition('for version in ')
        self.assertTrue(marker)
        shell = 'bash' if os.name != 'nt' else r'C:\Program Files\Git\bin\bash.exe'
        digest = hashlib.sha256(b'reviewed').hexdigest()
        fixture = """
curl() {
  local url=${!#}
  echo "$url" >> requests
  while [[ $# -gt 0 && $1 != --output ]]; do shift; done
  printf '%s' "$bytes" > "$2"
  case "$url" in
    "$central"/*) printf '%s' "$first" ;;
    "$mirror"/*) printf 200 ;;
    *) exit 1 ;;
  esac
}
fetch test.jar ./out.jar "$expected" 64
"""
        for status, payload, success, count in [
            ('302', 'reviewed', True, 2), ('302', 'wrong', False, 2),
            ('200', 'wrong', False, 1), ('404', 'reviewed', False, 1),
        ]:
            with self.subTest(status=status, payload=payload), tempfile.TemporaryDirectory() as directory:
                result = subprocess.run([shell, '--noprofile', '--norc', '-s', '--', '.'],
                                        input=(fetch + fixture).encode(), cwd=directory,
                                        env=dict(os.environ, first=status, bytes=payload, expected=digest),
                                        capture_output=True, timeout=15)
                requests = (Path(directory)/'requests').read_text().splitlines()
                self.assertEqual(requests, ['https://repo.maven.apache.org/maven2/test.jar',
                                            'https://maven-central.storage-download.googleapis.com/maven2/test.jar'][:count])
                self.assertEqual(result.returncode == 0, success)
                self.assertEqual((Path(directory)/'out.jar').exists(), success)

    def test_hosted_release_producers_retry_only_the_strict_gradle_configuration_rate_limit(self):
        wrappers = (
            '.github/workflows/build-release.yml', '.private/release_checks.sh', '.private/build_core_pair.sh',
        )
        for path in wrappers:
            with self.subTest(path=path):
                content = (ROOT / path).read_text()
                retry_commands = content.replace('\\\n', ' ').splitlines()
                commands = [line for line in retry_commands
                            if 'python3 -B .private/gradle_resolution.py --rate-limit-only -- ' in line]
                self.assertEqual(len(commands), 1)
                self.assertIn('./gradlew', commands[0])
                self.assertIn('--dependency-verification strict', commands[0])

    def test_proposals_exclude_majors_and_runtime_dependency_sweep(self):
        config=(ROOT/'.github/dependabot.yml').read_text()
        self.assertIn('dependency-name: gradle-wrapper',config)
        self.assertEqual(config.count('version-update:semver-major'),2)
        self.assertNotIn('dependency-name: com.',config)
        self.assertIn('open-pull-requests-limit: 1',config)

    def test_hosted_tool_smoke_matches_the_actual_installers(self):
        workflows = ROOT / '.github/workflows'
        smoke = (workflows / 'toolchain-review.yml').read_text().split('  compatibility:')[0]
        self.assertIn('    permissions: {}', smoke)
        self.assertNotIn('actions/checkout', smoke)
        workflows_using_tool = {
            'actions/setup-node': {'hosted-core': 1, 'hosted-acceptance-probe': 1},
            'oras-project/setup-oras': {'hosted-core': 2, 'hosted-acceptance-probe': 1, 'preserve-hosted-fixture': 2},
        }
        for tool, uses in workflows_using_tool.items():
            pattern = rf'uses: {tool}@([a-f0-9]{{40}}).*?\n +with:\n +(?:node-)?version: (\S+)'
            expected = re.findall(pattern, smoke)
            self.assertEqual(1, len(expected))
            for wf, count in uses.items():
                text = (workflows / f'{wf}.yml').read_text()
                self.assertEqual(count, text.count(f'uses: {tool}@'), wf)
                self.assertEqual(expected * count, re.findall(pattern, text), wf)

    def test_pull_request_job_has_no_signing_or_write_credentials(self):
        workflow=(ROOT/'.github/workflows/toolchain-review.yml').read_text()
        self.assertIn('pull_request:',workflow)
        self.assertNotIn('pull_request_target:',workflow)
        self.assertNotIn('secrets.',workflow)
        self.assertNotIn('contents: write',workflow)
        self.assertNotIn('release create',workflow)
        self.assertIn('cache-read-only: true',workflow)
        self.assertIn('persist-credentials: false',workflow)

class GradleResolutionTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.metadata = Path(self.temp.name) / 'verification-metadata.xml'
        self.pom = b'pinned public fixture'
        self.digest = hashlib.sha256(self.pom).hexdigest()
        artifacts = ('kotlin-stdlib', 'kotlin-gradle-plugin-api', 'kotlin-gradle-plugins-bom')
        self.metadata.write_text('<verification-metadata><components>' + ''.join(
            f'<component group="org.jetbrains.kotlin" name="{name}" version="2.4.21">'
            f'<artifact name="{name}-2.4.21.pom"><sha256 value="{self.digest}"/></artifact></component>'
            for name in artifacts) + '</components></verification-metadata>')
        self.command = ['./gradlew', '-I', 'existing.gradle', '--dependency-verification', 'strict',
                        '--no-daemon', ':app:assembleZcashmainnetFossDebug']

    def failure(self, coordinates=('org.jetbrains.kotlin:kotlin-stdlib:2.4.21',)):
        return ("A problem occurred configuring project ':build-conventions-secant'.\n"
                "> Could not resolve all artifacts for configuration 'classpath'.\n" +
                '\n'.join('   > Could not find ' + coordinate + '.' for coordinate in coordinates))

    def execute(self, log, *, second=0, verify=True, command=None):
        runner = Mock(side_effect=[(7, log), (second, '')])
        probe = Mock(return_value=verify)
        code = resolution.run_with_recovery(command or self.command, metadata=self.metadata,
                                            runner=runner, verify=probe)
        return code, runner, probe

    def test_pinned_misses_refresh_exact_command_once_and_propagate_second_status(self):
        log = self.failure(('org.jetbrains.kotlin:kotlin-stdlib:2.4.21',
                            'org.jetbrains.kotlin:kotlin-gradle-plugins-bom:2.4.21'))
        code, runner, probe = self.execute(log, second=19)
        self.assertEqual(code, 19)
        self.assertEqual(runner.call_count, 2)
        self.assertEqual(runner.call_args.args[0], [self.command[0], '--refresh-dependencies', *self.command[1:]])
        self.assertEqual(probe.call_count, 2)
        for call in probe.call_args_list:
            self.assertEqual(call.args[1], ('pom', {self.digest}))
            self.assertLessEqual(call.args[2], 10)

    def test_ordinary_success_has_no_network_or_retry(self):
        runner, probe = Mock(return_value=(0, 'BUILD SUCCESSFUL')), Mock()
        self.assertEqual(resolution.run_with_recovery(self.command, runner=runner, verify=probe), 0)
        self.assertEqual(runner.call_count, 1)
        probe.assert_not_called()

    def rate_limit(self, url=None, status=429):
        url = url or resolution.CENTRAL + 'org/jetbrains/kotlin/kotlin-stdlib/2.4.21/kotlin-stdlib-2.4.21.pom'
        return ("* What went wrong:\n"
                "A problem occurred configuring project ':build-conventions-secant'.\n"
                "> Could not resolve all artifacts for configuration 'classpath'.\n"
                f"   > Could not GET '{url}'.\n"
                f"      > Received status code {status} from server: Synthetic HTTP error\n"
                "\n* Try:\n")

    def test_rate_limit_retries_the_same_coordinate_only_once(self):
        log = self.rate_limit()
        runner = Mock(side_effect=[(7, log), (19, log)])
        sleep, probe = Mock(), Mock()
        code = resolution.run_with_recovery(self.command, metadata=self.metadata, runner=runner,
                                            verify=probe, sleep=sleep)
        self.assertEqual(code, 19)
        self.assertEqual(runner.call_args_list, [call(self.command), call(self.command)])
        sleep.assert_called_once_with(resolution.RATE_LIMIT_BACKOFF_SECONDS)
        probe.assert_not_called()

    def test_production_timing_counts_the_actual_gradle_commands(self):
        receipt = Path(self.temp.name) / 'attempts.txt'
        second = self.rate_limit().replace('kotlin-stdlib', 'kotlin-gradle-plugin-api')
        for results in ([(0, '')], [(7, self.rate_limit()), (0, '')],
                        [(7, self.rate_limit()), (19, second), (0, '')]):
            with self.subTest(attempts=len(results)), \
                    patch.object(resolution, 'run_logged', side_effect=results) as gradle, \
                    patch.object(resolution, 'RATE_LIMIT_BACKOFF_SECONDS', 0):
                status = resolution.run_command(
                    self.command, rate_limit_only=True, attempts_file=receipt,
                )
                self.assertEqual(status, 0)
                self.assertEqual(gradle.call_args_list, [call(self.command)] * len(results))
                self.assertEqual(int(receipt.read_text(encoding='utf-8')), len(results))

    def test_rate_limit_rejects_other_hosts_missing_pins_mixed_failures_and_started_tasks(self):
        exact = self.rate_limit()
        variants = (
            self.rate_limit(status=503),
            exact.replace('repo.maven.apache.org', 'example.invalid'),
            exact.replace('2.4.21', '2.4.22'),
            exact + self.failure(),
            exact + self.rate_limit(status=403),
            exact.replace('\n* Try:', "\nA problem occurred configuring project ':unrelated'.\n* Try:"),
            exact + '\n> Task :app:compileKotlin\n',
            exact + '\nDependency verification failed',
            exact.replace('\n* Try:', '\n   > No matching variant of com.example:other:1.0 was found.\n* Try:'),
            exact + "\nCould not HEAD 'https://example.invalid/pom'.",
        )
        for log in variants:
            with self.subTest(log=log):
                self.assertFalse(resolution.rate_limited_before_tasks(log, self.metadata))

    def test_rate_limit_only_never_probes_missing_metadata_or_changes_the_command(self):
        runner, probe, sleep = Mock(return_value=(7, self.failure())), Mock(), Mock()
        self.assertEqual(resolution.run_with_recovery(
            self.command, metadata=self.metadata, runner=runner, verify=probe, sleep=sleep, rate_limit_only=True,
        ), 7)
        runner.assert_called_once_with(self.command)
        probe.assert_not_called()
        sleep.assert_not_called()

    def test_retained_rate_limit_structure_and_independent_failure(self):
        url = resolution.CENTRAL + (
            'org/jetbrains/kotlin/kotlin-sam-with-receiver/2.4.21/kotlin-sam-with-receiver-2.4.21.pom'
        )
        log = self.rate_limit(url).replace(
            '   > Could not GET',
            "   > Could not resolve org.jetbrains.kotlin:kotlin-stdlib:2.4.21.\n"
            "     Required by:\n"
            "         buildscript of project ':build-conventions-secant'\n"
            "      > Repository MavenRepo is disabled due to earlier error below:\n"
            "         > Could not resolve org.jetbrains.kotlin:kotlin-sam-with-receiver:2.4.21.\n"
            f"            > Could not get resource '{url}'.\n"
            '   > Could not GET',
        ).replace('\n* Try:', '\n> There are 5 more failures with identical causes.\n* Try:')
        pins = ROOT / 'gradle/verification-metadata.xml'
        self.assertTrue(resolution.rate_limited_before_tasks(log, pins))
        mixed = log.replace('\n* Try:', '\n   > No matching variant of example:other:1.0 was found.\n* Try:')
        self.assertFalse(resolution.rate_limited_before_tasks(mixed, pins))

    def test_release_incident_coordinates_are_pinned(self):
        for artifact in ('kotlin-assignment', 'kotlin-sam-with-receiver'):
            url = resolution.CENTRAL + f'org/jetbrains/kotlin/{artifact}/2.4.21/{artifact}-2.4.21.pom'
            self.assertTrue(resolution.rate_limited_before_tasks(
                self.rate_limit(url), ROOT/'gradle/verification-metadata.xml'))

    def release_preflight_rate_limit(self, artifact):
        url = resolution.CENTRAL + f'org/jetbrains/kotlin/{artifact}/2.4.21/{artifact}-2.4.21.pom'
        return ("* What went wrong:\n"
                "A fine-grained performance profile is available: use the --scan option.\n"
                "A problem occurred configuring project ':build-conventions-secant'.\n"
                "> Could not resolve all artifacts for configuration 'classpath'.\n"
                "   > Could not resolve org.jetbrains.kotlin:kotlin-stdlib:2.4.21.\n"
                "     Required by:\n"
                "         buildscript of project ':build-conventions-secant'\n"
                "         buildscript of project ':build-conventions-secant' > org.gradle.kotlin.kotlin-dsl:"
                "org.gradle.kotlin.kotlin-dsl.gradle.plugin:6.7.13 > org.gradle.kotlin:gradle-kotlin-dsl-plugins:6.7.13\n"
                "      > Repository MavenRepo is disabled due to earlier error below:\n"
                f"         > Could not resolve org.jetbrains.kotlin:{artifact}:2.4.21.\n"
                f"            > Could not get resource '{url}'.\n"
                f"               > Could not GET '{url}'.\n"
                "                  > Received status code 429 from server: Too Many Requests\n"
                "> There are 5 more failures with identical causes.\n"
                "\n* Try:\n")

    def test_release_profile_advisory_does_not_hide_the_original_rate_limit(self):
        artifact = 'kotlin-sam-with-receiver'
        log = self.release_preflight_rate_limit(artifact)
        pins = ROOT / 'gradle/verification-metadata.xml'
        self.assertEqual(resolution.rate_limited_before_tasks(log, pins), ('org.jetbrains.kotlin', artifact, '2.4.21'))
        for mixed in (log.replace('\n* Try:', '\nA second configuration failure occurred.\n* Try:'),
                      log.replace('use the --scan option.', 'check a second build failure.')):
            with self.subTest(mixed=mixed):
                self.assertFalse(resolution.rate_limited_before_tasks(mixed, pins))

    def test_distinct_release_preflight_rate_limits_retry_the_unchanged_command(self):
        sam = self.release_preflight_rate_limit('kotlin-sam-with-receiver')
        assignment = self.release_preflight_rate_limit('kotlin-assignment')
        runner, sleep, probe = Mock(side_effect=[(7, sam), (19, assignment), (0, '')]), Mock(), Mock()
        self.assertEqual(resolution.run_with_recovery(
            self.command, runner=runner, sleep=sleep, verify=probe, rate_limit_only=True,
        ), 0)
        self.assertEqual(runner.call_args_list, [call(self.command)] * 3)
        self.assertEqual(sleep.call_args_list, [call(resolution.RATE_LIMIT_BACKOFF_SECONDS)] * 2)
        probe.assert_not_called()

    def test_recovery_stops_at_its_budget_or_a_previous_coordinate(self):
        sam = self.release_preflight_rate_limit('kotlin-sam-with-receiver')
        assignment = self.release_preflight_rate_limit('kotlin-assignment')
        stdlib = self.rate_limit()
        fourth = stdlib.replace('kotlin-stdlib', 'kotlin-gradle-plugin-api')
        results = (
            ([(7, sam), (19, assignment), (30, sam.replace('.pom', '.module'))], 2),
            ([(7, sam), (19, assignment), (30, stdlib), (40, fourth)], 3),
        )
        for failures, waits in results:
            with self.subTest(waits=waits):
                runner, sleep = Mock(side_effect=failures), Mock()
                self.assertEqual(resolution.run_with_recovery(
                    self.command, runner=runner, sleep=sleep, rate_limit_only=True,
                ), failures[-1][0])
                self.assertEqual(runner.call_args_list, [call(self.command)] * (waits + 1))
                self.assertEqual(sleep.call_args_list, [call(resolution.RATE_LIMIT_BACKOFF_SECONDS)] * waits)

    def test_rate_limit_retry_stops_at_mixed_errors_started_tasks_or_missing_metadata(self):
        sam = self.release_preflight_rate_limit('kotlin-sam-with-receiver')
        assignment = self.release_preflight_rate_limit('kotlin-assignment')
        failures = (
            assignment.replace('\n* Try:', '\n   > No matching variant of example:other:1.0 was found.\n* Try:'),
            assignment + '\n> Task :app:compileKotlin\n',
            self.failure(),
        )
        for failure in failures:
            with self.subTest(failure=failure):
                runner, sleep, probe = Mock(side_effect=[(7, sam), (19, failure)]), Mock(), Mock()
                self.assertEqual(resolution.run_with_recovery(
                    self.command, runner=runner, sleep=sleep, verify=probe,
                ), 19)
                self.assertEqual(runner.call_args_list, [call(self.command)] * 2)
                sleep.assert_called_once_with(resolution.RATE_LIMIT_BACKOFF_SECONDS)
                probe.assert_not_called()

    def bridge_rate_limit(self, artifact='kotlin-gradle-plugin', version='2.2.10'):
        url = resolution.CENTRAL + f'org/jetbrains/kotlin/{artifact}/{version}/{artifact}-{version}.pom'
        return ("* What went wrong:\n"
               "A problem occurred configuring root project 'UiBridge'.\n"
               "> Could not resolve all artifacts for configuration 'classpath'.\n"
               "   > Could not resolve com.google.guava:guava:33.4.0-jre.\n"
               "     Required by:\n"
               "         buildscript of root project 'UiBridge' > com.android.tools.build:gradle:9.5.1\n"
               "      > Repository MavenRepo is disabled due to earlier error below:\n"
               f"         > Could not resolve org.jetbrains.kotlin:{artifact}:{version}.\n"
               f"            > Could not get resource '{url}'.\n"
               f"               > Could not GET '{url}'.\n"
               "                  > Received status code 429 from server: Too Many Requests\n"
               "> There are 8 more failures with identical causes.\n"
               "\n* Try:\n")

    def test_bridge_root_wrapper_requires_its_own_disabled_repository_rate_limit(self):
        log = self.bridge_rate_limit('kotlin-gradle-plugin-api', '2.4.21')
        pins = self.metadata
        self.assertTrue(resolution.rate_limited_before_tasks(log, pins))
        for malformed in (
            log.replace('is disabled due to earlier error below:', 'had an unexpected error:'),
            log.replace("               > Could not GET", "   > Could not GET"),
            log.replace("   > Could not resolve com.google", "   > Could not resolve example:other:1.0.\n"
                        "   > Could not resolve com.google"),
        ):
            with self.subTest(malformed=malformed):
                self.assertFalse(resolution.rate_limited_before_tasks(malformed, pins))

    def test_bridge_retries_one_known_pom_with_older_verification_metadata(self):
        log = self.bridge_rate_limit()
        for command in (
            ['./gradlew', '-p', '.private/ui-bridge', '--no-daemon', '--no-watch-fs', 'assembleDebug'],
            [str(ROOT / 'gradlew'), '-p', str(ROOT / '.private/ui-bridge'), '--no-daemon', '--no-watch-fs',
             '--dependency-verification', 'strict', 'assembleDebug'],
        ):
            with self.subTest(command=command):
                runner, sleep, probe = Mock(side_effect=[(7, log), (0, '')]), Mock(), Mock()
                self.assertEqual(resolution.run_with_recovery(
                    command, metadata=self.metadata, runner=runner, sleep=sleep, verify=probe,
                ), 0)
                self.assertEqual(runner.call_args_list, [call(command), call(command)])
                sleep.assert_called_once_with(resolution.RATE_LIMIT_BACKOFF_SECONDS)
                probe.assert_not_called()

    def test_bridge_pom_exception_rejects_other_invocations_and_failures(self):
        bridge = ['./gradlew', '-p', '.private/ui-bridge', '--no-daemon', '--no-watch-fs', 'assembleDebug']
        log = self.bridge_rate_limit()
        for command, failure in (
            (self.command, log),
            ([*bridge[:-1], '--project-dir', '.private/other', bridge[-1]], log),
            (bridge, log.replace("'UiBridge'", "'OtherRoot'")),
            (bridge, log.replace('.pom', '.module')),
            (bridge, log.replace('2.2.10', '2.2.11')),
            (bridge, log.replace('429', '503')),
            (bridge, log + '\n> Task :app:compileKotlin\n'),
            (bridge, log.replace("               > Could not GET", "   > Could not GET")),
            (bridge, self.failure(('org.jetbrains.kotlin:kotlin-gradle-plugin:2.2.10',))),
        ):
            with self.subTest(command=command, failure=failure):
                runner, sleep, probe = Mock(return_value=(7, failure)), Mock(), Mock()
                self.assertEqual(resolution.run_with_recovery(
                    command, metadata=self.metadata, runner=runner, sleep=sleep, verify=probe,
                ), 7)
                runner.assert_called_once_with(command)
                sleep.assert_not_called()
                probe.assert_not_called()

    def test_healthy_bridge_runs_once_without_reading_pins(self):
        command = ['./gradlew', '-p', '.private/ui-bridge', '--no-daemon', '--no-watch-fs', 'assembleDebug']
        runner, sleep, probe = Mock(return_value=(0, 'BUILD SUCCESSFUL')), Mock(), Mock()
        with patch.object(resolution, 'pinned_metadata') as pins:
            self.assertEqual(resolution.run_with_recovery(command, runner=runner, sleep=sleep, verify=probe), 0)
        runner.assert_called_once_with(command)
        pins.assert_not_called()
        sleep.assert_not_called()
        probe.assert_not_called()

    def test_repeated_metadata_errors_must_refer_to_the_same_pinned_coordinate(self):
        failure = self.rate_limit()
        request = failure.split('   > Could not GET', 1)[1].split('\n\n* Try:', 1)[0]
        second_request = '   > Could not GET' + request
        same = failure.replace('\n* Try:', '\n' + second_request.replace('.pom', '.module') + '\n\n* Try:')
        other = failure.replace(
            '\n* Try:', '\n' + second_request.replace('kotlin-stdlib', 'kotlin-gradle-plugin-api') + '\n\n* Try:',
        )
        self.assertTrue(resolution.rate_limited_before_tasks(same, self.metadata))
        self.assertFalse(resolution.rate_limited_before_tasks(other, self.metadata))

    def test_real_configuration_names_and_ansi_are_accepted(self):
        for log in (self.failure(), self.failure().replace("'classpath'", "':classpath'"),
                    '\x1b[31m' + self.failure() + '\x1b[0m'):
            with self.subTest(log=log):
                self.assertEqual(self.execute(log)[0], 0)

    def test_checksum_lock_task_unknown_and_unpinned_failures_stay_failed(self):
        variants = [self.failure() + '\n' + error for error in (
            'Dependency verification failed', 'checksum mismatch', 'lock state mismatch',
            'Execution failed for task :app:compileKotlin', '> Task :app:lint FAILED',
            'Could not GET https://elsewhere.invalid/module', 'Read timed out')]
        variants += [self.failure(('com.other:module:1.0.0',)),
                     self.failure(('org.jetbrains.kotlin:kotlin-stdlib:2.4.22',)),
                     self.failure(('org.jetbrains.kotlin:kotlin-stdlib:2.4.21-RC1',)),
                     self.failure(('org.jetbrains.kotlin:kotlin-stdlib:2.4.21', 'com.other:module:1.0.0')),
                     'HTTP timeout', self.failure().replace('A problem occurred configuring ', 'Task failed ')]
        for log in variants:
            with self.subTest(log=log):
                code, runner, probe = self.execute(log)
                self.assertEqual(code, 7)
                self.assertEqual(runner.call_count, 1)
                probe.assert_not_called()

    def test_unavailable_pom_and_already_refreshed_or_offline_commands_stay_failed(self):
        code, runner, _ = self.execute(self.failure(), verify=False)
        self.assertEqual((code, runner.call_count), (7, 1))
        for flag in ('--refresh-dependencies', '--offline', '--write-locks', '--write-verification-metadata'):
            code, runner, probe = self.execute(self.failure(), command=[*self.command, flag])
            self.assertEqual((code, runner.call_count), (7, 1))
            probe.assert_not_called()

    def test_invalid_metadata_keeps_original_failure(self):
        self.metadata.write_text('<broken')
        code, runner, probe = self.execute(self.failure())
        self.assertEqual((code, runner.call_count), (7, 1))
        probe.assert_not_called()

    def test_live_pom_probe_requires_the_exact_https_url_and_pinned_bytes(self):
        coordinate = ('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.21')
        url = resolution.CENTRAL + 'org/jetbrains/kotlin/kotlin-stdlib/2.4.21/kotlin-stdlib-2.4.21.pom'
        for data, destination, expected in ((self.pom, url, True), (b'changed', url, False),
                                             (self.pom, 'https://elsewhere.invalid/file', False)):
            response = Mock(status=200, read=Mock(return_value=data), geturl=Mock(return_value=destination))
            context = Mock(__enter__=Mock(return_value=response), __exit__=Mock(return_value=False))
            with patch.object(resolution, 'urlopen', return_value=context) as request:
                self.assertEqual(resolution.verify_metadata(coordinate, ('pom', {self.digest}), 2), expected)
                self.assertEqual(request.call_args.args, (url,))
                self.assertLessEqual(request.call_args.kwargs['timeout'], 2)
        with patch.object(resolution, 'urlopen', side_effect=OSError('unavailable')):
            self.assertFalse(resolution.verify_metadata(coordinate, ('pom', {self.digest}), 2))

    def test_actual_incident_coordinates_use_the_committed_pom_or_module_pins(self):
        log = self.failure(('org.jetbrains.kotlin:kotlin-stdlib:2.4.21',
                            'org.jetbrains.kotlin:kotlin-gradle-plugin-api:2.4.21',
                            'org.jetbrains.kotlin:kotlin-gradle-plugins-bom:2.4.21'))
        pins = resolution.recoverable(log, ROOT/'gradle/verification-metadata.xml')
        self.assertEqual(len(pins), 3)
        self.assertEqual(pins[('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.21')][0], 'module')
        self.assertEqual(pins[('org.jetbrains.kotlin', 'kotlin-gradle-plugin-api', '2.4.21')][0], 'module')
        self.assertEqual(pins[('org.jetbrains.kotlin', 'kotlin-gradle-plugins-bom', '2.4.21')][0], 'pom')

    def test_plugin_scopes_route_kotlin_to_central_and_keep_portal_markers(self):
        for name in ('settings.gradle.kts', 'buildSrc/settings.gradle.kts',
                     'build-conventions-secant/settings.gradle.kts',
                     '.private/ui-bridge/settings.gradle.kts'):
            text = (ROOT/name).read_text().split('dependencyResolutionManagement')[0]
            with self.subTest(name=name):
                self.assertIn('pluginManagement', text)
                self.assertLess(text.index('mavenCentral'), text.index('gradlePluginPortal'))
                self.assertIn('excludeGroup("org.jetbrains.kotlin")', text)
                self.assertNotIn('includeGroupByRegex("org\\\\.jetbrains\\\\.kotlin', text)


if __name__=='__main__':unittest.main()
