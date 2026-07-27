param(
    [string]$UsbSerial = '010058YUD18082406465',
    [string]$RobotSerial = 'EAA019UBT10000401',
    [string]$OutputJson = ''
)

$ErrorActionPreference = 'Stop'

$CanonicalRoot = 'W:\DevPool\alphamincamera'
$AndroidRoot = Join-Path $CanonicalRoot 'alpha-code-android'
$Phase00Verifier = Join-Path $CanonicalRoot 'pc-relay\verify-alpha-action-phase00.ps1'
$ExpectedSourceSha256 =
    '82420750B70B2D46D421CF872E885B2CF9C034DA427AF23B452A16D7FC7E5B5E'
$SystemActionPath = '/system/files/actions/move_forward_avatar.ubx'
$Adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'

if ($UsbSerial -ne '010058YUD18082406465' `
        -or $RobotSerial -ne 'EAA019UBT10000401') {
    throw 'Robot identity does not match the verified Alpha Mini X100'
}
if (-not (Test-Path -LiteralPath $Adb -PathType Leaf)) {
    throw 'ADB is unavailable'
}
if (-not (Test-Path -LiteralPath $Phase00Verifier -PathType Leaf)) {
    throw 'The accepted custom-action verifier is unavailable'
}

$connected = & $Adb devices |
    Select-Object -Skip 1 |
    Where-Object { $_ -match ('^' + [regex]::Escape($UsbSerial) + '\s+device(?:\s|$)') }
if ($connected.Count -ne 1) {
    throw 'The verified robot is not connected exactly once'
}

$runId = [DateTime]::UtcNow.ToString('yyyyMMddHHmmssfff')
$temporaryRoot = Join-Path ([IO.Path]::GetTempPath()) "alpha-action-phase02-$runId"
New-Item -ItemType Directory -Path $temporaryRoot | Out-Null
$sourceLocal = Join-Path $temporaryRoot 'move_forward_avatar.system.ubx'
$candidateLocal = Join-Path $temporaryRoot 'move_forward_avatar.locked-arm.ubx'
$previousFixture = $env:ALPHA_UBX_FIXTURE
$previousExport = $env:ALPHA_UBX_EXPORT_PATH

try {
    & $Adb -s $UsbSerial pull $SystemActionPath $sourceLocal | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw 'Unable to pull the system forward action'
    }
    $sourceSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $sourceLocal).Hash
    if ($sourceSha256 -ne $ExpectedSourceSha256) {
        throw 'The system forward action hash is not the accepted Phase 00 source'
    }

    $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
    $env:ALPHA_UBX_FIXTURE = $sourceLocal
    $env:ALPHA_UBX_EXPORT_PATH = $candidateLocal
    Push-Location $AndroidRoot
    try {
        & '.\gradlew.bat' `
            :lan-controller:testDebugUnitTest `
            --tests com.ubtrobot.mini.sdkdemo.lan.LockedArmActionHardwareExporterTest `
            --rerun-tasks `
            --no-daemon
        if ($LASTEXITCODE -ne 0) {
            throw 'The bounded locked-arm exporter test failed'
        }
    } finally {
        Pop-Location
    }
    if (-not (Test-Path -LiteralPath $candidateLocal -PathType Leaf)) {
        throw 'The compiler did not produce the hardware-smoke candidate'
    }
    if ((Get-Item -LiteralPath $candidateLocal).Length -ne
            (Get-Item -LiteralPath $sourceLocal).Length) {
        throw 'The original-length smoke candidate changed the UBX file size'
    }

    $phase00Arguments = @{
        UsbSerial = $UsbSerial
        RobotSerial = $RobotSerial
        CandidateFile = $candidateLocal
    }
    if (-not [string]::IsNullOrWhiteSpace($OutputJson)) {
        $phase00Arguments.OutputJson = $OutputJson
    }
    & $Phase00Verifier @phase00Arguments
    if ($LASTEXITCODE -ne 0) {
        throw 'The bounded custom-action hardware smoke failed'
    }
    Write-Output 'Phase 02 original-length locked-arm hardware smoke passed'
} finally {
    $env:ALPHA_UBX_FIXTURE = $previousFixture
    $env:ALPHA_UBX_EXPORT_PATH = $previousExport
    $resolvedTemporaryRoot = [IO.Path]::GetFullPath($temporaryRoot)
    $resolvedSystemTemp = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
    if ($resolvedTemporaryRoot.StartsWith(
            $resolvedSystemTemp,
            [StringComparison]::OrdinalIgnoreCase) `
            -and (Test-Path -LiteralPath $resolvedTemporaryRoot)) {
        Remove-Item -LiteralPath $resolvedTemporaryRoot -Recurse -Force
    }
}
