package top.kyarurat.signalprobe;

final class ProfileCheck {
    static int checks;
    static void check(boolean result){
        if(!result)throw new AssertionError("Profile check "+(checks+1));
        checks++;
    }
    public static void main(String[] args){
        for(String mode:new String[]{"follow","location","snapshot","shared"}){
            int slot=mode.equals("snapshot") ? 9 : 2;
            ProfileSource source=new ProfileSource(mode,2,slot);
            check(source.slot==slot && source.sharedSlot==2);
            check(source.diagnostic().equals("profileMode="+mode+" sharedSlot=2"));
            check(source.description().contains("生效槽位  "+slot));
            check(source.description().contains("共享槽位  2"));
        }
        check(new ProfileSource("location",0,0).description().contains("独立定位"));
        check(new ProfileSource("snapshot",0,10).description().contains("独立快照"));
        check(new ProfileSource("follow",0,0).description().contains("跟随共享"));
        check(new ProfileSource("shared",0,0).description().contains("兼容模式"));
        for(String mode:new String[]{null,"","other\nslot=42","198.51.100.1"}){
            ProfileSource invalid=new ProfileSource(mode,-10,11);
            check(invalid.slot==0 && invalid.diagnostic().equals("profileMode=unknown sharedSlot=0"));
        }
        for(String suffix:new String[]{"",".peer"}){
            Context ctx=new Context("top.kyarurat.signalprobe"+suffix);
            for(String method:new String[]{"probeStatus","probeSnapshot","probeLive"}){
                check(Controller.read(ctx,method)==ctx.data);
                check(ctx.getPackageName().equals(ctx.lastCaller));
            }
            check(Controller.read(ctx,"admin")==null && Controller.read(ctx,"sync")==null);
            ctx.matched=false;
            check(Controller.read(ctx,"probeSnapshot")==null);
            ctx.matched=true;
            ctx.provider.packageName="other.owner";
            check(Controller.read(ctx,"probeLive")==null);
            check(ctx.calls==3);
            ctx.provider.packageName="top.kyarurat.signallab";
            ctx.denied=true;
            check(Controller.read(ctx,"probeStatus")==null);
        }
        System.out.println("PASS "+checks+" checks for profile sources, slot limits and read-only provider calls from both probes");
    }
}

class ProviderInfo {String packageName="top.kyarurat.signallab";}
class Bundle {}
class Uri {
    static Uri parse(String value){
        if(!value.equals("content://top.kyarurat.signallab.control/session"))throw new AssertionError();
        return new Uri();
    }
    String getAuthority(){return "top.kyarurat.signallab.control";}
}
class PackageManager {
    static final int SIGNATURE_MATCH=0;
    final ProviderInfo provider=new ProviderInfo();
    boolean matched=true;
    String lastCaller;
    ProviderInfo resolveContentProvider(String name,int flags){
        return "top.kyarurat.signallab.control".equals(name)?provider:null;
    }
    int checkSignatures(String caller,String target){
        lastCaller=caller;
        return matched && target.equals("top.kyarurat.signallab")?SIGNATURE_MATCH:-1;
    }
}
class Context extends PackageManager {
    private final String name;
    final Bundle data=new Bundle();
    boolean denied;
    int calls;
    Context(String name){this.name=name;}
    String getPackageName(){return name;}
    PackageManager getPackageManager(){return this;}
    Context getContentResolver(){return this;}
    Bundle call(Uri uri,String method,String arg,Bundle extras){
        calls++;
        if(denied)throw new SecurityException();
        return data;
    }
}
