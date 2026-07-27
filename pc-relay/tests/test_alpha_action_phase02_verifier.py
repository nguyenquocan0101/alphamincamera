"""Static safety contracts for the bounded Phase 02 locked-arm smoke."""

from pathlib import Path


RELAY_ROOT = Path(__file__).resolve().parents[1]
VERIFIER = RELAY_ROOT / "verify-alpha-action-phase02.ps1"
PHASE00 = RELAY_ROOT / "verify-alpha-action-phase00.ps1"


def _source() -> str:
    assert VERIFIER.is_file()
    return VERIFIER.read_text(encoding="utf-8")


def test_phase02_pins_robot_source_and_golden_hash() -> None:
    source = _source().lower()
    assert "010058yud18082406465" in source
    assert "eaa019ubt10000401" in source
    assert "/system/files/actions/move_forward_avatar.ubx" in source
    assert (
        "82420750b70b2d46d421cf872e885b2cf9c034da427af23b452a16d7fc7e5b5e"
        in source
    )


def test_phase02_exports_through_the_production_compiler_test() -> None:
    source = _source()
    assert "LockedArmActionHardwareExporterTest" in source
    assert "ALPHA_UBX_FIXTURE" in source
    assert "ALPHA_UBX_EXPORT_PATH" in source
    assert ":lan-controller:testDebugUnitTest" in source
    assert "Push-Location $AndroidRoot" in source
    assert "Pop-Location" in source


def test_phase02_reuses_accepted_atomic_play_stop_cleanup_gate() -> None:
    source = _source()
    assert "verify-alpha-action-phase00.ps1" in source
    assert "CandidateFile" in source
    assert "& $Phase00Verifier @phase00Arguments" in source

    phase00_source = PHASE00.read_text(encoding="utf-8")
    assert "stopCustomizeActionByName" in phase00_source
    assert "stopAction" in phase00_source
    assert "Remove-ManagedProviderRow" in phase00_source
    assert "CandidateFile" in phase00_source


def test_phase02_never_writes_or_remounts_system_partition() -> None:
    source = _source().lower()
    assert " remount" not in source
    assert "mount -o rw" not in source
    assert "push /system" not in source
    assert "mv /system" not in source
    assert "rm /system" not in source


def test_phase02_uses_scoped_os_temp_cleanup() -> None:
    source = _source()
    assert "[IO.Path]::GetTempPath()" in source
    assert "$resolvedTemporaryRoot.StartsWith(" in source
    assert "Remove-Item -LiteralPath $resolvedTemporaryRoot -Recurse -Force" in source
