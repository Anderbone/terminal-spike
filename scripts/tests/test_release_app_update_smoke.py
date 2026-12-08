from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import unittest


SOURCE_ROOT = Path(__file__).resolve().parents[2]


class ReleaseAppUpdateSmokeTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory(prefix="terminal spike release smoke ")
        self.root = Path(self.temporary.name)
        self.fixture = self.root / "integration-tests/openssh"
        self.fixture.mkdir(parents=True)
        scripts = self.root / "scripts"
        scripts.mkdir()
        shutil.copy2(SOURCE_ROOT / "scripts/terminal_test_markers.py", scripts / "terminal_test_markers.py")
        shutil.copy2(
            SOURCE_ROOT / "integration-tests/openssh/release-app-install-update-smoke.sh",
            self.fixture / "release-app-install-update-smoke.sh",
        )
        self.runner = self.fixture / "release-app-install-update-smoke.sh"
        self.runner.chmod(0o755)
        (self.fixture / "compose.yaml").write_text("services: {}\n", encoding="utf-8")
        self.write_tool(
            self.fixture / "smoke.sh",
            r'''printf 'smoke\n' >> "$FAKE_COMMAND_LOG"
[[ "${FAKE_SMOKE_FAIL:-0}" != "1" ]]
''',
        )
        self.bin = self.root / "fake tools"
        self.bin.mkdir()
        self.write_tool(self.bin / "java", ":\n")
        self.log = self.root / "commands.log"
        self.initial_apk = self.root / "initial app.apk"
        self.update_apk = self.root / "update app.apk"
        self.initial_apk.write_bytes(b"initial")
        self.update_apk.write_bytes(b"update")
        self.serial = "emulator-5560"
        self.write_tool(
            self.bin / "adb",
            r'''printf 'adb %s\n' "$*" >> "$FAKE_COMMAND_LOG"
case "$*" in
  "devices -l")
    printf 'List of devices attached\n%s\tdevice product:sdk model:sdk device:emu transport_id:9\n' "$FAKE_SERIAL"
    ;;
  *" get-state") printf 'device\n' ;;
  *"shell getprop ro.kernel.qemu") printf '%s\n' "${FAKE_QEMU:-1}" ;;
  *"emu avd name") printf '%s\nOK\n' "${FAKE_AVD:-terminal-spike-release-test}" ;;
  *"shell pm list packages"*) : ;;
  *" install "*) [[ "${FAKE_INSTALL_FAIL:-0}" != "1" ]] ;;
esac
''',
        )
        self.write_tool(
            self.bin / "apksigner",
            r'''printf 'apksigner %s\n' "$*" >> "$FAKE_COMMAND_LOG"
case "$*" in
  *"update app.apk") cert=${FAKE_UPDATE_CERT:-CERTIFICATE_A} ;;
  *) cert=CERTIFICATE_A ;;
esac
printf '%s certificate SHA-256 digest: %s\n' "${FAKE_SIGNER_PREFIX:-Signer #1}" "$cert"
''',
        )
        self.write_tool(
            self.bin / "aapt",
            r'''printf 'aapt %s\n' "$*" >> "$FAKE_COMMAND_LOG"
case "$*" in
  *"update app.apk") package=${FAKE_UPDATE_PACKAGE:-com.yanjiyu.terminalspike}; version=${FAKE_UPDATE_VERSION:-2} ;;
  *) package=${FAKE_INITIAL_PACKAGE:-com.yanjiyu.terminalspike}; version=${FAKE_INITIAL_VERSION:-1} ;;
esac
printf "package: name='%s' versionCode='%s' versionName='test'\n" "$package" "$version"
''',
        )
        self.write_tool(
            self.bin / "docker",
            r'''printf 'docker %s\n' "$*" >> "$FAKE_COMMAND_LOG"
''',
        )
        self.env = os.environ.copy()
        self.env.update(
            {
                "ADB": str(self.bin / "adb"),
                "APKSIGNER": str(self.bin / "apksigner"),
                "AAPT": str(self.bin / "aapt"),
                "PATH": f"{self.bin}:{self.env['PATH']}",
                "FAKE_COMMAND_LOG": str(self.log),
                "FAKE_SERIAL": self.serial,
                "JAVA_HOME": "",
                "TMPDIR": str(self.root),
            }
        )

    def tearDown(self) -> None:
        self.temporary.cleanup()

    def write_tool(self, path: Path, body: str) -> None:
        path.write_text("#!/usr/bin/env bash\nset -euo pipefail\n" + body, encoding="utf-8")
        path.chmod(0o755)

    def run_runner(self, *, env: dict[str, str] | None = None, serial: str | None = None):
        return subprocess.run(
            [str(self.runner), serial or self.serial, str(self.initial_apk), str(self.update_apk)],
            cwd=self.root,
            env=env or self.env,
            check=False,
            capture_output=True,
            text=True,
            timeout=10,
        )

    def commands(self) -> list[str]:
        return self.log.read_text(encoding="utf-8").splitlines() if self.log.exists() else []

    def test_unsafe_serial_is_rejected_before_any_external_command(self) -> None:
        result = self.run_runner(serial="emulator-5560;bad")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual([], self.commands())

    def test_physical_or_wrong_avd_target_is_rejected_before_fixture_and_install(self) -> None:
        for variable, value in (("FAKE_QEMU", "0"), ("FAKE_AVD", "personal-phone")):
            with self.subTest(variable=variable):
                env = self.env.copy()
                env[variable] = value
                result = self.run_runner(env=env)
                self.assertNotEqual(0, result.returncode)
                commands = self.commands()
                self.assertFalse(any(line.startswith("docker ") for line in commands))
                self.assertFalse(any(" install " in f" {line} " for line in commands))
                self.log.unlink(missing_ok=True)

    def test_mismatched_certificate_package_or_version_is_rejected_before_fixture(self) -> None:
        cases = (
            ("FAKE_UPDATE_CERT", "CERTIFICATE_B"),
            ("FAKE_UPDATE_PACKAGE", "example.not.the.app"),
            ("FAKE_INITIAL_VERSION", "3"),
        )
        for variable, value in cases:
            with self.subTest(variable=variable):
                env = self.env.copy()
                env[variable] = value
                result = self.run_runner(env=env)
                self.assertNotEqual(0, result.returncode)
                self.assertFalse(any(line.startswith("docker ") for line in self.commands()))
                self.log.unlink(missing_ok=True)

    def test_versioned_signer_output_preserves_certificate_continuity_check(self) -> None:
        for prefix in ("V2 Signer:", "V3 Signer:", "V3.1 Signer:"):
            with self.subTest(prefix=prefix):
                env = self.env.copy()
                env["FAKE_SIGNER_PREFIX"] = prefix
                env["FAKE_SMOKE_FAIL"] = "1"
                result = self.run_runner(env=env)
                self.assertIn("stage=preflight status=pass", result.stdout)
                self.assertIn("stage=fixture status=start", result.stdout)
                self.log.unlink(missing_ok=True)

                env["FAKE_UPDATE_CERT"] = "CERTIFICATE_B"
                result = self.run_runner(env=env)
                self.assertNotEqual(0, result.returncode)
                self.assertIn("same signing certificate", result.stderr)
                self.assertFalse(any(line.startswith("docker ") for line in self.commands()))
                self.log.unlink(missing_ok=True)

    def test_fixture_start_failure_is_cleaned_without_installing(self) -> None:
        env = self.env.copy()
        env["FAKE_SMOKE_FAIL"] = "1"
        result = self.run_runner(env=env)
        self.assertNotEqual(0, result.returncode)
        commands = self.commands()
        self.assertEqual(1, commands.count("smoke"))
        self.assertEqual(2, sum(line.endswith(" down") for line in commands if line.startswith("docker ")))
        self.assertFalse(any(" install " in f" {line} " for line in commands))
        self.assertEqual([], list(self.root.glob("terminal-spike-release-smoke.*")))

    def test_install_failure_rechecks_exact_avd_and_always_stops_fixture(self) -> None:
        env = self.env.copy()
        env["FAKE_INSTALL_FAIL"] = "1"
        result = self.run_runner(env=env)
        self.assertNotEqual(0, result.returncode)
        commands = self.commands()
        adb = [line for line in commands if line.startswith("adb ")]
        scoped = [line for line in adb if line != "adb devices -l"]
        self.assertTrue(scoped)
        self.assertTrue(all(line.startswith(f"adb -s {self.serial} ") for line in scoped))
        self.assertGreaterEqual(adb.count("adb devices -l"), 3)
        self.assertEqual(2, sum(line.endswith(" down") for line in commands if line.startswith("docker ")))
        self.assertEqual([], list(self.root.glob("terminal-spike-release-smoke.*")))

    def test_current_ui_contract_uses_connections_and_opt_in_password_flow(self) -> None:
        text = self.runner.read_text(encoding="utf-8")
        self.assertIn('wait_for_ui_text "Connections"', text)
        self.assertIn('tap_node content-desc "Add host"', text)
        self.assertIn('fixture_host=10.0.2.2', text)
        self.assertIn('tap_node content-desc "Connect to $fixture_host"', text)
        self.assertNotIn('adb reverse ', text)
        self.assertIn('node_center text "Open shell"', text)
        self.assertIn("credential=prompted_after_update", text)
        self.assertNotIn('wait_for_ui_text "Workspace"', text)
        self.assertNotIn('tap_node text "New connection"', text)
        self.assertNotIn('tap_node text "Save host details"', text)

    def test_connections_complete_real_first_run_guide_and_keep_blockers_red(self) -> None:
        source = self.runner.read_text(encoding="utf-8")
        helper = "wait_for_connections() {" + source.split("wait_for_connections() {", 1)[1].split("\n}\n", 1)[0] + "\n}\n"
        probe = r'''
page=$1
stuck=$2
taps=0
dump_ui() { :; }
node_center() {
    if [ "$2" = Connections ] && [ "$page" -eq 4 ]; then printf '10 20'; fi
    if [ "$2" = 'Getting started' ] && [ "$page" -lt 4 ]; then printf '10 20'; fi
}
tap_node() {
    [ "$*" = 'text Next' ] || exit 2
    taps=$((taps + 1))
    if [ "$stuck" = no ]; then page=$((page + 1)); fi
}
log_stage() { :; }
sleep() { :; }
''' + helper + r'''
code=0
wait_for_connections || code=$?
printf 'taps=%s code=%s\n' "$taps" "$code"
exit "$code"
'''
        for page, stuck, code, taps in ((0, "no", 0, 4), (4, "no", 0, 0), (0, "yes", 1, 4)):
            with self.subTest(page=page, stuck=stuck):
                result = subprocess.run(
                    ["sh", "-c", probe, "guide-probe", str(page), stuck],
                    capture_output=True, text=True, timeout=5,
                )
                self.assertEqual(code, result.returncode, result.stderr)
                self.assertIn(f"taps={taps} code={code}", result.stdout)

    def test_terminal_readiness_opens_shell_from_the_current_session_chooser(self) -> None:
        import xml.etree.ElementTree as ET

        strings = ET.parse(SOURCE_ROOT / "app/src/main/res/values/strings.xml").getroot()
        title = next(item.text for item in strings if item.get("name") == "tmux_selector_title")
        source = self.runner.read_text(encoding="utf-8")
        ready = "wait_for_terminal_ready() {" + source.split("wait_for_terminal_ready() {", 1)[1].split("\n}\n", 1)[0] + "\n}\n"
        probe = r'''
ui_xml=$1
title=$2
opened=0
dump_ui() {
    if [ "$opened" -eq 0 ]; then
        printf '<hierarchy><node text="%s" /><node text="Open shell" /></hierarchy>' "$title" > "$ui_xml"
    else
        printf '<hierarchy><node content-desc="Native terminal renderer" /></hierarchy>' > "$ui_xml"
    fi
}
node_center() { printf '10 20'; }
adb() { [ "$*" = 'shell input tap 10 20' ] && opened=1; }
log_stage() { :; }
sleep() { :; }
dismiss_notification_rationale_from_dump() { return 1; }
''' + ready + r'''
wait_for_terminal_ready || exit 1
[ "$opened" -eq 1 ]
'''
        result = subprocess.run(
            ["sh", "-c", probe, "chooser-probe", str(self.root / "ui.xml"), title],
            capture_output=True, text=True, timeout=10,
        )
        self.assertEqual(0, result.returncode, result.stderr)

    def test_marker_input_opens_typing_only_when_needed_and_accepts_edittext(self) -> None:
        source = self.runner.read_text(encoding="utf-8")
        helper = "ensure_buffered_input() {" + source.split("ensure_buffered_input() {", 1)[1].split("\n}\n", 1)[0] + "\n}\n"
        probe = r'''
ui_xml=$1
typing=$2
dump_ui() {
    if [ "$typing" = yes ]; then
        printf '<hierarchy><node content-desc="Buffered terminal input" class="android.widget.EditText" /></hierarchy>' > "$ui_xml"
    else
        printf '<hierarchy><node content-desc="Type" class="android.widget.Button" /></hierarchy>' > "$ui_xml"
    fi
}
tap_node() {
    [ "$#" -eq 2 ] || return 1
    printf '%s\n' "$2"
    if [ "$2" = Type ]; then typing=yes; fi
    [ "$typing" = yes ]
}
''' + helper + '\nensure_buffered_input\n'
        for typing, expected in (("yes", ["Buffered terminal input"]),
                                 ("no", ["Type", "Buffered terminal input"])):
            with self.subTest(typing=typing):
                result = subprocess.run(
                    ["sh", "-ec", probe, "input-probe", str(self.root / "ui.xml"), typing],
                    capture_output=True, text=True, timeout=10,
                )
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual(expected, result.stdout.splitlines())

    def test_ui_capture_recovers_one_truncated_transfer_but_bounds_persistent_failure(self) -> None:
        source = self.runner.read_text(encoding="utf-8")
        capture = "dump_ui() {" + source.split("dump_ui() {", 1)[1].split("\n}\n", 1)[0] + "\n}\n"
        probe = r'''
ui_xml=$1
mode=$2
captures=0
adb() {
    if [ "$1" = shell ]; then
        captures=$((captures + 1))
    elif [ "$mode" = always ] || [ "$captures" -eq 1 ]; then
        printf '<hierarchy><node'
    else
        printf '<hierarchy><node text="ready" /></hierarchy>'
    fi
}
''' + capture + r'''
result=0
dump_ui || result=$?
printf 'captures=%s\n' "$captures"
exit "$result"
'''
        for mode, expected_captures, expected_code in (("once", 2, 0), ("always", 3, 1)):
            with self.subTest(mode=mode):
                result = subprocess.run(
                    ["sh", "-c", probe, "capture-probe", str(self.root / "ui.xml"), mode],
                    capture_output=True, text=True, timeout=10,
                )
                self.assertEqual(expected_code, result.returncode, result.stderr)
                self.assertIn(f"captures={expected_captures}", result.stdout)


if __name__ == "__main__":
    unittest.main()
