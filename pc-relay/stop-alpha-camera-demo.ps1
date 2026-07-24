param(
    [string]$Serial = '010058YUD18082406465',
    [string]$RobotSerial = 'EAA019UBT10000401',
    [int]$Port = 8765
)

$ErrorActionPreference = 'Stop'
$script:Adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$statusUrl = "http://127.0.0.1:$Port/api/trtc/status?robotSerial=$RobotSerial"

function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    & $script:Adb -s $Serial @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "ADB command failed: $($Arguments[0])"
    }
}

function Test-PublisherReleased {
    $cameraDump = Invoke-Adb shell dumpsys media.camera | Out-String
    $active = [regex]::Match(
        $cameraDump,
        'Active Camera Clients:\s*(\[[\s\S]*?\])\s*Allowed users:'
    )
    $services = Invoke-Adb shell dumpsys activity services `
        com.ubtrobot.mini.sdkdemo.debug | Out-String
    return $active.Success `
        -and $active.Groups[1].Value.Trim() -eq '[]' `
        -and $services -notmatch 'TrtcPublisherService'
}

function Wait-PublisherReleased([int]$Attempts) {
    for ($attempt = 0; $attempt -lt $Attempts; $attempt += 1) {
        if (Test-PublisherReleased) {
            return $true
        }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

if (-not (Test-Path -LiteralPath $script:Adb)) {
    throw "ADB was not found at $script:Adb"
}
if ($Serial -notmatch '^[A-Za-z0-9._-]{1,64}$') {
    throw 'Serial format is invalid'
}
if ($RobotSerial -notmatch '^[A-Za-z0-9._-]{1,64}$') {
    throw 'RobotSerial format is invalid'
}
$serialPattern = [regex]::Escape($Serial)
$connected = & $script:Adb devices |
    Select-Object -Skip 1 |
    Where-Object { $_ -match "^$serialPattern\s+device(?:\s|$)" }
if ($connected.Count -ne 1) {
    throw 'The intended robot serial is not connected and authorized exactly once'
}

Invoke-RestMethod `
    -Method Post `
    -Uri "http://127.0.0.1:$Port/api/trtc/stop-all" `
    -ContentType 'application/json' `
    -Body (@{ robotSerial = $RobotSerial } | ConvertTo-Json) | Out-Null

$metadataStopped = $false
for ($attempt = 0; $attempt -lt 30; $attempt += 1) {
    $status = Invoke-RestMethod -Method Get -Uri $statusUrl -TimeoutSec 2
    if ($status.publisher.active -eq $false -and $null -eq $status.command.pending) {
        $metadataStopped = $true
        break
    }
    Start-Sleep -Milliseconds 500
}
if (-not $metadataStopped -or -not (Wait-PublisherReleased 10)) {
    Invoke-Adb -Arguments @(
        'shell',
        'am',
        'start',
        '-n',
        'com.ubtrobot.mini.sdkdemo.debug/com.ubtrobot.mini.sdkdemo.lan.TrtcPublisherLauncherActivity',
        '-a',
        'com.ubtrobot.mini.sdkdemo.lan.action.TRTC_PUBLISHER_STOP'
    ) | Out-Null
    if (-not (Wait-PublisherReleased 20)) {
        throw 'Publisher service or camera owner remained active; VideoLive was not started'
    }
}

Invoke-Adb -Arguments @(
    'shell',
    'am',
    'start',
    '-n',
    'com.ubt.mini.videolive/.EmptyActivity',
    '-a',
    'android.intent.action.MAIN'
) | Out-Null
$videoLiveRestored = $false
for ($attempt = 0; $attempt -lt 20; $attempt += 1) {
    $pidText = (& $script:Adb -s $Serial shell pidof com.ubt.mini.videolive | Out-String).Trim()
    if ($pidText) {
        $videoLiveRestored = $true
        break
    }
    Start-Sleep -Milliseconds 500
}
if (-not $videoLiveRestored) {
    throw 'VideoLive did not restart; relay was left running for diagnostics'
}

$ownershipPath = Join-Path $PSScriptRoot '.alpha-camera-relay.json'
if (Test-Path -LiteralPath $ownershipPath) {
    $ownership = Get-Content -LiteralPath $ownershipPath -Raw | ConvertFrom-Json
    if ($ownership.serial -ne $Serial `
            -or [int]$ownership.port -ne $Port `
            -or ($ownership.PSObject.Properties.Name -contains 'robotSerial' `
                -and $ownership.robotSerial -ne $RobotSerial)) {
        throw 'Relay ownership record does not match the requested target'
    }
    $process = Get-CimInstance Win32_Process -Filter "ProcessId = $([int]$ownership.pid)"
    if ($process) {
        $expectedPort = "--port $Port"
        if ($process.CommandLine -notmatch 'uvicorn' `
                -or $process.CommandLine -notmatch 'app\.main:app' `
                -or $process.CommandLine -notlike "*$expectedPort*") {
            throw 'Refusing to stop a process that is not the owned camera relay'
        }
        Stop-Process -Id ([int]$ownership.pid) -Force
    }
    Remove-Item -LiteralPath $ownershipPath -Force
}

Write-Output 'Publisher stopped; owned relay cleanup complete; VideoLive restored'
