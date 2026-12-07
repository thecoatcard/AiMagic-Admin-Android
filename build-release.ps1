param(
    [string]$SigningDirectory = (Join-Path $env:LOCALAPPDATA 'AiMagicAdminSigning'),
    [string]$Sdk = $env:ANDROID_HOME,
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string]$VersionName,
    [ValidateRange(1, 2100000000)]
    [int]$VersionCode,
    [switch]$Install
)

$ErrorActionPreference = 'Stop'

function Invoke-Checked {
    param([string]$Program, [string[]]$Arguments)
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with code $LASTEXITCODE." }
}

if (-not $Sdk) { throw 'Set ANDROID_HOME or pass -Sdk.' }
if ([bool]$VersionName -ne [bool]$VersionCode) { throw 'Supply VersionName and VersionCode together.' }
$Sdk = (Resolve-Path -LiteralPath $Sdk).Path
$env:ANDROID_HOME = $Sdk
$key = Join-Path $SigningDirectory 'release.p12'
$password = Join-Path $SigningDirectory 'release-password.txt'
if (-not (Test-Path -LiteralPath $key -PathType Leaf) -or -not (Test-Path -LiteralPath $password -PathType Leaf)) {
    throw 'The release keystore and its password file must exist in the signing directory.'
}

Push-Location $PSScriptRoot
try {
    $tasks = @(':app:testDebugUnitTest', ':app:lintRelease', ':app:assembleRelease')
    if ($VersionName) { $tasks += @("-PappVersionName=$VersionName", "-PappVersionCode=$VersionCode") }
    Invoke-Checked '.\gradlew.bat' $tasks
    $tools = Join-Path $Sdk 'build-tools/35.0.0'
    $unsigned = 'app/build/outputs/apk/release/app-release-unsigned.apk'
    $aligned = 'app/build/outputs/apk/release/app-aligned.apk'
    $metadata = Get-Content -Raw -LiteralPath 'app/build/outputs/apk/release/output-metadata.json' | ConvertFrom-Json
    $version = $metadata.elements[0].versionName
    $apk = "dist/AiMagic-Admin-$version.apk"
    New-Item -ItemType Directory -Force 'dist' | Out-Null
    Invoke-Checked (Join-Path $tools 'zipalign.exe') @('-f', '-p', '4', $unsigned, $aligned)
    Invoke-Checked (Join-Path $tools 'apksigner.bat') @('sign', '--ks', $key, '--ks-key-alias', 'aimagic-admin',
        '--ks-pass', "file:$password", '--v4-signing-enabled', 'false', '--out', $apk, $aligned)
    Invoke-Checked (Join-Path $tools 'apksigner.bat') @('verify', $apk)
    Get-FileHash -LiteralPath $apk -Algorithm SHA256
    if ($Install) {
        $adb = Join-Path $Sdk 'platform-tools/adb.exe'
        Invoke-Checked $adb @('-d', 'install', '-r', $apk)
        Invoke-Checked $adb @('-d', 'shell', 'am', 'start', '-W', '-n', 'com.aimagic.admin/.MainActivity')
    }
} finally {
    Pop-Location
}
