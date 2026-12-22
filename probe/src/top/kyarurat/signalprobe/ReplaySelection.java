package top.kyarurat.signalprobe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Read-only comparisons. Never replace the probe's API measurements with expected values. */
final class ReplaySelection {
    enum Group {
        GPS("gps","定位"), CONNECTION("connection","已连 WLAN"), WIFI("wifi","附近 WLAN"),
        BLE("ble","蓝牙"), CELLS("cells","基站"),
        OPERATOR("operator","运营商"), TRANSPORT("transport","网络类型"),
        METERED("metered","计费状态"), IP("ip","本机 IP"),
        DNS("dns","DNS"), LINK("link","链路"), STATUS("status","连接与验证");

        final String flag, title;
        Group(String flag,String title){this.flag=flag;this.title=title;}
    }

    enum Match {
        SAME("true","一致"), DIFFERENT("false","不同"), UNKNOWN("unknown","无法核对");
        final String diagnostic, label;
        Match(String diagnostic,String label){this.diagnostic=diagnostic;this.label=label;}
    }

    static final Group[] BASIC={Group.GPS,Group.CONNECTION,Group.WIFI,Group.BLE,Group.CELLS};
    static final Group[] ADVANCED={Group.OPERATOR,Group.TRANSPORT,Group.METERED,Group.IP};
    private final EnumSet<Group> enabled=EnumSet.noneOf(Group.class);
    private final EnumMap<Group,Match> comparisons=new EnumMap<>(Group.class);

    ReplaySelection(int version, Map<?,?> flags, Map<?,?> api, Map<?,?> saved, Map<?,?> live){
        if(version==2 && saved!=null){
            for(Group[] section:new Group[][]{BASIC,ADVANCED})
                for(Group g:section)if(Boolean.TRUE.equals(flags.get(g.flag)))enabled.add(g);
        }
        for(Group g:Group.values()){
            Map<?,?> target=active(g)?saved:live;
            comparisons.put(g,target==null ? Match.UNKNOWN : compare(g,api,target,live));
        }
    }
    boolean active(Group g){return enabled.contains(g);}
    Match match(Group g){return comparisons.get(g);}

    private static Map<?,?> map(Object v){return v instanceof Map ? (Map<?,?>)v : Collections.emptyMap();}
    private static List<?> list(Object v){return v instanceof List ? (List<?>)v : Collections.emptyList();}
    private static Match equal(boolean value){return value ? Match.SAME : Match.DIFFERENT;}

    private Match compare(Group g,Map<?,?> api,Map<?,?> expected,Map<?,?> live){
        if(g==Group.CELLS || g==Group.OPERATOR)
            return compareCells(g,map(api.get("cells")),map(expected.get("cells")));
        Map<?,?> a=map(api.get("network")), b=map(expected.get("network"));
        if(!valid(a) || !valid(b))return Match.UNKNOWN;
        if(g==Group.STATUS)return compareKeys(a,b,"status","available","validated");
        if(!Boolean.TRUE.equals(a.get("available")) || !Boolean.TRUE.equals(b.get("available")))return Match.UNKNOWN;
        switch(g){
            case TRANSPORT:
                List<?> observed=list(a.get("transports")), types=list(b.get("transports"));
                if(active(g)){
                    // VPN presence belongs to the current network, never to the saved one.
                    if(live!=null && valid(map(live.get("network"))) &&
                            observed.contains("VPN")!=list(map(live.get("network")).get("transports")).contains("VPN"))
                        return Match.DIFFERENT;
                    observed=new ArrayList<>(observed);
                    types=new ArrayList<>(types);
                    observed.remove("VPN");
                    types.remove("VPN");
                }
                return types.isEmpty() ? Match.UNKNOWN : equal(observed.equals(types));
            case METERED: return compareKeys(a,b,"metered");
            case IP:
                List<?> addresses=list(a.get("addresses")), saved=list(b.get("addresses"));
                if(active(g))return compareAddresses(addresses,saved);
                return addresses.isEmpty() && saved.isEmpty() ? Match.UNKNOWN : equal(addresses.equals(saved));
            case DNS:
                if(list(a.get("dns")).isEmpty() && list(b.get("dns")).isEmpty())return Match.UNKNOWN;
                return compareKeys(a,b,"dns");
            case LINK:
                if(!hasLink(a) && !hasLink(b))return Match.UNKNOWN;
                return compareKeys(a,b,"iface","mtu","gateways","routes");
            default: return Match.UNKNOWN; // Location, BLE and WLAN are observed on the radio page.
        }
    }

    private static boolean valid(Map<?,?> n){
        return "ok".equals(n.get("status")) || "offline".equals(n.get("status"));
    }
    private static boolean hasLink(Map<?,?> n){
        return n.containsKey("iface") || n.containsKey("mtu") ||
                !list(n.get("gateways")).isEmpty() || !list(n.get("routes")).isEmpty();
    }
    private static Match compareKeys(Map<?,?> a,Map<?,?> b,String... keys){
        boolean present=false;
        for(String key:keys){
            if(!Objects.equals(a.get(key),b.get(key)))return Match.DIFFERENT;
            present|=a.get(key)!=null;
        }
        return present ? Match.SAME : Match.UNKNOWN;
    }

    // Compare only addresses of the same family and scope, in their original order.
    // IPv6 scope identifiers describe a particular local interface.
    private static Map<String,List<String>> addressGroups(List<?> values){
        Map<String,List<String>> groups=new HashMap<>();
        for(Object v:values){
            String ip=String.valueOf(v).toLowerCase(Locale.ROOT).replaceFirst("%[^/]+","");
            boolean v6=ip.indexOf(':')>=0;
            boolean local=v6?ip.matches("fe[89ab][0-9a-f]:.*"):ip.startsWith("169.254.");
            String key=(v6?"v6":"v4")+(local?"local":"global");
            groups.computeIfAbsent(key,k->new ArrayList<>()).add(ip);
        }
        return groups;
    }
    private static Match compareAddresses(List<?> api,List<?> expected){
        Map<String,List<String>> saved=addressGroups(expected);
        boolean checked=false;
        for(Map.Entry<String,List<String>> entry:addressGroups(api).entrySet()){
            List<String> a=entry.getValue(), b=saved.get(entry.getKey());
            if(b==null)continue;
            for(int i=0;i<Math.min(a.size(),b.size());i++){
                checked=true;
                if(!a.get(i).equals(b.get(i)))return Match.DIFFERENT;
            }
        }
        return checked ? Match.SAME : Match.UNKNOWN;
    }

    // Cell ages, timestamps and registration can legitimately change between observations.
    private Match compareCells(Group group,Map<?,?> api,Map<?,?> expected){
        boolean operator=group==Group.OPERATOR, checked=false;
        if(operator && api.get("operator")!=null && expected.get("operator")!=null){
            checked=true;
            if(!api.get("operator").equals(expected.get("operator")))return Match.DIFFERENT;
        }
        String[] keys=operator ? new String[]{"mcc","mnc"} :
                new String[]{"id","area","pci","psc","cpid","sid","dbm"};
        List<?> rows=list(api.get("items")), targets=list(expected.get("items"));
        // The lab prioritises serving cells. Preserve API order for replay and sort
        // only when comparing an unmodified reading against the lab's current data.
        if(!active(group)){
            rows=new ArrayList<>(rows);
            rows.sort((x,y)->Boolean.compare(Boolean.TRUE.equals(map(y).get("registered")),
                                           Boolean.TRUE.equals(map(x).get("registered"))));
        }
        Map<Object,Integer> positions=new HashMap<>();
        for(Object item:rows){
            Map<?,?> row=map(item);
            Object type=row.get("type");
            if(type==null)continue;
            for(int i=positions.getOrDefault(type,0);i<targets.size();i++){
                Map<?,?> target=map(targets.get(i));
                if(!type.equals(target.get("type")))continue;
                positions.put(type,i+1);
                for(String key:keys){
                    if("dbm".equals(key) && !active(group))continue; // Signal strength drifts between calls.
                    Object a=row.get(key), b=target.get(key);
                    if(a==null || b==null)continue;
                    checked=true;
                    if(!a.equals(b))return Match.DIFFERENT;
                }
                break;
            }
        }
        return checked ? Match.SAME : Match.UNKNOWN;
    }
}
