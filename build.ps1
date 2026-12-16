# Builds ScrollGate.apk with the Android SDK tools directly (no Gradle, no downloads).
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$bt = Join-Path $sdk 'build-tools\36.0.0'
$androidJar = Join-Path $sdk 'platforms\android-36\android.jar'
$build = Join-Path $root 'build'

function Run($exe, [string[]]$argv) {
    & $exe @argv
    if ($LASTEXITCODE -ne 0) { throw "$exe failed with exit code $LASTEXITCODE" }
}

if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force "$build\gen", "$build\classes", "$build\dex" | Out-Null

Write-Host '1/6 Compiling resources'
Run "$bt\aapt2.exe" @('compile', '--dir', "$root\res", '-o', "$build\res.zip")

Write-Host '2/6 Linking resources and manifest'
Run "$bt\aapt2.exe" @('link', '-o', "$build\unsigned.apk", '-I', $androidJar,
    '--manifest', "$root\AndroidManifest.xml", '--java', "$build\gen",
    '--min-sdk-version', '26', '--target-sdk-version', '34',
    '--version-code', '3', '--version-name', '1.2', "$build\res.zip")

Write-Host '3/6 Compiling Java'
$sources = @(Get-ChildItem -Recurse "$root\src", "$build\gen" -Filter *.java | ForEach-Object FullName)
Run 'javac' (@('--release', '11', '-classpath', $androidJar, '-d', "$build\classes", '-Xlint:-options') + $sources)
Run 'jar' @('--create', '--file', "$build\classes.jar", '-C', "$build\classes", '.')

Write-Host '4/6 Converting to dex'
Run "$bt\d8.bat" @('--release', '--min-api', '26', '--lib', $androidJar, '--output', "$build\dex", "$build\classes.jar")
Run 'jar' @('--update', '--file', "$build\unsigned.apk", '--no-manifest', '-C', "$build\dex", 'classes.dex')

Write-Host '5/6 Aligning'
Run "$bt\zipalign.exe" @('-p', '-f', '4', "$build\unsigned.apk", "$build\aligned.apk")

Write-Host '6/6 Signing'
$ks = Join-Path $root 'keystore\scrollgate.keystore'
if (-not (Test-Path $ks)) {
    New-Item -ItemType Directory -Force (Split-Path $ks) | Out-Null
    Run 'keytool' @('-genkeypair', '-keystore', $ks, '-storepass', 'scrollgate', '-keypass', 'scrollgate',
        '-alias', 'scrollgate', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-dname', 'CN=ScrollGate')
}
$out = Join-Path $root 'ScrollGate.apk'
Run "$bt\apksigner.bat" @('sign', '--ks', $ks, '--ks-pass', 'pass:scrollgate', '--key-pass', 'pass:scrollgate',
    '--out', $out, "$build\aligned.apk")
Run "$bt\apksigner.bat" @('verify', $out)
Write-Host "Done: $out"
