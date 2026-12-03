package tw.triplelink.boost;

import android.content.*;


/** Starts the user-enabled network monitor at boot. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent i){
        String action=i.getAction();
        if(!Intent.ACTION_BOOT_COMPLETED.equals(action)&&!Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)&&!Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))return;
        if(!BondService.autoEnabled(c))return;
        try{
            c.startForegroundService(new Intent(c,BondService.class).setAction("auto"));
        }catch(RuntimeException ignored){ /* OEM background restrictions; allow the manufacturer's background autostart permission. */ }
    }
}
