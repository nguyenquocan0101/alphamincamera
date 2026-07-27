param(
    [switch]$Worker
)

$ErrorActionPreference = 'Stop'

$RobotUsbSerial = '010058YUD18082406465'
$RobotSerial = 'EAA019UBT10000401'
$CameraPanelUrl = 'http://127.0.0.1:8765/mbot/'
$DefaultCredentialDump =
    'W:\DevPool\alphamini\artifacts\videolive-audit\classes-dexdump.txt'

function Test-PrivateIpv4([string]$Address) {
    return $Address -match '^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)'
}

function Resolve-RelayAddress {
    $route = Get-NetRoute -DestinationPrefix '0.0.0.0/0' |
        Where-Object { $_.State -eq 'Alive' } |
        Sort-Object RouteMetric, InterfaceMetric |
        Select-Object -First 1
    if (-not $route) {
        throw 'No active IPv4 network was found'
    }
    $address = Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex $route.InterfaceIndex |
        Where-Object {
            $_.AddressState -eq 'Preferred' -and
            (Test-PrivateIpv4 $_.IPAddress)
        } |
        Select-Object -ExpandProperty IPAddress -First 1
    if (-not $address) {
        throw 'No private Wi-Fi address was found on this PC'
    }
    return $address
}

function Invoke-CheckedCommand {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments
    )
    & $FilePath @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Command failed: $([System.IO.Path]::GetFileName($FilePath))"
    }
}

function Stop-OwnedRelayIfPresent {
    param(
        [string]$Serial,
        [string]$RobotSerial,
        [int]$Port = 8765
    )
    $ownershipPath = Join-Path $PSScriptRoot '.alpha-camera-relay.json'
    if (-not (Test-Path -LiteralPath $ownershipPath)) {
        return
    }

    try {
        $ownership = Get-Content -Raw -LiteralPath $ownershipPath | ConvertFrom-Json
    } catch {
        throw 'Owned relay metadata is unreadable; no process was stopped'
    }
    if ($ownership.serial -ne $Serial `
            -or [int]$ownership.port -ne $Port `
            -or ($ownership.PSObject.Properties.Name -contains 'robotSerial' `
                -and $ownership.robotSerial -ne $RobotSerial)) {
        throw 'Owned relay metadata does not match the current robot'
    }

    $expectedPid = [int]$ownership.pid
    $listeners = Get-NetTCPConnection `
        -LocalPort $Port `
        -State Listen `
        -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty OwningProcess -Unique
    if (-not $listeners) {
        Remove-Item -LiteralPath $ownershipPath -Force
        return
    }
    if ($listeners.Count -ne 1 -or [int]$listeners[0] -ne $expectedPid) {
        throw "Port $Port is not owned by the managed camera relay"
    }

    $process = Get-CimInstance Win32_Process -Filter "ProcessId = $expectedPid"
    $expectedPort = "--port $Port"
    if (-not $process `
            -or $process.CommandLine -notmatch 'uvicorn' `
            -or $process.CommandLine -notmatch 'app\.main:app' `
            -or $process.CommandLine -notlike "*$expectedPort*") {
        throw 'The old relay process does not match the managed camera relay'
    }

    Write-Output 'Stopping the previously managed camera relay...'
    Stop-Process -Id $expectedPid -Force
    for ($attempt = 0; $attempt -lt 20; $attempt += 1) {
        if (-not (Get-Process -Id $expectedPid -ErrorAction SilentlyContinue)) {
            break
        }
        Start-Sleep -Milliseconds 250
    }
    if (Get-Process -Id $expectedPid -ErrorAction SilentlyContinue) {
        throw 'The old camera relay did not stop in time'
    }
    Remove-Item -LiteralPath $ownershipPath -Force
}

function Invoke-CameraWorker {
    try {
        Set-Location $PSScriptRoot
        Write-Output '[1/5] Checking prerequisites...'

        $androidSdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
        $adb = Join-Path $androidSdk 'platform-tools\adb.exe'
        if (-not (Test-Path -LiteralPath $adb)) {
            throw "Android SDK was not found at $androidSdk"
        }
        $env:ANDROID_HOME = $androidSdk
        $env:ANDROID_SDK_ROOT = $androidSdk

        $serialPattern = [regex]::Escape($RobotUsbSerial)
        $connected = & $adb devices |
            Select-Object -Skip 1 |
            Where-Object { $_ -match "^$serialPattern\s+device(?:\s|$)" }
        if ($connected.Count -ne 1) {
            throw 'Connect and authorize the intended robot over USB before starting'
        }
        $model = (& $adb -s $RobotUsbSerial shell getprop ro.product.model | Out-String).Trim()
        $device = (& $adb -s $RobotUsbSerial shell getprop ro.product.device | Out-String).Trim()
        $manufacturer =
            (& $adb -s $RobotUsbSerial shell getprop ro.product.manufacturer | Out-String).Trim()
        if ($LASTEXITCODE -ne 0 `
                -or $model -notin @('Alpha Mini', 'Alpha_Mini') `
                -or $device -ne 'X100' `
                -or $manufacturer -ne 'UBTECH') {
            throw 'The connected ADB device is not the intended Alpha Mini X100'
        }

        $credentialDump = $env:ALPHA_TRTC_CREDENTIAL_DUMP
        if ([string]::IsNullOrWhiteSpace($credentialDump)) {
            $credentialDump = $DefaultCredentialDump
        }
        if (-not (Test-Path -LiteralPath $credentialDump)) {
            throw 'The configured TRTC credential dump was not found'
        }
        $env:ALPHA_TRTC_CREDENTIAL_DUMP = $credentialDump
        Write-Output 'Android SDK: ready'
        Write-Output 'TRTC credential: ready'

        $venvPython = Join-Path $PSScriptRoot '.venv\Scripts\python.exe'
        if (-not (Test-Path -LiteralPath $venvPython)) {
            $py = (Get-Command py -ErrorAction SilentlyContinue).Source
            if (-not $py) {
                throw 'Python launcher (py.exe) was not found'
            }
            Write-Output '[2/5] Creating the Python environment...'
            Invoke-CheckedCommand $py -m venv .venv
            if (-not (Test-Path -LiteralPath $venvPython)) {
                throw 'The Python environment could not be created'
            }
            Write-Output '[3/5] Installing relay dependencies...'
            Invoke-CheckedCommand $venvPython -m pip install -r requirements.txt
        } else {
            Write-Output '[2/5] Python environment: ready'
            Write-Output '[3/5] Dependency install: skipped'
        }

        $relayAddress = Resolve-RelayAddress
        Write-Output "PC Wi-Fi address: $relayAddress"
        Write-Output '[4/5] Building and installing the Android app...'
        Stop-OwnedRelayIfPresent `
            -Serial $RobotUsbSerial `
            -RobotSerial $RobotSerial

        $launcher = Join-Path $PSScriptRoot 'start-alpha-camera-demo.ps1'
        & $launcher `
            -Serial $RobotUsbSerial `
            -RobotSerial $RobotSerial `
            -RelayAddress $relayAddress
        if ($LASTEXITCODE -ne 0) {
            throw 'The Alpha camera launcher failed'
        }

        Write-Output '[5/5] Camera is ready'
        exit 0
    } catch {
        Write-Output "ERROR: $($_.Exception.Message)"
        exit 1
    }
}

if ($Worker) {
    Invoke-CameraWorker
}

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

$form = New-Object System.Windows.Forms.Form
$form.Text = 'Alpha Mini Camera'
$form.StartPosition = 'CenterScreen'
$form.ClientSize = New-Object System.Drawing.Size(620, 420)
$form.MinimumSize = New-Object System.Drawing.Size(560, 380)
$form.Font = New-Object System.Drawing.Font('Segoe UI', 10)

$title = New-Object System.Windows.Forms.Label
$title.Text = 'Alpha Mini Camera'
$title.Font = New-Object System.Drawing.Font('Segoe UI Semibold', 18)
$title.AutoSize = $true
$title.Location = New-Object System.Drawing.Point(24, 20)
$form.Controls.Add($title)

$ipLabel = New-Object System.Windows.Forms.Label
$ipLabel.AutoSize = $true
$ipLabel.Location = New-Object System.Drawing.Point(27, 64)
$form.Controls.Add($ipLabel)

$statusLabel = New-Object System.Windows.Forms.Label
$statusLabel.Text = 'Ready'
$statusLabel.AutoSize = $true
$statusLabel.Location = New-Object System.Drawing.Point(27, 94)
$form.Controls.Add($statusLabel)

$startButton = New-Object System.Windows.Forms.Button
$startButton.Text = 'Start Camera'
$startButton.Font = New-Object System.Drawing.Font('Segoe UI Semibold', 11)
$startButton.Size = New-Object System.Drawing.Size(180, 44)
$startButton.Location = New-Object System.Drawing.Point(414, 28)
$form.Controls.Add($startButton)

$logBox = New-Object System.Windows.Forms.TextBox
$logBox.Multiline = $true
$logBox.ReadOnly = $true
$logBox.ScrollBars = 'Vertical'
$logBox.WordWrap = $false
$logBox.BackColor = [System.Drawing.Color]::FromArgb(248, 248, 248)
$logBox.Location = New-Object System.Drawing.Point(28, 130)
$logBox.Size = New-Object System.Drawing.Size(566, 260)
$logBox.Anchor = 'Top,Bottom,Left,Right'
$form.Controls.Add($logBox)

$workerProcess = $null
$lastOutput = ''
$lastError = ''
$logPrefix = Join-Path $env:TEMP ("alpha-camera-launcher-$PID")
$stdoutPath = "$logPrefix.out.log"
$stderrPath = "$logPrefix.err.log"

try {
    $detectedIp = Resolve-RelayAddress
    $ipLabel.Text = "PC Wi-Fi address: $detectedIp"
} catch {
    $ipLabel.Text = 'PC Wi-Fi address: unavailable'
    $statusLabel.Text = $_.Exception.Message
    $startButton.Enabled = $false
}

$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 300
$timer.Add_Tick({
    try {
        if (-not $workerProcess) {
            return
        }
        $output = ''
        if (Test-Path -LiteralPath $stdoutPath) {
            $output = [string](
                Get-Content `
                    -Raw `
                    -LiteralPath $stdoutPath `
                    -ErrorAction SilentlyContinue
            )
        }
        $errorOutput = ''
        if (Test-Path -LiteralPath $stderrPath) {
            $errorOutput = [string](
                Get-Content `
                    -Raw `
                    -LiteralPath $stderrPath `
                    -ErrorAction SilentlyContinue
            )
        }
        if ($output -ne $lastOutput -or $errorOutput -ne $lastError) {
            $script:lastOutput = $output
            $script:lastError = $errorOutput
            $logBox.Text = "$output$errorOutput".Trim()
            $logBox.SelectionStart = $logBox.TextLength
            $logBox.ScrollToCaret()
        }
        if (-not $workerProcess.HasExited) {
            return
        }

        $timer.Stop()
        $startButton.Enabled = $true
        if ($workerProcess.ExitCode -eq 0) {
            $statusLabel.Text = 'Camera is ready'
            Start-Process $CameraPanelUrl
        } else {
            $statusLabel.Text = 'Camera startup failed'
            [System.Windows.Forms.MessageBox]::Show(
                $form,
                'Camera startup failed. Check the launcher log for details.',
                'Alpha Mini Camera',
                [System.Windows.Forms.MessageBoxButtons]::OK,
                [System.Windows.Forms.MessageBoxIcon]::Error
            ) | Out-Null
        }
        $script:workerProcess = $null
    } catch {
        $timer.Stop()
        if ($workerProcess -and -not $workerProcess.HasExited) {
            Stop-Process `
                -Id $workerProcess.Id `
                -Force `
                -ErrorAction SilentlyContinue
        }
        $startButton.Enabled = $true
        $statusLabel.Text = "Launcher error: $($_.Exception.Message)"
        $script:workerProcess = $null
    }
})

$startButton.Add_Click({
    if ($workerProcess -and -not $workerProcess.HasExited) {
        return
    }
    Remove-Item -LiteralPath $stdoutPath, $stderrPath -Force -ErrorAction SilentlyContinue
    $script:lastOutput = ''
    $script:lastError = ''
    $logBox.Clear()
    $statusLabel.Text = 'Starting camera...'
    $startButton.Enabled = $false

    $pwsh = (Get-Command pwsh -ErrorAction SilentlyContinue).Source
    if (-not $pwsh) {
        $pwsh = (Get-Command powershell -ErrorAction Stop).Source
    }
    $script:workerProcess = Start-Process `
        -FilePath $pwsh `
        -ArgumentList @(
            '-NoProfile',
            '-ExecutionPolicy',
            'Bypass',
            '-File',
            $PSCommandPath,
            '-Worker'
        ) `
        -WorkingDirectory $PSScriptRoot `
        -WindowStyle Hidden `
        -RedirectStandardOutput $stdoutPath `
        -RedirectStandardError $stderrPath `
        -PassThru
    $timer.Start()
})

$form.Add_FormClosed({
    $timer.Stop()
    if (-not $workerProcess -or $workerProcess.HasExited) {
        Remove-Item -LiteralPath $stdoutPath, $stderrPath -Force -ErrorAction SilentlyContinue
    }
})

[void]$form.ShowDialog()
