# Dot-source this script (. .\env.ps1) to use the portable toolchain in .devenv.
# It changes the current PowerShell session only. Nothing is set system-wide.
$TollWiseRoot = $PSScriptRoot
$dev = Join-Path $TollWiseRoot ".devenv"

$env:JAVA_HOME         = Join-Path $dev "jdk"
$env:ANDROID_SDK_ROOT  = Join-Path $dev "android-sdk"
$env:ANDROID_HOME      = $env:ANDROID_SDK_ROOT
$env:ANDROID_USER_HOME = Join-Path $dev "android-home"
$env:ANDROID_AVD_HOME  = Join-Path $env:ANDROID_USER_HOME "avd"
$env:GRADLE_USER_HOME  = Join-Path $dev "gradle-home"

$env:PATH = @(
    (Join-Path $env:JAVA_HOME "bin"),
    (Join-Path $env:ANDROID_SDK_ROOT "cmdline-tools\latest\bin"),
    (Join-Path $env:ANDROID_SDK_ROOT "platform-tools"),
    (Join-Path $env:ANDROID_SDK_ROOT "emulator"),
    $env:PATH
) -join ";"
