# Builds the PC versions of the bulb's software with Visual Studio: tests.exe and sim.exe.
param([Parameter(Mandatory)][string]$Out, [Parameter(Mandatory)][string]$ArduinoJson, [string[]]$Only = @('tests', 'sim'), [switch]$Checked)
$ErrorActionPreference = 'Stop'
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products '*' -property installationPath
$brain = Join-Path $PSScriptRoot '..\lib\brain'
New-Item -ItemType Directory -Force $Out | Out-Null
$failed = 0
foreach ($name in $Only) {
    $dir = Join-Path $Out $name
    New-Item -ItemType Directory -Force $dir | Out-Null
    $flags = '/nologo /std:c++17 /EHsc /W4 /wd4458 /O2 /MP2 /D_CRT_SECURE_NO_WARNINGS /DARDUINOJSON_USE_DOUBLE=0 /DARDUINOJSON_ENABLE_STD_STRING=1'
    if ($Checked) { $flags += ' /fsanitize=address /Zi' }
    $cl = "cl $flags /external:W0 /external:I `"$ArduinoJson`" /I `"$brain`" /Fo`"$dir\\`" /Fd`"$dir\\`" /Fe`"$Out\$name.exe`" `"$PSScriptRoot\$name.cpp`" `"$brain\bulb.cpp`" `"$brain\light.cpp`" `"$brain\journal.cpp`" `"$brain\link.cpp`" ws2_32.lib bcrypt.lib"
    cmd /c "`"$vs\VC\Auxiliary\Build\vcvars64.bat`" >nul 2>nul && $cl" | Where-Object { $_ -match 'error|warning' }
    if ($LASTEXITCODE) { $failed = 1; "$name did not build" }
}
exit $failed
