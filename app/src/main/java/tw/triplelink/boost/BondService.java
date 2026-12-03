package tw.triplelink.boost;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiNetworkSpecifier;
import android.net.wifi.ScanResult;
import android.util.Base64;
import android.net.wifi.WifiManager;
import android.os.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.net.ssl.*;

public final class BondService extends VpnService {
    public static volatile String status="尚未啟動", channels="等待網路偵測", metrics="尚無流量測試";
    private ConnectivityManager cm;
    private final ScheduledExecutorService clock=Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService pool=Executors.newCachedThreadPool();
    private final ConcurrentHashMap<Network,Path> paths=new ConcurrentHashMap<>();
    private final Set<Network> connecting=ConcurrentHashMap.newKeySet();
    private ConnectivityManager.NetworkCallback cellular;
    private final List<ConnectivityManager.NetworkCallback> wifiRequests=new ArrayList<>();
    private boolean triedDual;
    private volatile boolean running, vpn, testing, parallel=true;
    private volatile String host, token; private volatile int port; private volatile String session;
    private volatile ParcelFileDescriptor tun;
    private volatile FileOutputStream tunOut;
    private final AtomicLong rr=new AtomicLong();
    private volatile String testResult="尚無測速";
    public static volatile String speedStatus="尚未測速", speedResults="";
    public static volatile boolean speedRunning=false;
    private volatile SpeedTestEngine.Control speedControl;
    private static final int MTU=1280;
    @Override public void onCreate(){super.onCreate();cm=getSystemService(ConnectivityManager.class);getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("triple","網路聚合",NotificationManager.IMPORTANCE_LOW));}
    @Override public int onStartCommand(Intent i,int flags,int id){if(i==null)return START_NOT_STICKY;
        if("stop".equals(i.getAction())){stopSelf();return START_NOT_STICKY;}
        Notification n=new Notification.Builder(this,"triple").setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("三路網路聚合執行中").setContentText("點擊返回控制面板").setOngoing(true).setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE)).addAction(new Notification.Action.Builder(null,"停止",PendingIntent.getService(this,1,new Intent(this,BondService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)).build()).build();
        if(Build.VERSION.SDK_INT>=34)startForeground(1,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(1,n);
        if(!running){running=true;status="偵測中";requestCell();clock.scheduleWithFixedDelay(()->{try{refresh();}catch(Exception ex){status="偵測錯誤："+ex.getClass().getSimpleName();}},0,1,TimeUnit.SECONDS);}
        String action=i.getAction();
        if("speed_cancel".equals(action)){SpeedTestEngine.Control c=speedControl;if(c!=null){speedStatus="正在取消測速";c.cancel();}}
        if(("test".equals(action)||"speed_individual".equals(action)||"speed_parallel".equals(action)||"speed_default".equals(action))&&!testing){
            testing=true;speedRunning=true;speedStatus="準備測速";speedResults="";
            SpeedTestEngine.Control c=new SpeedTestEngine.Control();speedControl=c;
            boolean standard=i.getBooleanExtra("standard",false);
            pool.execute(()->runSpeedTest(action,standard,c));
        }
        if("vpn".equals(i.getAction())&&!vpn&&!testing){host=i.getStringExtra("host");port=i.getIntExtra("port",4433);token=i.getStringExtra("token");parallel=i.getBooleanExtra("parallel",true);session=UUID.randomUUID().toString();vpn=true;status="等待 TLS 伺服器認證";}
        return START_NOT_STICKY;
    }
    private void requestCell(){try{cellular=new ConnectivityManager.NetworkCallback(){};cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),cellular);}catch(Exception ex){status="行動網路請求失敗，仍偵測其他路徑";}}
    private record Link(Network n,String label,int estimate){}
    private List<Link> links(){List<Link> list=new ArrayList<>();Set<String> interfaces=new HashSet<>();int wifi=0,cell=0;
        for(Network n:cm.getAllNetworks()){NetworkCapabilities c=cm.getNetworkCapabilities(n);LinkProperties p=cm.getLinkProperties(n);if(c==null||p==null||p.getInterfaceName()==null||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))continue;
            String label;if(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)){if(wifi>=2)continue;label="Wi-Fi "+(wifi+1);if(c.getTransportInfo() instanceof WifiInfo w){if(w.getFrequency()>0)label+=" · "+w.getFrequency()+" MHz";}}else if(c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)){if(cell>=1)continue;label="4G / 5G";}else continue;
            if(!interfaces.add(p.getInterfaceName()))continue;if(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))wifi++;else cell++;
            list.add(new Link(n,label+" ["+p.getInterfaceName()+"]",c.getLinkDownstreamBandwidthKbps()));
        }return list;}
    private synchronized void requestDualIfEnabled(){
        if(!running)return;
        try{WifiManager wm=getSystemService(WifiManager.class);
            boolean enabled=wm.isStaConcurrencyForMultiInternetSupported()&&wm.getStaConcurrencyForMultiInternetMode()!=0;
            if(!enabled){for(ConnectivityManager.NetworkCallback cb:wifiRequests)try{cm.unregisterNetworkCallback(cb);}catch(Exception ignored){}wifiRequests.clear();triedDual=false;return;}
            if(triedDual)return;triedDual=true;
            for(int band:new int[]{ScanResult.WIFI_BAND_24_GHZ,ScanResult.WIFI_BAND_5_GHZ}){
                try{ConnectivityManager.NetworkCallback cb=new ConnectivityManager.NetworkCallback(){};
                    WifiNetworkSpecifier spec=new WifiNetworkSpecifier.Builder().setBand(band).build();
                    cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build(),cb);
                    wifiRequests.add(cb);
                }catch(Exception ignored){ /* OEM may deny requests; never fabricate paths. */ }
            }
        }catch(Exception ignored){}
    }
    private synchronized void clearDualRequests(){for(ConnectivityManager.NetworkCallback cb:wifiRequests)try{cm.unregisterNetworkCallback(cb);}catch(Exception ignored){}wifiRequests.clear();}
    private void refresh(){if(!running)return;requestDualIfEnabled();List<Link> links=links();StringBuilder b=new StringBuilder();Set<Network> live=new HashSet<>();long tx=0,rx=0;
        for(Link l:links){live.add(l.n);Path p=paths.get(l.n);b.append(l.label).append("｜已驗證上網");if(p!=null&&p.alive){b.append("｜TLS 已連");tx+=p.tx.get();rx+=p.rx.get();}b.append('\n');if(vpn&&p==null&&connecting.add(l.n))pool.execute(()->open(l));}
        for(Path p:paths.values())if(!live.contains(p.link.n))p.close();
        try{WifiManager wm=getSystemService(WifiManager.class);b.append("雙 Wi-Fi 系統能力：").append(wm.isStaConcurrencyForMultiInternetSupported()?"支援":"未回報支援").append(" / 系統模式：").append(wm.getStaConcurrencyForMultiInternetMode()==0?"未啟用":"已啟用");}catch(Exception ex){b.append("雙 Wi-Fi 能力未能讀取");}
        channels=links.size()+" / 3 條可用路徑\n"+b;
        if(vpn){List<Path> active=active();if(links.isEmpty()&&tun==null)status="等待已驗證的行動網路或 Wi-Fi";if(!active.isEmpty()&&tun==null)establishTunnel();if(tun!=null){setUnderlyingNetworks(active.stream().map(p->p.link.n).toArray(Network[]::new));status=active.isEmpty()?"VPN 已建立，無可用路徑（暫停流量）":"VPN 已建立 · "+active.size()+" 路 TLS 傳輸";}}
        else status="網路偵測中（未啟動 VPN）";
        metrics=testResult+"\n目前連線隧道上傳："+tx+" B / 下載："+rx+" B（重連後重計）";
    }
    private record TestRoute(Network network,String label){}
    private boolean isVpn(Network n){NetworkCapabilities c=n==null?null:cm.getNetworkCapabilities(n);return c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_VPN);}
    private void runSpeedTest(String mode,boolean standard,SpeedTestEngine.Control control){
        try{
            if(!running||control.isCancelled())return;
            SpeedTestEngine.Plan plan=standard?SpeedTestEngine.Plan.standard():SpeedTestEngine.Plan.quick();
            boolean defaultMode="speed_default".equals(mode), concurrent="speed_parallel".equals(mode)||"test".equals(mode);
            boolean ownVpn=vpn&&tun!=null&&!active().isEmpty();
            Network current=cm.getActiveNetwork();List<TestRoute> targets=new ArrayList<>();
            String title;
            List<Path> before=active();
            if(defaultMode){
                if(current==null){speedStatus="沒有預設網路";return;}
                if(vpn&&(!ownVpn||!isVpn(current))){speedStatus="VPN 尚未建立或未成為預設路由；拒絕將普通測速當成聚合結果";return;}
                title=ownVpn?"VPN 路由實測（開始時 "+before.size()+" 條 TLS 隧道）":isVpn(current)?"系統預設 VPN 實測（非 TripleLink 聚合）":"一般預設網路實測（未聚合）";
                targets.add(new TestRoute(current,title));
            }else{
                if(vpn||isVpn(current)){speedStatus="請先關閉 VPN，再測試各獨立網路";return;}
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
                if(!Objects.equals(current,after)||cm.getNetworkCapabilities(current)==null||ownVpn&&(!vpn||tun==null||!isVpn(after)||active().isEmpty())){
                    speedResults+="\n警告：測試期間預設網路變動或失效，請重新測試。";
                }else if(ownVpn){speedResults+="\nVPN 結束時 TLS 隧道："+active().size()+" 路。此數值為 VPN 路由實測，不代表每一路都有分攤流量。";}
            }
            long finished=results.values().stream().filter(r->r.download().ok()&&r.upload().ok()).count();
            speedStatus=control.isCancelled()?"已取消（保留已取得結果）":finished==targets.size()?"測速完成":"測速結束（部分項目失敗）";
            testResult=speedStatus+"｜可於網路速度測試頁查看";
        }catch(InterruptedException ex){Thread.currentThread().interrupt();speedStatus="測速已中止";}
        catch(Exception ex){speedStatus="測速未完成："+ex.getClass().getSimpleName();}
        finally{control.close();if(speedControl==control){speedControl=null;testing=false;speedRunning=false;}}
    }
    private List<Path> active(){List<Path> list=new ArrayList<>();for(Path p:paths.values())if(p.alive)list.add(p);list.sort(Comparator.comparing(p->p.link.label));return list;}
    private void open(Link l){Socket raw=null;SSLSocket s=null;try{InetAddress[] ips=l.n.getAllByName(host);if(ips.length==0)throw new IOException("DNS");raw=new Socket();if(!protect(raw))throw new IOException("VPN protect");l.n.bindSocket(raw);raw.connect(new InetSocketAddress(ips[0],port),7000);raw.setTcpNoDelay(true);s=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(raw,host,port,true);SSLParameters param=s.getSSLParameters();param.setEndpointIdentificationAlgorithm("HTTPS");s.setSSLParameters(param);s.setSoTimeout(10000);s.startHandshake();DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));byte[] hello=("TL1 "+session+" "+Base64.encodeToString(token.getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP)+"\n").getBytes(StandardCharsets.UTF_8);out.write(hello);out.flush();if(in.readUnsignedByte()!=1)throw new IOException("認證失敗");s.setSoTimeout(20000);if(!running||!vpn){s.close();return;}Path p=new Path(l,s,in,out);paths.put(l.n,p);pool.execute(p::writer);pool.execute(p::reader);
        }catch(Exception ex){try{if(s!=null)s.close();else if(raw!=null)raw.close();}catch(Exception ignored){}if(running&&vpn&&tun==null)status="TLS 連線未成功："+ex.getClass().getSimpleName()+"（請確認伺服器與金鑰）";try{Thread.sleep(2500);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}}finally{connecting.remove(l.n);}}
    private void establishTunnel(){try{if(!running||!vpn)return;ParcelFileDescriptor fd=new Builder().setSession("TripleLink experimental").setMtu(MTU).addAddress("10.231.0.2",30).addRoute("0.0.0.0",0).addDnsServer("1.1.1.1").setBlocking(true).setUnderlyingNetworks(active().stream().map(p->p.link.n).toArray(Network[]::new)).establish();if(fd==null)throw new IOException("VPN 授權無效");tun=fd;tunOut=new FileOutputStream(fd.getFileDescriptor());pool.execute(()->readTun(fd));}catch(Exception ex){status="VPN 建立失敗："+ex.getClass().getSimpleName();}}
    private void readTun(ParcelFileDescriptor fd){try{FileInputStream in=new FileInputStream(fd.getFileDescriptor());byte[] buffer=new byte[MTU];while(running&&vpn){int n=in.read(buffer);if(n<0)break;if(n<20||(buffer[0]>>4)!=4)continue;List<Path> list=active();if(list.isEmpty())continue;byte[] packet=Arrays.copyOf(buffer,n);int start=parallel?Math.floorMod(rr.getAndIncrement(),list.size()):0;for(int i=0;i<list.size();i++){Path p=list.get((start+i)%list.size());if(p.queue.offer(packet))break;}}}catch(Exception ex){if(running)status="VPN TUN 讀取已中止";}finally{if(running&&vpn&&tun==fd)stopSelf();}}
    private final class Path {final Link link;final SSLSocket sock;final DataInputStream in;final DataOutputStream out;final BlockingQueue<byte[]> queue=new ArrayBlockingQueue<>(128);final AtomicLong tx=new AtomicLong(),rx=new AtomicLong();volatile boolean alive=true;
        Path(Link l,SSLSocket s,DataInputStream i,DataOutputStream o){link=l;sock=s;in=i;out=o;}
        void writer(){try{while(alive&&running){byte[] p=queue.poll(5,TimeUnit.SECONDS);if(p==null){out.writeShort(0);}else{out.writeShort(p.length);out.write(p);tx.addAndGet(p.length);}out.flush();}}catch(Exception ignored){}finally{close();}}
        void reader(){try{while(alive&&running){int n=in.readUnsignedShort();if(n==0)continue;if(n<20||n>MTU)throw new IOException("frame");byte[] p=new byte[n];in.readFully(p);if((p[0]&0xf0)!=0x40)continue;FileOutputStream f=tunOut;if(f!=null){synchronized(f){f.write(p);}rx.addAndGet(n);}}}catch(Exception ignored){}finally{close();}}
        void close(){alive=false;paths.remove(link.n,this);try{sock.close();}catch(Exception ignored){}}
    }
    @Override public void onRevoke(){stopSelf();super.onRevoke();}
    @Override public void onDestroy(){running=false;vpn=false;SpeedTestEngine.Control c=speedControl;if(c!=null)c.cancel();clearDualRequests();for(Path p:paths.values())p.close();if(cellular!=null)try{cm.unregisterNetworkCallback(cellular);}catch(Exception ignored){}try{if(tun!=null)tun.close();}catch(Exception ignored){}tun=null;tunOut=null;token=null;clock.shutdownNow();pool.shutdownNow();status="已停止";channels="等待重新啟動";metrics="服務已停止";stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();}
}
