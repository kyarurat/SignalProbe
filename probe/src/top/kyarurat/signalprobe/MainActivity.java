package top.kyarurat.signalprobe;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.ScanResult;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.net.wifi.WifiInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

@SuppressWarnings("deprecation")
public final class MainActivity extends Activity {
    static final int INK=0xff152c3b, SOFT=0xff486477, JADE=0xff006b58, MINT=0xffd8f4ea,
            WHITE=0xffffffff, PAPER=0xfff2f5f7, AMBER=0xff944900;
    final Handler main = new Handler(Looper.getMainLooper());
    private RadioReadings radio;
    MotionPanel motion;
    private SensorPanel sensors;
    private NetworkPanel network;
    private boolean foreground, selftest;
    private static final int RADIO=0, SENSORS=1, NETWORK=2;
    private int tab;
    private TextView status, samples;
    private Button grant, toggle, tabRadio, tabSensors, tabNetwork;
    private ScrollView radioPage, sensorPage, networkPage;
    private LinearLayout signals;
    private String gpsSample, wifiSample, bleSample;
    private long ticks;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            if (selftest) readSamples();
            else radio.refresh();
            sensors.render(tab==SENSORS);
            status.setText((selftest ? "固定样本自检" : "前台采集") + "   ·   "
                    + sensors.summary());
            main.postDelayed(this, selftest && motion.sampling() ? 500 : 750);
        }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        selftest = getIntent().getBooleanExtra("selftest", false);
        LinearLayout page = column();
        page.setBackgroundColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            page.setOnApplyWindowInsetsListener((v,insets)-> {
                android.graphics.Insets b = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(b.left,b.top,b.right,b.bottom);
                return insets;
            });
        }
        LinearLayout head = row();
        head.setPadding(dp(18),dp(12),dp(18),dp(8));
        LinearLayout name = column();
        name.addView(text(getTitle().toString(),25,INK,true));
        status = text("",13,JADE,false);
        name.addView(status);
        head.addView(name,weight());
        grant = button("授权",v -> requestMissing());
        head.addView(grant);
        page.addView(head);
        LinearLayout tabs=row();
        tabs.setPadding(dp(16),dp(4),dp(16),dp(4));
        tabRadio=button("定位与无线",v->selectTab(RADIO));
        tabSensors=button("传感器",v->selectTab(SENSORS));
        tabNetwork=button("网络与基站",v->selectTab(NETWORK));
        tabs.addView(tabRadio,weight());
        tabs.addView(tabSensors,weight());
        tabs.addView(tabNetwork,weight());
        page.addView(tabs);

        radioPage=new ScrollView(this);
        LinearLayout data=column();
        data.setPadding(dp(12),0,dp(12),dp(16));
        radioPage.addView(data);
        page.addView(radioPage,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout intro=card(data);
        intro.addView(text("探针只在前台采集，不保存读数。切到「信号台」设置参数，再回到这里核对结果。",14,SOFT,false));
        toggle=button("",v->switchTest(!selftest));
        intro.addView(toggle);
        samples=text("",15,AMBER,false);
        intro.addView(samples);
        motion=new MotionPanel(this,data);
        signals=column();
        data.addView(signals);
        radio=new RadioReadings(this,signals);
        sensorPage=new ScrollView(this);
        LinearLayout rows=column();
        rows.setPadding(dp(12),0,dp(12),dp(16));
        sensorPage.addView(rows);
        page.addView(sensorPage,new LinearLayout.LayoutParams(-1,0,1));
        sensors=new SensorPanel(this,rows);
        tabSensors.setText("传感器  "+sensors.size());
        networkPage=new ScrollView(this);
        LinearLayout details=column();
        details.setPadding(dp(12),0,dp(12),dp(16));
        networkPage.addView(details);
        page.addView(networkPage,new LinearLayout.LayoutParams(-1,0,1));
        network=new NetworkPanel(this,details);
        // An exported Activity's Intent may open the page, never trigger a network request.
        selectTab(getIntent().getBooleanExtra("networkcheck",false) ? NETWORK : RADIO);
        setContentView(page);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra("networkcheck",false)) {
            selectTab(NETWORK);
        } else if (intent.hasExtra("selftest") || intent.hasExtra("locationcheck") || intent.hasExtra("motioncheck")) {
            switchTest(intent.getBooleanExtra("selftest",false));
            selectTab(RADIO);
        }
    }
    private void selectTab(int next) {
        tab=next;
        sensorPage.setVisibility(tab==SENSORS ? View.VISIBLE : View.GONE);
        radioPage.setVisibility(tab==RADIO ? View.VISIBLE : View.GONE);
        networkPage.setVisibility(tab==NETWORK ? View.VISIBLE : View.GONE);
        colorButton(tabRadio,tab==RADIO);
        colorButton(tabSensors,tab==SENSORS);
        colorButton(tabNetwork,tab==NETWORK);
        network.setActive(foreground && tab==NETWORK);
    }
    private void switchTest(boolean enable) {
        selftest=enable;
        getIntent().putExtra("selftest",enable);
        if (foreground) {
            radio.stop();
            activateMode();
        }
    }
    private void activateMode() {
        toggle.setText(selftest ? "退出自检，恢复实测" : "启动固定样本自检");
        samples.setVisibility(selftest ? View.VISIBLE : View.GONE);
        signals.setVisibility(selftest ? View.GONE : View.VISIBLE);
        motion.activate(selftest,getIntent().getBooleanExtra("motioncheck",false));
        ticks=0;
        if (selftest) readSamples();
        else radio.start();
    }
    @Override protected void onResume() {
        super.onResume();
        foreground=true;
        network.setActive(tab==NETWORK);
        grant.setVisibility(missing().isEmpty() ? View.GONE : View.VISIBLE);
        activateMode();
        sensors.start();
        main.post(tick);
    }
    @Override protected void onPause() {
        foreground=false;
        network.setActive(false);
        main.removeCallbacks(tick);
        motion.pause();
        radio.stop();
        sensors.stop();
        super.onPause();
    }
    boolean has(String p) { return checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED; }
    private ArrayList<String> missing() {
        ArrayList<String> missing=new ArrayList<>();
        if(!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            missing.add(Manifest.permission.ACCESS_COARSE_LOCATION);
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if(Build.VERSION.SDK_INT>=31) {
            if(!has(Manifest.permission.BLUETOOTH_SCAN)) missing.add(Manifest.permission.BLUETOOTH_SCAN);
            if(!has(Manifest.permission.BLUETOOTH_CONNECT)) missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if(Build.VERSION.SDK_INT>=29 && !has(Manifest.permission.ACTIVITY_RECOGNITION))
            missing.add(Manifest.permission.ACTIVITY_RECOGNITION);
        return missing;
    }
    private void requestMissing() {
        ArrayList<String> p=missing();
        if(!p.isEmpty()) requestPermissions(p.toArray(new String[0]),1);
    }

    // Exercise real getters on synthetic objects only. Never feed live readings to dump().
    private void readSamples() {
        ticks++;
        Location l=new Location("gps");
        l.setLatitude(31.2304); l.setLongitude(121.4737); l.setAccuracy(10f);
        l.setAltitude(12); l.setTime(System.currentTimeMillis());
        l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        double lat=l.getLatitude(), lon=l.getLongitude();
        motion.observe(true,l.getElapsedRealtimeNanos()/1_000_000L,lat,lon,false);
        gpsSample=String.format(Locale.US,"lat=%.6f lon=%.6f accuracy=%.1f",
                lat,lon,l.getAccuracy());
        if (Build.VERSION.SDK_INT>=30) {
            android.location.GnssStatus.Builder gnss=new android.location.GnssStatus.Builder();
            for(int i=1;i<=8;i++) gnss.addSatellite(android.location.GnssStatus.CONSTELLATION_GPS,
                    i,30f,45f,i*35f,true,true,i<6,false,0f,false,0f);
            gpsSample+=" satellites="+gnss.build().getSatelliteCount();
        }
        wifiSample="unavailable";
        if (Build.VERSION.SDK_INT>=30) try {
            WifiInfo w=new WifiInfo.Builder().setSsid("ProbeWiFi".getBytes(StandardCharsets.UTF_8))
                    .setBssid("02:11:22:33:44:66").setRssi(-55).build();
            wifiSample="ssid="+oneLine(w.getSSID())+" bssid="+oneLine(w.getBSSID())+" rssi="+w.getRssi();
        } catch(RuntimeException ex) { wifiSample=ex.getClass().getSimpleName(); }
        bleSample="unavailable";
        try {
            BluetoothAdapter a=BluetoothAdapter.getDefaultAdapter();
            if (a!=null) {
                ScanResult b=new ScanResult(a.getRemoteDevice("02:11:22:33:44:55"),null,-62,
                        SystemClock.elapsedRealtimeNanos());
                bleSample="address="+oneLine(b.getDevice().getAddress())+" rssi="+b.getRssi();
            }
        } catch(RuntimeException ex) { bleSample=ex.getClass().getSimpleName(); }
        samples.setText("合成样本  ·  第 "+ticks+" 次读取\n真实定位和无线扫描已暂停。下方为系统对象返回的值。\n\n"
                +"GPS\n"+gpsSample+"\n\nWLAN\n"+wifiSample+"\n\nBLE\n"+bleSample);
    }
    static String oneLine(String value) {
        return value==null ? "—" : value.replace('\r',' ').replace('\n',' ');
    }
    @Override public void dump(String prefix,FileDescriptor fd,PrintWriter out,String[] args) {
        out.println(prefix+"PROBE_STATUS active="+foreground+" selftest="+selftest+" ticks="+ticks);
        if (motion!=null) out.println(prefix+"PROBE_MOTION "+motion.status());
        if (network!=null) out.println(prefix+"PROBE_NETWORK "+network.status());
        if (sensors!=null) out.println(prefix+"PROBE_SENSORS "+sensors.counts());
        if (selftest) {
            out.println(prefix+"PROBE_GPS "+gpsSample);
            out.println(prefix+"PROBE_WIFI "+wifiSample);
            out.println(prefix+"PROBE_BLE "+bleSample);
        } else if (radio!=null) {
            out.println(prefix+"PROBE_RADIO "+radio.counts());
            radio.dumpLocations(prefix,out);
        }
    }

    int dp(int n){ return Math.round(n*getResources().getDisplayMetrics().density); }
    LinearLayout row() {
        LinearLayout l=new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    LinearLayout column(){ LinearLayout l=row(); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout.LayoutParams weight(){ return new LinearLayout.LayoutParams(0,-2,1); }
    private GradientDrawable shape(int color) {
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(dp(14)); return bg;
    }
    LinearLayout card(LinearLayout parent) {
        LinearLayout c=column();
        c.setBackground(shape(WHITE));
        c.setPadding(dp(14),dp(12),dp(14),dp(12));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.setMargins(dp(4),dp(7),dp(4),dp(3));
        parent.addView(c,lp);
        return c;
    }
    TextView text(String s,int sp,int color,boolean bold) {
        TextView v=new TextView(this);
        v.setText(s); v.setTextSize(sp); v.setTextColor(color);
        v.setLineSpacing(dp(2),1f);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(0,dp(2),0,dp(2));
        return v;
    }
    Button button(String s,View.OnClickListener listener) {
        Button b=new Button(this);
        b.setText(s); b.setTextSize(15); b.setAllCaps(false);
        b.setMinHeight(dp(48)); b.setPadding(dp(10),dp(6),dp(10),dp(6));
        b.setOnClickListener(listener);
        colorButton(b,false);
        return b;
    }
    void colorButton(Button b,boolean selected) {
        b.setBackground(shape(selected ? JADE : MINT));
        b.setTextColor(selected ? WHITE : JADE);
    }
}
