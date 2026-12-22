#Requires -Version 7.2
# Check the same comparisons used by the phone. This test does not contact a device or any host.
$ErrorActionPreference='Stop'
$folder=Join-Path $PSScriptRoot ".build/network/$([guid]::NewGuid().ToString('N'))"
[void][IO.Directory]::CreateDirectory($folder)
$source=Join-Path $PSScriptRoot 'probe/src/top/kyarurat/signalprobe/ReplaySelection.java'
$test=Join-Path $PSScriptRoot 'tests/network/SelectionCheck.java'
$jdk=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME 'bin'} else {Split-Path (Get-Command javac.exe).Source}
& (Join-Path $jdk 'javac.exe') '-encoding' 'UTF-8' '-proc:none' '-d' $folder $source $test
if($LASTEXITCODE){throw 'Could not compile network comparison check'}
& (Join-Path $jdk 'java.exe') '-cp' $folder 'top.kyarurat.signalprobe.SelectionCheck'
if($LASTEXITCODE){throw 'Network comparison check failed'}
