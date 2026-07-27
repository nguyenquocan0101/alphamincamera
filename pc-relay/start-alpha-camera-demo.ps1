param(
    [string]$Serial = '010058YUD18082406465',
    [string]$RobotSerial = 'EAA019UBT10000401',
    [string]$RelayAddress = '',
    [int]$Port = 8765,
    [string]$RelayKey = '',
    [switch]$SkipInstall
)

$ErrorActionPreference = 'Stop'

function Test-PrivateIpv4([string]$Address) {
    return $Address -match '^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)'
}

function Resolve-RelayAddress {
    if ($RelayAddress) {
        if (-not (Test-PrivateIpv4 $RelayAddress)) {
            throw 'RelayAddress must be a private IPv4 address'
        }
        return $RelayAddress
    }
    $route = Get-NetRoute -DestinationPrefix '0.0.0.0/0' |
        Where-Object { $_.State -eq 'Alive' } |
        Sort-Object RouteMetric, InterfaceMetric |
        Select-Object -First 1
    if (-not $route) {
        throw 'No active IPv4 default route was found'
    }
    $address = Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex $route.InterfaceIndex |
        Where-Object { $_.AddressState -eq 'Preferred' -and (Test-PrivateIpv4 $_.IPAddress) } |
        Select-Object -ExpandProperty IPAddress -First 1
    if (-not $address) {
        throw 'No private IPv4 address was found on the active interface'
    }
    return $address
}

function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    & $script:Adb -s $Serial @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "ADB command failed: $($Arguments[0])"
    }
}

function Wait-Until {
    param(
        [scriptblock]$Condition,
        [int]$Attempts = 15,
        [int]$DelayMs = 500,
        [string]$FailureMessage = 'Timed out waiting for condition'
    )
    for ($attempt = 0; $attempt -lt $Attempts; $attempt += 1) {
        if (& $Condition) {
            return
        }
        Start-Sleep -Milliseconds $DelayMs
    }
    throw $FailureMessage
}

function Restore-VideoLive {
    Invoke-Adb -Arguments @(
        'shell',
        'am',
        'start',
        '-n',
        'com.ubtrobot.mini.sdkdemo.debug/com.ubtrobot.mini.sdkdemo.lan.TrtcPublisherLauncherActivity',
        '-a',
        'com.ubtrobot.mini.sdkdemo.lan.action.TRTC_PUBLISHER_STOP'
    ) | Out-Null
    Wait-Until -Attempts 20 -FailureMessage 'Publisher camera did not release during rollback' -Condition {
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
    Invoke-Adb -Arguments @(
        'shell',
        'am',
        'start',
        '-n',
        'com.ubt.mini.videolive/.EmptyActivity',
        '-a',
        'android.intent.action.MAIN'
    ) | Out-Null
    Wait-Until -Attempts 20 -FailureMessage 'VideoLive process did not restart' -Condition {
        $pidText = (& $script:Adb -s $Serial shell pidof com.ubt.mini.videolive | Out-String).Trim()
        return [bool]$pidText
    }
}

$androidSdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$script:Adb = Join-Path $androidSdk 'platform-tools\adb.exe'
if (-not (Test-Path -LiteralPath $script:Adb)) {
    throw "ADB was not found at $script:Adb"
}
$env:ANDROID_HOME = $androidSdk
$env:ANDROID_SDK_ROOT = $androidSdk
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
$model = (Invoke-Adb shell getprop ro.product.model | Out-String).Trim()
$device = (Invoke-Adb shell getprop ro.product.device | Out-String).Trim()
$manufacturer = (Invoke-Adb shell getprop ro.product.manufacturer | Out-String).Trim()
if ($model -notin @('Alpha Mini', 'Alpha_Mini') -or
    $device -ne 'X100' -or
    $manufacturer -ne 'UBTECH') {
    throw 'Connected device is not an Alpha Mini'
}

$resolvedAddress = Resolve-RelayAddress
$httpUrl = "http://${resolvedAddress}:$Port"
$wsUrl = "ws://${resolvedAddress}:$Port"
$statusUrl = "http://127.0.0.1:$Port/api/trtc/status?robotSerial=$RobotSerial"
$suppliedRelayKey = if ($RelayKey) { $RelayKey } else { $env:ALPHA_RELAY_KEY }
$relayRunning = $false
try {
    $relayRunning = (Invoke-WebRequest -UseBasicParsing $statusUrl -TimeoutSec 2).StatusCode -eq 200
} catch {
    $relayRunning = $false
}

if ($relayRunning) {
    if (-not $suppliedRelayKey) {
        throw 'RelayKey is required when reusing an existing relay'
    }
    try {
        $probe = Invoke-RestMethod `
            -Method Get `
            -Uri "http://127.0.0.1:$Port/api/trtc/publisher/auth-probe" `
            -Headers @{ 'x-alpha-relay-key' = $suppliedRelayKey } `
            -TimeoutSec 2
        if ($probe.robotSerial -ne $RobotSerial) {
            throw 'Existing relay targets a different robot'
        }
    } catch {
        throw 'Existing relay authentication or serial verification failed'
    }
    $RelayKey = $suppliedRelayKey
} else {
    $portOwner = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
    if ($portOwner) {
        throw "Port $Port is occupied by a process that is not a compatible Phase 04 relay"
    }
    $RelayKey = if ($suppliedRelayKey) {
        $suppliedRelayKey
    } else {
        'phase04-demo-' + [guid]::NewGuid().ToString('N')
    }
}

$env:ALPHA_RELAY_EXPECTED_SERIAL = $RobotSerial
$env:ALPHA_RELAY_KEY = $RelayKey
$env:ALPHA_LAN_RELAY_WS_URL = $wsUrl
$env:ALPHA_LAN_RELAY_HTTP_URL = $httpUrl

$androidRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\alpha-code-android')).Path
$apk = Join-Path $androidRoot 'lan-controller\build\outputs\apk\debug\lan-controller-debug.apk'
$spawnedRelay = $null
$ownedRelayPid = $null
$videoLiveStopped = $false
$videoLiveWasRunning = $false

try {
    if (-not $SkipInstall) {
        Push-Location $androidRoot
        try {
            & (Join-Path $androidRoot 'gradlew.bat') `
                ':lan-controller:assembleDebug' `
                '--no-daemon'
        } finally {
            Pop-Location
        }
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $apk)) {
            throw 'Android debug APK build failed'
        }
        & $script:Adb -s $Serial install -r $apk
        if ($LASTEXITCODE -ne 0) {
            throw 'Android debug APK install failed'
        }
    }

    $videoLiveWasRunning = [bool](
        (& $script:Adb -s $Serial shell pidof com.ubt.mini.videolive | Out-String).Trim()
    )
    Invoke-Adb shell am force-stop com.ubt.mini.videolive
    $videoLiveStopped = $true
    $videoLivePidAfterStop = (& $script:Adb -s $Serial shell pidof com.ubt.mini.videolive | Out-String).Trim()
    if ($videoLivePidAfterStop) {
        Write-Output 'VideoLive process remained resident after force-stop; continuing because camera ownership is checked separately.'
    }
    Wait-Until -FailureMessage 'The robot camera still has an active owner' -Condition {
        $cameraDump = Invoke-Adb shell dumpsys media.camera | Out-String
        $active = [regex]::Match(
            $cameraDump,
            'Active Camera Clients:\s*(\[[\s\S]*?\])\s*Allowed users:'
        )
        return $active.Success -and $active.Groups[1].Value.Trim() -eq '[]'
    }

    if (-not $relayRunning) {
        $relayScript = Join-Path $PSScriptRoot 'run-trtc-demo.ps1'
        $relayShell = (Get-Command pwsh -ErrorAction SilentlyContinue).Source
        if (-not $relayShell) {
            $relayShell = (Get-Command powershell -ErrorAction Stop).Source
        }
        $spawnedRelay = Start-Process -FilePath $relayShell `
            -ArgumentList @(
                '-NoProfile',
                '-ExecutionPolicy',
                'Bypass',
                '-File',
                $relayScript,
                '-Port',
                $Port
            ) `
            -WorkingDirectory $PSScriptRoot `
            -WindowStyle Hidden `
            -PassThru
        Wait-Until -Attempts 30 -FailureMessage 'Relay did not become ready' -Condition {
            try {
                return (Invoke-WebRequest -UseBasicParsing $statusUrl -TimeoutSec 2).StatusCode -eq 200
            } catch {
                return $false
            }
        }
        $relayOwners = Get-NetTCPConnection -LocalPort $Port -State Listen |
            Select-Object -ExpandProperty OwningProcess -Unique
        if ($relayOwners.Count -ne 1) {
            throw 'Relay port ownership is ambiguous'
        }
        $relayProcess = Get-CimInstance Win32_Process `
            -Filter "ProcessId = $([int]$relayOwners[0])"
        if (-not $relayProcess `
                -or $relayProcess.CommandLine -notmatch 'uvicorn' `
                -or $relayProcess.CommandLine -notmatch 'app\.main:app') {
            throw 'Relay listener is not owned by the expected uvicorn command'
        }
        $ownedRelayPid = [int]$relayOwners[0]
    }

    Invoke-Adb shell pm grant com.ubtrobot.mini.sdkdemo.debug android.permission.CAMERA
    Invoke-Adb shell am start -n `
        com.ubtrobot.mini.sdkdemo.debug/com.ubtrobot.mini.sdkdemo.lan.MainActivity
    Wait-Until -Attempts 30 -FailureMessage 'Android camera listener did not connect to relay' -Condition {
        try {
            $status = Invoke-RestMethod -Method Get -Uri $statusUrl -TimeoutSec 2
            return $status.command.listenerOnline -eq $true
        } catch {
            return $false
        }
    }

    if ($ownedRelayPid) {
        $ownership = @{
            pid = $ownedRelayPid
            port = $Port
            serial = $Serial
            robotSerial = $RobotSerial
            startedAt = [DateTimeOffset]::UtcNow.ToString('O')
        } | ConvertTo-Json -Compress
        [System.IO.File]::WriteAllText(
            (Join-Path $PSScriptRoot '.alpha-camera-relay.json'),
            $ownership
        )
    }
} catch {
    $originalFailure = $_
    if ($ownedRelayPid) {
        Stop-Process -Id $ownedRelayPid -Force -ErrorAction SilentlyContinue
    }
    if ($spawnedRelay -and -not $spawnedRelay.HasExited) {
        Stop-Process -Id $spawnedRelay.Id -Force
    }
    if ($videoLiveStopped -and $videoLiveWasRunning) {
        try {
            Restore-VideoLive
        } catch {
            throw "Launcher failed and VideoLive rollback also failed: $($_.Exception.Message)"
        }
    }
    throw $originalFailure
}

$redactedSerial = if ($Serial.Length -gt 4) {
    ('*' * ($Serial.Length - 4)) + $Serial.Substring($Serial.Length - 4)
} else {
    $Serial
}
Write-Output "Robot: $redactedSerial"
Write-Output "Camera panel: http://127.0.0.1:$Port/mbot/"
Write-Output 'Android listener: online'
