package top.kyarurat.signalprobe;

import android.Manifest;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

import static top.kyarurat.signalprobe.MainActivity.*;

/** Foreground only. GPS callbacks and the fixed-object self-test never share a series. */
final class MotionPanel {
    private final MainActivity app;
    private final TextView source, description, readings;
    private final Button toggle, clear;
    private MotionStats stats;
    private boolean selftest, running, automatic, confirmed;
    private long started;
    private String waiting;

    MotionPanel(MainActivity app,LinearLayout parent) {
        this.app=app;
        LinearLayout card=app.card(parent), title=app.row();
        title.addView(app.text("定位波动分析",18,INK,true),app.weight());
        source=app.text("",13,JADE,true);
        title.addView(source);
        card.addView(title);
        description=app.text("",14,SOFT,false);
        card.addView(description);
        readings=app.text("",15,INK,false);
        card.addView(readings);
        LinearLayout buttons=app.row();
        toggle=app.button("开始采样",v->{
            automatic=false;
            if(running) {
                running=false;
                render();
            } else {
                running=true;
                reset();
            }
        });
        clear=app.button("清空",v->reset());
        buttons.addView(toggle,app.weight());
        LinearLayout.LayoutParams right=app.weight();
        right.leftMargin=app.dp(8);
        buttons.addView(clear,right);
        card.addView(buttons);
        reset();
    }
    void activate(boolean selftest,boolean automatic) {
        this.selftest=selftest;
        this.automatic=automatic;
        running=automatic;
        reset();
    }
    void pause() {
        running=false;
        reset();
    }
    boolean sampling() { return running; }
    private void reset() {
        stats=new MotionStats(selftest,null);
        started=SystemClock.elapsedRealtime();
        confirmed=false;
        waiting=null;
        render();
    }
    private static MotionStats.Reference reference(Bundle status) {
        if(status==null || !status.getBoolean("selected") || !status.getBoolean("enabled")
                || !status.getBoolean("confirmed") || status.getString("motion")==null)return null;
        try {
            JSONObject m=new JSONObject(status.getString("motion"));
            return new MotionStats.Reference(m.getString("mode"),status.getLong("revision",-1),
                    m.getLong("start"),m.getLong("intervalMs"),m.getLong("tick"),
                    m.getDouble("centerLat"),m.getDouble("centerLon"),m.getDouble("radius"),
                    m.getDouble("lat"),m.getDouble("lon"));
        } catch(JSONException | RuntimeException unavailable) {
            return null;
        }
    }
    void observe(boolean fixedObject,long measuredMs,double lat,double lon,boolean tagged) {
        if(!running || fixedObject!=selftest || measuredMs<started)return;
        Bundle status=Controller.read(app,"probeStatus");
        MotionStats.Reference ref=reference(status);
        confirmed=ref!=null;
        // Never let a sample taken before the module acknowledges a new configuration
        // pollute an automated measurement. Manual use also works without the module.
        if(ref==null && (automatic || (status!=null && status.getBoolean("enabled")
                && !status.getBoolean("confirmed")))) {
            waiting="等待信号台同步，请检查作用域和精确定位权限。";
            render();
            return;
        }
        waiting=null;
        if(!stats.sameSeries(ref))stats=new MotionStats(selftest,ref);
        if(stats.add(measuredMs,lat,lon,tagged,ref))render();
    }
    private void render() {
        source.setText(selftest ? "固定样本自检" : "GPS 回调");
        toggle.setText(running ? "停止采样" : stats.count==0 ? "开始采样" : "重新采样");
        app.colorButton(toggle,!running);
        clear.setEnabled(stats.count>0);
        clear.setAlpha(clear.isEnabled()?1f:0.55f);
        readings.setVisibility(stats.count==0 ? View.GONE : View.VISIBLE);
        if(stats.count==0) {
            readings.setText("");
            if(!running)description.setText("查看位置变化、最大位移和偏移范围。切到后台会清空本次采样。");
            else if(waiting!=null)description.setText(waiting);
            else if(selftest)description.setText("等待读取固定样本…");
            else if(!app.has(Manifest.permission.ACCESS_FINE_LOCATION))
                description.setText("请先授予精确定位权限，再开始采样。");
            else description.setText("等待新的 GPS 回调。室内没有信号时可切到固定样本自检。");
            return;
        }
        MotionStats.Reference ref=stats.reference;
        String summary=running ? "采样中" : "已停止";
        if(ref==null)summary+=" · 以第一个读数为中心，不判断越界";
        else {
            summary+=" · "+("offset".equals(ref.mode) ? "随机偏移" : "drift".equals(ref.mode) ? "平滑漂移" : "固定位置");
            if(!"fixed".equals(ref.mode))summary+=String.format(Locale.ROOT," · 半径 %.1f m",ref.radius);
        }
        description.setText(waiting==null ? summary : waiting);
        String result=String.format(Locale.ROOT,
                "采样 %d 次 · %.1f 秒 · 坐标变化 %d 次\n距中心 %.3f m · 平均偏移 %.3f m\n最大偏移 %.3f m · 最大相邻位移 %.3f m",
                stats.count,stats.durationMs()/1000d,stats.changes,stats.distance,stats.mean,stats.max,stats.step);
        if(ref!=null)result+="\n超出范围 "+stats.outside+" 次";
        if(stats.comparisonCount>0)result+=" · 同一时段吻合 "+stats.matched+"/"+stats.comparisonCount;
        if(!selftest && ref!=null)result+="\n带信号台标记 "+stats.syntheticCount+" 次，未标记的来源不确定";
        readings.setText(result);
        readings.setTextColor(stats.outside>0 || stats.comparisonCount>stats.matched ? AMBER : INK);
    }
    String status() {
        return stats.diagnostic(running,confirmed,SystemClock.elapsedRealtime());
    }
}
