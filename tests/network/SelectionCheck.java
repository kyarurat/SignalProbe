package top.kyarurat.signalprobe;

import java.util.*;
import static top.kyarurat.signalprobe.ReplaySelection.Group.*;
import static top.kyarurat.signalprobe.ReplaySelection.Match.*;
import top.kyarurat.signalprobe.ReplaySelection.Group;

/** Synthetic lab, snapshot and independently varied API readings for the probe's network page. */
final class SelectionCheck {
    static final List<Group> OPTIONS=List.of(GPS,CONNECTION,WIFI,BLE,CELLS,OPERATOR,TRANSPORT,METERED,IP);
    static final List<Group> MEASURED=List.of(CELLS,OPERATOR,TRANSPORT,METERED,IP,DNS,LINK,STATUS);
    static final Map<String,Object> NONE=Map.of();
    static int assertions;

    static void check(boolean success) {
        assertions++;
        if(!success)throw new AssertionError("Network check "+assertions);
    }
    static Map<String,Object> row(boolean cells,boolean operator) {
        return Map.of("type","LTE","registered",true,"id",cells?"12":"28","area",cells?"7":"8",
                "pci",cells?"22":"55","dbm",cells?-89:-68,"ageMs",cells?1400:18,
                "mcc",operator?"001":"002","mnc",operator?"00":"01");
    }
    static Map<String,Object> radio(boolean cells,boolean operator){
        return Map.of("operator",operator?"Lab A":"Lab B","items",List.of(row(cells,operator)));
    }
    static Map<String,Object> network(boolean transport,boolean metered,boolean ip,boolean differentLink) {
        Map<String,Object> n=new LinkedHashMap<>();
        n.put("status","ok");
        n.put("available",true);
        n.put("transports",List.of(transport?"CELLULAR":"WIFI"));
        n.put("validated",!differentLink);
        n.put("metered",metered);
        n.put("addresses",ip?List.of("198.51.100.2/24","2001:db8::2/64"):List.of("192.0.2.1/24","2001:db8::1/64"));
        n.put("dns",List.of(differentLink?"198.51.100.53":"192.0.2.53"));
        n.put("iface",differentLink?"test1":"test0");
        n.put("mtu",differentLink?1420:1500);
        n.put("gateways",List.of(differentLink?"198.51.100.1":"192.0.2.254"));
        n.put("routes",List.of(differentLink?"198.51.100.0/24":"192.0.2.0/24"));
        if(differentLink)n.put("publicIp","203.0.113.1");
        return Collections.unmodifiableMap(n);
    }
    static Map<String,Object> record(Map<?,?> link,Map<?,?> cells) {
        return Map.of("network",link,"cells",cells);
    }
    static Map<String,Object> replace(Map<String,Object> base,String field,Object value){
        Map<String,Object> copy=new LinkedHashMap<>(base);
        copy.put(field,value);
        return Collections.unmodifiableMap(copy);
    }
    static ReplaySelection api(Map<?,?> flags,Map<?,?> link,Map<?,?> cells) {
        return new ReplaySelection(2,flags,record(link,cells),SAVED,LIVE);
    }
    static final Map<String,Object> LINK_NOW=network(false,false,false,false);
    static final Map<String,Object> LINK_SAVED=network(true,true,true,true);
    static final Map<String,Object> LIVE=record(LINK_NOW,radio(false,false));
    static final Map<String,Object> SAVED=record(LINK_SAVED,radio(true,true));

    public static void main(String[] args) {
        check(Arrays.equals(ReplaySelection.BASIC,new Group[]{GPS,CONNECTION,WIFI,BLE,CELLS}));
        check(Arrays.equals(ReplaySelection.ADVANCED,new Group[]{OPERATOR,TRANSPORT,METERED,IP}));
        for(int mask=0;mask<512;mask++){
            Map<String,Object> flags=new HashMap<>();
            for(int i=0;i<OPTIONS.size();i++)flags.put(OPTIONS.get(i).flag,(mask&(1<<i))!=0);
            // Legacy and read-only option names must never substitute readings.
            for(String key:List.of("dns","link","publicIp","status","validated","full"))flags.put(key,true);
            boolean cells=(mask&16)!=0, operator=(mask&32)!=0, transport=(mask&64)!=0,
                    metered=(mask&128)!=0, ip=(mask&256)!=0;
            var observed=api(flags,network(transport,metered,ip,false),radio(cells,operator));
            for(int i=0;i<OPTIONS.size();i++)check(observed.active(OPTIONS.get(i))==((mask&(1<<i))!=0));
            for(Group g:List.of(DNS,LINK,STATUS))check(!observed.active(g));
            for(Group g:MEASURED)check(observed.match(g)==SAME);
            for(Group g:List.of(GPS,CONNECTION,WIFI,BLE))check(observed.match(g)==UNKNOWN);
            // A probe that paints the expectation over actual data would fail this check.
            var changed=api(flags,network(!transport,!metered,!ip,true),radio(!cells,!operator));
            for(Group g:MEASURED)check(changed.match(g)==DIFFERENT);
        }

        var stale=new ReplaySelection(1,Map.of("full",true,"cells",true,"ip",true),LIVE,SAVED,LIVE);
        var missing=new ReplaySelection(2,Map.of("ip",true),LIVE,null,null);
        for(Group group:Group.values()){
            check(!stale.active(group) && !missing.active(group));
            check(missing.match(group)==UNKNOWN);
        }
        check(!api(Map.of("metered","true"),LINK_NOW,NONE).active(METERED));
        var offline=record(Map.of("status","offline","available",false),NONE);
        var offlineFrame=new ReplaySelection(2,NONE,offline,SAVED,offline);
        check(offlineFrame.match(STATUS)==SAME);
        for(Group group:MEASURED)if(group!=STATUS)check(offlineFrame.match(group)==UNKNOWN);
        var noSim=api(Map.of("cells",true,"operator",true),LINK_NOW,Map.of("status","empty","items",List.of()));
        check(noSim.match(CELLS)==UNKNOWN && noSim.match(OPERATOR)==UNKNOWN);
        var single=record(LINK_SAVED,radio(true,true));
        var noLab=new ReplaySelection(2,Map.of("ip",true),single,SAVED,null);
        check(noLab.match(IP)==SAME && noLab.match(LINK)==UNKNOWN && noLab.match(DNS)==UNKNOWN);
        check(api(NONE,replace(LINK_NOW,"status","changed"),NONE).match(LINK)==UNKNOWN);
        for(String key:List.of("iface","mtu","routes","gateways"))
            check(api(NONE,replace(LINK_NOW,key,"different"),NONE).match(LINK)==DIFFERENT);

        var local=replace(LINK_NOW,"addresses",List.of("192.0.2.5/24","fe80::5%wlan0/64"));
        var then=replace(LINK_SAVED,"addresses",List.of("fe80::5%test0/64"));
        var request=Map.of("ip",true);
        check(new ReplaySelection(2,request,record(local,NONE),record(then,NONE),LIVE).match(IP)==SAME);
        check(new ReplaySelection(2,request,LIVE,record(then,NONE),LIVE).match(IP)==UNKNOWN);
        var prefix=replace(local,"addresses",List.of("fe80::5%wlan0/128"));
        check(new ReplaySelection(2,request,record(prefix,NONE),record(then,NONE),LIVE).match(IP)==DIFFERENT);
        var vpn=replace(LINK_SAVED,"transports",List.of("CELLULAR","VPN"));
        var type=Map.of("transport",true);
        check(api(type,vpn,NONE).match(TRANSPORT)==DIFFERENT);
        check(new ReplaySelection(2,type,record(vpn,NONE),SAVED,record(vpn,NONE)).match(TRANSPORT)==SAME);

        var cellFlag=Map.of("cells",true);
        var other=Map.of("type","NR","id","456");
        var drift=replace(row(false,false),"dbm",-93);
        check(api(NONE,LINK_NOW,Map.of("items",List.of(drift))).match(CELLS)==SAME);
        check(api(cellFlag,LINK_NOW,Map.of("items",List.of(other))).match(CELLS)==UNKNOWN);
        check(api(cellFlag,LINK_NOW,Map.of("items",List.of(other,row(true,false)))).match(CELLS)==SAME);
        check(api(cellFlag,LINK_NOW,Map.of("items",List.of(drift))).match(CELLS)==DIFFERENT);
        var second=replace(row(true,false),"id","37");
        var two=record(NONE,Map.of("items",List.of(row(true,false),second)));
        var reversed=record(NONE,Map.of("items",List.of(second,row(true,false))));
        check(new ReplaySelection(2,cellFlag,reversed,two,null).match(CELLS)==DIFFERENT);
        check(new ReplaySelection(2,cellFlag,two,two,null).match(CELLS)==SAME);
        System.out.println("PASS "+assertions+" comparisons across 512 combinations, mismatches, legacy, offline, no SIM, VPN and IP scopes");
    }
}
