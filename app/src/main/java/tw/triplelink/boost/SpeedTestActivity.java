package tw.triplelink.boost;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;

/** Separate speed test screen; work is hosted by the foreground network service. */
public final class SpeedTestActivity extends Activity {
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private TextView channels,status,results;
    private ProgressBar busy;
    private RadioGroup plan;
    private Button cancel;
    private final List<Button> startButtons=new ArrayList<>();
    private boolean visible;
    private int dp(int x){return (int)(getResources().getDisplayMetrics().density*x+.5f);}
    private TextView label(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(8),0,dp(8));root.addView(t);return t;}
    private Button button(String s,View.OnClickListener click){Button b=new Button(this);b.setAllCaps(false);b.setText(s);b.setOnClickListener(click);root.addView(b);return b;}
    private void run(String action){boolean standard=plan.getCheckedRadioButtonId()==2;startForegroundService(new Intent(this,BondService.class).setAction(action).putExtra("standard",standard));}
    @Override public void onCreate(Bundle saved){super.onCreate(saved);
        ScrollView scroll=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(20),dp(16),dp(20),dp(24));root.setBackgroundColor(0xfff3f7fa);scroll.addView(root);setContentView(scroll);
        button("返回網路控制面板",v->finish());label("網路速度測試",28,0xff10243b);label("Cloudflare HTTPS 實際傳輸｜非 Wi-Fi 連線速率",14,0xff47637a);
        channels=label(BondService.channels,15,0xff10243b);
        plan=new RadioGroup(this);plan.setOrientation(RadioGroup.VERTICAL);
        RadioButton quick=new RadioButton(this);quick.setId(1);quick.setText("快速測試（每路下載 2 MB + 上傳 1 MB）");plan.addView(quick);
        RadioButton standard=new RadioButton(this);standard.setId(2);standard.setText("進階測試（每路下載 20 MB + 上傳 5 MB）");plan.addView(standard);plan.check(1);root.addView(plan);
        label("測試會使用行動數據，可能產生費用；四路進階測試最多約 100 MB 應用層資料，另有協定流量。高速網路短測可能低估峰值。",14,0xff805526);
        startButtons.add(button("測試各路獨立速度（依序）",v->run("speed_individual")));
        startButtons.add(button("測試雙 SIM ＋ 雙 Wi-Fi（並行）",v->run("speed_parallel")));
        startButtons.add(button("實測系統預設網路速度",v->run("speed_default")));
        cancel=button("取消測速",v->startForegroundService(new Intent(this,BondService.class).setAction("speed_cancel")));
        label("測試結果",21,0xff10243b);busy=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);busy.setIndeterminate(true);root.addView(busy);status=label(BondService.speedStatus,16,0xff16695f);results=label(BondService.speedResults,16,0xff10243b);results.setTextIsSelectable(true);
        label("延遲為 HTTPS 首回應時間中位數（含可能的連線建立）；抖動為相鄰成功取樣差值平均。並非 ICMP Ping；不宣稱為封包遺失率。各路獨立結果不可相加當成單一連線速度。本 App 不建立 VPN；各路測試透過獨立 Android Network 直接發送 HTTPS 請求。",13,0xff47637a);
    }
    private final Runnable update=new Runnable(){@Override public void run(){if(!visible)return;boolean active=BondService.speedRunning;channels.setText(BondService.channels);status.setText(BondService.speedStatus);results.setText(BondService.speedResults);busy.setVisibility(active?View.VISIBLE:View.GONE);cancel.setEnabled(active);for(Button b:startButtons)b.setEnabled(!active);for(int i=0;i<plan.getChildCount();i++)plan.getChildAt(i).setEnabled(!active);handler.postDelayed(this,250);}};
    @Override protected void onResume(){super.onResume();visible=true;handler.post(update);}
    @Override protected void onPause(){visible=false;handler.removeCallbacks(update);super.onPause();}
}
