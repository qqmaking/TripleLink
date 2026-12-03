package tw.triplelink.boost;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.VpnService;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.*;

public final class MainActivity extends Activity {
    private final Handler h = new Handler();
    private TextView status, channels, metrics;
    private EditText host, port, token;
    private Spinner policy;
    private boolean visible;
    private final Runnable update = new Runnable(){public void run(){if(!visible)return; status.setText(BondService.status); channels.setText(BondService.channels); metrics.setText(BondService.metrics); h.postDelayed(this, 900);}};
    private LinearLayout root;
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private TextView label(String text, int size, int color){TextView v=new TextView(this);v.setText(text);v.setTextSize(size);v.setTextColor(color);v.setPadding(0,dp(8),0,dp(8));root.addView(v);return v;}
    private EditText entry(String hint,int type){EditText e=new EditText(this); e.setHint(hint);e.setSingleLine(true);e.setInputType(type);root.addView(e);return e;}
    private void button(String title, View.OnClickListener l){Button b=new Button(this);b.setText(title);b.setAllCaps(false);b.setOnClickListener(l);root.addView(b);}
    @Override public void onCreate(Bundle b){super.onCreate(b); ScrollView scroll=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(20),dp(18),dp(20),dp(25));root.setBackgroundColor(0xfff3f7fa);scroll.addView(root);setContentView(scroll);
        label("TRIPLE LINK",30,0xff10243b);label("4G / 5G + Wi-Fi 1 + Wi-Fi 2",16,0xff47637a);
        status=label(BondService.status,18,0xff16695f);channels=label(BondService.channels,16,0xff10243b);metrics=label(BondService.metrics,15,0xff314a61);
        button("啟動三路偵測（會啟用行動數據）",v->send("monitor"));
        button("Wi-Fi 設定／開啟雙 WLAN",v->startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        button("網路速度測試｜下載 / 上傳 / 延遲",v->startActivity(new Intent(this,SpeedTestActivity.class)));
        label("全手機 VPN 聚合 · 實驗版",21,0xff10243b);label("需要自有 TLS 聚合伺服器。未部署前，只能測試連線。啟動 VPN 後 IPv6 不支援；可能增加數據與耗電。",14,0xff47637a);
        host=entry("伺服器網域（TLS 憑證名稱）",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        host.setText(getPreferences(0).getString("host",""));port=entry("連接埠",InputType.TYPE_CLASS_NUMBER);port.setText(getPreferences(0).getString("port","4433"));
        token=entry("伺服器存取金鑰",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        policy=new Spinner(this);policy.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"並行模式（多路傳輸）","備援上傳（優先第一條）"}));root.addView(policy);
        button("啟動全手機 VPN 聚合",v->prepareVpn());button("停止全部服務",v->stopService(new Intent(this,BondService.class)));
        label("版本 0.2.0-alpha｜只顯示系統提供的實際網路。Wi-Fi 雙連線必須由手機系統啟用，並且具備獨立網際網路連線。",13,0xff47637a);
        if(checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},4);
    }
    private Intent command(String action){return new Intent(this,BondService.class).setAction(action);}
    private void send(String action){startForegroundService(command(action));}
    private void prepareVpn(){String name=host.getText().toString().trim();int p;try{p=Integer.parseInt(port.getText().toString());}catch(Exception ex){p=0;}
        if(!name.matches("[A-Za-z0-9.-]{1,253}")||p<1||p>65535||token.getText().toString().length()<24){Toast.makeText(this,"請輸入有效的網域、連接埠及至少 24 字元金鑰",Toast.LENGTH_LONG).show();return;}
        Intent i=VpnService.prepare(this);if(i!=null)startActivityForResult(i,2);else connect();}
    @Override protected void onActivityResult(int r,int c,Intent d){super.onActivityResult(r,c,d);if(r==2&&c==RESULT_OK)connect();}
    private void connect(){getPreferences(0).edit().putString("host",host.getText().toString().trim()).putString("port",port.getText().toString()).apply();startForegroundService(command("vpn").putExtra("host",host.getText().toString().trim()).putExtra("port",Integer.parseInt(port.getText().toString())).putExtra("token",token.getText().toString()).putExtra("parallel",policy.getSelectedItemPosition()==0));}
    @Override protected void onResume(){super.onResume();visible=true;h.post(update);}
    @Override protected void onPause(){visible=false;h.removeCallbacks(update);super.onPause();}
}
