package tw.triplelink.boost;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class SpeedTestEngineTest {
    private static void check(boolean b,String message){if(!b)throw new AssertionError(message);}
    private static final SpeedTestEngine.Plan PLAN=new SpeedTestEngine.Plan(100_000, 50_000, 5);
    private static int requested(HttpExchange exchange){return Integer.parseInt(exchange.getRequestURI().getQuery().split("=")[1]);}
    public static void main(String[] args) throws Exception {
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        ExecutorService pool=Executors.newCachedThreadPool();server.setExecutor(pool);
        AtomicBoolean failUpload=new AtomicBoolean(),shortDownload=new AtomicBoolean(),failLatency=new AtomicBoolean();
        AtomicLong uploadBytes=new AtomicLong();
        server.createContext("/__down",x->{try(x){int n=requested(x);if(n==0&&failLatency.get()){x.sendResponseHeaders(503,-1);return;}if(n>0&&shortDownload.get())n/=2;x.sendResponseHeaders(200,n==0?-1:n);if(n>0){byte[] buf=new byte[4096];try(OutputStream out=x.getResponseBody()){for(int pos=0;pos<n;){int len=Math.min(buf.length,n-pos);out.write(buf,0,len);pos+=len;}}}}});
        server.createContext("/__up",x->{try(x){if(failUpload.get()){x.sendResponseHeaders(503,-1);return;}long received=0;try(InputStream in=x.getRequestBody()){byte[] buf=new byte[4096];for(int n;(n=in.read(buf))!=-1;)received+=n;}uploadBytes.addAndGet(received);x.sendResponseHeaders(received==requested(x)?200:400,-1);}});
        server.start();String base="http://127.0.0.1:"+server.getAddress().getPort();
        try {
            try(SpeedTestEngine.Control c=new SpeedTestEngine.Control()){
                var engine=new SpeedTestEngine(base,u->(HttpURLConnection)u.openConnection(),c);
                var r=engine.measure("test",PLAN,p->{});
                check(r.latencyOk()==5&&Double.isFinite(r.latencyMs())&&Double.isFinite(r.jitterMs()),"latency");
                check(r.download().ok()&&r.download().bytes()==PLAN.downBytes()&&r.download().mbps()>0,"download");
                check(r.upload().ok()&&r.upload().bytes()==PLAN.upBytes()&&r.upload().mbps()>0&&uploadBytes.get()==PLAN.upBytes(),"upload");
                check(r.render().contains("Mbps"),"render");System.out.println("PASS complete download, upload, latency and jitter");
            }
            shortDownload.set(true);failUpload.set(true);failLatency.set(true);
            try(SpeedTestEngine.Control c=new SpeedTestEngine.Control()){
                var r=new SpeedTestEngine(base,u->(HttpURLConnection)u.openConnection(),c).measure("failure",PLAN,p->{});
                check(!r.download().ok()&&r.download().bytes()==PLAN.downBytes()/2&&Double.isNaN(r.download().mbps()),"partial download not valid");
                check(!r.upload().ok()&&Double.isNaN(r.upload().mbps()),"upload failure not valid");
                check(r.latencyOk()==0&&Double.isNaN(r.latencyMs())&&Double.isNaN(r.jitterMs()),"failed latency");
                System.out.println("PASS partial response, HTTP errors, missing metrics");
            }
            shortDownload.set(false);failUpload.set(false);failLatency.set(false);
            try(SpeedTestEngine.Control c=new SpeedTestEngine.Control()){
                var r=new SpeedTestEngine(base,u->(HttpURLConnection)u.openConnection(),c).measure("cancel",PLAN,p->{if(p.equals("下載測試"))c.cancel();});
                check(r.cancelled()&&!r.download().ok()&&!r.upload().ok()&&r.download().bytes()==0,"cancelled");System.out.println("PASS cancellation");
            }
            try(SpeedTestEngine.Control c=new SpeedTestEngine.Control()){
                Future<SpeedTestEngine.Result>[] futures=new Future[3];
                for(int i=0;i<3;i++){final int n=i;futures[i]=pool.submit(()->new SpeedTestEngine(base,u->(HttpURLConnection)u.openConnection(),c).measure("path "+n,PLAN,p->{}));}
                for(Future<SpeedTestEngine.Result> f:futures){var r=f.get(20,TimeUnit.SECONDS);check(r.download().ok()&&r.upload().ok()&&r.latencyOk()==5,"parallel result");}
                System.out.println("PASS three concurrent measurement workers");
            }
        }finally{server.stop(0);pool.shutdownNow();}
    }
}
