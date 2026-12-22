package top.kyarurat.signalprobe;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.location.GnssStatus;
import android.location.LocationManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import static top.kyarurat.signalprobe.MainActivity.*;

@SuppressWarnings("deprecation")
final class RadioReadings {
    private final MainActivity app;
    private final LocationManager lm;
    private final WifiManager wm;
    private final LocationProbe locationProbe;
    private final TextView gps, network, satellites, wireless, nearby, locationChecks;
    private final TextView mockResult, mockReason, controller;
    private long nextStatus;
    private String configFields="available=false";
    private final LinkedHashMap<String,ScanResult> devices=new LinkedHashMap<>();
    private boolean running, gnssRegistered, fine;
    private String gnssStatus, bleStatus;
    private int bleEvents, aps, satelliteCount;
    private long wifiAt;
    private BluetoothLeScanner scanner;
    private ScanCallback bleCallback;

    RadioReadings(MainActivity activity, LinearLayout root) {
        app=activity;
        lm=app.getSystemService(LocationManager.class);
        locationProbe=new LocationProbe(app,lm);
        wm=app.getApplicationContext().getSystemService(WifiManager.class);
        LinearLayout detection=app.card(root);
        LinearLayout heading=app.row();
        heading.addView(app.text("模拟位置检测",18,INK,true),app.weight());
        heading.addView(app.button("立即检测",v->{ locationProbe.check(); refresh(); }));
        detection.addView(heading);
        mockResult=app.text("",20,INK,true);
        detection.addView(mockResult);
        mockReason=body(detection);
        detection.addView(app.text("检查近 10 秒的位置标记。未见标记也不能证明位置真实。",12,SOFT,false));
        controller=app.text("",13,INK,true);
        detection.addView(controller);
        LinearLayout location=app.card(root);
        location.addView(app.text("卫星定位",18,INK,true));
        gps=body(location);
        satellites=body(location);
        location.addView(app.text("网络定位",16,INK,true));
        network=body(location);
        locationChecks=body(location);
        LinearLayout wifi=app.card(root);
        wifi.addView(app.text("WLAN",18,INK,true));
        wireless=body(wifi);
        wifi.addView(app.text("扫描列表来自系统缓存，刷新时间由系统决定。",12,SOFT,false));
        LinearLayout ble=app.card(root);
        ble.addView(app.text("蓝牙低功耗广播",18,INK,true));
        nearby=body(ble);
        root.addView(app.button("重新连接信号源",v->{ stop(); start(); }));
    }
    private TextView body(LinearLayout card) {
        TextView value=app.text("",14,SOFT,false);
        card.addView(value);
        return value;
    }
    // The configured override and flags on positions actually delivered are separate observations.
    private void refreshDetection() {
        LocationProbe.Detection result=locationProbe.detection();
        mockResult.setText(result.headline());
        mockResult.setTextColor(result.detected() ? AMBER : result.unmarkedOnly() ? JADE : SOFT);
        mockReason.setText(result.detail());
        long now=SystemClock.elapsedRealtime();
        if(now<nextStatus) return;
        nextStatus=now+2000;
        String text="不可用";
        configFields="available=false";
        try {
            Bundle b=Controller.read(app,"probeStatus");
            if(b!=null && b.containsKey("selected")) {
                boolean selected=b.getBoolean("selected"), enabled=b.getBoolean("enabled");
                boolean fallback=b.getBoolean("fallback"), connected=b.getBoolean("connected");
                boolean confirmed=b.getBoolean("confirmed");
                boolean mockMarker=b.getBoolean("mockMarker",true);
                ProfileSource profile=new ProfileSource(b.getString("profileMode"),b.getInt("sharedSlot"),b.getInt("slot"));
                configFields="available=true selected="+selected+" enabled="+enabled+" fallback="+fallback
                        +" connected="+connected+" confirmed="+confirmed+" mockMarker="+mockMarker
                        +(selected?" "+profile.diagnostic()+" slot="+profile.slot+" revision="+b.getLong("revision",-1):"");
                if(!selected) text=!b.getBoolean("scopeMode")?"未选中探针":
                    b.getBoolean("scopeReady")?"探针未加入作用域":"信号台等待 LSPosed 连接";
                else {
                    text=enabled ? "已开启"+(fallback ? (mockMarker ? "（允许无定位时模拟，带标记）" : "（允许无定位时模拟，隐藏标记）") : "") : "已关闭";
                    text+=!connected ? " · 未连接" : confirmed ? " · 已同步" : " · 等待同步";
                    text+="\n"+profile.description();
                    if(enabled && fallback && !mockMarker)
                        text+="\n补发位置不带 Android 或信号台标记，探针会把它当作未标记位置，无法识别来源。";
                    if(enabled) text+="\n改写已有位置时不会增加或清除其模拟标记。";
                }
            }
        } catch (RuntimeException ignored) { }
        controller.setText("信号台坐标修改   "+text);
    }
    private final GnssStatus.Callback gnss=new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus status) {
            if(!running) return;
            try {
                int used=0;
                satelliteCount=status.getSatelliteCount();
                float strongest=0;
                for(int i=0;i<satelliteCount;i++) {
                    if(status.usedInFix(i)) used++;
                    strongest=Math.max(strongest,status.getCn0DbHz(i));
                }
                gnssStatus=String.format(Locale.US,"可见 %d 颗  ·  参与定位 %d 颗  ·  最强 %.1f dB-Hz",
                        satelliteCount,used,strongest);
            } catch(RuntimeException ex) { gnssStatus="卫星状态暂不可读"; }
        }
        @Override public void onStopped() { satelliteCount=0; gnssStatus="卫星搜索已停止"; }
    };
    private String wifiText() {
        aps=0;
        if (wm==null) return "没有 WLAN 服务";
        try {
            if(!wm.isWifiEnabled()) return "WLAN 已关闭";
            WifiInfo link=wm.getConnectionInfo();
            StringBuilder out=new StringBuilder();
            if(link==null) out.append("暂无连接信息");
            else {
                String ssid=oneLine(link.getSSID());
                out.append("当前  ").append(ssid).append("\n").append(oneLine(link.getBSSID()))
                   .append("  ·  ").append(link.getRssi()).append(" dBm  ·  ").append(link.getFrequency()).append(" MHz");
                if("<unknown ssid>".equals(ssid)) out.append("\n未连接或系统隐藏了网络名称");
            }
            if(!fine) return out+"\n查看附近热点需要精确定位权限";
            if(lm!=null && !lm.isLocationEnabled()) return out+"\n开启系统定位后才能读取附近热点";
            List<android.net.wifi.ScanResult> scans=wm.getScanResults();
            aps=scans.size();
            out.append("\n\n可见热点  ").append(aps);
            if (aps==0) out.append("  ·  暂无缓存");
            for (int i=0;i<Math.min(aps,6);i++) {
                android.net.wifi.ScanResult r=scans.get(i);
                out.append("\n").append(oneLine(r.SSID)).append("  ·  ").append(r.level)
                   .append(" dBm\n").append(oneLine(r.BSSID)).append("  ·  ").append(r.frequency).append(" MHz");
            }
            if(aps>6) out.append("\n仅显示前 6 个热点");
            return out.toString();
        } catch(SecurityException ex) { return "WLAN 读取权限不足"; }
        catch(RuntimeException ex) { return "WLAN 暂不可用"; }
    }
    private void startBle() {
        if (Build.VERSION.SDK_INT>=31) {
            if (!app.has(Manifest.permission.BLUETOOTH_SCAN) || !app.has(Manifest.permission.BLUETOOTH_CONNECT)) {
                bleStatus="请授予附近设备权限";
                return;
            }
        }
        if(!fine) { bleStatus="用于定位的蓝牙扫描需要精确定位权限"; return; }
        try {
            BluetoothAdapter adapter=BluetoothAdapter.getDefaultAdapter();
            if(adapter==null) { bleStatus="没有蓝牙适配器"; return; }
            if(!adapter.isEnabled()) { bleStatus="蓝牙已关闭"; return; }
            if(lm!=null && !lm.isLocationEnabled()) { bleStatus="请开启系统定位"; return; }
            scanner=adapter.getBluetoothLeScanner();
            if(scanner==null) { bleStatus="扫描器不可用"; return; }
            bleStatus="扫描中，等待附近设备广播";
            bleCallback=new ScanCallback() {
                @Override public void onScanResult(int type,ScanResult r) {
                    if (!running || bleCallback!=this || r==null) return;
                    try {
                        String address=r.getDevice().getAddress();
                        devices.remove(address);
                        devices.put(address,r);
                        if(devices.size()>64) devices.remove(devices.keySet().iterator().next());
                        bleEvents++;
                    } catch(RuntimeException ex) { bleStatus="设备信息不可读"; }
                }
                @Override public void onBatchScanResults(List<ScanResult> batch) {
                    for(ScanResult r:batch) onScanResult(0,r);
                }
                @Override public void onScanFailed(int code) {
                    if (running && bleCallback==this) bleStatus="扫描失败  ·  错误码 "+code+"，请稍后重试";
                }
            };
            scanner.startScan(bleCallback);
        } catch(SecurityException ex) { bleStatus="蓝牙权限不足"; }
        catch(RuntimeException ex) { bleStatus="蓝牙暂不可用"; }
    }
    private String bleText() {
        long now=SystemClock.elapsedRealtimeNanos();
        devices.values().removeIf(r->now-r.getTimestampNanos()>30_000_000_000L);
        if (devices.isEmpty()) return bleStatus;
        StringBuilder out=new StringBuilder("近 30 秒看到 "+devices.size()+" 台  ·  "+bleEvents+" 次广播");
        int index=0;
        try {
            for (ScanResult r:devices.values()) {
                if(index++<devices.size()-6) continue;
                out.append("\n").append(oneLine(r.getDevice().getAddress()))
                   .append("  ·  ").append(r.getRssi()).append(" dBm");
                String name=r.getScanRecord()==null ? null : r.getScanRecord().getDeviceName();
                if(name!=null) out.append("  ·  ").append(oneLine(name));
            }
        } catch(RuntimeException ex) { out.append("\n设备信息不可读"); }
        return out.toString();
    }
    void start() {
        running=true;
        fine=app.has(Manifest.permission.ACCESS_FINE_LOCATION);
        bleEvents=aps=satelliteCount=0;
        wifiAt=0;
        nextStatus=0;
        locationProbe.start();
        gnssStatus="";
        if(fine && lm!=null) try {
            if(lm.isLocationEnabled() && lm.isProviderEnabled("gps")) {
                gnssRegistered=lm.registerGnssStatusCallback(gnss,app.main);
                gnssStatus=gnssRegistered ? "等待卫星状态" : "无法监听卫星状态";
            }
        } catch(RuntimeException ex) { gnssStatus="卫星状态不可用"; }
        startBle();
        refresh();
    }
    void refresh() {
        if(!running) return;
        refreshDetection();
        gps.setText(locationProbe.gpsText());
        network.setText(locationProbe.networkText());
        String checks=locationProbe.checkText();
        locationChecks.setVisibility(checks.isEmpty() ? View.GONE : View.VISIBLE);
        locationChecks.setText(checks);
        satellites.setText(gnssStatus);
        if(SystemClock.elapsedRealtime()>=wifiAt) {
            wireless.setText(wifiText());
            wifiAt=SystemClock.elapsedRealtime()+2200;
        }
        nearby.setText(bleText());
    }
    void stop() {
        running=false;
        locationProbe.stop();
        if(lm!=null) {
            if(gnssRegistered) try { lm.unregisterGnssStatusCallback(gnss); } catch(RuntimeException ignored) { }
        }
        gnssRegistered=false;
        if(scanner!=null && bleCallback!=null) try { scanner.stopScan(bleCallback); } catch(RuntimeException ignored) { }
        scanner=null; bleCallback=null;
        devices.clear();
        mockResult.setText(""); mockReason.setText(""); controller.setText("");
        configFields="available=false";
        locationChecks.setText("");
        gps.setText(""); network.setText(""); satellites.setText(""); wireless.setText(""); nearby.setText("");
    }
    String counts(){
        return locationProbe.counts()
                +" satellites="+satelliteCount+" wifiScans="+aps+" bleEvents="+bleEvents;
    }
    void dumpLocations(String prefix,PrintWriter out){
        locationProbe.dump(prefix,out);
        out.println(prefix+"PROBE_CONFIG "+configFields);
    }
}
