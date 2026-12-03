package tw.triplelink.boost;
import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import android.provider.Settings;
import android.view.View;
import android.widget.*;
public final class MainActivity extends Activity {
    private final Handler h=new Handler(Looper.getMainLooper());
    private TextView status,channels,metrics,automatic;
    private boolean visible;
    private LinearLayout root;
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private TextView label(String s,int size,int color){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);v.setPadding(0,dp(8),0,dp(8));root.addView(v);return v;}
    private void button(String s,View.OnClickListener l){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setOnClickListener(l);root.addView(b);}
    private Intent command(String action){return new Intent(this,BondService.class).setAction(action);}
    private void send(String action){startForegroundService(command(action));}
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);ScrollView scroll=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20),dp(18),dp(20),dp(25));root.setBackgroundColor(0xfff3f7fa);scroll.addView(root);setContentView(scroll);
        label("TRIPLE LINK",30,0xff10243b);label("雙 SIM 4G/5G ＋ 雙 Wi-Fi ｜ 免 VPN",16,0xff47637a);
        status=label(BondService.status,19,0xff16695f);channels=label(BondService.channels,16,0xff10243b);metrics=label(BondService.metrics,15,0xff314a61);automatic=label("",14,0xff47637a);
        button("啟用四路網路維持＋開機自動啟動",v->enable());
        button("雙 SIM 網路診斷",v->startActivity(new Intent(this,SimDiagnosticsActivity.class)));
        button("SIM 卡與行動數據設定",v->openSettings(Settings.ACTION_DATA_ROAMING_SETTINGS));
        button("Wi-Fi／原廠網路加速設定",v->openSettings(Settings.ACTION_WIFI_SETTINGS));
        button("四路獨立／並行網路速度測試",v->startActivity(new Intent(this,SpeedTestActivity.class)));
        button("停止服務及 App 自動啟動",v->{BondService.setAuto(this,false);stopService(command("stop"));});
        label("版本 0.6.0 · 免 VPN",14,0xff47637a);
        label("首次允許電話狀態、附近 Wi-Fi 裝置及通知。請在 HyperOS 網路加速功能啟用雙 WLAN 與行動數據加速，並允許本 App 開機自啟及背景執行。",14,0xff47637a);
        label("本 App 不建立 VPN、不攔截封包、不需要遠端伺服器。可維持及直接測試系統提供的四條獨立網路。其他 App 的流量由 HyperOS 決定；不能強制所有 App 四路聚合，也不保證速度相加。雙卡若無法獨立上網，只會顯示實際可用路徑，不切換預設數據 SIM。",14,0xff47637a);
        label("行動數據與電池使用量可能增加。測速只在手動操作時執行。",13,0xff805526);
        if(BondService.autoEnabled(this))send("auto");
    }
    private void openSettings(String action){try{startActivity(new Intent(action));}catch(RuntimeException e){startActivity(new Intent(Settings.ACTION_SETTINGS));}}
    private void enable(){java.util.ArrayList<String> needed=new java.util.ArrayList<>();if(checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)!=PackageManager.PERMISSION_GRANTED)needed.add(Manifest.permission.NEARBY_WIFI_DEVICES);if(checkSelfPermission(Manifest.permission.READ_PHONE_STATE)!=PackageManager.PERMISSION_GRANTED)needed.add(Manifest.permission.READ_PHONE_STATE);if(!needed.isEmpty()){requestPermissions(needed.toArray(new String[0]),10);return;}connect();}
    private void connect(){BondService.setAuto(this,true);send("enable");if(checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},4);}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==10)connect();}
    private final Runnable update=new Runnable(){public void run(){if(!visible)return;status.setText(BondService.status);channels.setText(BondService.channels);metrics.setText(BondService.metrics);automatic.setText("App 開機自動啟動："+(BondService.autoEnabled(MainActivity.this)?"已設定":"未設定"));h.postDelayed(this,900);}};
    @Override protected void onResume(){super.onResume();visible=true;h.post(update);}
    @Override protected void onPause(){super.onPause();visible=false;h.removeCallbacks(update);}
}
