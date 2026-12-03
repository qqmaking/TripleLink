package tw.triplelink.boost;
import android.app.Activity;
import android.content.Intent;
import android.os.*;
import android.provider.Settings;
import android.view.View;
import android.widget.*;

public final class SimDiagnosticsActivity extends Activity {
    private final Handler h=new Handler(Looper.getMainLooper());
    private TextView report;
    private boolean visible;
    private LinearLayout root;
    private int dp(int x){return (int)(x*getResources().getDisplayMetrics().density+.5f);}
    private void label(String text,int size){TextView t=new TextView(this);t.setText(text);t.setTextSize(size);t.setTextColor(0xff10243b);t.setPadding(0,dp(8),0,dp(8));root.addView(t);}
    private void button(String text,View.OnClickListener l){Button b=new Button(this);b.setText(text);b.setAllCaps(false);root.addView(b);b.setOnClickListener(l);}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);ScrollView scroll=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(20),dp(18),dp(20),dp(24));root.setBackgroundColor(0xfff3f7fa);scroll.addView(root);setContentView(scroll);
        label("雙 SIM · 系統診斷",24);
        label("即時顯示電話網路政策與主動、被動連線請求結果。重新申請不會修改預設上網卡或 APN。",14);
        report=new TextView(this);report.setTextSize(16);report.setTextColor(0xff10243b);report.setTextIsSelectable(true);root.addView(report);
        button("重新申請雙 SIM 網路",v->{if(!BondService.speedRunning)startForegroundService(new Intent(this,BondService.class).setAction("retry"));else Toast.makeText(this,"請先完成測速",Toast.LENGTH_SHORT).show();});
        button("開啟 SIM 行動網路設定",v->{try{startActivity(new Intent(Settings.ACTION_DATA_ROAMING_SETTINGS));}catch(RuntimeException e){startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));}});
        label("若兩張 SIM 均可單獨上網，但永遠只有預設卡取得獨立網路，可能是韌體、數據機或電信商限制。若系統提供雙卡數據並發開關，請手動啟用；自動切換數據卡不等於雙卡並行。",14);
        button("返回",v->finish());
    }
    private final Runnable refresh=new Runnable(){public void run(){if(!visible)return;report.setText(BondService.simDiagnostics);h.postDelayed(this,1000);}};
    @Override protected void onResume(){super.onResume();visible=true;h.post(refresh);}
    @Override protected void onPause(){visible=false;h.removeCallbacks(refresh);super.onPause();}
}
