param([Parameter(ValueFromRemainingArguments = $true)][string[]]$ListenerArgs)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
$env:PYTHONUTF8 = "1"
$env:PYTHONIOENCODING = "utf-8"

$sdkPlatformTools = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools"
if (Test-Path $sdkPlatformTools) {
    $env:PATH = "$sdkPlatformTools;$env:PATH"
}
if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
    Write-Error "adb.exe not found. Install Android Platform-Tools or add it to PATH."
    exit 1
}
$adbState = (& adb get-state 2>$null)
if ($LASTEXITCODE -ne 0 -or "$adbState".Trim() -ne "device") {
    Write-Error "Connect one authorized Android phone over USB or Wireless Debugging first."
    exit 1
}
$tokenFile = if ($env:SKYDIVE_TOKEN_FILE) { $env:SKYDIVE_TOKEN_FILE } else { Join-Path $env:USERPROFILE ".skydive_token" }
if (-not $env:SKYDIVE_MCP_TOKEN -and -not (Test-Path $tokenFile)) {
    $sec = Read-Host "Paste your DeepDive MCP token locally (hidden)" -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try {
        $env:SKYDIVE_MCP_TOKEN = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}
if (Get-Command py -ErrorAction SilentlyContinue) {
    & py -3 antigem_live_listener.py @ListenerArgs
} else {
    & python antigem_live_listener.py @ListenerArgs
}
