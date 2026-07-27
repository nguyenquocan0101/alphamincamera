"""Static contracts for the non-mutating Phase 00 action verifier.

The verifier is deliberately inspected rather than executed here: the RED
step must be safe to run without a connected robot and must never invoke ADB.
"""

from __future__ import annotations

import re
import shutil
import subprocess
from pathlib import Path


RELAY_ROOT = Path(__file__).resolve().parents[1]
VERIFIER = RELAY_ROOT / "verify-alpha-action-phase00.ps1"
PROBE_ACTIVITY = (
    RELAY_ROOT.parent
    / "alpha-code-android"
    / "lan-controller"
    / "src"
    / "debug"
    / "java"
    / "com"
    / "ubtrobot"
    / "mini"
    / "sdkdemo"
    / "lan"
    / "CustomActionPhase00ProbeActivity.java"
)


def _source() -> str:
    assert VERIFIER.is_file(), (
        "Phase 00 verifier is not implemented: "
        "pc-relay/verify-alpha-action-phase00.ps1"
    )
    return VERIFIER.read_text(encoding="utf-8")


def test_verifier_pins_the_exact_canonical_source_and_deployed_paths() -> None:
    source = _source().lower()

    expected_paths = (
        r"w:\devpool\alphamincamera\pc-relay\alpha camera launcher.cmd",
        r"w:\devpool\alphamincamera\pc-relay\launch-alpha-camera.ps1",
        r"w:\devpool\alphamincamera\pc-relay\start-alpha-camera-demo.ps1",
        r"w:\devpool\alphamincamera\alpha-code-android",
        r"w:\devpool\alphamincamera\alpha-code-android"
        r"\lan-controller\build\outputs\apk\debug\lan-controller-debug.apk",
        r"w:\devpool\alphamincamera\mbot",
        r"w:\devpool\alphamincamera\pc-relay\run-trtc-demo.ps1",
    )
    for expected in expected_paths:
        assert expected in source

    assert ":lan-controller" in source
    assert (
        "com.ubtrobot.mini.sdkdemo.debug/"
        "com.ubtrobot.mini.sdkdemo.lan.mainactivity"
    ) in source
    assert "app.main:app" in source
    assert "--host 0.0.0.0" in source
    assert "--port 8765" in source


def test_verifier_validates_fixed_robot_identity_and_read_only_source() -> None:
    source = _source()
    lowered = source.lower()

    assert "010058YUD18082406465" in source
    assert "EAA019UBT10000401" in source
    assert re.search(r"(?i)usbserial.+-ne.+010058yud18082406465", source)
    assert re.search(r"(?i)robotserial.+-ne.+eaa019ubt10000401", source)
    assert "/system/files/actions/move_forward_avatar.ubx" in source
    assert re.search(r"(?i)(exec-out|pull).+move_forward_avatar\.ubx", source)

    forbidden_system_writes = (
        r"(?i)adb\b[^\r\n]*\bpush\b[^\r\n]*/system",
        r"(?i)\b(remount|mount\s+-o\s+rw)\b",
        r"(?i)\b(cp|mv|rm|chmod|chown)\b[^\r\n]*/system/",
    )
    for pattern in forbidden_system_writes:
        assert re.search(pattern, source) is None, lowered


def test_verifier_uses_managed_atomic_custom_copy() -> None:
    source = _source()
    lowered = source.lower()

    assert "/sdcard/customize/actions" in source
    assert "alpha_locked_forward_phase00_" in lowered
    assert ".tmp" in lowered
    assert re.search(
        r"(?i)\bmv\b[^\r\n]*/sdcard/customize/actions/[^\r\n]*\.tmp"
        r"[^\r\n]*/sdcard/customize/actions/",
        source,
    )
    assert re.search(r"(?i)(same.directory|same-directory|atomic)", source)


def test_verifier_records_hash_equality_and_full_rollback_baseline() -> None:
    lowered = _source().lower()

    required_json_fields = (
        "systemsha256before",
        "copiedsha256",
        "systemsha256after",
        "sourcepath",
        "sourcesize",
        "custompath",
        "sdkactionid",
        "startedatutc",
        "finishedatutc",
        "packagename",
        "packageversion",
        "packagesignaturesha256",
        "installedapkpath",
        "installedapksha256",
        "runningcomponent",
        "custominventorybefore",
    )
    for field in required_json_fields:
        assert field in lowered

    assert re.search(
        r"systemsha256before\s+-ne\s+\$?[a-z0-9_.]*copiedsha256", lowered
    )
    assert re.search(
        r"systemsha256before\s+-ne\s+\$?[a-z0-9_.]*systemsha256after", lowered
    )


def test_verifier_requires_custom_list_play_and_both_stop_layers() -> None:
    lowered = _source().lower()

    evidence_fields = (
        "custominventoryaftercopy",
        "custominventoryaftercleanup",
        "customplayattempted",
        "namedstopattempted",
        "globalstopattempted",
        "terminalstate",
    )
    for field in evidence_fields:
        assert field in lowered

    assert "playcustomizeaction" in lowered
    assert "stopcustomizeactionbyname" in lowered
    assert "stopaction" in lowered


def test_verifier_discovers_embedded_sdk_id_from_two_clean_inventories() -> None:
    source = _source()
    lowered = source.lower()

    assert "customfileinventorybefore" in lowered
    assert "probeinventorybefore" in lowered
    assert "probeinventoryaftercopy" in lowered
    assert lowered.count("customactionids") >= 2

    pre_copy_guard = re.search(
        r"(?is)if\s*\(\s*\$customfileinventorybefore\.count\s+-ne\s+0\s*\)"
        r".{0,300}?throw",
        source,
    )
    assert pre_copy_guard

    before_inventory = lowered.index("probeinventorybefore")
    after_inventory = lowered.index("probeinventoryaftercopy")
    sdk_assignment = re.search(
        r"(?i)\$sdkactionid\s*=.*\$probeinventoryaftercopy",
        source,
    )
    assert sdk_assignment
    assert before_inventory < after_inventory < sdk_assignment.start()
    assert pre_copy_guard.start() < sdk_assignment.start()


def test_verifier_explicitly_requests_vendor_custom_action_scan() -> None:
    source = _source()
    lowered = source.lower()

    assert "com.ubtrobot.mini.action.scan_action" in lowered
    assert "com.ubtrobot.action_provider" in lowered
    assert re.search(
        r"(?is)\bam\b.{0,120}\bstartservice\b"
        r".{0,240}\$vendoractionscanintent"
        r".{0,240}\bscan_sdcard\b.{0,80}\btrue\b",
        source,
    )
    assert "vendorscanrequested" in lowered

    copy_publish = lowered.index("same-directory atomic publish")
    scan_request = lowered.index("invoke-vendorcustomactionscan", copy_publish)
    after_inventory = lowered.index("$probeinventoryaftercopy =", scan_request)
    assert copy_publish < scan_request < after_inventory


def test_verifier_cleanup_is_scoped_to_its_managed_file() -> None:
    source = _source()
    lowered = source.lower()

    assert re.search(r"(?i)startswith\([^\r\n]*managedprefix", source)
    assert re.search(r"(?i)\brm\b[^\r\n]*\$custompath", source)

    forbidden_cleanup = (
        "rm -rf",
        "/sdcard/customize/actions/*",
        "rm /sdcard/customize/actions",
    )
    for command in forbidden_cleanup:
        assert command not in lowered


def test_verifier_emits_safe_json_without_credential_material() -> None:
    lowered = _source().lower()

    assert "convertto-json" in lowered
    assert "outputjson" in lowered
    forbidden_material = (
        "alpha_trtc_credential_dump",
        "sdksecretkey",
        "usersig",
        "private key",
        "-----begin",
    )
    for secret in forbidden_material:
        assert secret not in lowered


def test_verifier_has_robot_free_source_only_and_dry_run_modes() -> None:
    source = _source()

    assert re.search(r"(?i)\[switch\]\s*\$sourceonly", source)
    assert re.search(r"(?i)\[switch\]\s*\$dryrun", source)
    assert re.search(r"(?i)if\s*\(\s*\$sourceonly\s*\)", source)
    assert re.search(r"(?i)if\s*\(\s*\$dryrun\s*\)", source)
    assert re.search(r"(?i)sourceonly[^\r\n]*(return|exit)", source)
    assert re.search(r"(?i)dryrun[^\r\n]*(return|exit)", source)


def test_verifier_tolerates_robot_with_no_resumed_activity() -> None:
    source = _source()

    assert "$runningActivity =" in source
    assert re.search(
        r"(?is)if\s*\(\s*\$null\s+-eq\s+\$runningActivity\s*\)"
        r".{0,120}['\"]{2}",
        source,
    )


def test_debug_probe_has_provider_inventory_fallback_for_firmware_sdk_bug() -> None:
    source = PROBE_ACTIVITY.read_text(encoding="utf-8")

    assert "content://com.ubtrobot.providers.action/customize_action" in source
    assert 'new String[]{"action_id"}' in source
    assert 'getColumnIndex("action_id")' in source
    assert "getCustomizeActionList()" in source


def test_verifier_removes_only_its_exact_provider_row_during_cleanup() -> None:
    source = _source()
    lowered = source.lower()

    assert "content://com.ubtrobot.providers.action/customize_action" in lowered
    assert "content delete" in lowered
    assert "--where" in lowered
    assert "action_id=" in lowered
    assert re.search(
        r"(?is)function\s+remove-managedproviderrow"
        r".{0,500}startswith\([^\r\n]*managedprefix"
        r".{0,900}content delete"
        r".{0,300}action_id=.{0,120}managedactionid",
        source,
    )


def test_verifier_persists_probe_flags_and_provider_cleanup_inventory() -> None:
    lowered = _source().lower()

    assert "probeterminalresult" in lowered
    assert "probelisted" in lowered
    assert "probeplayed" in lowered
    assert "providerinventorybefore" in lowered
    assert "providerinventoryaftercleanup" in lowered
    assert "get-provideractionids" in lowered


def test_verifier_tracks_temp_final_and_best_effort_cleanup_to_baseline() -> None:
    source = _source()
    lowered = source.lower()

    required = (
        "customtempcreated",
        "customfinalcreated",
        "customtempcleanupattempted",
        "customfinalcleanupattempted",
        "providercleanupattempted",
        "customfileinventoryaftercleanup",
        "cleanuperrors",
        "compare-object",
    )
    for token in required:
        assert token in lowered

    finally_block = source[source.index("} finally {") :]
    assert "$customTempPath" in finally_block
    assert "$customPath" in finally_block
    assert "Remove-ManagedProviderRow" in finally_block
    assert finally_block.count("try {") >= 4


def test_failure_path_validates_baselines_before_rethrowing_primary_error() -> None:
    source = _source()
    lowered = source.lower()

    assert "$primaryError = $null" in source
    assert re.search(
        r"(?is)\}\s*catch\s*\{\s*\$primaryError\s*=\s*\$_\.Exception\s*\}"
        r"\s*finally\s*\{",
        source,
    )

    finally_start = lowered.index("} finally {")
    evidence_write = lowered.index("write-saferesult", finally_start)
    baseline_check = lowered.index("get-phase00baselineerrors", finally_start)
    assert baseline_check < evidence_write

    post_finally = lowered[evidence_write:]
    assert "primaryerror" in post_finally
    assert "phase 00 failed" in post_finally


def test_baseline_validator_reports_failure_path_leaks_without_adb() -> None:
    powershell = shutil.which("pwsh") or shutil.which("powershell")
    assert powershell is not None
    command = (
        f". '{VERIFIER}' -SourceOnly | Out-Null; "
        "$errors = @(Get-Phase00BaselineErrors "
        "-SystemSha256Before 'before' -SystemSha256After 'after' "
        "-CustomFilesBefore @() -CustomFilesAfter @('leftover.ubx') "
        "-ProviderIdsBefore @() -ProviderIdsAfter @('leftover_action')); "
        "$errors | ConvertTo-Json -Compress"
    )

    completed = subprocess.run(
        [powershell, "-NoProfile", "-Command", command],
        check=False,
        capture_output=True,
        text=True,
        timeout=30,
    )

    assert completed.returncode == 0, completed.stderr
    assert "system action hash changed" in completed.stdout.lower()
    assert "file inventory did not return" in completed.stdout.lower()
    assert "provider inventory did not return" in completed.stdout.lower()
