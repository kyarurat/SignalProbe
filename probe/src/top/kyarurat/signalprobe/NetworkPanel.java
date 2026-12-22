package top.kyarurat.signalprobe;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import static top.kyarurat.signalprobe.MainActivity.*;
import top.kyarurat.signalprobe.ReplaySelection.Group;
import static top.kyarurat.signalprobe.ReplaySelection.Group.*;

/** The probe's own API readings, raw lab references and saved records remain separate. */
final class NetworkPanel {
    private final String checkAction;
    private final MainActivity app;
    private final TextView state, result, source, shown, radios, links, location;
    private final LinearLayout extras;
    private final Button check;
    private final Fold wifiList, bleList, cellList, routes, liveDetail, savedDetail;
    private final Fold[] folds;
    private ExecutorService reader;
    private NetworkCheck test;
    private boolean registered, pending;
    private Frame frame;

    NetworkPanel(MainActivity app,LinearLayout root){
        this.app=app;
        checkAction=app.getPackageName()+".NETWORK_CHECK";
        LinearLayout panel=app.card(root);
        LinearLayout head=app.row();
        head.addView(app.text("联网检测",18,INK,true),app.weight());
        check=app.button("检测联网",v->requestCheck());
        app.colorButton(check,true);
        head.addView(check);
        panel.addView(head);
        state=app.text("正在读取网络",15,JADE,true);
        panel.addView(state);
        result=body(panel);
        panel.addView(app.text("点检测后访问 "+NetworkCheck.FIRST+" 和 "+NetworkCheck.SECOND+
                "，检查域名解析、HTTPS 和两种 IP 的 443 端口连接。不会上传快照。",12,SOFT,false));

        LinearLayout compare=app.card(root);
        compare.addView(app.text("快照选项与实测",18,INK,true));
        source=app.text("",14,JADE,true);
        compare.addView(source);
        shown=body(compare);
        compare.addView(app.text("实测值来自探针调用的 Android 接口。已选项对照快照，其余项对照信号台本机读数。读数一致也可能只是环境相同。",12,SOFT,false));
        liveDetail=new Fold(compare);
        savedDetail=new Fold(compare);

        extras=app.card(root);
        extras.setVisibility(View.GONE);
        extras.addView(app.text("位置与无线  ·  快照原始记录",18,INK,true));
        location=body(extras);
        wifiList=new Fold(extras);
        bleList=new Fold(extras);
        extras.addView(app.text("在地图上修改模拟坐标，不会改动这里的原始记录。要看应用当前收到的回调，请切到「定位与无线」。",12,SOFT,false));

        LinearLayout cells=app.card(root);
        cells.addView(app.text("移动基站  ·  探针实测",18,INK,true));
        radios=body(cells);
        cellList=new Fold(cells);

        LinearLayout details=app.card(root);
        details.addView(app.text("网络连接参数  ·  只读",18,INK,true));
        links=body(details);
        routes=new Fold(details);
        folds=new Fold[]{wifiList,bleList,cellList,routes,liveDetail,savedDetail};
    }
    private TextView body(LinearLayout parent) {
        TextView view=app.text("",14,SOFT,false);
        parent.addView(view);
        return view;
    }

    /** Retain the open state across periodic refreshes, never across a slot or page change. */
    private final class Fold {
        final Button toggle;
        final TextView text;
        boolean open;
        Fold(LinearLayout parent){
            toggle=app.button("",v->{if(frame!=null){open=!open; render();}});
            parent.addView(toggle);
            text=body(parent);
            clear();
        }
        void clear(){
            open=false;
            toggle.setVisibility(View.GONE);
            toggle.setText("");
            text.setVisibility(View.GONE);
            text.setText("");
        }
        void show(String title,boolean available,Supplier<String> content){
            if(!available){clear();return;}
            toggle.setVisibility(View.VISIBLE);
            toggle.setText((open ? "收起" : "展开")+title);
            text.setVisibility(open ? View.VISIBLE : View.GONE);
            String value=open ? content.get() : "";
            if(!value.contentEquals(text.getText()))text.setText(value);
        }
    }
    private void collapse(){
        for(Fold fold:folds)fold.clear();
    }

    private final BroadcastReceiver trigger=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent) {
            if(checkAction.equals(intent.getAction()))requestCheck();
        }
    };
    private final Runnable refresh=this::read;
    void setActive(boolean active){
        if(active==(reader!=null))return;
        if(active){
            reader=Executors.newSingleThreadExecutor();
            IntentFilter filter=new IntentFilter(checkAction);
            try {
                // Normal launch and unprivileged broadcasts must never initiate external traffic.
                if(Build.VERSION.SDK_INT>=33)app.registerReceiver(trigger,filter,Manifest.permission.DUMP,
                        app.main,Context.RECEIVER_EXPORTED);
                else app.registerReceiver(trigger,filter,Manifest.permission.DUMP,app.main);
                registered=true;
            } catch(SecurityException ignored) { /* Manual tests remain available. */ }
            renderCheck();
            read();
        } else {
            if(registered)app.unregisterReceiver(trigger);
            registered=false;
            reader.shutdownNow();
            reader=null;
            app.main.removeCallbacks(refresh);
            if(test!=null)test.cancel();
            test=null;
            frame=null;
            pending=false;
            collapse();
            extras.setVisibility(View.GONE);
            for(TextView view:new TextView[]{state,result,source,shown,radios,links,location})
                view.setText("");
        }
    }
    private JSONObject request(Context context,String method) {
        try {
            Bundle b=Controller.read(context,method);
            if(b!=null && b.getString("json")!=null)return new JSONObject(b.getString("json"));
        } catch(JSONException|RuntimeException ignored) {}
        return new JSONObject();
    }
    private void read() {
        ExecutorService owner=reader;
        if(owner==null)return;
        Context context=app.getApplicationContext();
        owner.execute(()->{
            // No communication with the lab outside the foreground network tab.
            JSONObject config=request(context,"probeSnapshot");
            JSONObject api=NetworkSnapshot.read(context);
            if(owner.isShutdown())return;
            JSONObject reference=config.optInt("replayVersion")==2 && config.optLong("revision",-1)>=0 ?
                    request(context,"probeLive") : new JSONObject();
            Frame next=new Frame(api,config,reference);
            app.main.post(()->{
                if(owner!=reader)return;
                if(test!=null && frame!=null && (frame.revision!=next.revision || frame.slot!=next.slot ||
                        frame.confirmed!=next.confirmed || !sameLink(frame.api,next.api) ||
                        frame.liveReady && next.liveReady && !sameLink(frame.live,next.live))){
                    test.cancel();
                    test=null;
                }
                if(frame!=null && (frame.revision!=next.revision || frame.slot!=next.slot))collapse();
                frame=next;
                render();
                if(pending)requestCheck();
                app.main.postDelayed(refresh,3000);
            });
        });
    }

    private void requestCheck(){
        if(reader==null || (test!=null && test.running()))return;
        pending=frame==null;
        if(!pending){
            test=new NetworkCheck(app.main,this::renderCheck);
            test.start();
        }
        renderCheck();
    }
    private void renderCheck(){
        boolean busy=pending || test!=null && test.running();
        check.setEnabled(!busy);
        check.setText(busy ? "检测中" : "检测联网");
        app.colorButton(check,!busy);
        result.setText(test!=null ? test.description() : pending ? "等待读取系统状态" : "尚未进行联网检测");
    }

    private static JSONObject object(JSONObject parent,String key) {
        JSONObject value=parent.optJSONObject(key);
        return value==null ? new JSONObject() : value;
    }
    private static int count(JSONArray items){return items==null ? 0 : items.length();}
    private static int cellCount(JSONObject cells){return cells==null ? 0 : count(cells.optJSONArray("items"));}
    private static boolean wifi(JSONArray transports){
        for(int i=0;i<count(transports);i++)if("WIFI".equals(transports.optString(i)))return true;
        return false;
    }
    private static boolean sameLink(JSONObject a,JSONObject b){
        return a.optBoolean("available")==b.optBoolean("available") &&
                a.optString("addresses").equals(b.optString("addresses")) &&
                a.optString("transports").equals(b.optString("transports"));
    }

    /** Convert only fields used for comparison, without sharing mutable Android JSON nodes. */
    private static Object scalarOrList(Object value){
        if(value instanceof JSONObject)return fields((JSONObject)value);
        if(!(value instanceof JSONArray))return value;
        JSONArray array=(JSONArray)value;
        ArrayList<Object> list=new ArrayList<>();
        for(int i=0;i<array.length();i++)list.add(scalarOrList(array.opt(i)));
        return list;
    }
    private static Map<String,Object> fields(JSONObject data){
        Map<String,Object> values=new LinkedHashMap<>();
        for(Iterator<String> it=data.keys();it.hasNext();){
            String key=it.next();
            if(!data.isNull(key))values.put(key,scalarOrList(data.opt(key)));
        }
        return values;
    }
    private static Map<String,Object> readings(JSONObject data){
        Map<String,Object> values=new LinkedHashMap<>();
        values.put("network",fields(object(data,"network")));
        values.put("cells",fields(object(data,"cells")));
        return values;
    }
    private static String networkStatus(JSONObject data,String fallback){
        String status=data.optString("status");
        switch(status){
            case "ok":case "offline":case "changed":case "permission":case "unavailable":case "error":
                return status;
            default:return fallback;
        }
    }
    private static boolean hasLink(JSONObject data){
        return !data.optString("iface").isEmpty() || data.optInt("mtu")>0 ||
                count(data.optJSONArray("gateways"))>0 || count(data.optJSONArray("routes"))>0;
    }
    private static final class Frame {
        final JSONObject api, apiCells, live, liveCells, saved, snapshot;
        final ReplaySelection selection;
        final ProfileSource profile;
        final long revision;
        final int slot, version;
        final String description;
        final boolean hasSnapshot, liveReady, confirmed;

        Frame(JSONObject measured,JSONObject config,JSONObject reference) {
            revision=config.optLong("revision",-1);
            profile=new ProfileSource(config.optString("profileMode"),config.optInt("sharedSlot"),config.optInt("slot"));
            slot=profile.slot;
            version=config.optInt("replayVersion",0);
            confirmed=revision>=0 && config.optBoolean("confirmed");
            hasSnapshot=slot>0 && revision>=0 && config.optJSONObject("snapshot")!=null;
            snapshot=hasSnapshot ? object(config,"snapshot") : new JSONObject();
            saved=object(snapshot,"network");
            api=object(measured,"network");
            apiCells=object(measured,"cells");
            liveReady=version==2 && revision>=0 && reference.optLong("revision",-1)==revision &&
                    reference.optJSONObject("network")!=null && reference.optJSONObject("cells")!=null;
            live=liveReady ? object(reference,"network") : new JSONObject();
            liveCells=liveReady ? object(reference,"cells") : new JSONObject();
            selection=new ReplaySelection(version,fields(object(config,"replay")),readings(measured),
                    hasSnapshot?readings(snapshot):null,liveReady?readings(reference):null);

            if(revision<0)description="未连接信号台，显示探针实测值";
            else if(version!=2)description="请更新信号台后再核对三组选项";
            else if(!hasSnapshot)description=profile.description()
                    +(confirmed ? "\n配置已同步" : "\n模块尚未确认")+"  ·  当前没有生效快照";
            else {
                String name=oneLine(config.optString("name",""));
                description=profile.description()+"\n快照 "+slot+(name.isEmpty()?"":"  ·  "+name)
                        +(confirmed ? "  ·  配置已同步" : "  ·  模块尚未确认")
                        +"\n基础环境  ·  "+choices(ReplaySelection.BASIC)
                        +"\n高级环境  ·  "+choices(ReplaySelection.ADVANCED)
                        +"\n网络连接参数  ·  只读"
                        +"\n采集  "+time(config,"capturedAt")+"\n保存  "+time(config,"savedAt");
            }
        }
        String choices(Group[] groups){
            StringBuilder result=new StringBuilder();
            for(Group g:groups)if(selection.active(g)){
                if(result.length()>0)result.append("、");
                result.append(g.title);
            }
            return result.length()>0 ? result.toString() : "未启用";
        }
        String label(Group group){
            if(version!=2 || revision<0)return "";
            boolean selected=selection.active(group);
            if(selected && !confirmed)return "  ·  等待同步";
            String target=selected ? "快照" : "本机";
            ReplaySelection.Match match=selection.match(group);
            if(match==ReplaySelection.Match.UNKNOWN)return "  ·  无法核对";
            return "  ·  与"+target+match.label;
        }
        String status(){
            JSONObject savedCells=snapshot.optJSONObject("cells");
            StringBuilder flags=new StringBuilder();
            for(Group[] option:new Group[][]{ReplaySelection.BASIC,ReplaySelection.ADVANCED})
                for(Group g:option)flags.append(' ').append(g.flag).append('=').append(selection.active(g));
            for(Group g:new Group[]{CELLS,OPERATOR,TRANSPORT,METERED,IP,DNS,LINK,STATUS})
                flags.append(' ').append(g.flag).append("Match=").append(selection.match(g).diagnostic);
            return "ready=true linked="+(revision>=0)+" slot="+slot+" revision="+revision
                    +" "+profile.diagnostic()+" replayVersion="+version+" confirmed="+confirmed+flags
                    +" publicIp=false dnsReplay=false link=false full=false"
                    +" liveReady="+liveReady+" liveAvailable="+live.optBoolean("available")
                    +" liveDns="+count(live.optJSONArray("dns"))+" liveLink="+hasLink(live)
                    +" liveMeteredPresent="+live.has("metered")+" liveTransportPresent="+(count(live.optJSONArray("transports"))>0)
                    +" liveCells="+cellCount(liveCells)+" shownCells="+cellCount(apiCells)
                    +" liveAddresses="+count(live.optJSONArray("addresses"))+" shownAddresses="+count(api.optJSONArray("addresses"))
                    +" liveWifi="+wifi(live.optJSONArray("transports"))+" shownWifi="+wifi(api.optJSONArray("transports"))
                    +" networkStatus="+networkStatus(api,"unavailable")+" savedStatus="+networkStatus(saved,"none")
                    +" savedCells="+cellCount(savedCells)+" savedAddresses="+count(saved.optJSONArray("addresses"))
                    +" savedPublicIp="+saved.has("publicIp")+" savedDns="+count(saved.optJSONArray("dns"))
                    +" savedLink="+hasLink(saved)
                    +" savedWifi="+count(snapshot.optJSONArray("wifi"))+" savedBle="+count(snapshot.optJSONArray("ble"))
                    +" savedGps="+(snapshot.optJSONObject("gps")!=null)+" savedConnection="+(snapshot.optJSONObject("connection")!=null)
                    +" available="+api.optBoolean("available")+" validated="+api.optBoolean("validated");
        }
    }
    String status(){
        String snapshot=frame==null ? "ready=false linked=false" : frame.status();
        return snapshot+" "+(test==null ? (pending ? "state=running" : "state=idle") : test.status());
    }

    private void render(){
        Frame f=frame;
        renderCheck();
        boolean online=f.api.optBoolean("available");
        String network=online ? "探针有默认网络  ·  "+validation(f.api)
                : "offline".equals(f.api.optString("status")) ?
                "探针没有可用网络。若手机已联网，请检查系统是否允许探针访问网络。" : "暂时读不到网络状态";
        state.setText(network);
        state.setTextColor(online ? JADE : AMBER);
        source.setText(f.description);
        JSONObject data=f.api;
        shown.setText("网络类型"+f.label(TRANSPORT)+"\n"+transports(data.optJSONArray("transports"))
                +"\n计费状态"+f.label(METERED)+"\n"+cost(data)
                +"\n本机 IP"+f.label(IP)+"\n"+lines(data.optJSONArray("addresses"))
                +(f.liveReady?"":"\n暂时没有信号台本机读数可供对照"));
        liveDetail.show("信号台本机读数",f.liveReady,()->detail(f.live,f.liveCells));
        savedDetail.show("快照原始网络与基站",f.hasSnapshot,()->detail(f.saved,f.snapshot.optJSONObject("cells")));

        extras.setVisibility(f.hasSnapshot ? View.VISIBLE : View.GONE);
        location.setText(f.hasSnapshot ? location(f.snapshot) : "");
        JSONArray wifi=f.snapshot.optJSONArray("wifi"), ble=f.snapshot.optJSONArray("ble");
        wifiList.show("附近 WLAN（"+count(wifi)+"）",count(wifi)>0,()->signals(wifi,true));
        bleList.show("蓝牙广播（"+count(ble)+"）",count(ble)>0,()->signals(ble,false));

        JSONObject cells=f.apiCells;
        radios.setText("小区信息"+f.label(CELLS)+"\n运营商与 MCC/MNC"+f.label(OPERATOR)
                +"\n"+cellSummary(cells));
        cellList.show("小区明细（"+cellCount(cells)+"）",cellCount(cells)>0,()->cellDetails(cells));
        JSONArray paths=data.optJSONArray("routes");
        links.setText("连接与验证"+f.label(STATUS)+"\n"+connectivity(data)
                +"\nDNS"+f.label(DNS)+"\n"+lines(data.optJSONArray("dns"))
                +"\n接口与路由"+f.label(LINK)+"\n"+link(data)
                +"\n公网 IP  ·  探针不查询，仅可查看已保存的值");
        routes.show("路由（"+count(paths)+"）",count(paths)>0,()->lines(paths));
    }
    private static String value(JSONObject item,String field){
        if(item==null || item.isNull(field))return "未记录";
        String value=oneLine(item.optString(field));
        return value.isEmpty() ? "空" : value;
    }
    private static String unit(JSONObject item,String field,String unit){
        return item==null || item.isNull(field) ? "未记录" : value(item,field)+unit;
    }
    private static String time(JSONObject data,String field){
        long ms=data.optLong(field,0);
        if(ms<=0)return "未记录";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS",Locale.CHINA).format(new Date(ms));
    }
    private static String countText(JSONArray items){
        return items==null ? "未采集" : count(items)+" 条";
    }
    private static String location(JSONObject data){
        JSONObject gps=data.optJSONObject("gps"), connection=data.optJSONObject("connection");
        String fix=gps==null ? "未采到坐标" : "纬度  "+value(gps,"lat")+"\n经度  "+value(gps,"lon")
                +"\n精度  "+unit(gps,"accuracy"," 米")+"  ·  来源  "+value(gps,"provider")
                +"\n定位时间  "+time(gps,"time");
        return fix+(data.has("gpsNote")?"\n"+value(data,"gpsNote"):"")
                +"\n\n已连接 WLAN\n"+(connection==null?"未记录":signal(connection,true))
                +"\n\n附近 WLAN  ·  "+countText(data.optJSONArray("wifi"))
                +"\n蓝牙广播  ·  "+countText(data.optJSONArray("ble"));
    }
    private static String signal(JSONObject item,boolean wlan){
        return (wlan ? "SSID  "+value(item,"ssid")+"\nBSSID  "+value(item,"bssid")
                : "名称  "+value(item,"name")+"\n地址  "+value(item,"address"))
                +"\n信号  "+unit(item,"rssi"," dBm")+(wlan ? "  ·  频率  "+unit(item,"frequency"," MHz") : "");
    }
    private static String signals(JSONArray items,boolean wlan){
        StringBuilder text=new StringBuilder();
        for(int i=0;i<count(items);i++){
            if(i!=0)text.append("\n\n");
            text.append(i+1).append(".  ").append(signal(items.optJSONObject(i),wlan));
        }
        return text.toString();
    }
    private static String detail(JSONObject data,JSONObject cells){
        JSONArray routes=data.optJSONArray("routes");
        return transports(data.optJSONArray("transports"))+"  ·  "+cost(data)+"\n"+connectivity(data)
                +"\n本机 IP\n"+lines(data.optJSONArray("addresses"))
                +"\n公网 IP  ·  "+publicAddress(data)+"\nDNS\n"+lines(data.optJSONArray("dns"))
                +"\n"+link(data)+(count(routes)>0 ? "\n"+lines(routes) : "")
                +"\n\n移动基站\n"+cellSummary(cells)+cellDetails(cells);
    }
    private static String validation(JSONObject network){
        return !network.has("validated") ? "验证状态未知" : network.optBoolean("validated") ? "系统已验证" : "系统未验证";
    }
    private static String cost(JSONObject network){
        return !network.has("metered") ? "计费状态未知" : network.optBoolean("metered") ? "按流量计费" : "非计费";
    }
    private static String connectivity(JSONObject network){
        String status;
        switch(networkStatus(network,"")){
            case "ok":status="读取成功";break;
            case "offline":status="无默认网络";break;
            case "changed":status="采集期间网络已切换";break;
            case "permission":status="缺少权限";break;
            case "unavailable":status="网络信息不可用";break;
            case "error":status="读取失败";break;
            default:status="未采集";
        }
        String available=!network.has("available") ? "可用性未知" : network.optBoolean("available") ? "可用" : "不可用";
        return status+"  ·  "+available+"  ·  "+validation(network);
    }
    private static String publicAddress(JSONObject data){
        String status;
        switch(data.optString("publicIpStatus")){
            case "ok":status="查询成功";break;
            case "offline":status="离线";break;
            case "changed":status="网络已切换";break;
            case "invalid":status="查询结果无效";break;
            case "timeout":status="查询超时";break;
            case "error":status="查询失败";break;
            default:status=data.has("publicIpStatus") ? value(data,"publicIpStatus") : "未查询";
        }
        return data.has("publicIp") ? value(data,"publicIp")+"  ·  "+status : status;
    }
    private static String transports(JSONArray values) {
        if(values==null)return "未采集";
        StringBuilder text=new StringBuilder();
        for(int i=0;i<count(values);i++) {
            if(i>0)text.append(" / ");
            String type=values.optString(i);
            switch(type) {
                case "WIFI": text.append("WLAN"); break;
                case "CELLULAR": text.append("移动网络"); break;
                case "ETHERNET": text.append("以太网"); break;
                case "BLUETOOTH": text.append("蓝牙"); break;
                default: text.append(type);
            }
        }
        return text.length()==0 ? "无" : text.toString();
    }
    private static String lines(JSONArray values) {
        if(values==null)return "未采集";
        if(count(values)==0)return "无";
        StringBuilder text=new StringBuilder();
        for(int i=0;i<values.length();i++) {
            if(i>0)text.append('\n');
            text.append(values.optString(i));
        }
        return text.toString();
    }
    private static String link(JSONObject info){
        return "接口  "+value(info,"iface")+"  ·  MTU  "+value(info,"mtu")
                +"\n网关\n"+lines(info.optJSONArray("gateways"))+"\n路由  ·  "+countText(info.optJSONArray("routes"));
    }
    private static String cellSummary(JSONObject info){
        if(info==null)return "未采集";
        String status;
        switch(info.optString("status")){
            case "ok":status="读取成功";break;
            case "permission":status="请检查精确定位权限和系统定位开关";break;
            case "empty":status="系统未返回小区信息";break;
            case "unavailable":status="蜂窝网络信息不可用";break;
            case "error":status="读取失败";break;
            default:status="状态未知";
        }
        return "运营商  "+value(info,"operator")+"  ·  制式  "+value(info,"radio")
                +"\n"+status+"  ·  "+countText(info.optJSONArray("items"));
    }
    private static String cellDetails(JSONObject info){
        JSONArray list=info==null ? null : info.optJSONArray("items");
        StringBuilder text=new StringBuilder();
        for(int i=0;i<count(list);i++){
            JSONObject item=list.optJSONObject(i);
            if(item==null)continue;
            text.append("\n\n").append(i+1).append(".  ")
                    .append(!item.has("registered") ? "注册状态未知" : item.optBoolean("registered") ? "已注册" : "邻近")
                    .append("  ·  ").append(value(item,"type")).append("  ·  ").append(unit(item,"dbm"," dBm"))
                    .append("\n小区 ID  ").append(value(item,"id")).append("  区域码  ").append(value(item,"area"))
                    .append("\nMCC  ").append(value(item,"mcc")).append("  MNC  ").append(value(item,"mnc"));
            for(String key:new String[]{"pci","psc","cpid","sid"})
                if(item.has(key))text.append("  ").append(key.toUpperCase(Locale.ROOT)).append("  ").append(value(item,key));
            text.append("\n采集时缓存时长  ").append(unit(item,"ageMs"," 毫秒"));
        }
        return text.toString();
    }
}
