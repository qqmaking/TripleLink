package tw.triplelink.boost;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiNetworkSpecifier;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public final class BondService extends VpnService {
    public static volatile String status="尚未啟動",channels="等待網路偵測",metrics="尚無流量";
    public static volatile String speedStatus="尚未測速",speedResults="";
    public static volatile boolean speedRunning=false;
    private static final String PREFS="triplelink_local";
    private static final int MTU=1500;
    private ConnectivityManager cm;
    private final ScheduledExecutorService clock=Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService pool=Executors.newCachedThreadPool();
    private ConnectivityManager.NetworkCallback cellular;
    private final Map<Integer,ConnectivityManager.NetworkCallback> wifiRequests=new HashMap<>();
    private long nextWifiRequest,nextTunnelRetry;
    private volatile boolean running,requested,testing;
    private volatile SpeedTestEngine.Control speedControl;
    private volatile String testResult="尚無測速";
    private volatile List<LocalFlowProxy.Route> routes=List.of();
    private volatile LocalFlowProxy proxy;
    private volatile ParcelFileDescriptor tun;
    private boolean nativeStarted;
    private File configFile;
    private Network[] lastUnderlying=new Network[0];

    static boolean autoEnabled(Context c){return c.createDeviceProtectedStorageContext().getSharedPreferences(PREFS,MODE_PRIVATE).getBoolean("enabled",false);}
    static void setAuto(Context c,boolean enabled){c.createDeviceProtectedStorageContext().getSharedPreferences(PREFS,MODE_PRIVATE).edit().putBoolean("enabled",enabled).apply();}
    @Override public void onCreate(){
        super.onCreate();
        cm=getSystemService(ConnectivityManager.class);
        File[] stale=createDeviceProtectedStorageContext().getCacheDir().listFiles((d,n)->n.startsWith("local-flow-")&&n.endsWith(".yml"));if(stale!=null)for(File f:stale)f.delete();
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("triple","三路網路分流",NotificationManager.IMPORTANCE_LOW));
    }
    @Override public int onStartCommand(Intent i,int flags,int id){
        String action=i==null?null:i.getAction();
        if("stop".equals(action)){setAuto(this,false);requested=false;stopSelf();return START_NOT_STICKY;}
        Notification n=new Notification.Builder(this,"triple").setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("TripleLink 本機網路分流").setContentText("點擊查看各路連線與實際流量").setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE))
            .addAction(new Notification.Action.Builder(null,"停止",PendingIntent.getService(this,1,new Intent(this,BondService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)).build()).build();
        if(Build.VERSION.SDK_INT>=34)startForeground(1,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(1,n);
        boolean manual="local".equals(action);
        boolean restore=action==null||"auto".equals(action)||SERVICE_INTERFACE.equals(action);
        if(manual||restore&&(autoEnabled(this)||isAlwaysOn())){
            if(prepared()){
                requested=true;
                if(manual)setAuto(this,true);
                status="啟動本機多路分流";
            }else{requested=false;status="需要首次 VPN 授權";}
        }
        if(!running){
            running=true;requestCell();
            clock.scheduleWithFixedDelay(()->{
                try{refresh();}catch(RuntimeException|LinkageError ex){status="網路服務錯誤："+ex.getClass().getSimpleName();}
            },0,1,TimeUnit.SECONDS);
        }
        if("speed_cancel".equals(action)){
            SpeedTestEngine.Control c=speedControl;
            if(c!=null){speedStatus="正在取消測速";c.cancel();}
        }
        if(("test".equals(action)||"speed_individual".equals(action)||"speed_parallel".equals(action)||"speed_default".equals(action))&&!testing){
            testing=true;speedRunning=true;speedStatus="準備測速";speedResults="";
            SpeedTestEngine.Control c=new SpeedTestEngine.Control();speedControl=c;
            boolean standard=i.getBooleanExtra("standard",false);
            pool.execute(()->runSpeedTest(action,standard,c));
        }
        return requested?START_STICKY:START_NOT_STICKY;
    }
    private boolean prepared(){try{return VpnService.prepare(this)==null;}catch(RuntimeException e){return false;}}
    private void requestCell(){
        try{
            cellular=new ConnectivityManager.NetworkCallback(){};
            cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),cellular);
        }catch(RuntimeException ex){status="行動網路請求失敗，仍使用其他可用網路";}
    }
    private record Link(Network n,String label,int estimate){
        String key(){return Long.toString(n.getNetworkHandle());}
    }
    private List<Link> links(){
        List<Link> list=new ArrayList<>();Set<String> interfaces=new HashSet<>();
        Network[] networks=cm.getAllNetworks();
        Arrays.sort(networks,Comparator.comparingLong(Network::getNetworkHandle));
        int wifi=0,cell=0;
        for(Network n:networks){
            NetworkCapabilities c=cm.getNetworkCapabilities(n);LinkProperties p=cm.getLinkProperties(n);
            if(c==null||p==null||p.getInterfaceName()==null||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))continue;
            String label;boolean isWifi=c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            if(isWifi){
                if(wifi>=2)continue;
                label="Wi-Fi "+(wifi+1);
                if(c.getTransportInfo() instanceof WifiInfo w&&w.getFrequency()>0)label+=" · "+w.getFrequency()+" MHz";
            }else if(c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)){
                if(cell>=1)continue;label="4G / 5G";
            }else continue;
            if(!interfaces.add(p.getInterfaceName()))continue;
            if(isWifi)wifi++;else cell++;
            list.add(new Link(n,label+" ["+p.getInterfaceName()+"]",c.getLinkDownstreamBandwidthKbps()));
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
    private final class Binding implements LocalFlowProxy.Route{
        final Link l;
        Binding(Link l){this.l=l;}
        public String key(){return l.key();}
        public String label(){return l.label();}
        private InetAddress[] resolveAll(LocalFlowProxy.Target t)throws IOException{
            if(t.address()!=null)return new InetAddress[]{t.address()};
            if(t.domain()==null||t.domain().isEmpty())throw new UnknownHostException();
            return l.n().getAllByName(t.domain());
        }
        private boolean permitted(InetAddress ip){return !ip.isAnyLocalAddress()&&!ip.isLoopbackAddress()&&!ip.isMulticastAddress()&&!ip.isLinkLocalAddress();}
        public InetAddress resolve(LocalFlowProxy.Target t)throws IOException{
            for(InetAddress ip:resolveAll(t))if(permitted(ip))return ip;
            throw new UnknownHostException("No usable address");
        }
        public Socket connect(LocalFlowProxy.Target t)throws IOException{
            IOException last=new IOException("No usable network");
            int attempts=0;
            for(InetAddress ip:resolveAll(t)){
                if(!permitted(ip)||attempts++>=2)continue;
                Socket s=new Socket();
                try{
                    if(!protect(s))throw new IOException("VPN protect failed");
                    l.n().bindSocket(s);
                    s.connect(new InetSocketAddress(ip,t.port()),2500);
                    return s;
                }catch(IOException|RuntimeException e){try{s.close();}catch(IOException ignored){}last=new IOException("Network connect failed",e);}
            }
            throw last;
        }
        public DatagramSocket datagram()throws IOException{
            DatagramSocket s=new DatagramSocket();
            try{
                if(!protect(s))throw new IOException("VPN protect failed");
                l.n().bindSocket(s);return s;
            }catch(IOException|RuntimeException ex){s.close();throw new IOException("UDP route binding failed",ex);}
        }
    }
    private boolean localActive(){
        try{return tun!=null&&proxy!=null&&proxy.isOpen()&&LocalTunnelEngine.TProxyIsRunning()&&!routes.isEmpty();}
        catch(LinkageError|RuntimeException ex){return false;}
    }
    private synchronized void startTunnel(List<Link> links)throws IOException{
        if(!running||!requested||links.isEmpty()||tun!=null)return;
        LocalFlowProxy next=null;ParcelFileDescriptor fd=null;File conf=null;
        try{
            next=new LocalFlowProxy(()->routes);
            conf=File.createTempFile("local-flow-",".yml",createDeviceProtectedStorageContext().getCacheDir());
            String cfg="tunnel:\n  mtu: "+MTU+"\n  ipv4: 198.18.0.1\n  ipv6: 'fd42:7472:6970::1'\n  icmp: 'off'\n"+
                "socks5:\n  address: '127.0.0.1'\n  port: "+next.port()+"\n  udp: 'udp'\n  username: '"+LocalFlowProxy.USER+"'\n  password: '"+next.password()+"'\n"+
                "misc:\n  max-session-count: 64\n  connect-timeout: 18000\n  tcp-read-write-timeout: 120000\n  udp-read-write-timeout: 120000\n  log-level: 'error'\n";
            try(FileOutputStream out=new FileOutputStream(conf)){out.write(cfg.getBytes(StandardCharsets.UTF_8));}
            Network[] underlying=links.stream().map(Link::n).toArray(Network[]::new);
            fd=new Builder().setSession("TripleLink 本機多路分流").setMtu(MTU).setBlocking(false)
                .addAddress("198.18.0.1",30).addAddress("fd42:7472:6970::1",64)
                .addRoute("0.0.0.0",0).addRoute("::",0)
                .addDnsServer("1.1.1.1").addDnsServer("1.0.0.1")
                .setMetered(true).setUnderlyingNetworks(underlying).establish();
            if(fd==null)throw new IOException("VPN permission missing");
            if(!LocalTunnelEngine.TProxyStartService(conf.getAbsolutePath(),fd.getFd()))throw new IOException("Native engine start failed");
            nativeStarted=true;configFile=conf;proxy=next;tun=fd;lastUnderlying=underlying;
        }catch(IOException|RuntimeException|LinkageError ex){
            if(nativeStarted){try{LocalTunnelEngine.TProxyStopService();}catch(RuntimeException|LinkageError ignored){}nativeStarted=false;}
            if(fd!=null)try{fd.close();}catch(IOException ignored){}
            if(next!=null)next.close();if(conf!=null)conf.delete();
            throw new IOException("本機分流啟動失敗："+ex.getClass().getSimpleName(),ex);
        }
    }
    private synchronized void closeTunnel(){
        LocalFlowProxy p=proxy;proxy=null;
        if(p!=null)p.close();
        if(nativeStarted){try{LocalTunnelEngine.TProxyStopService();}catch(RuntimeException|LinkageError ignored){}nativeStarted=false;}
        ParcelFileDescriptor fd=tun;tun=null;
        if(fd!=null)try{fd.close();}catch(IOException ignored){}
        if(configFile!=null){configFile.delete();configFile=null;}
        lastUnderlying=new Network[0];
    }
    private synchronized void refresh(){
        if(!running)return;
        requestDualIfEnabled();
        List<Link> links=links();
        List<LocalFlowProxy.Route> bound=new ArrayList<>();for(Link l:links)bound.add(new Binding(l));routes=List.copyOf(bound);
        long now=SystemClock.elapsedRealtime();
        if(!requested||links.isEmpty()){
            if(tun!=null||proxy!=null)closeTunnel();
            status=requested?"等待可上網網路；有可用路徑後自動重連":"網路偵測中（分流尚未開啟）";
        }else{
            if(tun!=null&&!localActive())closeTunnel();
            if(tun==null&&!testing&&now>=nextTunnelRetry){
                nextTunnelRetry=now+5000;
                try{startTunnel(links);}catch(IOException ex){status=ex.getMessage()+"，自動重試";}
            }
            if(localActive()){
                Network[] underlying=links.stream().map(Link::n).toArray(Network[]::new);
                if(!Arrays.equals(lastUnderlying,underlying)){
                    if(setUnderlyingNetworks(underlying))lastUnderlying=underlying;
                }
                status="本機多路分流已啟用 · "+links.size()+"/3 條可用網路";
            }
        }
        StringBuilder b=new StringBuilder();int recent=0;long up=0,down=0;
        LocalFlowProxy p=proxy;
        for(Link l:links){
            b.append(l.label()).append("｜系統已驗證上網");
            if(p!=null){
                LocalFlowProxy.Usage u=p.usage(l.key());up+=u.up();down+=u.down();if(u.recent())recent++;
                b.append("\n  ").append(u.recent()?"近5秒有流量":"等待／暫無流量")
                    .append(" · 連線 ").append(u.active()).append(" · ↑ ").append(formatBytes(u.up())).append(" ↓ ").append(formatBytes(u.down()));
            }
            b.append('\n');
        }
        try{
            WifiManager wm=getSystemService(WifiManager.class);
            b.append("雙 Wi-Fi 系統能力：").append(wm.isStaConcurrencyForMultiInternetSupported()?"支援":"未回報支援")
                .append(" / 模式：").append(wm.getStaConcurrencyForMultiInternetMode()==0?"未啟用":"已啟用");
        }catch(RuntimeException ex){b.append("雙 Wi-Fi 系統能力未能讀取");}
        channels=links.size()+" / 3 條可用網路\n"+b;
        metrics="近 5 秒實際有流量："+recent+" / 3 路\n目前分流累計 ↑ "+formatBytes(up)+" / ↓ "+formatBytes(down)+"\n"+testResult;
    }
    private static String formatBytes(long b){return b<1024?b+" B":b<1048576?String.format(Locale.ROOT,"%.1f KB",b/1024.0):String.format(Locale.ROOT,"%.2f MB",b/1048576.0);}
    private record TestRoute(Network network,String label){}
    private boolean isVpn(Network n){NetworkCapabilities c=n==null?null:cm.getNetworkCapabilities(n);return c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_VPN);}
    private void runSpeedTest(String mode,boolean standard,SpeedTestEngine.Control control){
        try{
            if(!running||control.isCancelled())return;
            SpeedTestEngine.Plan plan=standard?SpeedTestEngine.Plan.standard():SpeedTestEngine.Plan.quick();
            boolean defaultMode="speed_default".equals(mode), concurrent="speed_parallel".equals(mode)||"test".equals(mode);
            boolean ownVpn=localActive();
            Network current=cm.getActiveNetwork();List<TestRoute> targets=new ArrayList<>();
            String title;
            int before=routes.size();
            if(defaultMode){
                if(current==null){speedStatus="沒有預設網路";return;}
                if(requested&&(!ownVpn||!isVpn(current))){speedStatus="VPN 尚未建立或未成為預設路由；拒絕將普通測速當成聚合結果";return;}
                title=ownVpn?"本機分流路由實測（開始時 "+before+" 條可用路徑）":isVpn(current)?"系統預設 VPN 實測（非 TripleLink）":"一般預設網路實測（未分流）";
                targets.add(new TestRoute(current,title));
            }else{
                if(requested||isVpn(current)){speedStatus="請先關閉 VPN，再測試各獨立網路";return;}
                // Wait briefly for requested cellular/dual WLAN links to become available.
                for(int wait=0;wait<5&&links().size()<3&&!control.isCancelled();wait++){
                    speedStatus="等待各網路驗證（"+links().size()+"/3）";Thread.sleep(1000);
                }
                for(Link l:links())targets.add(new TestRoute(l.n,l.label));
                if(targets.isEmpty()){speedStatus="沒有已驗證可上網的獨立網路";return;}
                title=(concurrent?"各路同時測試":"各路依序測試")+"｜偵測到 "+targets.size()+"/3 路（非 VPN 聚合）";
            }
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
                    SpeedTestEngine engine=new SpeedTestEngine(url->(HttpURLConnection)r.network.openConnection(url),control);
                    SpeedTestEngine.Result result=engine.measure(r.label,plan,p->{stage.put(r.label,p);publish.run();});
                    results.put(r.label,result);publish.run();
                };
                if(concurrent)tasks.add(pool.submit(job));else job.run();
            }
            for(Future<?> task:tasks)task.get();
            publish.run();
            if(defaultMode){
                Network after=cm.getActiveNetwork();
                if(!Objects.equals(current,after)||cm.getNetworkCapabilities(current)==null||ownVpn&&(!localActive()||!isVpn(after))){
                    speedResults+="\n警告：測試期間預設網路變動或失效，請重新測試。";
                }else if(ownVpn){speedResults+="\n結束時可用路徑："+routes.size()+" 路。單一測速連線不會跨路相加；各路實際流量請查看主頁。";}
            }
            long finished=results.values().stream().filter(r->r.download().ok()&&r.upload().ok()).count();
            speedStatus=control.isCancelled()?"已取消（保留已取得結果）":finished==targets.size()?"測速完成":"測速結束（部分項目失敗）";
            testResult=speedStatus+"｜可於網路速度測試頁查看";
        }catch(InterruptedException ex){Thread.currentThread().interrupt();speedStatus="測速已中止";}
        catch(Exception ex){speedStatus="測速未完成："+ex.getClass().getSimpleName();}
        finally{control.close();if(speedControl==control){speedControl=null;testing=false;speedRunning=false;}}
    }

    @Override public void onRevoke(){setAuto(this,false);requested=false;stopSelf();super.onRevoke();}
    @Override public void onDestroy(){
        running=false;requested=false;
        SpeedTestEngine.Control c=speedControl;if(c!=null)c.cancel();
        clock.shutdownNow();
        synchronized(this){closeTunnel();clearDualRequests();}
        if(cellular!=null)try{cm.unregisterNetworkCallback(cellular);}catch(RuntimeException ignored){}
        pool.shutdownNow();routes=List.of();status="已停止";channels="等待重新啟動";metrics="服務已停止";
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();
    }
}
