package top.kyarurat.signalprobe;

import android.Manifest;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
import java.io.PrintWriter;
import java.util.Locale;

/** Foreground observations of Android location APIs. Never constructs a location. */
@SuppressWarnings("deprecation")
final class LocationProbe {
    private static final String MARKER="top.kyarurat.signallab.synthetic";
    private static final int CHECK_MS=4000;
    private static final long FRESH_MS=10_000;
    private final MainActivity app;
    private final LocationManager lm;
    private final Feed gps=new Feed("gps"), network=new Feed("network");
    private LocationListener listener;
    private boolean foreground, automatic, stopped;
    private int afterStop, unexpected;
    private boolean checkCancellation;
    private int cancelRequests, cancelNotifications, cancelledCallbacks;
    private final Runnable cancelCheck=this::checkCancelledRequest;
    private final Runnable poll=new Runnable() {
        @Override public void run() {
            if (!foreground || !automatic) return;
            gps.check(false);
            network.check(false);
            app.main.postDelayed(this,CHECK_MS);
        }
    };
    private final Runnable unregister=()->removeUpdates();

    LocationProbe(MainActivity app,LocationManager manager) {
        this.app=app;
        lm=manager;
    }

    private static final class Observed {
        int simulated, unmarked, empty;
        long received;
        String state="idle", syntheticFields="";
        Evidence evidence, latestMarked, latestUnmarked;
        void reset() {
            simulated=unmarked=empty=0;
            clear("idle");
        }
        void clear(String reason) {
            state=reason;
            syntheticFields="";
            received=0;
            // Asking for another fix must not erase a recent observation before it arrives.
            if ("idle".equals(reason) || "paused".equals(reason) || "disabled".equals(reason)
                    || "stopped".equals(reason)) evidence=latestMarked=latestUnmarked=null;
        }
        Evidence accept(Location value) {
            if (value==null) {
                empty++;
                clear("empty");
                return null;
            }
            boolean tagged=false;
            try {
                Bundle extras=value.getExtras();
                tagged=extras!=null && extras.getBoolean(MARKER,false);
            } catch (RuntimeException ignored) { /* Fail closed for unknown extras. */ }
            boolean mock=Build.VERSION.SDK_INT>=31 ? value.isMock() : value.isFromMockProvider();
            received=SystemClock.elapsedRealtime();
            long elapsed=value.getElapsedRealtimeNanos()/1_000_000L;
            state=tagged ? "synthetic" : mock ? "mock" : "unmarked";
            if (tagged || mock) simulated++; else unmarked++;
            // Read once per delivered Location, so a later configuration change cannot
            // make the previous callback look like a new fix.
            double lat=value.getLatitude(), lon=value.getLongitude();
            float accuracy=value.getAccuracy();
            Evidence sample=null;
            if (elapsed>0 && elapsed<=received && lat>=-90 && lat<=90 && lon>=-180 && lon<=180
                    && (mock || tagged || (value.hasAccuracy() && Float.isFinite(accuracy) && accuracy>=0))) {
                String screenText=(tagged ? "信号台模拟" : (mock ? "其他模拟来源" : "位置未带模拟标记"))
                        +String.format(Locale.US,"  ·  %.6f, %.6f\n精度 %.1f m",lat,lon,accuracy)
                        +(value.hasAltitude() ? String.format(Locale.US,"  ·  海拔 %.1f m",value.getAltitude()) : "");
                sample=new Evidence(elapsed,mock,tagged,count(),screenText,lat,lon);
                if(evidence==null || elapsed>=evidence.time) evidence=sample;
                // A subsequent normal fix must not erase a marked fix within the same
                // 10-second window, even for a mixed batch from the same API.
                if(mock || tagged) {
                    if(latestMarked==null || elapsed>=latestMarked.time)latestMarked=sample;
                } else if(latestUnmarked==null || elapsed>=latestUnmarked.time)latestUnmarked=sample;
            }
            syntheticFields=tagged ? String.format(Locale.US," lat=%.6f lon=%.6f accuracy=%.1f isMock=%b",
                    lat,lon,accuracy,mock) : "";
            return sample;
        }
        int count() { return simulated+unmarked+empty; }
        String shortState() {
            switch(state) {
                case "synthetic": return "信号台模拟";
                case "mock": return "Android 模拟";
                case "unmarked": return "无模拟标记";
                case "empty": return "无数据";
                case "pending": return "等待中";
                case "unsupported": return "版本不支持";
                case "timeout": return "超时";
                default: return "不可用";
            }
        }
        String info() {
            long age=received>0 ? Math.max(0,SystemClock.elapsedRealtime()-received) : -1;
            boolean fresh=age>=0 && age<=CHECK_MS+1500;
            return "state="+state+" count="+count()+" synthetic="+simulated+" unmarked="+unmarked
                    +" empty="+empty+" ageMs="+age+" fresh="+fresh+(fresh ? syntheticFields : "");
        }
    }

    // Deliberately independent of controller settings and the fixed-sample self-test.
    private static final class Evidence {
        final long time;
        final boolean mock, tagged;
        final int sequence;
        final String screenText; // Local UI only. Never include this field in diagnostic output.
        final double lat,lon;
        Evidence(long time,boolean mock,boolean tagged,int sequence,String screenText,double lat,double lon) {
            this.time=time;
            this.mock=mock;
            this.tagged=tagged;
            this.sequence=sequence;
            this.screenText=screenText;
            this.lat=lat;
            this.lon=lon;
        }
    }
    static final class Detection {
        private final long now=SystemClock.elapsedRealtime();
        private Evidence chosen;
        private String provider="none", api="none";
        private int marked, unmarked;
        private boolean pending;

        private void observe(String source,String channel,Observed data) {
            pending|="pending".equals(data.state);
            include(source,channel,data.latestMarked);
            include(source,channel,data.latestUnmarked);
        }
        private void include(String source,String channel,Evidence e) {
            if(e==null) return;
            if(now-e.time<=FRESH_MS) {
                if(e.mock || e.tagged) marked++; else unmarked++;
            }
            // A fresh marked GPS reading wins over an unmarked network fix and vice versa.
            if (chosen==null || rank(e)>rank(chosen) || (rank(e)==rank(chosen) && e.time>chosen.time)) {
                chosen=e;
                provider=source;
                api=channel;
            }
        }
        private int rank(Evidence e) {
            if(now-e.time>FRESH_MS) return 0;
            return e.mock || e.tagged ? 2 : 1;
        }
        boolean detected() { return marked>0; }
        boolean unmarkedOnly() { return marked==0 && unmarked>0; }
        String headline() {
            if (detected()) return "检测到模拟位置";
            if (unmarkedOnly()) return "近期位置未见模拟标记";
            if (chosen!=null) return "位置已过期，无法判断";
            return "未收到有效位置，无法判断";
        }
        String detail() {
            if(chosen==null) return pending ? "正在请求单次定位" : "请确认定位权限，或点「立即检测」获取位置。";
            String source="gps".equals(provider) ? "GPS" : "网络";
            String channel="updates".equals(api) ? "持续回调" : ("current".equals(api) ? "单次定位" : "缓存位置");
            String flags=chosen.tagged ? (chosen.mock ? "信号台和 Android 均已标记" : "信号台标记")
                    : (chosen.mock ? "Android 模拟标记" : "无模拟标记");
            return source+" · "+channel+" · "+(now-chosen.time)/1000+" 秒前\n"+flags
                    +(detected() && unmarked>0 ? "，另有未标记位置" : "");
        }
        String info() {
            String state=detected() ? "mock" : unmarkedOnly() ? "unmarked" : chosen!=null ? "stale" : "unknown";
            return "state="+state+" provider="+provider+" api="+api
                    +" isMock="+(chosen!=null && chosen.mock)+" tagged="+(chosen!=null && chosen.tagged)
                    +" ageMs="+(chosen==null ? -1 : now-chosen.time)+" marked="+marked+" unmarked="+unmarked
                    +" pending="+pending;
        }
    }
    Detection detection() {
        Detection result=new Detection();
        for(Feed f:new Feed[]{gps,network}) {
            result.observe(f.provider,"updates",f.updates);
            result.observe(f.provider,"current",f.current);
            result.observe(f.provider,"last",f.last);
        }
        return result;
    }

    private final class Feed {
        final String provider;
        final Observed updates=new Observed(), last=new Observed(), current=new Observed();
        String message;
        boolean registered;
        CancellationSignal pending;
        final Runnable expire=()->{
            if(pending!=null) { cancel(); current.clear("timeout"); }
        };
        Feed(String provider) { this.provider=provider; }
        String problem() {
            if (lm==null) return "没有定位服务";
            if (!app.has(Manifest.permission.ACCESS_FINE_LOCATION)
                    && ("gps".equals(provider) || !app.has(Manifest.permission.ACCESS_COARSE_LOCATION)))
                return "gps".equals(provider) ? "需要精确定位权限" : "需要定位权限";
            if (!lm.isLocationEnabled()) return "系统定位开关已关闭";
            if (!lm.getAllProviders().contains(provider)) return "定位提供方不可用";
            if (!lm.isProviderEnabled(provider)) return "定位提供方已关闭";
            return null;
        }
        void start() {
            updates.reset(); last.reset(); current.reset();
            registered=false;
            try {
                message=problem();
                if(message!=null) return;
                lm.requestLocationUpdates(provider,1500,0,listener);
                registered=true;
                message="gps".equals(provider) ? "等待卫星定位，可移至室外" : "等待网络定位";
                if(!automatic) readLast();
            } catch(SecurityException e) { message="定位权限不足"; }
            catch(RuntimeException e) { message="定位暂不可用"; }
        }
        void readLast() {
            try { last.accept(lm.getLastKnownLocation(provider)); }
            catch(RuntimeException e) { last.clear("error"); }
        }
        void check(boolean manual) {
            try {
                if (problem()!=null) {
                    cancel();
                    last.clear("disabled"); current.clear("disabled");
                    return;
                }
                readLast();
                if (Build.VERSION.SDK_INT<30) { current.clear("unsupported"); return; }
                // Automatic checks are more frequent than the single-fix timeout.
                if (pending!=null && !manual) return;
                cancel();
                CancellationSignal request=new CancellationSignal();
                pending=request;
                current.clear("pending");
                app.main.postDelayed(expire,8000);
                lm.getCurrentLocation(provider,request,app.getMainExecutor(),value->{
                    if (!foreground || pending!=request) return;
                    // A synthetic result may arrive before the system finishes acquiring a fix.
                    try { current.accept(value); }
                    finally { cancel(); }
                });
            } catch(RuntimeException e) {
                cancel();
                current.clear("error");
            }
        }
        void cancel() {
            app.main.removeCallbacks(expire);
            CancellationSignal old=pending;
            pending=null;
            if(old!=null) try { old.cancel(); } catch(RuntimeException ignored) { }
        }
        void shutdown() {
            cancel();
            updates.clear("paused"); last.clear("paused"); current.clear("paused");
        }
        void disabled() {
            cancel();
            updates.clear("disabled"); last.clear("disabled"); current.clear("disabled");
            message="定位提供方已关闭";
        }
        Evidence newest() {
            Evidence best=updates.evidence;
            if(current.evidence!=null && (best==null || current.evidence.time>best.time)) best=current.evidence;
            if(last.evidence!=null && (best==null || last.evidence.time>best.time)) best=last.evidence;
            return best;
        }
        String summary() {
            Evidence obs=newest();
            if(obs==null) return message;
            long age=Math.max(0,SystemClock.elapsedRealtime()-obs.time);
            String route=obs==updates.evidence ? "持续回调 #"+obs.sequence
                    : obs==current.evidence ? "单次定位" : "缓存位置";
            return route+"  ·  "+age/1000+" 秒前"+(age>FRESH_MS ? "  ·  已过期" : "")+"\n"+obs.screenText;
        }
        String checks() { return "缓存 "+last.shortState()+"  ·  单次 "+current.shortState(); }
        void dump(String p,PrintWriter out) {
            String head=p+"PROBE_LOCATION provider="+provider+" api=";
            out.println(head+"updates registered="+registered+" "+updates.info());
            out.println(head+"last "+last.info());
            out.println(head+"current "+current.info());
        }
    }

    private LocationListener createListener() {
        return new LocationListener() {
            @Override public void onLocationChanged(Location location) {
                if(this!=listener || !foreground || location==null) return;
                if(stopped) { afterStop++; return; }
                if("gps".equals(location.getProvider())) {
                    Evidence sample=gps.updates.accept(location);
                    if(sample!=null)app.motion.observe(false,sample.time,sample.lat,sample.lon,sample.tagged);
                }
                else if("network".equals(location.getProvider())) network.updates.accept(location);
                else unexpected++;
            }
            @Override public void onStatusChanged(String provider,int status,Bundle extras) { }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) {
                if(this!=listener || !foreground || stopped) return;
                if("gps".equals(provider)) gps.disabled();
                else if("network".equals(provider)) network.disabled();
            }
        };
    }

    void start() {
        foreground=true;
        stopped=false;
        afterStop=unexpected=0;
        automatic=app.getIntent().getBooleanExtra("locationcheck",false);
        checkCancellation=automatic && app.getIntent().getBooleanExtra("cancelcheck",false);
        cancelRequests=cancelNotifications=cancelledCallbacks=0;
        listener=createListener();
        gps.start(); network.start();
        if(automatic) {
            app.main.post(poll);
            if(checkCancellation)app.main.postDelayed(cancelCheck,2500);
            int seconds=app.getIntent().getIntExtra("stopupdates",0);
            if (seconds>0) app.main.postDelayed(unregister,seconds*1000L);
        }
    }
    // Only for the explicit ADB regression. This request must not feed the UI or detection history.
    private void checkCancelledRequest() {
        if(!foreground || !gps.registered || Build.VERSION.SDK_INT<30)return;
        CancellationSignal token=new CancellationSignal();
        token.setOnCancelListener(()->cancelNotifications++);
        try {
            lm.getCurrentLocation("gps",token,app.getMainExecutor(),ignored->cancelledCallbacks++);
            cancelRequests++;
        } catch(RuntimeException unavailable) {
            // Zero successful requests must fail the test, even when there are no callbacks.
        } finally { token.cancel(); }
    }
    void check() {
        if(!foreground) return;
        gps.check(true);
        network.check(true);
    }
    private void removeUpdates() {
        if(stopped || listener==null) return;
        stopped=true;
        if(lm!=null && (gps.registered || network.registered)) {
            try {
                lm.removeUpdates(listener);
                gps.registered=network.registered=false;
            } catch(RuntimeException ignored) { }
        }
        gps.updates.clear("stopped");
        network.updates.clear("stopped");
    }
    void stop() {
        foreground=false;
        app.main.removeCallbacks(poll);
        app.main.removeCallbacks(cancelCheck);
        app.main.removeCallbacks(unregister);
        removeUpdates();
        listener=null;
        gps.shutdown(); network.shutdown();
    }
    String gpsText() { return stopped ? "持续监听已停止" : gps.summary(); }
    String networkText() { return stopped ? "持续监听已停止" : network.summary(); }
    String checkText() {
        if(!automatic && "idle".equals(gps.current.state) && "idle".equals(network.current.state)) return "";
        return (automatic ? "每 4 秒检查一次\n" : "")+"GPS  ·  "+gps.checks()+"\n网络  ·  "+network.checks();
    }
    String counts() {
        return "fixes="+(gps.updates.count()+network.updates.count())
                +" gpsKnown="+(gps.newest()!=null)
                +" networkKnown="+(network.newest()!=null)
                +" locationcheck="+(foreground && automatic)+" stopped="+stopped
                +" postStopCallbacks="+afterStop+" unknownProvider="+unexpected;
    }
    void dump(String prefix,PrintWriter out) {
        out.println(prefix+"PROBE_MOCK "+detection().info());
        if(checkCancellation)out.println(prefix+"PROBE_CANCEL requests="+cancelRequests
                +" notifications="+cancelNotifications+" callbacks="+cancelledCallbacks);
        gps.dump(prefix,out);
        network.dump(prefix,out);
    }
}
