"""Static contracts for the one-click Windows camera launcher.

These tests intentionally parse or inspect scripts without executing the GUI,
worker, relay, Android build, or ADB commands.
"""

from __future__ import annotations

import shutil
import subprocess
from pathlib import Path

import pytest


RELAY_ROOT = Path(__file__).resolve().parents[1]
START_SCRIPT = RELAY_ROOT / "start-alpha-camera-demo.ps1"
GUI_SCRIPT = RELAY_ROOT / "launch-alpha-camera.ps1"
CMD_LAUNCHER = RELAY_ROOT / "Alpha Camera Launcher.cmd"


def _read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def _powershells() -> list[str]:
    executables = [
        executable
        for executable in (shutil.which("pwsh"), shutil.which("powershell"))
        if executable
    ]
    if not executables:
        pytest.skip("PowerShell is unavailable")
    return list(dict.fromkeys(executables))


@pytest.mark.parametrize("script", [START_SCRIPT, GUI_SCRIPT])
def test_powershell_script_parses_without_errors(script: Path) -> None:
    command = (
        "$tokens=$null;$errors=$null;"
        f"[System.Management.Automation.Language.Parser]::ParseFile("
        f"'{str(script).replace(chr(39), chr(39) * 2)}',"
        "[ref]$tokens,[ref]$errors)|Out-Null;"
        "if($errors.Count){$errors|ForEach-Object{$_.Message};exit 1}"
    )

    for executable in _powershells():
        result = subprocess.run(
            [executable, "-NoProfile", "-NonInteractive", "-Command", command],
            check=False,
            capture_output=True,
            text=True,
            timeout=15,
        )
        assert result.returncode == 0, (
            f"{executable}: {result.stdout}{result.stderr}"
        )


def test_camera_is_released_before_relay_and_android_listener_start() -> None:
    source = _read(START_SCRIPT)

    force_stop = source.index(
        "Invoke-Adb shell am force-stop com.ubt.mini.videolive"
    )
    camera_empty = source.index(
        "Wait-Until -FailureMessage 'The robot camera still has an active owner'"
    )
    relay_start = source.index("$spawnedRelay = Start-Process")
    main_activity = source.index(
        "com.ubtrobot.mini.sdkdemo.debug/com.ubtrobot.mini.sdkdemo.lan.MainActivity"
    )

    assert force_stop < camera_empty < relay_start < main_activity


def test_worker_bootstraps_once_and_invokes_launcher_with_detected_ip() -> None:
    source = _read(GUI_SCRIPT)

    venv_guard = source.index(
        "if (-not (Test-Path -LiteralPath $venvPython))"
    )
    create_venv = source.index("Invoke-CheckedCommand $py -m venv .venv")
    install_requirements = source.index(
        "Invoke-CheckedCommand $venvPython -m pip install -r requirements.txt"
    )
    existing_venv_branch = source.index("} else {", install_requirements)
    resolve_ip = source.index("$relayAddress = Resolve-RelayAddress")
    adb_preflight = source.index("$connected = & $adb devices")
    cleanup_owned_relay = source.index("Stop-OwnedRelayIfPresent", resolve_ip)
    invoke_launcher = source.index("& $launcher")

    assert venv_guard < create_venv < install_requirements < existing_venv_branch
    assert adb_preflight < resolve_ip < cleanup_owned_relay < invoke_launcher
    assert "-RelayAddress $relayAddress" in source
    assert "$env:ANDROID_HOME = $androidSdk" in source
    assert "$env:ANDROID_SDK_ROOT = $androidSdk" in source
    assert "$credentialDump = $env:ALPHA_TRTC_CREDENTIAL_DUMP" in source
    assert "$credentialDump = $DefaultCredentialDump" in source
    assert "$env:ALPHA_TRTC_CREDENTIAL_DUMP = $credentialDump" in source


def test_worker_only_stops_a_relay_matching_ownership_metadata() -> None:
    source = _read(GUI_SCRIPT)

    assert "Get-Content -Raw -LiteralPath $ownershipPath | ConvertFrom-Json" in source
    assert "$ownership.serial -ne $Serial" in source
    assert "[int]$ownership.port -ne $Port" in source
    assert "[int]$listeners[0] -ne $expectedPid" in source
    assert "$process.CommandLine -notmatch 'uvicorn'" in source
    assert "$process.CommandLine -notmatch 'app\\.main:app'" in source
    assert "Stop-Process -Id $expectedPid -Force" in source


def test_cmd_launches_gui_script_in_sta_mode() -> None:
    source = _read(CMD_LAUNCHER).lower()

    assert "launch-alpha-camera.ps1" in source
    assert "-sta" in source
    assert "-worker" not in source
    assert "pwsh.exe" in source
    assert "powershell.exe" in source


def test_gui_timer_handles_empty_log_files_without_null_method_calls() -> None:
    source = _read(GUI_SCRIPT)

    assert "$output = ''" in source
    assert "if (Test-Path -LiteralPath $stdoutPath)" in source
    assert "$errorOutput = ''" in source
    assert "if (Test-Path -LiteralPath $stderrPath)" in source
    assert '$logBox.Text = "$output$errorOutput".Trim()' in source
    assert "$statusLabel.Text = \"Launcher error: $($_.Exception.Message)\"" in source
    assert "-Id $workerProcess.Id" in source


def test_launcher_sources_do_not_embed_private_key_material() -> None:
    combined = "\n".join(
        _read(path) for path in (START_SCRIPT, GUI_SCRIPT, CMD_LAUNCHER)
    )
    lowered = combined.lower()

    assert "-----begin private key-----" not in lowered
    assert "-----begin ec private key-----" not in lowered
    assert "-----begin encrypted private key-----" not in lowered
    assert "sdksecretkey" not in lowered
