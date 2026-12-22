#Requires -Version 7.2
# No SDK, device or application data required. Exercises the production distance and sampling code.
$ErrorActionPreference='Stop'
$folder=Join-Path $PSScriptRoot ".build/motion/$([guid]::NewGuid().ToString('N'))"
[void][IO.Directory]::CreateDirectory($folder)
$source=Join-Path $PSScriptRoot 'probe/src/top/kyarurat/signalprobe/MotionStats.java'
$test=Join-Path $PSScriptRoot 'tests/motion/MotionCheck.java'
$jdk=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME 'bin'}else{Split-Path (Get-Command javac.exe).Source}
& (Join-Path $jdk 'javac.exe') --release 8 -encoding UTF-8 -proc:none -d $folder $source $test
if($LASTEXITCODE){throw 'Motion check compilation failed'}
& (Join-Path $jdk 'java.exe') -cp $folder top.kyarurat.signalprobe.MotionCheck
if($LASTEXITCODE){throw 'Motion analysis regression'}
