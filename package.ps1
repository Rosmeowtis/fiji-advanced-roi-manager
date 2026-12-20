param(
    [string]$OutputDir = ""
)

$ErrorActionPreference = "Stop"
$ProjectDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$PackageName = "fiji-advanced-roi-manager-0.1.0-SNAPSHOT"
$JarName = "$PackageName.jar"
$BuildScript = Join-Path $ProjectDir "build.ps1"
$BuiltJar = Join-Path $ProjectDir "target\$JarName"

if (-not $OutputDir) {
    $OutputDir = Join-Path $ProjectDir "dist"
}

Write-Host "Building and verifying plugin before packaging..."
& powershell -NoProfile -ExecutionPolicy Bypass -File $BuildScript
if ($LASTEXITCODE -ne 0) {
    throw "Build failed with exit code $LASTEXITCODE; package was not created."
}
if (-not (Test-Path -LiteralPath $BuiltJar -PathType Leaf)) {
    throw "Built plugin JAR not found: $BuiltJar"
}

$StageRoot = Join-Path $ProjectDir "target\package"
if (Test-Path -LiteralPath $StageRoot) {
    Remove-Item -LiteralPath $StageRoot -Recurse -Force
}
$StageDir = Join-Path $StageRoot $PackageName
New-Item -ItemType Directory -Force -Path $StageDir | Out-Null
Copy-Item -LiteralPath $BuiltJar -Destination (Join-Path $StageDir $JarName) -Force
Copy-Item -LiteralPath $BuildScript -Destination (Join-Path $StageDir "build.ps1") -Force

if (-not (Test-Path -LiteralPath $OutputDir -PathType Container)) {
    New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
}
$ZipPath = Join-Path $OutputDir "$PackageName.zip"
if (Test-Path -LiteralPath $ZipPath) {
    Remove-Item -LiteralPath $ZipPath -Force
}
Compress-Archive -Path $StageDir -DestinationPath $ZipPath -CompressionLevel Optimal

$zip = Get-Item -LiteralPath $ZipPath
$hash = (Get-FileHash -LiteralPath $ZipPath -Algorithm SHA256).Hash
Write-Host ""
Write-Host "Package ready: $($zip.FullName)"
Write-Host ("Size: {0:N0} bytes" -f $zip.Length)
Write-Host "SHA256: $hash"
Write-Host "Contents: $PackageName/build.ps1, $PackageName/$JarName"
Write-Host ""
Write-Host "On the target machine:"
Write-Host "  1. Extract the zip."
Write-Host "  2. In PowerShell, from the extracted folder, run:"
Write-Host "     powershell -ExecutionPolicy Bypass -File .\build.ps1 -FijiDir `"<path-to-Fiji.app>`" -Deploy"
