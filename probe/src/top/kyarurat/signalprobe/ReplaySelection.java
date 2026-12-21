package top.kyarurat.signalprobe;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Android-independent selection. The snapshot and live readings are immutable for one frame. */
final class ReplaySelection {
    enum Group {
        CELLS("cells","cells"),
        TRANSPORT("transport","transports","status","available","validated","metered"),
        IP("ip","addresses"),
        PUBLIC_IP("publicIp","publicIp","publicIpStatus"),
        DNS("dns","dns"),
        LINK("link","iface","mtu","gateways","routes");

        final String flag;
        final String[] keys;
        Group(String flag,String... keys){this.flag=flag; this.keys=keys;}

        boolean present(Map<String,Object> values){
            if(this==LINK){
                for(String key:keys)if(values.containsKey(key))return true;
                return false;
            }
            // A failed public IP query alone is not an address. An empty list is an observation.
            return values.containsKey(keys[0]);
        }
    }

    final boolean full;
    final Map<String,Object> values;
    private final Map<String,Object> live, saved;
    private final Set<Group> enabled=EnumSet.noneOf(Group.class);

    ReplaySelection(Map<String,Object> live,Map<String,Object> snapshot,Set<Group> flags,boolean useFull){
        this.live=live;
        saved=snapshot==null ? Collections.emptyMap() : snapshot;
        full=useFull && snapshot!=null;
        // A full replay must leave missing fields absent, even on a connected phone.
        Map<String,Object> selected=new LinkedHashMap<>(full ? saved : live);
        for(Group group:flags){
            if(!group.present(saved))continue;
            enabled.add(group);
            if(!full)for(String key:group.keys){
                if(saved.containsKey(key))selected.put(key,saved.get(key));
                else selected.remove(key);
            }
        }
        values=Collections.unmodifiableMap(selected);
    }

    boolean active(Group group){return enabled.contains(group);}
    boolean any(){return full || !enabled.isEmpty();}

    boolean matches(Group group,Map<String,Object> displayed){
        Map<String,Object> expected=full || active(group) ? saved : live;
        for(String key:group.keys)
            if(displayed.containsKey(key)!=expected.containsKey(key)
                    || !Objects.equals(displayed.get(key),expected.get(key)))return false;
        return true;
    }

    boolean matchesAll(Map<String,Object> displayed){
        if(full)return saved.equals(displayed);
        for(Group group:Group.values())if(!matches(group,displayed))return false;
        return values.equals(displayed);
    }
}
