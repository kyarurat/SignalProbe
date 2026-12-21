package top.kyarurat.signalprobe;

import android.os.Handler;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

/** One explicit, foreground check. Use only the live network and fixed test hosts. */
final class NetworkCheck {
    static final String FIRST="www.baidu.com", SECOND="www.qq.com";
    private final Handler main;
    private final Runnable render;
    private final ExecutorService work=Executors.newFixedThreadPool(6);
    private final Runnable deadline=this::finish;
    private final Site first=new Site(FIRST),second=new Site(SECOND);
    private boolean running;

    NetworkCheck(Handler main,Runnable render) {
        this.main=main;
        this.render=render;
    }
    void start() {
        running=true;
        main.postDelayed(deadline,13000);
        first.start();
        second.start();
    }
    boolean running(){return running;}
    void cancel(){
        running=false;
        main.removeCallbacks(deadline);
        work.shutdownNow();
    }
    private void finish(){
        if(!running)return;
        cancel();
        first.timeout();
        second.timeout();
        render.run();
    }
    private void update(){
        if(first.done() && second.done())finish();
        else render.run();
    }

    // Keep every completed measurement, even when the other host's resolver stalls.
    // Only the main thread writes results or schedules more work.
    private final class Site {
        final String host;
        String dns,https,ipv4,ipv6;
        int code;
        Site(String host){this.host=host;}
        void start(){
            work.execute(this::resolve);
            work.execute(this::web);
        }
        boolean done(){return dns!=null && https!=null && ipv4!=null && ipv6!=null;}
        void timeout(){
            if(dns==null)dns="timeout";
            if(https==null)https="timeout";
            if(ipv4==null)ipv4="timeout";
            if(ipv6==null)ipv6="timeout";
        }
        void resolve(){
            InetAddress[] results=null;
            try { results=InetAddress.getAllByName(host); }
            catch(IOException | RuntimeException unavailable){}
            final InetAddress[] addresses=results;
            main.post(()->{
                if(!running)return;
                InetAddress v4=null,v6=null;
                if(addresses!=null)for(InetAddress address:addresses){
                    if(v4==null && address instanceof Inet4Address)v4=address;
                    if(v6==null && address instanceof Inet6Address)v6=address;
                }
                dns=v4==null && v6==null?"fail":"ok";
                connect(v4,true);
                connect(v6,false);
                update();
            });
        }
        void connect(InetAddress address,boolean four){
            if(address==null){
                if(four)ipv4="missing";else ipv6="missing";
                return;
            }
            work.execute(()->{
                String result;
                try(Socket socket=new Socket()){
                    socket.connect(new InetSocketAddress(address,443),2500);
                    result="ok";
                } catch(SocketTimeoutException timeout){ result="timeout"; }
                catch(IOException | RuntimeException failure){ result="fail"; }
                final String outcome=result;
                main.post(()->{
                    if(!running)return;
                    if(four)ipv4=outcome;else ipv6=outcome;
                    update();
                });
            });
        }
        void web(){
            int response=0;
            String result;
            HttpsURLConnection request=null;
            try {
                request=(HttpsURLConnection)new URL("https://"+host+"/").openConnection();
                request.setConnectTimeout(3000);
                request.setReadTimeout(2250);
                request.setUseCaches(false);
                request.setInstanceFollowRedirects(false);
                request.setRequestMethod("HEAD");
                request.setRequestProperty("Connection","close");
                response=request.getResponseCode();
                result=response>=200 && response<400 ? "ok" : "fail";
            } catch(SocketTimeoutException timeout){ result="timeout"; }
            catch(IOException | RuntimeException failure){ result="fail"; }
            finally { if(request!=null)request.disconnect(); }
            final int http=response;
            final String outcome=result;
            main.post(()->{
                if(!running)return;
                code=http;
                https=outcome;
                update();
            });
        }
        String detail(){
            return host+"\nDNS "+label(dns)+"  ·  HTTPS "+label(https)+(code>0?" "+code:"")
                    +"\nIPv4 "+label(ipv4)+"  ·  IPv6 "+label(ipv6);
        }
        String summary(){
            return status(dns)+","+status(https)+","+code+","+status(ipv4)+","+status(ipv6);
        }
    }

    private static String label(String value) {
        if(value==null)return "检测中";
        switch(value){
            case "ok":return "成功";
            case "missing":return "没有可测地址";
            case "timeout":return "超时";
            default:return "失败";
        }
    }
    String description(){return first.detail()+"\n\n"+second.detail();}
    private static String status(String value){return value==null?"pending":value;}
    private static String best(String a,String b){
        if("ok".equals(a)||"ok".equals(b))return "ok";
        if(a==null || b==null)return "pending";
        if("timeout".equals(a)||"timeout".equals(b))return "timeout";
        return "fail".equals(a)||"fail".equals(b)?"fail":"missing";
    }
    String status(){
        int code="ok".equals(first.https)?first.code:second.code>0?second.code:first.code;
        return "state="+(running ? "running" : "done")+" dns="+best(first.dns,second.dns)
                +" https="+best(first.https,second.https)+" httpCode="+code
                +" ipv4="+best(first.ipv4,second.ipv4)+" ipv6="+best(first.ipv6,second.ipv6)
                +" first="+first.summary()+" second="+second.summary();
    }
}
