#Requires -Version 7.2
# Host-only profile checks. The optional APK checks read two existing builds.
param(
    [switch] $CheckApks,
    [string] $ToolsDir = (Join-Path $PSScriptRoot '.tools')
)
$ErrorActionPreference='Stop'
$folder=Join-Path $PSScriptRoot ".build/peer/$([guid]::NewGuid().ToString('N'))"
[void][IO.Directory]::CreateDirectory($folder)
$source=Join-Path $PSScriptRoot 'probe/src/top/kyarurat/signalprobe'
$controller=Join-Path $folder 'Controller.java'
# Use package-local Android test doubles for calls to the signed provider.
Get-Content -LiteralPath (Join-Path $source 'Controller.java') -Encoding utf8 |
    Where-Object {$_ -notmatch '^import android\.'} |
    Set-Content -LiteralPath $controller -Encoding utf8NoBOM
$profile=Join-Path $source 'ProfileSource.java'
$test=Join-Path $PSScriptRoot 'tests/peer/ProfileCheck.java'
$jdk=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME 'bin'}else{Split-Path (Get-Command javac.exe).Source}
& (Join-Path $jdk 'javac.exe') --release 8 -encoding UTF-8 -proc:none -d $folder $profile $controller $test
if($LASTEXITCODE){throw 'Peer test compilation failed'}
& (Join-Path $jdk 'java.exe') -cp $folder top.kyarurat.signalprobe.ProfileCheck
if($LASTEXITCODE){throw 'Peer regression'}
if(!$CheckApks){return}

$bt=Join-Path $ToolsDir 'android-16'
$certificate=$null
foreach($peer in @($false,$true)){
    $name=if($peer){'probe-peer'}else{'probe'}
    $apk=Join-Path $PSScriptRoot "out/$name.apk"
    $id=if($peer){'top.kyarurat.signalprobe.peer'}else{'top.kyarurat.signalprobe'}
    $title=if($peer){'信号探针 B'}else{'信号探针'}
    $lines=& "$bt\aapt2.exe" dump badging $apk
    if($LASTEXITCODE -or !($lines -clike "package: name='$id' *") -or
            !($lines -ceq "application-label:'$title'") -or
            !($lines -clike "launchable-activity: name='top.kyarurat.signalprobe.MainActivity'*")){
        throw "Unexpected package, title or launch component in $name"
    }
    $tree=& "$bt\aapt2.exe" dump xmltree --file AndroidManifest.xml $apk
    if($LASTEXITCODE -or !($tree -cmatch 'android:name.*="top\.kyarurat\.signallab"')){
        throw "$name cannot query SignalLab"
    }
    $info=& (Join-Path $jdk 'java.exe') '-Duser.language=en' -jar "$bt\lib\apksigner.jar" verify --print-certs $apk
    if($LASTEXITCODE){throw "Invalid APK signature on $name"}
    $digest=@($info -match '^Signer #\d+ certificate SHA-256 digest: [0-9a-f]{64}$')
    if($digest.Count -ne 1 -or ($certificate -and $certificate -ne $digest[0])){
        throw 'Expected both probes to use the same signing certificate'
    }
    $certificate=$digest[0]
}
'PASS both APK identities, launchers, SignalLab queries and matching signatures'
