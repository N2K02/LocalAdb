#!/usr/bin/env python3
"""Guard the public release contract without Android builds or credentials."""
from pathlib import Path
import re
import subprocess
import os
import unittest
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from verify_shared_updater_pin import validate, UP, UP_SHA, NET_SHA

class PublicReleaseContract(unittest.TestCase):
    def test_token_free_source(self):
        for p in (ROOT / '.github/workflows').glob('*.yml'):
            source = p.read_text()
            self.assertNotIn('secrets.ANDROID_DISTRIBUTION_TOKEN', source, str(p))
            self.assertNotIn('publish-distribution.sh', source, str(p))
        self.assertFalse((ROOT / '.github/scripts/publish-distribution.sh').exists())

    def test_runtime_uses_public_release_adapter(self):
        build = (ROOT / 'app/build.gradle.kts').read_text()
        settings = (ROOT / 'settings.gradle.kts').read_text()
        self.assertTrue(validate(build, settings, minimum=(0, 1, 34)))
        for p in (ROOT / 'app/src').rglob('*.kt'):
            if '/test/' not in str(p):
                self.assertNotIn('publishedSource = PublishedUpdateSource(', p.read_text(), str(p))

    def test_gradle_zipfile_import_avoids_java_extension_shadowing(self):
        build = (ROOT / 'app/build.gradle.kts').read_text()
        self.assertIn('import java.util.zip.ZipFile', build)
        self.assertIn('ZipFile(updaterAar.singleFile)', build)
        self.assertNotIn('java.util.zip.ZipFile(', build)

    def test_exact_experimental_updater_exception_is_narrow(self):
        build = (ROOT / 'app/build.gradle.kts').read_text()
        settings = (ROOT / 'settings.gradle.kts').read_text()
        self.assertEqual(validate(build, settings), [UP])
        for changed in (build.replace(UP, "0.1.0-exp-unreviewed"), build.replace(UP, "0.1.0-exp-118da9bb39a9"), build.replace(UP_SHA, "bad"),
                        build.replace(NET_SHA, "bad"), build.replace("dependsOn(verifyExperimentalUpdaterArtifacts)", ""),
                        build.replace("requested.version == networkCoreVersion", ""),
                        build.replace("selected.version == networkCoreVersion", ""),
                        build.replace("check(core.size == 1)", "")):
            with self.assertRaises(ValueError):
                validate(changed, settings)
        with self.assertRaises(ValueError):
            validate(build, settings, stable=True)
        with self.assertRaises(ValueError):
            validate(build, settings.replace('"n2k02NetworkCore" to "networkcore"', ""))
        with self.assertRaises(ValueError):
            validate(build, settings.replace('includeModule("dev.n2k02", "networkcore-updater")', ""))
        with self.assertRaises(ValueError):
            validate(build.replace('dependencySubstitution', 'disabledSubstitution'), settings)
        old = build.replace(UP, "0.1.54")
        self.assertEqual(validate(old, settings, stable=True), ["0.1.54"])

    def test_stable_has_one_automatic_trigger(self):
        build = (ROOT / '.github/workflows/build.yml').read_text()
        events = re.search(r'(?m)^on:\n((?:[ \t].*\n)+)', build).group(1)
        self.assertEqual(
            set(re.findall(r'(?m)^  (\w+):', events)),
            {'push', 'pull_request', 'workflow_dispatch'},
        )
        self.assertRegex(events, r'(?m)^  push:\n    branches: \[\s*main\s*\]$')
        self.assertRegex(
            events, r'(?m)^    types: \[opened, synchronize, reopened\]$'
        )
        self.assertNotIn('pull_request_target', build)
        self.assertIn(
            "github.event_name != 'pull_request' || "
            "(github.event.pull_request.head.repo.full_name == github.repository",
            build,
        )

    def test_bot_pr_uses_non_publishing_validation(self):
        workflows = ROOT / '.github/workflows'
        build = (workflows / 'build.yml').read_text()
        verify = (workflows / 'validate-pr.yml').read_text()
        release_gate = re.search(r"(?m)^  build:\n(?:    [^\n]+\n)*?    if: ([^\n]+)", build).group(1)
        self.assertIn("github.event.pull_request.head.repo.full_name == github.repository", release_gate)
        self.assertIn("github.actor != 'dependabot[bot]'", release_gate)
        self.assertIn("!startsWith(github.event.pull_request.head.ref, 'dependabot/')", release_gate)
        self.assertRegex(verify, r"(?m)^  pull_request:$")
        self.assertRegex(verify, r"(?m)^  contents: read$")
        self.assertRegex(verify, r"(?m)^  packages: read$")
        self.assertNotIn("contents: write", verify)
        self.assertNotIn("secrets.SIGNING_", verify)
        self.assertNotIn("secrets.ANDROID_SIGNING_", verify)
        self.assertNotIn("gh release", verify)
        self.assertIn("testDebugUnitTest", verify)
        self.assertIn("assembleDebug", verify)

    def test_emulator_is_manual_opt_in_and_does_not_publish(self):
        build = (ROOT / '.github/workflows/build.yml').read_text()
        self.assertRegex(build, r"(?s)      emulator_smoke:\n.*?type: boolean\n.*?default: false")
        gate = "if: ${{ github.event_name == 'workflow_dispatch' && inputs.emulator_smoke }}"
        for name in ("Enable KVM for the release startup test",
                     "Prepare the minified release for the emulator",
                     "Start the minified release and walk through its pages"):
            step = build.split(f"      - name: {name}\n", 1)[1].split("      - name:", 1)[0]
            self.assertIn(gate, step)
        self.assertIn("always() && github.event_name == 'workflow_dispatch' && inputs.emulator_smoke", build)
        self.assertIn("if: ${{ !(github.event_name == 'workflow_dispatch' && inputs.emulator_smoke) }}", build)
        self.assertIn('script: bash scripts/verify_release_startup.sh', build)
        self.assertIn('ui_tour.py', (ROOT / 'scripts/verify_release_startup.sh').read_text())
        self.assertIn('testDebugUnitTest lintDebug', build)
        self.assertIn('verify_release_workmanager.py', build)
        self.assertIn('verify-shizuku-supervisor.py verify', build)
        self.assertIn('apksigner" verify', build)
        self.assertIn('zipalign" -c -P 16', build)

    def test_standardized_sequence_reaches_both_apk_variants_and_signed_gate(self):
        build = (ROOT / '.github/workflows/build.yml').read_text()
        self.assertIn('VERSION_SUFFIX="${VERSION_SUFFIX:-}"', build)
        self.assertNotIn('VERSION_SUFFIX="-experimental.$GITHUB_RUN_NUMBER"', build)
        self.assertIn('-PappVersionSuffix="$VERSION_SUFFIX"', build)
        self.assertIn('BUILD_VARIANT=Debug', build)
        self.assertIn('assembleRelease', build)
        self.assertIn('release-version-contract.sh verify "$BADGING"', build)
        self.assertIn('release-version-contract.sh verify-smoke "$SMOKE_BADGING"', build)
        self.assertLess(build.index('release-version-contract.sh verify "$BADGING"'), build.index('Publish '))
        self.assertIn('tag="experimental-pr-$PR_NUMBER-run-$GITHUB_RUN_NUMBER"', build)

    def test_version_gate_rejects_wrong_sequence_code_package_and_variant(self):
        script = ROOT / '.github/scripts/release-version-contract.sh'
        env = dict(os.environ, APP='LocalAdb', VERSION='4.9', VERSION_CODE='100489',
                   GITHUB_EVENT_NAME='pull_request', BUILD_VARIANT='Debug',
                   VERSION_SUFFIX='-experimental.3', EXPERIMENTAL_TITLE='LocalAdb 4.9-experimental.3',
                   APK_NAME='LocalAdb-4.9-experimental.3')
        def verify(name, code='100489', package='dev.n2k02.localadb', mode='verify', custom=None):
            return subprocess.run(['bash', str(script), mode,
                f"package: name='{package}' versionCode='{code}' versionName='{name}'"],
                env=env if custom is None else custom, capture_output=True, text=True).returncode
        self.assertEqual(0, verify('4.9-experimental.3-debug'))
        self.assertEqual(0, verify('4.9-experimental.3', mode='verify-smoke'))
        self.assertNotEqual(0, verify('4.9-experimental.438-debug'))
        self.assertNotEqual(0, verify('4.9-experimental.3-debug', code='100488'))
        self.assertNotEqual(0, verify('4.9-experimental.3-debug', package='dev.n2k02.other'))
        self.assertNotEqual(0, verify('4.9-experimental.3'))
        self.assertNotEqual(0, verify('4.9-experimental.3-debug', mode='verify-smoke'))
        self.assertNotEqual(0, verify('4.9-experimental.3-debug',
            custom=dict(env, APK_NAME='LocalAdb-4.9-experimental.438')))
        stable = dict(env, GITHUB_EVENT_NAME='push', BUILD_VARIANT='Release', VERSION_SUFFIX='',
                      APK_NAME='LocalAdb-4.9')
        self.assertEqual(0, verify('4.9', custom=stable))
        self.assertEqual(0, verify('4.9', mode='verify-smoke', custom=stable))
        self.assertNotEqual(0, verify('4.9-debug', custom=stable))

    def test_both_channels_keep_real_version_metadata(self):
        workflows = [p.read_text() for p in (ROOT / '.github/workflows').glob('*.yml')]
        publishers = [t for t in workflows if '--notes-file release-notes.md' in t or 'body_path: release-notes.md' in t]
        self.assertTrue(publishers)
        for t in publishers:
            self.assertIn('Version code:', t)
            self.assertIn('--prerelease', t)
            self.assertIn('--latest=false', t)
            self.assertRegex(t, r'(make_latest: true|--latest[)\s])')

if __name__ == '__main__':
    unittest.main()
