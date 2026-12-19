#Requires -Version 7.2
# 直接取探针的判断逻辑，用固定时钟和测试位置运行，无需手机。
$ErrorActionPreference='Stop'
$source=Get-Content -Raw -Encoding utf8 (Join-Path $PSScriptRoot 'probe/src/top/kyarurat/signalprobe/LocationProbe.java')
$constants=$source.IndexOf('private static final String MARKER')
$fields=$source.IndexOf('private final MainActivity app')
$start=$source.IndexOf('private static final class Observed')
$stop=$source.IndexOf('Detection detection()')
if($constants -lt 0 -or $fields -le $constants -or $start -le $fields -or $stop -le $start){
    throw 'LocationProbe 源码结构已变，请更新测试脚本。'
}
$defs=$source.Substring($constants,$fields-$constants)+$source.Substring($start,$stop-$start)
$setup=@'
import java.util.Locale;
class DetectionCheck {
 static class Build { static class VERSION {static int SDK_INT=31;} }
 static class SystemClock { static long now=20000; static long elapsedRealtime(){return now;} }
 record Bundle(boolean tag) {
   boolean getBoolean(String key,boolean fallback) {
     return "top.kyarurat.signallab.synthetic".equals(key) ? tag : fallback;
   }
 }
 record Location(long measured,boolean android,boolean signal) {
   Bundle getExtras(){return new Bundle(signal);}
   boolean isMock(){if(Build.VERSION.SDK_INT<31) throw new AssertionError("API < 31"); return android;}
   boolean isFromMockProvider(){return android;}
   long getElapsedRealtimeNanos(){return measured*1000000L;}
   double getLatitude(){return 0;} double getLongitude(){return 0;}
   boolean hasAltitude(){return false;} double getAltitude(){return 0;}
   boolean hasAccuracy(){return true;} float getAccuracy(){return 5;}
 }
'@
$end=@'
 static void expect(Observed data,String state,boolean both){
   Detection d=new Detection();
   d.observe("gps","updates",data);
   if(!d.info().startsWith("state="+state+" ") || (both && !d.detail().contains("另有未标记位置"))) throw new AssertionError(d.info());
 }
 public static void main(String[] args) {
   Observed o=new Observed();
   o.accept(null); expect(o,"unknown",false);
   o.accept(new Location(19900,false,false)); expect(o,"unmarked",false);
   o.accept(new Location(19920,true,false)); expect(o,"mock",true);
   o.accept(new Location(19955,false,false)); expect(o,"mock",true);
   SystemClock.now=29921; expect(o,"unmarked",false);
   SystemClock.now=29956; expect(o,"stale",false);
   o.reset(); expect(o,"unknown",false);
   o.accept(new Location(29940,false,true)); expect(o,"mock",false);
   o.reset(); Build.VERSION.SDK_INT=30;
   o.accept(new Location(29940,true,false)); expect(o,"mock",false);
   o.clear("paused"); expect(o,"unknown",false);
   System.out.println("PASS 10 detection decisions including Android-only, module-only, mixed fixes, expiry and legacy");
 }
}
'@
$folder=Join-Path $PSScriptRoot '.build'
[void][IO.Directory]::CreateDirectory($folder)
$test=Join-Path $folder 'DetectionCheck.java'
Set-Content -LiteralPath $test -Encoding utf8NoBOM -Value ($setup+"`n"+$defs+"`n"+$end)
$java=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME 'bin/java.exe'} else {'java'}
& $java '-Dfile.encoding=UTF-8' $test
if ($LASTEXITCODE -ne 0) {throw 'Location probe regression failed'}
