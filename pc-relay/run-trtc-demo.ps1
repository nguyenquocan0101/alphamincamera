param([int]$Port = 8765)

$ErrorActionPreference = 'Stop'

# Demo-only launcher. Credential material stays in this process environment and
# is never written or printed. A local audit dump is an optional input and is
# deliberately excluded from Git.
if (-not $env:ALPHA_TRTC_PRIVATE_KEY) {
    $dump = $env:ALPHA_TRTC_CREDENTIAL_DUMP
    if (-not $dump -or -not (Test-Path -LiteralPath $dump)) {
        throw 'Set ALPHA_TRTC_PRIVATE_KEY or ALPHA_TRTC_CREDENTIAL_DUMP before starting the relay'
    }
    $line = Get-Content -LiteralPath $dump | Where-Object {
        $_ -match 'const-string v0, "-----BEGIN PRIVATE KEY-----'
    } | Select-Object -First 1
    if (-not $line) { throw 'Embedded VideoLive private key was not found' }
    $match = [regex]::Match(
        $line,
        '"(-----BEGIN PRIVATE KEY-----.+-----END PRIVATE KEY-----)"'
    )
    if (-not $match.Success) { throw 'Embedded private key format was not recognized' }
    $env:ALPHA_TRTC_PRIVATE_KEY = $match.Groups[1].Value.Replace('\n', "`n")
}
if (-not $env:ALPHA_TRTC_SDK_APP_ID) {
    $env:ALPHA_TRTC_SDK_APP_ID = '1400204751'
}
$env:ALPHA_TRTC_EXPIRE_SECONDS = '900'

Set-Location $PSScriptRoot
& .\.venv\Scripts\python.exe -m uvicorn app.main:app --host 0.0.0.0 --port $Port
