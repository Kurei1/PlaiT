$ErrorActionPreference = "Stop"

$installerDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$pcDir = Split-Path -Parent $installerDir
$stagingDir = Join-Path $installerDir "staging"
New-Item -ItemType Directory -Force -Path $stagingDir | Out-Null

# Ensure release binary is built cleanly
Push-Location $pcDir
try {
    cargo build --release -p plait-app
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} finally {
    Pop-Location
}

# Stage yt-dlp.exe (from PATH or %LOCALAPPDATA%\PlaiT\bin\yt-dlp.exe)
$ytDlpSrc = Join-Path $env:LOCALAPPDATA "PlaiT\bin\yt-dlp.exe"
if (-not (Test-Path $ytDlpSrc)) {
    $cmd = Get-Command "yt-dlp.exe" -ErrorAction SilentlyContinue
    if ($cmd) { $ytDlpSrc = $cmd.Source }
}
if (-not (Test-Path $ytDlpSrc)) {
    throw "yt-dlp.exe not found in $env:LOCALAPPDATA\PlaiT\bin\ or PATH."
}
Copy-Item -Path $ytDlpSrc -Destination (Join-Path $stagingDir "yt-dlp.exe") -Force

# Locate Inno Setup 6 compiler
$isccCandidates = @(
    "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
    "${env:ProgramFiles}\Inno Setup 6\ISCC.exe",
    "${env:LOCALAPPDATA}\Programs\Inno Setup 6\ISCC.exe"
)
$iscc = $isccCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) {
    $cmd = Get-Command "iscc.exe" -ErrorAction SilentlyContinue
    if ($cmd) { $iscc = $cmd.Source }
}
if (-not $iscc) {
    throw "Inno Setup 6 (ISCC.exe) not found. Install it via: winget install JRSoftware.InnoSetup"
}

& $iscc (Join-Path $installerDir "PlaiT.iss")
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$outExe = Join-Path $pcDir "dist\PlaiT-PC-Setup-0.1.0.exe"
Get-Item $outExe | Select-Object FullName, Length, LastWriteTime
