param(
    [Parameter(Mandatory=$true)][string]$NdkBin,
    [Parameter(Mandatory=$true)][string]$ShadowHookRoot,
    [string]$Adb = 'adb',
    [string]$Serial = 'dfe6d8a8',
    [string]$OutputDirectory,
    [string[]]$Tests = @('sensor_connection_test','system_steps_test','sensor_abi_accel','sensor_abi_steps','sensor_hook_chain_test'),
    [string]$Case = '',
    [string[]]$Definitions = @(),
    [ValidateSet('0','1','2')][string]$Optimization = '1',
    [switch]$BranchProtection,
    [switch]$BuildOnly
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
if (!$OutputDirectory) { $OutputDirectory = Join-Path $repo '.superpowers/sdd/2026-12-06-coloros17-global/native-tests' }
$out = [IO.Path]::GetFullPath($OutputDirectory)
$null = New-Item -ItemType Directory -Force -Path $out
$compiler = Join-Path $NdkBin 'aarch64-linux-android26-clang++.cmd'
$include = Join-Path $ShadowHookRoot 'prefab/modules/shadowhook/include'
$libDir = Join-Path $ShadowHookRoot 'jni/arm64-v8a'
$remote = '/data/local/tmp/locationspoofer-coloros17-tests'
$results = @()
$ready = @()
foreach ($name in $Tests) {
    if ($name -notin @('sensor_connection_test','system_steps_test','sensor_abi_accel','sensor_abi_steps','sensor_hook_chain_test')) { throw "Unknown test: $name" }
    $sourceName = if ($name -like 'sensor_abi_*') { 'sensor_abi_test' } else { $name }
    $sources = @(Join-Path $repo "xposed/src/test/cpp/$sourceName.cpp")
    if ($name -eq 'sensor_hook_chain_test') {
        $sources += Join-Path $repo 'xposed/src/test/cpp/sensor_chain_accel.cpp'
        $sources += Join-Path $repo 'xposed/src/test/cpp/sensor_chain_steps.cpp'
    }
    $compilerArgs = @('-std=c++17',"-O$Optimization",'-g','-Wall','-Wextra','-Wno-unused-parameter','-static-libstdc++','-I',$include)
    if ($BranchProtection) { $compilerArgs += '-mbranch-protection=standard' }
    if ($name -eq 'sensor_abi_steps') { $compilerArgs += '-DTEST_STEPS_BACKEND' }
    foreach ($definition in $Definitions) { $compilerArgs += "-D$definition" }
    $exe = Join-Path $out $name
    $log = Join-Path $out "$name.build.log"
    & $compiler @compilerArgs @sources (Join-Path $libDir 'libshadowhook.so') '-llog' '-ldl' '-o' $exe *> $log
    $code = $LASTEXITCODE
    $results += [pscustomobject]@{test=$name; phase='build'; exitCode=$code; log=$log}
    if ($code -ne 0) { Get-Content $log; continue }
    $ready += $name
}
if (!$BuildOnly -and $ready.Count) {
    & $Adb -s $Serial shell "mkdir -p $remote"
    if ($LASTEXITCODE) { throw 'Unable to prepare independent test directory' }
    foreach ($lib in @('libshadowhook.so','libshadowhook_nothing.so')) {
        & $Adb -s $Serial push (Join-Path $libDir $lib) "$remote/$lib"
        if ($LASTEXITCODE) { throw "Push failed: $lib" }
    }
    if ($Case -and $Case -notmatch '^[a-z-]+$') { throw 'Invalid case name' }
    foreach ($name in $ready) {
        & $Adb -s $Serial push (Join-Path $out $name) "$remote/$name"
        if ($LASTEXITCODE) { throw "Push failed: $name" }
        $log = Join-Path $out "$name.run.log"
        & $Adb -s $Serial shell "chmod 700 $remote/$name && LD_LIBRARY_PATH=$remote timeout 45 $remote/$name $Case" *> $log
        $code = $LASTEXITCODE
        $results += [pscustomobject]@{test=$name; phase='run'; exitCode=$code; log=$log}
        Get-Content $log
    }
}
$results | ConvertTo-Json -Depth 3 | Set-Content -Encoding utf8 (Join-Path $out 'results.json')
$results | Format-Table test,phase,exitCode -AutoSize
if (@($results | Where-Object { $_.exitCode -ne 0 }).Count) { exit 1 }
exit 0
