package tw.triplelink.boost;
import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public final class BondService extends Service {
    public static volatile String status="尚未啟動",channels="等待網路偵測",metrics="尚無獨立連線實測";
    public static volatile String speedStatus="尚未測速",speedResults="";
    public static volatile boolean speedRunning=false;
    private static final String PREFS="triplelink_local";
    private ConnectivityManager cm;
    private final ScheduledExecutorService clock=Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService pool=Executors.newCachedThreadPool();
    private ConnectivityManager.NetworkCallback cellular;
    private final Map<Integer,SimRequest> simRequests=new HashMap<>();
    private volatile Map<Integer,Integer> simSlots=Map.of();
    private volatile String simState="等待雙 SIM 權限與偵測";
    private long nextSimRequest;
    private final Map<Integer,ConnectivityManager.NetworkCallback> wifiRequests=new HashMap<>();
    private long nextWifiRequest;
    private volatile boolean running,testing;
    private volatile long lastVerified;
    private volatile SpeedTestEngine.Control speedControl;
    private volatile String testResult="尚無獨立連線實測";
    static boolean autoEnabled(Context c){return c.createDeviceProtectedStorageContext().getSharedPreferences(PREFS,MODE_PRIVATE).getBoolean("enabled",false);}
    static void setAuto(Context c,boolean enabled){c.createDeviceProtectedStorageContext().getSharedPreferences(PREFS,MODE_PRIVATE).edit().putBoolean("enabled",enabled).apply();}
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){super.onCreate();cm=getSystemService(ConnectivityManager.class);getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("triple","四路網路維持",NotificationManager.IMPORTANCE_LOW));}
    @Override public int onStartCommand(Intent i,int flags,int id){
        String action=i==null?null:i.getAction();
        if("stop".equals(action)){setAuto(this,false);stopSelf();return START_NOT_STICKY;}
        if(action==null&&!autoEnabled(this)){stopSelf();return START_NOT_STICKY;}
        Notification n=new Notification.Builder(this,"triple").setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("TripleLink · 免 VPN").setContentText("維持可用網路；其他 App 流量由原廠系統分配").setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE))
            .addAction(new Notification.Action.Builder(null,"停止",PendingIntent.getService(this,1,new Intent(this,BondService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)).build()).build();
        if(Build.VERSION.SDK_INT>=34)startForeground(1,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(1,n);
        if("enable".equals(action))setAuto(this,true);
        if(!running){running=true;clock.scheduleWithFixedDelay(()->{try{refresh();}catch(RuntimeException ex){status="網路偵測錯誤："+ex.getClass().getSimpleName();}},0,2,TimeUnit.SECONDS);}
        if("speed_cancel".equals(action)){SpeedTestEngine.Control c=speedControl;if(c!=null){speedStatus="正在取消測速";c.cancel();}}
        if(("test".equals(action)||"speed_individual".equals(action)||"speed_parallel".equals(action)||"speed_default".equals(action))&&!testing){
            testing=true;speedRunning=true;speedStatus="準備測速";speedResults="";
            SpeedTestEngine.Control c=new SpeedTestEngine.Control();speedControl=c;
            boolean standard=i.getBooleanExtra("standard",false);pool.execute(()->runSpeedTest(action,standard,c));
        }
        return autoEnabled(this)?START_STICKY:START_NOT_STICKY;
    }
    private synchronized void requestCell(){
        if(cellular!=null)return;
        try{
            cellular=new ConnectivityManager.NetworkCallback(){};
            cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),cellular);
        }catch(RuntimeException ex){cellular=null;status="行動網路請求失敗，仍使用其他可用網路";}
    }
    // A successful subscription-specific NetworkRequest callback is our
    // association evidence; privileged NetworkCapabilities subscription IDs
    // are not available to a normal app.
    private final class SimRequest extends ConnectivityManager.NetworkCallback {
        final int subId; volatile Network network; volatile boolean unavailable;
        SimRequest(int id){subId=id;}
        @Override public void onAvailable(Network n){network=n;unavailable=false;}
        @Override public void onLost(Network n){if(Objects.equals(network,n))network=null;}
        @Override public void onUnavailable(){network=null;unavailable=true;}
    }
    private synchronized void updateSimRequests(){
        if(!running)return;
        long now=SystemClock.elapsedRealtime();
        if(now<nextSimRequest)return;
        nextSimRequest=now+15000;
        Map<Integer,Integer> active=new LinkedHashMap<>();
        boolean readable=false;
        try{
            SubscriptionManager sm=getSystemService(SubscriptionManager.class);
            List<SubscriptionInfo> infos=sm==null?null:sm.getActiveSubscriptionInfoList();
            readable=sm!=null;
            if(infos!=null)for(SubscriptionInfo i:infos){
                int slot=i.getSimSlotIndex();
                if(slot>=0&&slot<2&&active.size()<2&&!active.containsValue(slot))
                    active.put(i.getSubscriptionId(),slot);
            }
        }catch(RuntimeException e){simState="未取得電話狀態權限，僅維持一般行動網路";}
        simSlots=Map.copyOf(active);
        Iterator<Map.Entry<Integer,SimRequest>> it=simRequests.entrySet().iterator();
        while(it.hasNext()){
            Map.Entry<Integer,SimRequest> e=it.next();
            if(!active.containsKey(e.getKey())||e.getValue().unavailable){
                try{cm.unregisterNetworkCallback(e.getValue());}catch(RuntimeException ignored){}
                it.remove();
            }
        }
        // Keep a generic request for fallback. Never modify the preferred
        // data subscription, enable disabled mobile data, or request hidden APNs.
        requestCell();
        for(int id:active.keySet()){
            if(simRequests.containsKey(id))continue;
            try{
                SimRequest cb=new SimRequest(id);
                NetworkRequest req=new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(new TelephonyNetworkSpecifier.Builder().setSubscriptionId(id).build())
                    .build();
                cm.requestNetwork(req,cb,12000);
                simRequests.put(id,cb);
            }catch(RuntimeException ignored){}
        }
        if(readable)simState=active.size()+" 張有效 SIM；雙卡數據需系統允許";
    }
    private synchronized void clearSimRequests(){
        for(SimRequest cb:simRequests.values())try{cm.unregisterNetworkCallback(cb);}catch(RuntimeException ignored){}
        simRequests.clear();simSlots=Map.of();
    }
    private record Link(Network n,String label,int estimate,int simSlot){
        String key(){return Long.toString(n.getNetworkHandle());}
    }
    private synchronized List<Link> links(){
        List<Link> list=new ArrayList<>();
        Set<String> interfaces=new HashSet<>();Set<Network> used=new HashSet<>();
        Set<Integer> usedSlots=new HashSet<>();
        Map<Network,Set<Integer>> mapping=new HashMap<>();
        for(Map.Entry<Integer,SimRequest> e:simRequests.entrySet()){
            Network n=e.getValue().network;Integer slot=simSlots.get(e.getKey());
            if(n!=null&&slot!=null)mapping.computeIfAbsent(n,k->new HashSet<>()).add(slot);
        }
        Network[] networks=cm.getAllNetworks();
        Arrays.sort(networks,Comparator.comparingLong(Network::getNetworkHandle));
        int wifi=0,cell=0;
        // Known subscription-specific routes first; unknown cell routes only
        // serve as a single fallback, never a fabricated second SIM.
        for(int pass=0;pass<2;pass++)for(Network n:networks){
            if(used.contains(n))continue;
            NetworkCapabilities c=cm.getNetworkCapabilities(n);LinkProperties lp=cm.getLinkProperties(n);
            if(c==null||lp==null||lp.getInterfaceName()==null
                ||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                ||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED))continue;
            String iface=lp.getInterfaceName();
            if(interfaces.contains(iface))continue;
            String label;int slot=-1;
            if(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)){
                if(pass!=0||wifi>=2)continue;
                label="Wi-Fi "+(wifi+1);
                if(c.getTransportInfo() instanceof WifiInfo w&&w.getFrequency()>0)label+=" · "+w.getFrequency()+" MHz";
                wifi++;
            }else if(c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)){
                Set<Integer> match=mapping.get(n);
                if(pass==0){
                    if(cell>=2||match==null||match.size()!=1)continue;
                    slot=match.iterator().next();if(!usedSlots.add(slot))continue;
                    label="SIM "+(slot+1)+" · 4G/5G";
                }else{
                    if(cell!=0)continue;
                    label="行動網路 · SIM 尚未確認";
                }
                cell++;
            }else continue;
            used.add(n);interfaces.add(iface);
            list.add(new Link(n,label+" ["+iface+"]",c.getLinkDownstreamBandwidthKbps(),slot));
        }
        return list;
    }
    private synchronized void requestDualIfEnabled(){
        if(!running)return;
        try{
            WifiManager wm=getSystemService(WifiManager.class);
            boolean enabled=wm.isStaConcurrencyForMultiInternetSupported()&&wm.getStaConcurrencyForMultiInternetMode()!=0;
            if(!enabled){clearDualRequests();return;}
            long now=SystemClock.elapsedRealtime();
            if(now<nextWifiRequest)return;
            nextWifiRequest=now+20000;
            for(int band:new int[]{ScanResult.WIFI_BAND_24_GHZ,ScanResult.WIFI_BAND_5_GHZ}){
                if(wifiRequests.containsKey(band))continue;
                try{
                    ConnectivityManager.NetworkCallback cb=new ConnectivityManager.NetworkCallback(){};
                    WifiNetworkSpecifier spec=new WifiNetworkSpecifier.Builder().setBand(band).build();
                    cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build(),cb);
                    wifiRequests.put(band,cb);
                }catch(RuntimeException ignored){}
            }
        }catch(RuntimeException ignored){}
    }
    private synchronized void clearDualRequests(){
        for(ConnectivityManager.NetworkCallback cb:wifiRequests.values())try{cm.unregisterNetworkCallback(cb);}catch(RuntimeException ignored){}
        wifiRequests.clear();
    }

    private void refresh(){
        if(!running)return;
        updateSimRequests();requestDualIfEnabled();
        List<Link> found=links();Network current=cm.getActiveNetwork();
        StringBuilder b=new StringBuilder();
        for(Link l:found)b.append(l.label()).append("｜系統已驗證上網").append(Objects.equals(current,l.n())?"（系統預設）":"").append('\n');
        try{WifiManager wm=getSystemService(WifiManager.class);b.append("雙 Wi-Fi 系統能力：").append(wm.isStaConcurrencyForMultiInternetSupported()?"支援":"未回報支援").append(" / 模式：").append(wm.getStaConcurrencyForMultiInternetMode()==0?"未啟用":"已啟用");}catch(RuntimeException ex){b.append("雙 Wi-Fi 能力未能讀取");}
        for(int slot=0;slot<2;slot++){
            final int s=slot;
            boolean matched=found.stream().anyMatch(l->l.simSlot()==s);
            if(!matched)b.append("\nSIM ").append(slot+1).append(simSlots.containsValue(slot)?"：未確認獨立上網":"：未偵測／未授權");
        }
        b.append("\n").append(simState);
        channels=found.size()+" / 4 條可用網路\n"+b;
        status=isVpn(current)?"偵測到其他 VPN（本 App 未啟用 VPN）":"免 VPN 網路維持中 · "+found.size()+"/4 條可用網路";
        metrics=testResult+(lastVerified>0?"\n上次測試："+new java.text.SimpleDateFormat("HH:mm:ss",Locale.ROOT).format(new Date(lastVerified)):"")+"\n其他 App 的各路流量由系統控制，無法從本 App 驗證。";
    }
    private record TestRoute(Network network,String label){}
    private boolean isVpn(Network n){NetworkCapabilities c=n==null?null:cm.getNetworkCapabilities(n);return c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_VPN);}
    private void runSpeedTest(String mode,boolean standard,SpeedTestEngine.Control control){
        try{
            if(!running||control.isCancelled())return;
            SpeedTestEngine.Plan plan=standard?SpeedTestEngine.Plan.standard():SpeedTestEngine.Plan.quick();
            boolean defaultMode="speed_default".equals(mode), concurrent="speed_parallel".equals(mode)||"test".equals(mode);
            Network current=cm.getActiveNetwork();List<TestRoute> targets=new ArrayList<>();
            String title;
            if(defaultMode){
                if(current==null){speedStatus="沒有預設網路";return;}
                title=isVpn(current)?"系統預設網路（另有 VPN）":"系統預設網路實測（原廠調度）";
                targets.add(new TestRoute(current,title));
            }else{
                if(isVpn(current)){speedStatus="偵測到其他 VPN，請先關閉以確保測試正確";return;}
                // Wait briefly for requested cellular/dual WLAN links to become available.
                for(int wait=0;wait<15&&links().size()<4&&!control.isCancelled();wait++){
                    speedStatus="等待各網路驗證（"+links().size()+"/4）";Thread.sleep(1000);
                }
                for(Link l:links())targets.add(new TestRoute(l.n,l.label));
                if(targets.isEmpty()){speedStatus="沒有已驗證可上網的獨立網路";return;}
                title=(concurrent?"各路同時測試":"各路依序測試")+"｜偵測到 "+targets.size()+"/4 路（各路直接上網）";
            }
            DownloadOverlap overlap=new DownloadOverlap();
            Map<String,String> stage=new ConcurrentHashMap<>();Map<String,SpeedTestEngine.Result> results=new ConcurrentHashMap<>();
            Runnable publish=()->{
                StringBuilder out=new StringBuilder(title).append('\n');
                for(TestRoute r:targets){SpeedTestEngine.Result result=results.get(r.label);out.append("\n").append(result==null?r.label+"｜"+stage.getOrDefault(r.label,"等待"):result.render()).append('\n');}
                speedResults=out.toString();
            };
            publish.run();speedStatus="測速進行中";
            List<Future<?>> tasks=new ArrayList<>();
            for(TestRoute r:targets){
                Runnable job=()->{
                    if(control.isCancelled())return;
                    SpeedTestEngine engine=new SpeedTestEngine(url->(HttpURLConnection)r.network.openConnection(url),control, bytes->overlap.record(r.label,bytes,System.nanoTime()));
                    SpeedTestEngine.Result result=engine.measure(r.label,plan,p->{stage.put(r.label,p);publish.run();});
                    results.put(r.label,result);publish.run();
                };
                if(concurrent)tasks.add(pool.submit(job));else job.run();
            }
            for(Future<?> task:tasks)task.get();
            publish.run();
            if(defaultMode){
                Network after=cm.getActiveNetwork();
                if(!Objects.equals(current,after)||cm.getNetworkCapabilities(current)==null){
                    speedResults+="\n警告：測試期間預設網路變動或失效，請重新測試。";
                }
            }
            if(concurrent&&!control.isCancelled()){
                Set<String> completed=new HashSet<>();
                for(Map.Entry<String,SpeedTestEngine.Result> e:results.entrySet())
                    if(e.getValue().download().ok())completed.add(e.getKey());
                DownloadOverlap.Summary simultaneous=overlap.summarize(completed);
                speedResults+="\n同一秒內下載讀取有進展（已完成下載路徑）：最多 "+simultaneous.maxRoutes()+"/4 路";
                speedResults+="\nSIM 1＋SIM 2 同秒有下載資料："+(simultaneous.bothSims()?"已觀察到":"未觀察到");
                speedResults+="\n此為 App 層時間窗觀察，不等同無線電封包完全同時、單一連線速度加總或全手機聚合。";
            }
            long finished=results.values().stream().filter(r->r.download().ok()&&r.upload().ok()).count();
            speedStatus=control.isCancelled()?"已取消（保留已取得結果）":finished==targets.size()?"測速完成":"測速結束（部分項目失敗）";
            testResult=speedStatus+"｜成功完成下載及上傳："+finished+"/"+targets.size()+" 路"; lastVerified=System.currentTimeMillis();
        }catch(InterruptedException ex){Thread.currentThread().interrupt();speedStatus="測速已中止";}
        catch(Exception ex){speedStatus="測速未完成："+ex.getClass().getSimpleName();}
        finally{control.close();if(speedControl==control){speedControl=null;testing=false;speedRunning=false;}}
    }


    @Override public void onDestroy(){running=false;SpeedTestEngine.Control c=speedControl;if(c!=null)c.cancel();clock.shutdownNow();clearSimRequests();clearDualRequests();if(cellular!=null)try{cm.unregisterNetworkCallback(cellular);}catch(RuntimeException ignored){}pool.shutdownNow();status="已停止";channels="等待重新啟動";metrics="服務已停止";stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();}
}
