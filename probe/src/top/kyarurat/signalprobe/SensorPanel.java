package top.kyarurat.signalprobe;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.TriggerEvent;
import android.hardware.TriggerEventListener;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Locale;

import static top.kyarurat.signalprobe.MainActivity.*;

final class SensorPanel implements SensorEventListener {
    private final MainActivity app;
    private final SensorManager sm;
    private final ArrayList<Entry> entries=new ArrayList<>();
    private final IdentityHashMap<Sensor,Entry> bySensor=new IdentityHashMap<>();
    private final Button filter;
    private boolean selectedOnly, running;
    private long total;

    private final TriggerEventListener trigger=new TriggerEventListener() {
        @Override public void onTrigger(TriggerEvent event) {
            Entry e=bySensor.get(event.sensor);
            if (e!=null && running && e.active) {
                e.accept(event.timestamp,event.values);
                e.active=false;
                e.wanted=false;
                e.status="已触发，可重新开启";
                e.render();
            }
        }
    };

    SensorPanel(MainActivity app,LinearLayout content) {
        this.app=app;
        sm=app.getSystemService(SensorManager.class);
        LinearLayout options=app.card(content);
        options.addView(app.text("系统向应用公开的全部传感器",17,INK,true));
        options.addView(app.text("常用项按低频请求。特殊触发和厂商传感器可单独开启，长时间使用会增加耗电。",13,SOFT,false));
        LinearLayout controls=app.row();
        controls.addView(app.button("常用项",v->preset(true)),app.weight());
        controls.addView(app.button("全部停止",v->preset(false)),app.weight());
        filter=app.button("仅已选",v->{
            selectedOnly=!selectedOnly;
            filterLabel();
        });
        controls.addView(filter,app.weight());
        options.addView(controls);
        if (sm==null) return;
        for (Sensor sensor:sm.getSensorList(Sensor.TYPE_ALL)) {
            Entry e=new Entry(sensor,content);
            entries.add(e);
            bySensor.put(sensor,e);
        }
    }
    private void filterLabel() {
        filter.setText(selectedOnly ? "显示全部" : "仅已选");
        app.colorButton(filter,selectedOnly);
        for (Entry e:entries) e.card.setVisibility(selectedOnly && !e.wanted ? View.GONE : View.VISIBLE);
    }
    private void preset(boolean defaults) {
        for (Entry e:entries) e.select(defaults && e.common);
        if (!defaults) selectedOnly=false;
        filterLabel();
    }
    private static boolean commonType(int type) {
        switch(type) {
            case Sensor.TYPE_ACCELEROMETER: case Sensor.TYPE_MAGNETIC_FIELD:
            case Sensor.TYPE_GYROSCOPE: case Sensor.TYPE_LIGHT: case Sensor.TYPE_PRESSURE:
            case Sensor.TYPE_PROXIMITY: case Sensor.TYPE_GRAVITY: case Sensor.TYPE_LINEAR_ACCELERATION:
            case Sensor.TYPE_ROTATION_VECTOR: case Sensor.TYPE_RELATIVE_HUMIDITY:
            case Sensor.TYPE_AMBIENT_TEMPERATURE: case Sensor.TYPE_GAME_ROTATION_VECTOR:
            case Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR: case Sensor.TYPE_STEP_COUNTER:
            case Sensor.TYPE_STEP_DETECTOR: case Sensor.TYPE_ACCELEROMETER_UNCALIBRATED:
            case Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED: case Sensor.TYPE_GYROSCOPE_UNCALIBRATED:
                return true;
            default: return false;
        }
    }
    private static String unit(int type) {
        switch(type) {
            case 1: case 9: case 10: case 35: return "m/s²";
            case 2: case 14: return "μT";
            case 3: return "°";
            case 4: case 16: return "rad/s";
            case 5: return "lx";
            case 6: return "hPa";
            case 7: case 13: return "°C";
            case 8: return "cm";
            case 12: return "%";
            case 19: return "步";
            case 21: return "bpm";
            default: return "";
        }
    }
    private static String mode(int m) {
        switch(m) {
            case Sensor.REPORTING_MODE_CONTINUOUS: return "连续";
            case Sensor.REPORTING_MODE_ON_CHANGE: return "变化上报";
            case Sensor.REPORTING_MODE_ONE_SHOT: return "单次触发";
            default: return "特殊触发";
        }
    }
    private final class Entry {
        final Sensor sensor;
        final LinearLayout card;
        final TextView state, reading;
        final Button button;
        final boolean common, once;
        boolean wanted, active;
        String status="未开启";
        float[] last;
        int n;
        long count, since, lastTime;
        float hz;
        Entry(Sensor s,LinearLayout content) {
            sensor=s;
            once=s.getReportingMode()==Sensor.REPORTING_MODE_ONE_SHOT;
            wanted=common=commonType(s.getType()) && s.equals(sm.getDefaultSensor(s.getType()));
            card=app.card(content);
            LinearLayout head=app.row();
            head.addView(app.text(s.getName(),16,INK,true),app.weight());
            button=app.button("开启",v->{ select(!wanted); filterLabel(); });
            head.addView(button);
            card.addView(head);
            card.addView(app.text(s.getStringType()+"  ·  #"+s.getType()+"\n"+s.getVendor()+"  ·  "
                    +mode(s.getReportingMode())+(s.isWakeUpSensor() ? "  ·  唤醒" : ""),12,SOFT,false));
            reading=app.text("",16,JADE,true);
            card.addView(reading);
            state=app.text("",13,SOFT,false);
            card.addView(state);
            render();
        }
        void select(boolean value) {
            wanted=value;
            if (wanted && running && !active) enable();
            else if (!wanted) disable();
            render();
        }
        void enable() {
            count=0; n=0; hz=0; last=null;
            try {
                active=once ? sm.requestTriggerSensor(trigger,sensor) :
                        sm.registerListener(SensorPanel.this,sensor,SensorManager.SENSOR_DELAY_NORMAL,app.main);
                status=active ? "等待上报" : "未能注册，系统可能限制此项";
            } catch(SecurityException ex) {
                status="缺少权限，请检查授权后重试";
            } catch(RuntimeException ex) {
                status="注册失败  "+ex.getClass().getSimpleName();
            }
        }
        void disable() {
            if(active) try {
                if (once) sm.cancelTriggerSensor(trigger,sensor);
                else sm.unregisterListener(SensorPanel.this,sensor);
            } catch(RuntimeException ignored) { }
            active=false;
            last=null;
            status="未开启";
        }
        void accept(long ts,float[] values) {
            if (last==null || last.length!=values.length) last=new float[values.length];
            System.arraycopy(values,0,last,0,values.length);
            if (n==0) since=ts;
            n++;
            if (ts-since>=1_000_000_000L) {
                hz=(n-1)*1_000_000_000f/(ts-since); since=ts; n=1;
            }
            lastTime=ts; count++; total++;
        }
        void render() {
            String action=active ? "停止" : (wanted ? "取消" : "开启");
            if(!action.contentEquals(button.getText())) {
                button.setText(action);
                app.colorButton(button,active);
            }
            state.setTextColor(wanted && !active ? AMBER : SOFT);
            if (last==null) {
                state.setText(status);
                reading.setVisibility(View.GONE);
                return;
            }
            StringBuilder value=new StringBuilder();
            for (int i=0;i<last.length;i++) {
                if(i>0) value.append("   ");
                if ((i%3)==0 && i>0) value.append('\n');
                value.append(String.format(Locale.US,"%.5g",last[i]));
            }
            reading.setText(value+"  "+unit(sensor.getType()));
            reading.setVisibility(View.VISIBLE);
            String rate=(sensor.getReportingMode()==Sensor.REPORTING_MODE_CONTINUOUS && hz>0)
                    ? String.format(Locale.US,"  ·  %.1f Hz",hz) : "";
            long age=Math.max(0,(SystemClock.elapsedRealtimeNanos()-lastTime)/1_000_000_000L);
            state.setText((active ? count+" 次"+rate : status)+"  ·  "+(age<1 ? "刚刚" : age+" 秒前"));
        }
    }
    @Override public void onSensorChanged(SensorEvent event) {
        Entry e=bySensor.get(event.sensor);
        if (running && e!=null && e.active) e.accept(event.timestamp,event.values);
    }
    @Override public void onAccuracyChanged(Sensor sensor,int accuracy) { }
    void start() {
        running=true;
        for (Entry e:entries) if(e.wanted && !e.active) e.enable();
    }
    void stop() {
        running=false;
        for (Entry e:entries) if(e.active) e.disable();
    }
    void render(boolean visible) {
        if (visible) for(Entry e:entries) if (e.card.getVisibility()==View.VISIBLE) e.render();
    }
    int size() { return entries.size(); }
    private int active() {
        int count=0;
        for (Entry e:entries) if(e.active) count++;
        return count;
    }
    String summary(){ return active()+"/"+entries.size()+" 项监听中"; }
    String counts(){
        int seen=0;
        for (Entry e:entries) if(e.count>0) seen++;
        return "listed="+entries.size()+" active="+active()+" reporting="+seen+" events="+total;
    }
}
