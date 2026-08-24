param([switch]$BuildOnly)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$SourceScript = Join-Path $Root 'build.ps1'
$TempScript = Join-Path $Root '.build-diag1.generated.ps1'

if (-not (Test-Path $SourceScript)) {
    throw "Production build script not found: $SourceScript"
}

$source = Get-Content $SourceScript -Raw
$oldApk = 'MagicSwipe-v0.4.1.apk'
$newApk = 'MagicSwipe-v0.4.2-diag1.apk'
$oldVersion = "--version-code 9 --version-name '0.4.1'"
$newVersion = "--version-code 10 --version-name '0.4.2-diag1'"

if (-not $source.Contains($oldApk)) {
    throw "Expected production APK name not found in build.ps1: $oldApk"
}
if (-not $source.Contains($oldVersion)) {
    throw "Expected production version arguments not found in build.ps1. Diagnostic wrapper was not applied."
}

$source = $source.Replace($oldApk, $newApk).Replace($oldVersion, $newVersion)

try {
    Set-Content -Path $TempScript -Value $source -Encoding UTF8
    if ($BuildOnly) {
        & $TempScript -BuildOnly
    } else {
        & $TempScript
    }
} finally {
    Remove-Item $TempScript -Force -ErrorAction SilentlyContinue
}
