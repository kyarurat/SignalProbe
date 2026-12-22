package top.kyarurat.signalprobe;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;

/** The controller verifies the calling UID and its current scope on every request. */
final class Controller {
    private static final String LAB="top.kyarurat.signallab";
    private static final Uri SESSION=Uri.parse("content://"+LAB+".control/session");
    private Controller(){}

    static Bundle read(Context context,String method){
        if(!"probeStatus".equals(method) && !"probeSnapshot".equals(method) && !"probeLive".equals(method))
            return null;
        try{
            PackageManager pm=context.getPackageManager();
            ProviderInfo provider=pm.resolveContentProvider(SESSION.getAuthority(),0);
            if(provider==null || !LAB.equals(provider.packageName) ||
                    pm.checkSignatures(context.getPackageName(),LAB)!=PackageManager.SIGNATURE_MATCH)return null;
            return context.getContentResolver().call(SESSION,method,null,null);
        }catch(RuntimeException unavailable){
            return null;
        }
    }
}
