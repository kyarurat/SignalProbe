#Requires -Version 7.2
# Test the probe's field selection without a SIM, a phone, or network access.
$ErrorActionPreference='Stop'
$folder=Join-Path $PSScriptRoot ".build/network/$([guid]::NewGuid().ToString('N'))"
[void][IO.Directory]::CreateDirectory($folder)
$source=Join-Path $PSScriptRoot 'probe/src/top/kyarurat/signalprobe/ReplaySelection.java'
$test=Join-Path $folder 'SelectionCheck.java'
$code=@'
package top.kyarurat.signalprobe;
import java.util.*;
import top.kyarurat.signalprobe.ReplaySelection.Group;
import static top.kyarurat.signalprobe.ReplaySelection.Group.*;

class SelectionCheck {
    static void check(boolean ok){ if(!ok)throw new AssertionError("Replay selection mismatch"); }
    static Map<String,Object> readings(boolean saved){
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("cells",Map.of("status","ok","operator",saved?"A":"B","radio",saved?"NR":"LTE",
                "items",List.of(Map.of("type",saved?"NR":"LTE","registered",true,"id",saved?"2":"1",
                    "area","3","pci","4","mcc","000","mnc","00","dbm",saved?-86:-70,"ageMs",5L))));
        m.put("status",saved?"ok":"changed");
        m.put("available",saved);
        m.put("transports",List.of(saved?"CELLULAR":"WIFI"));
        m.put("validated",!saved);
        m.put("metered",saved);
        m.put("addresses",saved?List.of("198.51.100.2/24","2001:db8::2/64"):List.of("192.0.2.1/24"));
        m.put("dns",List.of(saved?"198.51.100.53":"192.0.2.53"));
        m.put("iface",saved?"test1":"test0");
        m.put("mtu",saved?1420:1500);
        m.put("gateways",List.of(saved?"198.51.100.1":"192.0.2.254"));
        m.put("routes",List.of(saved?"198.51.100.0/24":"192.0.2.0/24"));
        if(saved){
            m.put("publicIp","203.0.113.1");
            m.put("publicIpStatus","ok");
            m.put("gps",Map.of("provider","gps","lat",1.5,"lon",-2.1,"accuracy",7.2,"time",123456789L));
            var ap=Map.of("ssid","Example","bssid","02:00:00:00:00:01","rssi",-71,"frequency",5180);
            m.put("connection",ap);
            m.put("wifi",List.of(ap,Map.of("ssid","","bssid","02:00:00:00:00:02","rssi",-64,"frequency",2412)));
            m.put("ble",List.of(Map.of("address","02:00:00:00:00:03","name","","rssi",-62)));
        }
        return Collections.unmodifiableMap(m);
    }
    public static void main(String[] args) {
        var live=readings(false);
        var saved=readings(true);
        var all=EnumSet.allOf(Group.class);
        var groups=List.of(CELLS,TRANSPORT,IP,PUBLIC_IP,DNS,LINK);
        var keys=List.of(List.of("cells"),List.of("status","available","transports","validated","metered"),
            List.of("addresses"),List.of("publicIp","publicIpStatus"),List.of("dns"),
            List.of("iface","mtu","gateways","routes"));
        check(groups.size()==all.size());
        for(int mask=0;mask<64;mask++){
            var flags=EnumSet.noneOf(Group.class);
            var expected=new LinkedHashMap<>(live);
            for(int i=0;i<groups.size();i++)if((mask&(1<<i))!=0){
                flags.add(groups.get(i));
                for(String key:keys.get(i))expected.put(key,saved.get(key));
            }
            var partial=new ReplaySelection(live,saved,flags,false);
            check(!partial.full && partial.any()==(mask!=0) && partial.values.equals(expected));
            check(partial.matchesAll(expected));
            var full=new ReplaySelection(live,saved,flags,true);
            check(full.full && full.any() && full.values.equals(saved) && full.matchesAll(saved));
            for(int i=0;i<groups.size();i++){
                Group group=groups.get(i);
                check(partial.active(group)==flags.contains(group) && partial.matches(group,expected));
                for(String key:keys.get(i)){
                    var tampered=new LinkedHashMap<>(expected);
                    tampered.put(key,"unexpected");
                    check(!partial.matches(group,tampered) && !partial.matchesAll(tampered));
                }
            }
        }
        for(String key:saved.keySet()){
            var missing=new LinkedHashMap<>(saved);
            missing.remove(key);
            check(!new ReplaySelection(live,saved,all,true).matchesAll(missing));
        }
        var absent=new ReplaySelection(live,null,all,true);
        check(!absent.any() && !absent.full && absent.values.equals(live));
        Map<String,Object> legacy=Map.of("gpsNote","No recent position","wifi",List.of(),"ble",List.of());
        var fallback=new ReplaySelection(live,legacy,all,false);
        check(!fallback.any() && fallback.values.equals(live));
        var oldFull=new ReplaySelection(live,legacy,all,true);
        check(oldFull.full && oldFull.values.equals(legacy) && !oldFull.matchesAll(live));
        Map<String,Object> offline=Map.of("status","offline","available",false,"transports",List.of(),
                "publicIpStatus","timeout","routes",List.of(),"cells",Map.of("status","empty","items",List.of()));
        var source=new ReplaySelection(live,offline,EnumSet.of(TRANSPORT,PUBLIC_IP,LINK),false);
        check(source.active(TRANSPORT) && source.active(LINK) && !source.active(PUBLIC_IP));
        check(source.values.get("transports").equals(List.of()) && !source.values.containsKey("validated"));
        check(!source.values.containsKey("metered") && !source.values.containsKey("mtu")
            && !source.values.containsKey("gateways") && !source.values.containsKey("iface"));
        check(source.values.get("addresses").equals(live.get("addresses"))
            && !source.values.containsKey("publicIpStatus"));
        var allOffline=new ReplaySelection(live,offline,EnumSet.of(TRANSPORT),true);
        check(allOffline.values.equals(offline) && allOffline.matchesAll(offline));
        check(allOffline.matches(PUBLIC_IP,offline) && !allOffline.matches(IP,live));
        check(live.equals(readings(false)) && saved.equals(readings(true)));
        System.out.println("PASS 64 partial and 64 full replay combinations, missing fields, legacy, offline, and mismatch checks");
    }
}
'@
Set-Content -LiteralPath $test -Encoding utf8NoBOM -Value $code
$jdk=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME 'bin'} else {Split-Path (Get-Command javac.exe).Source}
& (Join-Path $jdk 'javac.exe') '-encoding' 'UTF-8' '-d' $folder $source $test
if($LASTEXITCODE){throw 'Could not compile replay check'}
& (Join-Path $jdk 'java.exe') '-cp' $folder 'top.kyarurat.signalprobe.SelectionCheck'
if($LASTEXITCODE){throw 'Replay selection check failed'}
