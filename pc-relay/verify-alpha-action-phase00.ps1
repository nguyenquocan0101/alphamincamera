param(
    [string]$UsbSerial = '010058YUD18082406465',
    [string]$RobotSerial = 'EAA019UBT10000401',
    [string]$OutputJson = '',
    [string]$CandidateFile = '',
    [switch]$SourceOnly,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

$CanonicalRoot = 'W:\DevPool\alphamincamera'
$CmdLauncher = 'W:\DevPool\alphamincamera\pc-relay\Alpha Camera Launcher.cmd'
$GuiLauncher = 'W:\DevPool\alphamincamera\pc-relay\launch-alpha-camera.ps1'
$StartLauncher = 'W:\DevPool\alphamincamera\pc-relay\start-alpha-camera-demo.ps1'
$RelayLauncher = 'W:\DevPool\alphamincamera\pc-relay\run-trtc-demo.ps1'
$AndroidRoot = 'W:\DevPool\alphamincamera\alpha-code-android'
$DebugApk =
    'W:\DevPool\alphamincamera\alpha-code-android\lan-controller\build\outputs\apk\debug\lan-controller-debug.apk'
$WebRoot = 'W:\DevPool\alphamincamera\mbot'
$AndroidModule = ':lan-controller'
$MainComponent =
    'com.ubtrobot.mini.sdkdemo.debug/com.ubtrobot.mini.sdkdemo.lan.MainActivity'
$ProbeComponent =
    'com.ubtrobot.mini.sdkdemo.debug/com.ubtrobot.mini.sdkdemo.lan.CustomActionPhase00ProbeActivity'
$RelayCommand = 'app.main:app --host 0.0.0.0 --port 8765'
$PackageName = 'com.ubtrobot.mini.sdkdemo.debug'
$SystemActionPath = '/system/files/actions/move_forward_avatar.ubx'
$CustomRoot = '/sdcard/customize/actions'
$ManagedPrefix = 'alpha_locked_forward_phase00_'
$VendorActionProviderPackage = 'com.ubtrobot.action_provider'
$VendorActionScanIntent = 'com.ubtrobot.mini.action.SCAN_ACTION'
$CustomActionProviderUri =
    'content://com.ubtrobot.providers.action/customize_action'
$ExpectedProbeMethods = @(
    'playCustomizeAction',
    'stopCustomizeActionByName',
    'stopAction'
)

function Assert-CanonicalSource {
    $expected = @(
        $CmdLauncher,
        $GuiLauncher,
        $StartLauncher,
        $RelayLauncher,
        $AndroidRoot,
        $WebRoot
    )
    foreach ($path in $expected) {
        if (-not (Test-Path -LiteralPath $path)) {
            throw "Canonical path is missing: $path"
        }
    }
    $gitRoot = (& git -C $CanonicalRoot rev-parse --show-toplevel | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 `
            -or $gitRoot.Replace('/', '\') -ne $CanonicalRoot) {
        throw 'Canonical Git root does not match the verified source tree'
    }
    return [ordered]@{
        gitRoot = $CanonicalRoot
        gitHead = (& git -C $CanonicalRoot rev-parse HEAD | Out-String).Trim()
        gitDirty = [bool](& git -C $CanonicalRoot status --porcelain)
        androidModule = $AndroidModule
        debugApk = $DebugApk
        mainComponent = $MainComponent
        relayCommand = $RelayCommand
        webRoot = $WebRoot
    }
}

function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    & $script:Adb -s $UsbSerial @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "ADB command failed: $($Arguments -join ' ')"
    }
}

function Get-CustomInventory {
    return @(
        Invoke-Adb -Arguments @('shell', 'ls', '-la', $CustomRoot) |
            ForEach-Object { "$_".Trim() } |
            Where-Object { $_ }
    )
}

function Get-CustomFileInventory {
    return @(
        Invoke-Adb -Arguments @('shell', 'ls', '-1', $CustomRoot) |
            ForEach-Object { "$_".Trim() } |
            Where-Object { $_ -and $_ -notmatch '^total\s' }
    )
}

function Get-ProbeInventory {
    param(
        [string]$ProbeRunId,
        [string]$Stage,
        [string]$ExpectedMethod
    )
    Invoke-Adb -Arguments @(
        'shell', 'am', 'start', '-n', $ProbeComponent,
        '--es', 'runId', $ProbeRunId,
        '--es', 'operation', 'inventory'
    ) | Out-Null
    for ($attempt = 0; $attempt -lt 40; $attempt += 1) {
        $line = Invoke-Adb -Arguments @(
            'logcat', '-d', '-s', 'AlphaActionPhase00:I', '*:S'
        ) |
            Where-Object {
                $_ -match 'PHASE00_INVENTORY' -and
                $_ -match ('runId=' + [regex]::Escape($ProbeRunId))
            } |
            Select-Object -Last 1
        if ($line) {
            if ($line -notmatch ('method=' + [regex]::Escape($ExpectedMethod))) {
                throw "The $Stage probe inventory method is invalid"
            }
            $ids = [regex]::Match($line, 'ids=([^\s]*)').Groups[1].Value
            if ([string]::IsNullOrWhiteSpace($ids)) {
                return @()
            }
            return @($ids.Split(',') | Where-Object { $_ })
        }
        Start-Sleep -Milliseconds 250
    }
    throw "The $Stage probe inventory timed out"
}

function Wait-ProbeInventoryContains {
    param(
        [string]$ProbeRunIdPrefix,
        [string]$ExpectedActionId,
        [string]$Stage
    )
    for ($attempt = 0; $attempt -lt 40; $attempt += 1) {
        $ids = @(
            Get-ProbeInventory `
                -ProbeRunId ($ProbeRunIdPrefix + $attempt) `
                -Stage $Stage `
                -ExpectedMethod 'customActionIds'
        )
        if ($ids -contains $ExpectedActionId) {
            return $ids
        }
        Start-Sleep -Milliseconds 250
    }
    throw "The $Stage probe did not list the scanned custom action"
}

function Invoke-VendorCustomActionScan {
    Invoke-Adb -Arguments @(
        'shell', 'am', 'startservice',
        '-a', $VendorActionScanIntent,
        '--ez', 'scan_sdcard', 'true',
        '-p', $VendorActionProviderPackage
    ) | Out-Null
}

function Remove-ManagedProviderRow {
    param([string]$ManagedActionId)
    if (-not $ManagedActionId.StartsWith($ManagedPrefix)) {
        throw 'Refusing to remove an unmanaged custom-action provider row'
    }
    $remoteCommand = (
        'content delete --uri {0} --where "action_id=''{1}''"' -f
            $CustomActionProviderUri,
            $ManagedActionId
    )
    Invoke-Adb -Arguments @('shell', $remoteCommand) | Out-Null
}

function Get-ProviderActionIds {
    $ids = @()
    $lines = @(
        Invoke-Adb -Arguments @(
            'shell', 'content', 'query',
            '--uri', $CustomActionProviderUri
        )
    )
    foreach ($line in $lines) {
        $match = [regex]::Match("$line", '(?:^|,\s)action_id=([^,\r\n]+)')
        if ($match.Success) {
            $ids += $match.Groups[1].Value.Trim()
        }
    }
    return @($ids | Sort-Object -Unique)
}

function Get-Phase00BaselineErrors {
    param(
        [string]$SystemSha256Before,
        [string]$SystemSha256After,
        [string[]]$CustomFilesBefore,
        [string[]]$CustomFilesAfter,
        [string[]]$ProviderIdsBefore,
        [string[]]$ProviderIdsAfter
    )
    $errors = [Collections.Generic.List[string]]::new()
    if ($SystemSha256Before -ne $SystemSha256After) {
        $errors.Add('The system action hash changed during Phase 00')
    }
    if (@(Compare-Object `
                -ReferenceObject @($CustomFilesBefore) `
                -DifferenceObject @($CustomFilesAfter)).Count -ne 0) {
        $errors.Add('The custom-action file inventory did not return to its baseline')
    }
    if (@(Compare-Object `
                -ReferenceObject @($ProviderIdsBefore) `
                -DifferenceObject @($ProviderIdsAfter)).Count -ne 0) {
        $errors.Add('The custom-action provider inventory did not return to its baseline')
    }
    return @($errors)
}

function Get-ApkSigner {
    return Get-ChildItem `
        -LiteralPath (Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools') `
        -Filter 'apksigner.bat' `
        -Recurse |
        Sort-Object FullName -Descending |
        Select-Object -First 1 -ExpandProperty FullName
}

function Write-SafeResult([hashtable]$Result) {
    if ([string]::IsNullOrWhiteSpace($OutputJson)) {
        $artifactRoot = Join-Path $PSScriptRoot 'artifacts'
        New-Item -ItemType Directory -Force -Path $artifactRoot | Out-Null
        $script:OutputJson = Join-Path $artifactRoot (
            'alpha-action-phase00-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ') + '.json'
        )
    }
    $parent = Split-Path -Parent $OutputJson
    if ($parent) {
        New-Item -ItemType Directory -Force -Path $parent | Out-Null
    }
    $Result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $OutputJson -Encoding UTF8
    Write-Output "Phase 00 evidence: $OutputJson"
}

$canonical = Assert-CanonicalSource
if ($SourceOnly) { Write-Output ($canonical | ConvertTo-Json -Depth 4); return }

if ($UsbSerial -ne '010058YUD18082406465') {
    throw 'UsbSerial does not match the verified X100'
}
if ($RobotSerial -ne 'EAA019UBT10000401') {
    throw 'RobotSerial does not match the verified Alpha Mini'
}

$script:Adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
if (-not (Test-Path -LiteralPath $script:Adb)) {
    throw 'ADB is unavailable'
}
$connected = & $script:Adb devices |
    Select-Object -Skip 1 |
    Where-Object { $_ -match ('^' + [regex]::Escape($UsbSerial) + '\s+device(?:\s|$)') }
if ($connected.Count -ne 1) {
    throw 'The verified robot is not connected exactly once'
}
if ((Invoke-Adb shell getprop ro.product.model | Out-String).Trim() -notin
        @('Alpha Mini', 'Alpha_Mini') `
        -or (Invoke-Adb shell getprop ro.product.device | Out-String).Trim() -ne 'X100' `
        -or (Invoke-Adb shell getprop ro.product.manufacturer | Out-String).Trim() -ne 'UBTECH') {
    throw 'The connected ADB target is not the verified Alpha Mini X100'
}

$startedAtUtc = [DateTime]::UtcNow.ToString('o')
$runId = [DateTime]::UtcNow.ToString('yyyyMMddHHmmssfff')
$managedActionId = $ManagedPrefix + $runId
$customTempPath = "$CustomRoot/$managedActionId.ubx.tmp"
$customPath = "$CustomRoot/$managedActionId.ubx"
$localTemp = Join-Path ([IO.Path]::GetTempPath()) ("alpha-action-phase00-$runId")
New-Item -ItemType Directory -Force -Path $localTemp | Out-Null
$sourceLocal = Join-Path $localTemp 'move_forward_avatar.ubx'
$copyLocal = Join-Path $localTemp 'managed-copy.ubx'
$afterLocal = Join-Path $localTemp 'move_forward_avatar.after.ubx'
$installedLocal = Join-Path $localTemp 'installed-base.apk'

Invoke-Adb pull /system/files/actions/move_forward_avatar.ubx $sourceLocal | Out-Null
$systemSha256Before = (Get-FileHash -Algorithm SHA256 -LiteralPath $sourceLocal).Hash
$sourceSize = (Get-Item -LiteralPath $sourceLocal).Length
$publishLocal = $sourceLocal
$expectedPublishedSha256 = $systemSha256Before
$candidateSha256 = ''
if (-not [string]::IsNullOrWhiteSpace($CandidateFile)) {
    if (-not (Test-Path -LiteralPath $CandidateFile -PathType Leaf)) {
        throw 'The host-compiled candidate file is missing'
    }
    $publishLocal = (Resolve-Path -LiteralPath $CandidateFile).Path
    $expectedPublishedSha256 = (
        Get-FileHash -Algorithm SHA256 -LiteralPath $publishLocal
    ).Hash
    $candidateSha256 = $expectedPublishedSha256
}
$installedApkPath = (
    Invoke-Adb shell pm path $PackageName |
        Select-Object -First 1
).Replace('package:', '').Trim()
if (-not $installedApkPath) {
    throw 'The debug package is not installed'
}
Invoke-Adb pull $installedApkPath $installedLocal | Out-Null
$installedApkSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $installedLocal).Hash
$packageDump = Invoke-Adb shell dumpsys package $PackageName | Out-String
$packageVersion = [regex]::Match($packageDump, 'versionName=([^\s]+)').Groups[1].Value
$runningActivity = (
    Invoke-Adb shell dumpsys activity activities |
        Select-String -Pattern 'mResumedActivity' |
        Select-Object -First 1
)
$runningComponent = if ($null -eq $runningActivity) {
    ''
} else {
    "$($runningActivity.Line)".Trim()
}
$apkSigner = Get-ApkSigner
if (-not $apkSigner) {
    throw 'APK signer utility is unavailable'
}
$signerOutput = & $apkSigner verify --print-certs $installedLocal | Out-String
$packageSignatureSha256 = [regex]::Match(
    $signerOutput,
    'Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F]+)'
).Groups[1].Value
if (-not $packageSignatureSha256) {
    throw 'Installed APK certificate digest could not be read'
}
$customInventoryBefore = Get-CustomInventory
$customFileInventoryBefore = @(Get-CustomFileInventory)
if ($customFileInventoryBefore.Count -ne 0) {
    throw 'Phase 00 requires an empty custom action directory for unambiguous SDK ID discovery'
}
$probeInventoryBefore = @(
    Get-ProbeInventory `
        -ProbeRunId ($runId + 'before') `
        -Stage 'before-copy' `
        -ExpectedMethod 'customActionIds'
)
$providerInventoryBefore = @(Get-ProviderActionIds)

$result = [ordered]@{
    sourcePath = $SystemActionPath
    sourceSize = $sourceSize
    systemSha256Before = $systemSha256Before
    copiedSha256 = ''
    candidateSha256 = $candidateSha256
    systemSha256After = ''
    customPath = $customPath
    sdkActionId = $managedActionId
    startedAtUtc = $startedAtUtc
    finishedAtUtc = ''
    packageName = $PackageName
    packageVersion = $packageVersion
    packageSignatureSha256 = $packageSignatureSha256
    installedApkPath = $installedApkPath
    installedApkSha256 = $installedApkSha256
    runningComponent = $runningComponent
    customInventoryBefore = $customInventoryBefore
    customFileInventoryBefore = $customFileInventoryBefore
    probeInventoryBefore = $probeInventoryBefore
    probeInventoryAfterCopy = @()
    providerInventoryBefore = $providerInventoryBefore
    providerInventoryAfterCleanup = @()
    customInventoryAfterCopy = @()
    customInventoryAfterCleanup = @()
    customFileInventoryAfterCleanup = @()
    customTempCleanupAttempted = $false
    customFinalCleanupAttempted = $false
    providerCleanupAttempted = $false
    localTempCleanupAttempted = $false
    cleanupErrors = @()
    vendorScanRequested = $false
    customPlayAttempted = $false
    probeTerminalResult = ''
    probeListed = $false
    probePlayed = $false
    namedStopAttempted = $false
    globalStopAttempted = $false
    terminalState = 'NOT_RUN'
    canonical = $canonical
}

if ($DryRun) {
    $result.finishedAtUtc = [DateTime]::UtcNow.ToString('o')
    Write-SafeResult $result
    if ($DryRun) { return }
}

$customTempCreated = $false
$customFinalCreated = $false
$systemSha256After = ''
$primaryError = $null
try {
    Invoke-Adb -Arguments @('shell', 'mkdir', '-p', $CustomRoot) | Out-Null
    Invoke-Adb -Arguments @('push', $publishLocal, $customTempPath) | Out-Null
    $customTempCreated = $true
    # Same-directory atomic publish: the temp and final paths share CustomRoot.
    Invoke-Adb shell mv /sdcard/customize/actions/$managedActionId.ubx.tmp /sdcard/customize/actions/$managedActionId.ubx | Out-Null
    $customTempCreated = $false
    $customFinalCreated = $true

    Invoke-Adb pull $customPath $copyLocal | Out-Null
    $copiedSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $copyLocal).Hash
    $result.copiedSha256 = $copiedSha256
    if ([string]::IsNullOrWhiteSpace($CandidateFile)) {
        if ($systemSha256Before -ne $copiedSha256) {
            throw 'The managed custom copy differs from the system source'
        }
    } elseif ($expectedPublishedSha256 -ne $copiedSha256) {
        throw 'The managed custom copy differs from the host-compiled candidate'
    }
    Invoke-VendorCustomActionScan
    $result.vendorScanRequested = $true
    $result.customInventoryAfterCopy = Get-CustomInventory
    $probeInventoryAfterCopy = @(
        Wait-ProbeInventoryContains `
            -ProbeRunIdPrefix ($runId + 'after') `
            -ExpectedActionId $managedActionId `
            -Stage 'after-copy'
    )
    $result.probeInventoryAfterCopy = $probeInventoryAfterCopy
    $sdkActionId = @($probeInventoryAfterCopy | Where-Object { $_ -notin $probeInventoryBefore })
    if ($sdkActionId.Count -ne 1) {
        throw 'The copied UBX did not produce exactly one discoverable custom SDK action ID'
    }
    $sdkActionId = [string]$sdkActionId[0]
    $result.sdkActionId = $sdkActionId

    Invoke-Adb -Arguments @(
        'shell', 'am', 'start', '-n', $ProbeComponent,
        '--es', 'runId', $runId,
        '--es', 'operation', 'run',
        '--es', 'managedFileToken', $managedActionId,
        '--es', 'sdkActionId', $sdkActionId,
        '--ei', 'stopAfterMs', '800'
    ) | Out-Null
    $result.customPlayAttempted = $true

    $probeLine = $null
    for ($attempt = 0; $attempt -lt 60; $attempt += 1) {
        $probeLine = Invoke-Adb -Arguments @(
            'logcat', '-d', '-s', 'AlphaActionPhase00:I', '*:S'
        ) |
            Where-Object {
                $_ -match 'PHASE00_RESULT' -and
                $_ -match ('runId=' + [regex]::Escape($runId))
            } |
            Select-Object -Last 1
        if ($probeLine) {
            break
        }
        Start-Sleep -Milliseconds 250
    }
    if (-not $probeLine) {
        throw 'The debug custom-action probe did not report a terminal result'
    }
    $result.probeTerminalResult = "$probeLine".Trim()
    $result.probeListed = $probeLine -match 'listed=true'
    $result.probePlayed = $probeLine -match 'played=true'
    $probeLogs = Invoke-Adb -Arguments @(
        'logcat', '-d', '-s', 'AlphaActionPhase00:I', '*:S'
    ) | Out-String
    foreach ($method in $ExpectedProbeMethods) {
        if ($probeLogs -notmatch [regex]::Escape($method)) {
            throw "The debug probe did not report SDK method evidence: $method"
        }
    }
    $result.namedStopAttempted = $probeLine -match 'namedStop=true'
    $result.globalStopAttempted = $probeLine -match 'globalStop=true'
    $result.terminalState = [regex]::Match(
        $probeLine,
        'terminal=([A-Z_]+)'
    ).Groups[1].Value
    if (-not $result.probeListed `
            -or -not $result.probePlayed `
            -or -not $result.namedStopAttempted `
            -or -not $result.globalStopAttempted `
            -or $result.terminalState -ne 'STOPPED') {
        throw "The unchanged custom action gate failed: $probeLine"
    }
} catch {
    $primaryError = $_.Exception
} finally {
    $cleanupErrors = [Collections.Generic.List[string]]::new()
    if ($customTempCreated -and $customTempPath.StartsWith("$CustomRoot/$ManagedPrefix")) {
        $result.customTempCleanupAttempted = $true
        try {
            Invoke-Adb shell rm -f $customTempPath | Out-Null
        } catch {
            $cleanupErrors.Add("temp file: $($_.Exception.Message)")
        }
    }
    if ($customFinalCreated `
            -and [IO.Path]::GetFileNameWithoutExtension($customPath).StartsWith($ManagedPrefix)) {
        $result.customFinalCleanupAttempted = $true
        try {
            Invoke-Adb shell rm -f $customPath | Out-Null
        } catch {
            $cleanupErrors.Add("final file: $($_.Exception.Message)")
        }
    }
    $result.providerCleanupAttempted = $true
    try {
        Remove-ManagedProviderRow -ManagedActionId $managedActionId
    } catch {
        $cleanupErrors.Add("provider row: $($_.Exception.Message)")
    }
    try {
        Invoke-Adb pull /system/files/actions/move_forward_avatar.ubx $afterLocal | Out-Null
        $systemSha256After = (Get-FileHash -Algorithm SHA256 -LiteralPath $afterLocal).Hash
        $result.systemSha256After = $systemSha256After
    } catch {
        $cleanupErrors.Add("system re-hash: $($_.Exception.Message)")
    }
    try {
        $result.customInventoryAfterCleanup = Get-CustomInventory
        $result.customFileInventoryAfterCleanup = @(Get-CustomFileInventory)
    } catch {
        $cleanupErrors.Add("custom file inventory: $($_.Exception.Message)")
    }
    try {
        $result.providerInventoryAfterCleanup = @(Get-ProviderActionIds)
    } catch {
        $cleanupErrors.Add("provider inventory: $($_.Exception.Message)")
    }
    try {
        $baselineErrors = @(
            Get-Phase00BaselineErrors `
                -SystemSha256Before $systemSha256Before `
                -SystemSha256After $systemSha256After `
                -CustomFilesBefore $customFileInventoryBefore `
                -CustomFilesAfter $result.customFileInventoryAfterCleanup `
                -ProviderIdsBefore $providerInventoryBefore `
                -ProviderIdsAfter $result.providerInventoryAfterCleanup
        )
        foreach ($baselineError in $baselineErrors) {
            $cleanupErrors.Add($baselineError)
        }
    } catch {
        $cleanupErrors.Add("baseline validation: $($_.Exception.Message)")
    }
    $result.localTempCleanupAttempted = $true
    try {
        $resolvedLocalTemp = [IO.Path]::GetFullPath($localTemp)
        $resolvedSystemTemp = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
        if (-not $resolvedLocalTemp.StartsWith(
                $resolvedSystemTemp,
                [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Refusing to remove a local directory outside the OS temp root'
        }
        if (Test-Path -LiteralPath $resolvedLocalTemp) {
            Remove-Item -LiteralPath $resolvedLocalTemp -Recurse -Force
        }
    } catch {
        $cleanupErrors.Add("local temp: $($_.Exception.Message)")
    }
    $result.cleanupErrors = @($cleanupErrors)
    $result.finishedAtUtc = [DateTime]::UtcNow.ToString('o')
    Write-SafeResult $result
}

$failureMessages = [Collections.Generic.List[string]]::new()
if ($null -ne $primaryError) {
    $failureMessages.Add("primary gate: $($primaryError.Message)")
}
foreach ($cleanupError in $result.cleanupErrors) {
    $failureMessages.Add("cleanup: $cleanupError")
}
if ($failureMessages.Count -ne 0) {
    throw "Phase 00 failed: $($failureMessages -join '; ')"
}
Write-Output 'Phase 00 unchanged custom-action gate passed'
