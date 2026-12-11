from pathlib import Path
import json
import os
import shutil
import subprocess
import tempfile
import unittest


SOURCE_SCRIPTS = Path(__file__).resolve().parents[1]


class AndroidEmulatorRunnerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory(prefix="terminal spike emulator runner ")
        self.root = Path(self.temporary.name)
        scripts = self.root / "scripts"
        scripts.mkdir()
        for name in (
            "run-android-emulator-tests.sh",
            "instrumentation-output-to-junit.py",
            "redact-android-test-log.py",
            "install-android-sdk.py",
            "verify-android-test-contract.py",
        ):
            shutil.copy2(SOURCE_SCRIPTS / name, scripts / name)
            (scripts / name).chmod(0o755)
        (scripts / "android-test-contract.json").write_text(
            json.dumps(
                {
                    "schema": 1,
                    "supported_apis": list(range(26, 38)),
                    "suites": {
                        "full": {"required_tests": ["com.example.Test#works"]},
                        "boundary": {"required_tests": ["com.example.Test#works"]},
                    },
                    "allowed_skip_rules": [],
                }
            ),
            encoding="utf-8",
        )
        self.runner = scripts / "run-android-emulator-tests.sh"
        self.app_apk = self.root / "app.apk"
        self.test_apk = self.root / "test.apk"
        self.orchestrator_apk = self.root / "orchestrator.apk"
        self.test_services_apk = self.root / "test-services.apk"
        self.app_apk.write_bytes(b"app")
        self.test_apk.write_bytes(b"test")
        self.orchestrator_apk.write_bytes(b"orchestrator")
        self.test_services_apk.write_bytes(b"services")
        self.output = self.root / "results"
        self.tmp = self.root / "temporary"
        self.tmp.mkdir()
        self.state = self.root / "state"
        self.state.mkdir()
        self.log = self.root / "sdk.log"

        sdk = self.root / "sdk"
        (sdk / "cmdline-tools/latest/bin").mkdir(parents=True)
        (sdk / "emulator").mkdir()
        (sdk / "emulator/source.properties").write_text("Pkg.Revision=37.2.12\n")
        (sdk / "platform-tools").mkdir()
        self.write_tool(
            sdk / "cmdline-tools/latest/bin/sdkmanager",
            'printf "sdkmanager %s\\n" "$*" >> "$FAKE_SDK_LOG"\n',
        )
        self.write_tool(
            sdk / "cmdline-tools/latest/bin/avdmanager",
            'cat >/dev/null\n'
            'name=""\npackage=""\n'
            'for ((index = 1; index <= $#; index++)); do\n'
            '  if [[ "${!index}" == "--name" ]]; then next=$((index + 1)); name="${!next}"; fi\n'
            '  if [[ "${!index}" == "--package" ]]; then next=$((index + 1)); package="${!next}"; fi\n'
            'done\n'
            'printf "%s\\n" "$name" >"$FAKE_STATE_DIR/avd"\n'
            'target=${package#system-images;}\ntarget=${target%%;*}\n'
            'printf "target=%s\\n" "${FAKE_AVD_TARGET:-$target}" >"$ANDROID_AVD_HOME/$name.ini"\n'
            'mkdir -p "$ANDROID_AVD_HOME/$name.avd"\n'
            ': >"$ANDROID_AVD_HOME/$name.avd/config.ini"\n'
            'printf "avdmanager %s AVD_HOME=%s\\n" "$*" "$ANDROID_AVD_HOME" >> "$FAKE_SDK_LOG"\n',
        )
        self.write_tool(
            sdk / "emulator/emulator",
            'printf "emulator %s AVD_HOME=%s\\n" "$*" "$ANDROID_AVD_HOME" >> "$FAKE_SDK_LOG"\nexec tail -f /dev/null\n',
        )
        self.write_tool(
            sdk / "platform-tools/adb",
            r'''printf "adb %s\n" "$*" >> "$FAKE_SDK_LOG"
case "$*" in
  "devices") [[ "${FAKE_INVENTORY_FAIL:-0}" != "1" ]] || exit 1; printf 'List of devices attached\n%s\n' "${FAKE_DEVICES:-}" ;;
  *"shell getprop sys.boot_completed") printf '%s\n' "${FAKE_BOOTED:-1}" ;;
  *"shell getprop ro.kernel.qemu") printf '%s\n' "${FAKE_QEMU:-1}" ;;
  *"emu avd name") printf '%s\nOK\n' "${FAKE_AVD:-$(cat "$FAKE_STATE_DIR/avd")}" ;;
  *"emu kill") [[ "${FAKE_STUCK_SHUTDOWN:-0}" != "1" ]] || sleep 300 ;;
  *"shell pm path android") [[ "${FAKE_PM_READY:-1}" == "1" ]] && printf 'package:/system/framework/framework-res.apk\n' ;;
  *"shell am get-config; cmd overlay list")
    count=$(( $(cat "$FAKE_STATE_DIR/config-samples" 2>/dev/null || echo 0) + 1 ))
    printf '%s\n' "$count" >"$FAKE_STATE_DIR/config-samples"
    if (( count <= ${FAKE_CONFIG_CHANGES:-0} )); then printf 'config: changing-%s\n' "$count"; else printf 'config: settled\n'; fi
    ;;
  *" install "*) [[ "${FAKE_INSTALL_FAIL:-0}" != "1" ]] ;;
  *"logcat -c") [[ "${FAKE_LOGCAT_CLEAR_FAIL:-0}" != "1" ]] ;;
  *"shell am instrument"*"terminalSpikeBackupCleanInstallStage export"*)
    printf '%s\n' 'INSTRUMENTATION_STATUS: class=com.yanjiyu.terminalspike.backup.BackupDocumentsProviderIntegrationTest'
    printf '%s\n' 'INSTRUMENTATION_STATUS: test=exportStandardAndFullArchivesForCleanInstall'
    printf '%s\n' 'INSTRUMENTATION_STATUS_CODE: 0' 'OK (1 test)'
    ;;
  *"shell am instrument"*"terminalSpikeBackupCleanInstallStage restore-standard"*)
    printf '%s\n' 'INSTRUMENTATION_STATUS: class=com.yanjiyu.terminalspike.backup.BackupDocumentsProviderIntegrationTest'
    printf '%s\n' 'INSTRUMENTATION_STATUS: test=restoreStandardArchiveAfterCleanInstall'
    printf '%s\n' 'INSTRUMENTATION_STATUS_CODE: 0' 'OK (1 test)'
    ;;
  *"shell am instrument"*"terminalSpikeBackupCleanInstallStage restore-full"*)
    printf '%s\n' 'INSTRUMENTATION_STATUS: class=com.yanjiyu.terminalspike.backup.BackupDocumentsProviderIntegrationTest'
    printf '%s\n' 'INSTRUMENTATION_STATUS: test=restoreFullArchiveAfterCleanInstall'
    printf '%s\n' 'INSTRUMENTATION_STATUS_CODE: 0' 'OK (1 test)'
    ;;
  *"ShellMain am instrument"*) sleep "${FAKE_INSTRUMENTATION_DELAY:-0}"; printf '%s\n' "$FAKE_INSTRUMENTATION_OUTPUT" ;;
  *"shell dumpsys window") printf '%s\n' 'mCurrentFocus=Window{example password=hidden 192.168.1.2}' 'private unrelated window data' ;;
  *"exec-out run-as com.yanjiyu.terminalspike cat files/backup-documents/clean-install-"*)
    printf 'opaque-encrypted-archive-bytes'
    ;;
  *"logcat -d") [[ "${FAKE_STUCK_LOGCAT:-0}" != "1" ]] || sleep 300; printf 'password=hidden 192.168.1.2\n' ;;
  *"shell pm grant com.yanjiyu.terminalspike android.permission.ACCESS_LOCAL_NETWORK") touch "$FAKE_STATE_DIR/permission" ;;
  *"shell pm revoke com.yanjiyu.terminalspike android.permission.ACCESS_LOCAL_NETWORK") rm -f "$FAKE_STATE_DIR/permission" "$FAKE_STATE_DIR/pid" ;;
  *"shell dumpsys package com.yanjiyu.terminalspike")
    [[ -f "$FAKE_STATE_DIR/permission" ]] && printf 'android.permission.ACCESS_LOCAL_NETWORK: granted=true\n' || printf 'android.permission.ACCESS_LOCAL_NETWORK: granted=false\n'
    ;;
  *"shell am start -W -n com.yanjiyu.terminalspike/.MainActivity") printf '123\n' >"$FAKE_STATE_DIR/pid" ;;
  *"shell pidof com.yanjiyu.terminalspike") [[ -f "$FAKE_STATE_DIR/pid" ]] && cat "$FAKE_STATE_DIR/pid" ;;
  *"shell dumpsys activity activities")
    [[ -f "$FAKE_STATE_DIR/pid" ]] && printf 'mResumedActivity com.yanjiyu.terminalspike/.MainActivity\n'
    ;;
esac
''',
        )
        self.env = os.environ.copy()
        self.env.update(
            {
                "ANDROID_SDK_ROOT": str(sdk),
                "FAKE_SDK_LOG": str(self.log),
                "FAKE_STATE_DIR": str(self.state),
                "FAKE_BOOTED": "1",
                "FAKE_QEMU": "1",
                "FAKE_INSTRUMENTATION_OUTPUT": (
                    "INSTRUMENTATION_STATUS: class=com.example.Test\n"
                    "INSTRUMENTATION_STATUS: test=works\n"
                    "INSTRUMENTATION_STATUS_CODE: 0\n"
                    "OK (1 test)"
                ),
                "TMPDIR": str(self.tmp),
                "TERMINAL_SPIKE_EMULATOR_BOOT_ATTEMPTS": "1",
                "TERMINAL_SPIKE_EMULATOR_BOOT_POLL_SECONDS": "0",
                "TERMINAL_SPIKE_SETTLE_POLL_SECONDS": "0",
                "TERMINAL_SPIKE_INSTRUMENTATION_TIMEOUT_SECONDS": "5",
            }
        )

    def tearDown(self) -> None:
        self.temporary.cleanup()

    def write_tool(self, path: Path, body: str) -> None:
        path.write_text("#!/usr/bin/env bash\nset -euo pipefail\n" + body, encoding="utf-8")
        path.chmod(0o755)

    def run_runner(self, *arguments: str, env: dict[str, str] | None = None):
        selected_env = (env or self.env).copy()
        return subprocess.run(
            [
                str(self.runner),
                *arguments,
                "--app-apk",
                str(self.app_apk),
                "--test-apk",
                str(self.test_apk),
                "--orchestrator-apk",
                str(self.orchestrator_apk),
                "--test-services-apk",
                str(self.test_services_apk),
                "--output-dir",
                str(self.output),
            ],
            cwd=self.root,
            env=selected_env,
            check=False,
            capture_output=True,
            text=True,
            timeout=15,
        )

    def commands(self) -> list[str]:
        return self.log.read_text(encoding="utf-8").splitlines() if self.log.exists() else []

    def test_dry_run_prints_exact_matrix_identity_without_sdk_access(self) -> None:
        result = self.run_runner("--api", "26", "--suite", "full", "--dry-run")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("api=26 avd=terminal-spike-api26-full suite=full", result.stdout)
        self.assertIn("filter=<all>", result.stdout)
        self.assertIn("isolation=orchestrator", result.stdout)
        self.assertEqual([], self.commands())

    def test_api27_selects_published_64_bit_aosp_image(self) -> None:
        result = self.run_runner("--api", "27", "--suite", "full", "--dry-run")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("image=system-images;android-27;default;x86_64", result.stdout)

    def test_rejects_unknown_api_and_suite_before_sdk_access(self) -> None:
        for args in (("--api", "25", "--suite", "full"), ("--api", "35", "--suite", "tiny")):
            with self.subTest(args=args):
                result = self.run_runner(*args)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual([], self.commands())

    def test_diagnostic_filter_is_exact_and_cannot_weaken_openssh(self) -> None:
        custom = "com.example.FirstTest,com.example.SecondTest#method"
        result = self.run_runner(
            "--api", "26", "--suite", "full", "--test-filter", custom, "--dry-run"
        )
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn(f"filter={custom}", result.stdout)

        blocked = self.run_runner(
            "--api", "35", "--suite", "openssh", "--test-filter", "com.example.Test"
        )
        self.assertNotEqual(0, blocked.returncode)
        self.assertIn("fixed required test lists", blocked.stderr)

        blocked_lan = self.run_runner(
            "--api", "37", "--suite", "lan-openssh", "--test-filter", "com.example.Test"
        )
        self.assertNotEqual(0, blocked_lan.returncode)
        self.assertIn("fixed required test lists", blocked_lan.stderr)

    def test_shard_uses_exact_filter_without_disabling_membership_verification(self) -> None:
        for api in range(26, 38):
            with self.subTest(api=api):
                result = self.run_runner("--api", str(api), "--suite", "full",
                                         "--shard-index", "0", "--shard-count", "1")
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIn("membership=exact", result.stdout)

    def test_shards_cannot_bypass_suite_or_custom_filter_gates(self) -> None:
        for args in (
            ("--api", "35", "--suite", "full", "--test-filter", "com.example.FakeTest"),
            ("--api", "35", "--suite", "boundary"),
        ):
            with self.subTest(args=args):
                result = self.run_runner(*args, "--shard-index", "0", "--shard-count", "2", "--dry-run")
                self.assertNotEqual(0, result.returncode)
                self.assertIn("Shards require the full suite", result.stderr)

    def test_dead_emulator_logcat_does_not_hang_or_lose_test_evidence(self) -> None:
        env = self.env.copy()
        env["FAKE_STUCK_LOGCAT"] = "1"
        env["FAKE_INSTRUMENTATION_OUTPUT"] = "INSTRUMENTATION_FAILED: emulator crashed"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("logcat collection failed or timed out", result.stderr)
        self.assertIn("emulator crashed", (self.output / "instrumentation-api35-full.txt").read_text())

    def test_optional_logcat_timeout_does_not_fail_validated_tests(self) -> None:
        env = self.env.copy()
        env["FAKE_STUCK_LOGCAT"] = "1"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("WARNING: Android logcat", result.stderr)
        self.assertIn("membership=exact", result.stdout)
        self.assertTrue((self.output / "TEST-api35-full.xml").exists())

    def test_optional_logcat_timeout_cannot_hide_missing_tests(self) -> None:
        env = self.env.copy()
        env["FAKE_STUCK_LOGCAT"] = "1"
        env["FAKE_INSTRUMENTATION_OUTPUT"] = "OK (0 tests)\nINSTRUMENTATION_CODE: -1"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertNotEqual(0, result.returncode)

    def test_instrumentation_timeout_retains_failure_xml_and_cleans(self) -> None:
        env = self.env.copy()
        env["FAKE_INSTRUMENTATION_DELAY"] = "2"
        env["TERMINAL_SPIKE_INSTRUMENTATION_TIMEOUT_SECONDS"] = "1"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertEqual(124, result.returncode)
        self.assertTrue((self.output / "instrumentation-api35-full.txt").exists())
        self.assertIn('errors="1"', (self.output / "TEST-api35-full.xml").read_text())
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

    def test_focus_evidence_is_filtered_redacted_and_keeps_test_failure(self) -> None:
        env = self.env.copy()
        env["FAKE_INSTRUMENTATION_DELAY"] = "2"
        env["FAKE_INSTRUMENTATION_OUTPUT"] = "INSTRUMENTATION_FAILED: failed fixture"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertNotEqual(0, result.returncode)
        evidence = (self.output / "focus-api35-full.txt").read_text()
        self.assertIn("mCurrentFocus=", evidence)
        self.assertNotIn("hidden", evidence)
        self.assertNotIn("192.168.1.2", evidence)
        self.assertNotIn("private unrelated window data", evidence)
        self.assertEqual([], list(self.tmp.iterdir()))

    def test_success_targets_only_exact_emulator_and_cleans_temporary_avd(self) -> None:
        result = self.run_runner("--api", "35", "--suite", "full")
        self.assertEqual(0, result.returncode, result.stderr)
        emulator = [line for line in self.commands() if line.startswith("emulator ")]
        self.assertEqual(1, len(emulator))
        self.assertIn("-memory 4096", emulator[0])
        self.assertIn("-partition-size 4096", emulator[0])
        self.assertIn("-gpu swiftshader ", emulator[0])
        self.assertNotIn("-gpu software", emulator[0])
        self.assertNotIn("GuestAngle", emulator[0])
        adb = [line for line in self.commands() if line.startswith("adb ")]
        self.assertTrue(adb)
        self.assertEqual(["adb devices"], [line for line in adb if line == "adb devices"])
        self.assertTrue(all(line == "adb devices" or line.startswith("adb -s emulator-5554 ") for line in adb))
        instrumentation = [line for line in adb if "ShellMain am instrument" in line]
        self.assertEqual(1, len(instrumentation))
        self.assertIn("targetInstrumentation", instrumentation[0])
        self.assertIn("TerminalSpikeTestRunner", instrumentation[0])
        self.assertIn("clearPackageData true", instrumentation[0])
        self.assertTrue((self.output / "TEST-api35-full.xml").is_file())
        self.assertNotIn("192.168.1.2", (self.output / "logcat-api35-full.txt").read_text())
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

    def test_instrumentation_waits_for_post_boot_configuration_to_settle(self) -> None:
        env = self.env.copy()
        env["FAKE_CONFIG_CHANGES"] = "4"
        result = self.run_runner("--api", "33", "--suite", "boundary", env=env)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("did not settle", result.stderr)
        commands = self.commands()
        samples = [index for index, line in enumerate(commands) if "am get-config; cmd overlay list" in line]
        installs = [index for index, line in enumerate(commands) if " install " in f" {line} "]
        instrumentation = [index for index, line in enumerate(commands) if "ShellMain am instrument" in line]
        # Four changing samples, then three identical ones.
        self.assertEqual(7, len(samples))
        self.assertLess(max(installs), min(samples))
        self.assertLess(max(samples), min(instrumentation))

    def test_unsettled_configuration_is_bounded_and_still_runs_tests(self) -> None:
        env = self.env.copy()
        env["FAKE_CONFIG_CHANGES"] = "1000"
        env["TERMINAL_SPIKE_SETTLE_ATTEMPTS"] = "5"
        result = self.run_runner("--api", "26", "--suite", "boundary", env=env)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("did not settle", result.stderr)
        self.assertEqual(5, sum("am get-config; cmd overlay list" in line for line in self.commands()))
        self.assertTrue(any("ShellMain am instrument" in line for line in self.commands()))

    def test_stuck_adb_and_emulator_shutdown_are_bounded_after_success(self) -> None:
        self.write_tool(
            self.root / "sdk/emulator/emulator",
            "exec python3 -c 'import os, signal, time; from pathlib import Path; "
            "signal.signal(signal.SIGTERM, signal.SIG_IGN); "
            'Path(os.environ["FAKE_STATE_DIR"], "emulator.pid").write_text(str(os.getpid())); '
            "time.sleep(300)'\n",
        )
        env = self.env.copy()
        env["FAKE_STUCK_SHUTDOWN"] = "1"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue((self.output / "TEST-api35-full.xml").is_file())
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))
        pid = int((self.state / "emulator.pid").read_text())
        with self.assertRaises(ProcessLookupError):
            os.kill(pid, 0)

    def test_emulator_memory_override_is_bounded_and_forwarded(self) -> None:
        invalid_env = self.env.copy()
        invalid_env["TERMINAL_SPIKE_EMULATOR_MEMORY_MB"] = "1024"
        invalid = self.run_runner("--api", "35", "--suite", "full", env=invalid_env)
        self.assertNotEqual(0, invalid.returncode)
        self.assertIn("integer from 2048 through 8192", invalid.stderr)
        self.assertFalse(any(line.startswith("emulator ") for line in self.commands()))
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

        override_env = self.env.copy()
        override_env["TERMINAL_SPIKE_EMULATOR_MEMORY_MB"] = "6144"
        result = self.run_runner("--api", "35", "--suite", "full", env=override_env)
        self.assertEqual(0, result.returncode, result.stderr)
        emulator = [line for line in self.commands() if line.startswith("emulator ")]
        self.assertEqual(1, len(emulator))
        self.assertIn("-memory 6144", emulator[0])

    def test_current_android_installer_receives_selected_image_license_acceptance(self) -> None:
        android_cli = self.root / "sdk/cmdline-tools/latest/bin/android"
        self.write_tool(
            android_cli,
            'read -r acceptance\n'
            '[[ "$acceptance" == "y" ]]\n'
            'printf "android %s\\n" "$*" >> "$FAKE_SDK_LOG"\n',
        )

        result = self.run_runner("--api", "32", "--suite", "boundary")

        self.assertEqual(0, result.returncode, result.stderr)
        commands = self.commands()
        self.assertIn(
            "android sdk install system-images;android-32;google_apis;x86_64",
            commands,
        )
        self.assertFalse(any(line.startswith("sdkmanager ") for line in commands))

    def test_sdkmanager_fallback_receives_selected_image_license_acceptance(self) -> None:
        self.write_tool(
            self.root / "sdk/cmdline-tools/latest/bin/sdkmanager",
            'read -r acceptance\n'
            '[[ "$acceptance" == "y" ]]\n'
            'printf "sdkmanager %s\\n" "$*" >> "$FAKE_SDK_LOG"\n',
        )
        result = self.run_runner("--api", "32", "--suite", "boundary")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("sdkmanager system-images;android-32;google_apis;x86_64", self.commands())

    def test_android_cli_cache_failure_falls_back_to_same_image_and_still_fails_closed(self) -> None:
        self.write_tool(self.root / "sdk/cmdline-tools/latest/bin/android", 'exit 1\n')
        result = self.run_runner("--api", "27", "--suite", "full")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("sdkmanager system-images;android-27;default;x86_64", self.commands())
        self.write_tool(self.root / "sdk/cmdline-tools/latest/bin/sdkmanager", 'exit 1\n')
        self.log.unlink()
        result = self.run_runner("--api", "27", "--suite", "full")
        self.assertEqual(4, result.returncode)
        self.assertFalse(any(line.startswith("emulator ") for line in self.commands()))

    def test_old_image_logcat_clear_failure_does_not_suppress_tests(self) -> None:
        env = self.env.copy()
        env["FAKE_LOGCAT_CLEAR_FAIL"] = "1"
        result = self.run_runner("--api", "26", "--suite", "boundary", env=env)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue((self.output / "TEST-api26-boundary.xml").is_file())

    def test_rejects_old_tools_api_zero_before_starting_emulator(self) -> None:
        env = self.env.copy()
        env["FAKE_AVD_TARGET"] = "android-0"
        result = self.run_runner("--api", "37", "--suite", "boundary", env=env)
        self.assertEqual(4, result.returncode)
        self.assertIn("AVD target does not match requested API 37", result.stderr)
        self.assertFalse(any(line.startswith("emulator ") for line in self.commands()))

    def test_prefers_pinned_tools_over_legacy_latest(self) -> None:
        sdk = Path(self.env["ANDROID_SDK_ROOT"])
        (sdk / "cmdline-tools/latest").rename(sdk / "cmdline-tools/22.0")
        (sdk / "cmdline-tools/latest/bin").mkdir(parents=True)
        self.write_tool(sdk / "cmdline-tools/latest/bin/avdmanager", "exit 99\n")
        result = self.run_runner("--api", "37", "--suite", "boundary")
        self.assertEqual(0, result.returncode, result.stderr)

    def test_api37_required_suite_proves_external_permission_revocation_and_relaunch(self) -> None:
        result = self.run_runner("--api", "37", "--suite", "boundary")
        self.assertEqual(0, result.returncode, result.stderr)
        emulator = [line for line in self.commands() if line.startswith("emulator ")]
        self.assertIn("-gpu software -feature Vulkan -feature GuestAngle", emulator[0])
        evidence = self.output / "local-network-revocation-api37-boundary.txt"
        self.assertEqual(
            [
                "LOCAL_NETWORK_REVOCATION_E2E stage=grant status=pass",
                "LOCAL_NETWORK_REVOCATION_E2E stage=running status=pass",
                "LOCAL_NETWORK_REVOCATION_E2E stage=revoked status=pass",
                "LOCAL_NETWORK_REVOCATION_E2E stage=relaunched-denied status=pass",
            ],
            evidence.read_text(encoding="utf-8").splitlines(),
        )
        commands = self.commands()
        self.assertTrue(any("shell pm revoke" in line for line in commands))
        self.assertTrue(any("shell dumpsys activity activities" in line for line in commands))

    def test_boot_timeout_fails_without_install_and_still_cleans(self) -> None:
        env = self.env.copy()
        env["FAKE_BOOTED"] = "0"
        result = self.run_runner("--api", "26", "--suite", "boundary", env=env)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Timed out", result.stderr)
        self.assertFalse(any(" install " in f" {line} " for line in self.commands()))
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

    def test_non_emulator_identity_fails_before_install(self) -> None:
        env = self.env.copy()
        env["FAKE_QEMU"] = "0"
        result = self.run_runner("--api", "32", "--suite", "boundary", env=env)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Refusing non-emulator", result.stderr)
        self.assertFalse(any(" install " in f" {line} " for line in self.commands()))

    def test_preexisting_target_is_rejected_even_when_offline_or_unauthorized(self) -> None:
        for state in ("device", "offline", "unauthorized"):
            with self.subTest(state=state):
                self.log.unlink(missing_ok=True)
                env = self.env.copy()
                env["FAKE_DEVICES"] = f"emulator-5554\t{state}"
                result = self.run_runner("--api", "35", "--suite", "full", env=env)
                self.assertEqual(4, result.returncode, result.stderr)
                self.assertIn("already exists", result.stderr)
                self.assertFalse(any(line.startswith("emulator ") for line in self.commands()))
                self.assertEqual(["adb devices"], [line for line in self.commands() if line.startswith("adb ")])
                self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

    def test_inventory_failure_stops_before_launch_or_device_mutation(self) -> None:
        env = self.env.copy()
        env["FAKE_INVENTORY_FAIL"] = "1"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertEqual(4, result.returncode, result.stderr)
        self.assertIn("inventory", result.stderr)
        self.assertFalse(any(line.startswith("emulator ") for line in self.commands()))
        self.assertEqual(["adb devices"], [line for line in self.commands() if line.startswith("adb ")])
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

    def test_same_named_foreign_avd_appearing_after_inventory_is_not_adopted(self) -> None:
        env = self.env.copy()
        env["FAKE_AVD"] = "terminal-spike-api35-full"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertEqual(4, result.returncode, result.stderr)
        self.assertIn("AVD identity", result.stderr)
        self.assertFalse(any(" install " in f" {line} " or "settings put" in line for line in self.commands()))
        self.assertFalse(any(line.endswith(" emu kill") for line in self.commands()))
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

    def test_unrelated_existing_serial_does_not_block_the_owned_target(self) -> None:
        env = self.env.copy()
        env["FAKE_DEVICES"] = "emulator-5556\tdevice"
        result = self.run_runner("--api", "35", "--suite", "full", env=env)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse(any("-s emulator-5556" in line for line in self.commands()))

    def test_wrong_avd_cleanup_stops_only_the_process_started_by_this_runner(self) -> None:
        self.write_tool(
            self.root / "sdk/emulator/emulator",
            'printf "%s\\n" "$$" >"$FAKE_STATE_DIR/emulator.pid"\nexec tail -f /dev/null\n',
        )
        env = self.env.copy()
        env["FAKE_AVD"] = "unrelated-running-avd"

        result = self.run_runner("--api", "35", "--suite", "full", env=env)

        self.assertEqual(4, result.returncode, result.stderr)
        self.assertFalse(any(line.endswith(" emu kill") for line in self.commands()))
        self.assertFalse(any(" install " in f" {line} " for line in self.commands()))
        pid = int((self.state / "emulator.pid").read_text())
        with self.assertRaises(ProcessLookupError):
            os.kill(pid, 0)
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

    def test_failed_emulator_launch_does_not_close_an_existing_console_target(self) -> None:
        self.write_tool(self.root / "sdk/emulator/emulator", "exit 1\n")
        env = self.env.copy()
        env["FAKE_AVD"] = "unrelated-running-avd"

        result = self.run_runner("--api", "35", "--suite", "full", env=env)

        self.assertEqual(4, result.returncode, result.stderr)
        self.assertFalse(any(line.endswith(" emu kill") for line in self.commands()))
        self.assertFalse(any(" install " in f" {line} " for line in self.commands()))
        self.assertEqual([], list(self.tmp.glob("terminal-spike-avd.*")))

    def test_install_failure_is_bounded_and_never_starts_instrumentation(self) -> None:
        env = self.env.copy()
        env["FAKE_INSTALL_FAIL"] = "1"
        env["TERMINAL_SPIKE_INSTALL_ATTEMPTS"] = "2"
        env["TERMINAL_SPIKE_INSTALL_POLL_SECONDS"] = "0"
        result = self.run_runner("--api", "26", "--suite", "boundary", env=env)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Failed to install APK after bounded retries", result.stderr)
        self.assertFalse(any("ShellMain am instrument" in line for line in self.commands()))

    def test_zero_test_and_failure_outputs_fail(self) -> None:
        for output in ("OK (0 tests)", "FAILURES!!!\nTests run: 1, Failures: 1"):
            with self.subTest(output=output):
                env = self.env.copy()
                env["FAKE_INSTRUMENTATION_OUTPUT"] = output
                result = self.run_runner("--api", "33", "--suite", "boundary", env=env)
                self.assertNotEqual(0, result.returncode)
                shutil.rmtree(self.output, ignore_errors=True)
                self.log.unlink(missing_ok=True)

    def test_full_suite_rejects_missing_or_unexpected_contract_membership(self) -> None:
        fixtures = (
            (
                "INSTRUMENTATION_STATUS: class=com.example.OtherTest\n"
                "INSTRUMENTATION_STATUS: test=works\n"
                "INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)",
                "membership differs",
            ),
            (
                "INSTRUMENTATION_STATUS: class=com.example.Test\n"
                "INSTRUMENTATION_STATUS: test=works\n"
                "INSTRUMENTATION_STATUS_CODE: -4\nOK (1 test)",
                "skip identity differs",
            ),
        )
        for output, expected_error in fixtures:
            with self.subTest(expected_error=expected_error):
                env = self.env.copy()
                env["FAKE_INSTRUMENTATION_OUTPUT"] = output
                result = self.run_runner("--api", "35", "--suite", "full", env=env)
                self.assertNotEqual(0, result.returncode)
                self.assertIn(expected_error, result.stderr)
                shutil.rmtree(self.output, ignore_errors=True)
                self.log.unlink(missing_ok=True)

    def test_explicit_diagnostic_filter_bypasses_release_suite_contract(self) -> None:
        env = self.env.copy()
        env["FAKE_INSTRUMENTATION_OUTPUT"] = (
            "INSTRUMENTATION_STATUS: class=com.example.DiagnosticTest\n"
            "INSTRUMENTATION_STATUS: test=focused\n"
            "INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)"
        )
        result = self.run_runner(
            "--api",
            "35",
            "--suite",
            "full",
            "--test-filter",
            "com.example.DiagnosticTest#focused",
            env=env,
        )
        self.assertEqual(0, result.returncode, result.stderr)

    def test_openssh_requires_key_and_all_named_tests_without_skips(self) -> None:
        missing = self.run_runner("--api", "35", "--suite", "openssh")
        self.assertNotEqual(0, missing.returncode)
        key = self.root / "fixture key"
        key.write_text("private fixture", encoding="utf-8")
        env = self.env.copy()
        env["FAKE_INSTRUMENTATION_OUTPUT"] = "OK (4 tests)"
        incomplete = self.run_runner(
            "--api", "35", "--suite", "openssh", "--private-key-file", str(key), env=env
        )
        self.assertNotEqual(0, incomplete.returncode)
        adb = [line for line in self.commands() if line.startswith("adb ")]
        self.assertTrue(any("reverse tcp:22222 tcp:22222" in line for line in adb))
        instrumentation = [line for line in adb if "ShellMain am instrument" in line]
        self.assertEqual(1, len(instrumentation))
        self.assertIn("sshE2eHost 127.0.0.1", instrumentation[0])
        self.assertIn("terminalSpikeSftpHost 127.0.0.1", instrumentation[0])

    def test_api37_lan_openssh_uses_private_gateway_and_requires_both_methods(self) -> None:
        wrong_api = self.run_runner("--api", "35", "--suite", "lan-openssh")
        self.assertNotEqual(0, wrong_api.returncode)
        self.assertIn("pinned to API 37", wrong_api.stderr)

        env = self.env.copy()
        env["FAKE_INSTRUMENTATION_OUTPUT"] = (
            "INSTRUMENTATION_STATUS: class=com.yanjiyu.terminalspike.connection.LocalNetworkSocketRuntimeTest\n"
            "INSTRUMENTATION_STATUS: test=deniedPermissionBlocksRawTcpAndProductionSshBeforeProtocolTraffic\n"
            "INSTRUMENTATION_STATUS_CODE: 0\n"
            "INSTRUMENTATION_STATUS: class=com.yanjiyu.terminalspike.connection.LocalNetworkSocketRuntimeTest\n"
            "INSTRUMENTATION_STATUS: test=grantedPermissionCompletesProductionSshAndSftpAgainstTheSameLanServer\n"
            "INSTRUMENTATION_STATUS_CODE: 0\nOK (2 tests)"
        )
        result = self.run_runner("--api", "37", "--suite", "lan-openssh", env=env)
        self.assertEqual(0, result.returncode, result.stderr)
        instrumentation = [
            line for line in self.commands() if "ShellMain am instrument" in line
        ]
        self.assertEqual(1, len(instrumentation))
        self.assertIn("terminalSpikeLanHost 10.0.2.2", instrumentation[0])
        self.assertIn("terminalSpikeRunApi37Lan true", instrumentation[0])

    def test_clean_install_backup_uninstalls_and_restores_both_encrypted_archives(self) -> None:
        wrong_api = self.run_runner("--api", "36", "--suite", "backup-clean-install")
        self.assertNotEqual(0, wrong_api.returncode)
        self.assertIn("pinned to API 35", wrong_api.stderr)

        dry_run = self.run_runner(
            "--api", "35", "--suite", "backup-clean-install", "--dry-run"
        )
        self.assertEqual(0, dry_run.returncode, dry_run.stderr)
        self.assertIn("isolation=uninstall-reinstall", dry_run.stdout)

        result = self.run_runner("--api", "35", "--suite", "backup-clean-install")
        self.assertEqual(0, result.returncode, result.stderr)
        evidence = self.output / "backup-clean-install-api35.txt"
        self.assertTrue(evidence.is_file())
        self.assertIn("old_private_state=absent", evidence.read_text(encoding="utf-8"))
        self.assertTrue((self.output / "TEST-api35-backup-clean-install-export.xml").is_file())
        self.assertTrue((self.output / "TEST-api35-backup-clean-install-restore-standard.xml").is_file())
        self.assertTrue((self.output / "TEST-api35-backup-clean-install-restore-full.xml").is_file())
        commands = self.commands()
        self.assertTrue(any("uninstall com.yanjiyu.terminalspike" in line for line in commands))
        direct_stages = [
            line for line in commands
            if "shell am instrument" in line and "terminalSpikeBackupCleanInstallStage" in line
        ]
        self.assertEqual(3, len(direct_stages))
        self.assertTrue(any(" export " in f" {line} " for line in direct_stages))
        self.assertTrue(any(" restore-standard " in f" {line} " for line in direct_stages))
        self.assertTrue(any(" restore-full " in f" {line} " for line in direct_stages))
        self.assertEqual(
            2,
            sum(line.endswith("uninstall com.yanjiyu.terminalspike") for line in commands),
        )


if __name__ == "__main__":
    unittest.main()
