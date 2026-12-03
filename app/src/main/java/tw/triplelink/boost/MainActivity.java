package tw.triplelink.boost;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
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
        super.onCreate(saved);
        ScrollView scroll=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20),dp(18),dp(20),dp(25));root.setBackgroundColor(0xfff3f7fa);scroll.addView(root);setContentView(scroll);
        label("TRIPLE LINK",30,0xff10243b);
        label("4G / 5G ＋ 雙 Wi-Fi ｜ 本機多路分流",16,0xff47637a);
        status=label(BondService.status,19,0xff16695f);
        channels=label(BondService.channels,16,0xff10243b);
        metrics=label(BondService.metrics,15,0xff314a61);
        automatic=label("",14,0xff47637a);
        button("啟用三路分流 ＋ 開機自動啟動",v->enable());
        button("系統 VPN 設定（開啟一律開啟 VPN）",v->openSettings("android.settings.VPN_SETTINGS"));
        button("Wi-Fi 設定（啟用雙 WLAN）",v->openSettings(Settings.ACTION_WIFI_SETTINGS));
        button("網路速度測試｜下載 / 上傳 / 延遲",v->startActivity(new Intent(this,SpeedTestActivity.class)));
        button("只偵測可用網路",v->send("monitor"));
        button("停止分流與 App 自動啟動",v->{
            BondService.setAuto(this,false);stopService(command("stop"));
            Toast.makeText(this,"若系統仍設為一律開啟 VPN，請同時在 VPN 設定關閉。",Toast.LENGTH_LONG).show();
        });
        label("版本 0.3.0 · 本機多路分流",14,0xff47637a);
        label("使用方式",21,0xff10243b);
        label("首次允許 Android VPN 與附近 Wi-Fi 裝置權限。小米／Redmi 的雙 WLAN 必須由系統網路加速設定啟用。建議同時開啟「一律開啟 VPN」，允許自啟及背景執行，讓重開機後恢復服務。",14,0xff47637a);
        label("不需遠端伺服器。不同 TCP 連線及 UDP 工作階段輪流使用實際可用路徑，同一條連線固定於同一網路；不宣稱單一連線頻寬相加。DNS 使用 Cloudflare。此模式不提供遠端 VPN 的加密隧道或隱藏 IP。",14,0xff47637a);
        label("行動數據及耗電可能增加。網路可用數依硬體、韌體與網路而異。所有路徑消失時解除本機 VPN 並自動重試；若系統設有 VPN 封鎖模式，系統仍可能暫停上網。",13,0xff805526);
        if(BondService.autoEnabled(this)&&VpnService.prepare(this)==null)send("auto");
    }
    private void openSettings(String action){try{startActivity(new Intent(action));}catch(RuntimeException ex){startActivity(new Intent(Settings.ACTION_SETTINGS));}}
    private void enable(){
        if(checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.NEARBY_WIFI_DEVICES},10);return;
        }
        prepareVpn();
    }
    private void prepareVpn(){
        Intent i=VpnService.prepare(this);if(i!=null)startActivityForResult(i,2);else connect();
    }
    private void connect(){
        BondService.setAuto(this,true);send("local");
        if(checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},4);
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==10)prepareVpn();}
    @Override protected void onActivityResult(int r,int c,Intent d){super.onActivityResult(r,c,d);if(r==2&&c==RESULT_OK)connect();}
    private final Runnable update=new Runnable(){public void run(){if(!visible)return;status.setText(BondService.status);channels.setText(BondService.channels);metrics.setText(BondService.metrics);automatic.setText("App 開機自動啟動："+(BondService.autoEnabled(MainActivity.this)?"已設定":"未設定"));h.postDelayed(this,900);}};
    @Override protected void onResume(){super.onResume();visible=true;h.post(update);}
    @Override protected void onPause(){visible=false;h.removeCallbacks(update);super.onPause();}
}
