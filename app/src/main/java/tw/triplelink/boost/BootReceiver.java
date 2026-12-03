package tw.triplelink.boost;

import android.content.*;
import android.net.VpnService;

/** The user must have launched the app and approved Android's VPN dialog once. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent i){
        String action=i.getAction();
        if(!Intent.ACTION_BOOT_COMPLETED.equals(action)&&!Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)&&!Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))return;
        if(!BondService.autoEnabled(c))return;
        try{
            if(VpnService.prepare(c)==null)
                c.startForegroundService(new Intent(c,BondService.class).setAction("auto"));
        }catch(RuntimeException ignored){ /* OEM background restrictions; system always-on VPN is the recommended route. */ }
    }
}
