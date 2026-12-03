package tw.triplelink.boost;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Bounded application-layer HTTPS speed measurements. No Android dependency. */
public final class SpeedTestEngine {
    public static final String BASE = "https://speed.cloudflare.com";
    public record Plan(int downBytes, int upBytes, int latencySamples) {
        public static Plan quick() { return new Plan(2_000_000, 1_000_000, 5); }
        public static Plan standard() { return new Plan(20_000_000, 5_000_000, 5); }
    }
    @FunctionalInterface public interface ConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }
    public record Transfer(double mbps, long bytes, double seconds, String error) {
        static Transfer failed(long bytes, Exception e) { return new Transfer(Double.NaN, bytes, 0, describe(e)); }
        public boolean ok() { return error == null; }
    }
    public record Result(String label, double latencyMs, double jitterMs, int latencyOk, int latencyTotal,
                         Transfer download, Transfer upload, boolean cancelled) {
        public String render() {
            return label + "\n下載 " + format(download) + "  /  上傳 " + format(upload)
                + "\nHTTP 延遲 " + number(latencyMs, " ms") + "  /  抖動 " + number(jitterMs, " ms")
                + "\n延遲取樣 " + latencyOk + "/" + latencyTotal + "｜資料量（不含協定）約 "
                + String.format(Locale.TAIWAN,"%.2f MB", (download.bytes + upload.bytes)/1e6)
                + (cancelled ? "｜已取消" : "");
        }
        private static String format(Transfer t) { return t.ok() ? number(t.mbps," Mbps") : "未完成 ("+t.error+")"; }
        private static String number(double v,String unit) { return Double.isFinite(v)?String.format(Locale.TAIWAN,"%.2f%s",v,unit):"--"; }
    }
    /** One cancellation scope per run; closes in-flight connections on a worker thread. */
    public static final class Control implements AutoCloseable {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final Set<HttpURLConnection> connections = ConcurrentHashMap.newKeySet();
        private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t=new Thread(r,"speed-deadlines"); t.setDaemon(true); return t;
        });
        public boolean isCancelled(){ return cancelled.get() || Thread.currentThread().isInterrupted(); }
        void check() throws InterruptedIOException { if (isCancelled()) throw new InterruptedIOException("cancelled"); }
        void register(HttpURLConnection c) throws IOException {
            connections.add(c);
            if(isCancelled()){connections.remove(c);c.disconnect();throw new InterruptedIOException("cancelled");}
        }
        void unregister(HttpURLConnection c) { connections.remove(c); }
        private void disconnectAsync(HttpURLConnection c) {
            Thread t=new Thread(()->{try{c.disconnect();}catch(RuntimeException ignored){}},"speed-close");t.setDaemon(true);t.start();
        }
        public void cancel(){cancelled.set(true); for(HttpURLConnection c:connections)disconnectAsync(c);}
        @Override public void close(){timer.shutdownNow(); if(!connections.isEmpty())cancel();}
    }
    private final String base;
    private final ConnectionFactory factory;
    private final Control control;
    private final LongConsumer downloaded;
    public SpeedTestEngine(ConnectionFactory f, Control c){this(BASE,f,c,ignored->{});}
    public SpeedTestEngine(ConnectionFactory f,Control c,LongConsumer progress){this(BASE,f,c,progress);}
    SpeedTestEngine(String base, ConnectionFactory f, Control c){this(base,f,c,ignored->{});}
    private SpeedTestEngine(String base,ConnectionFactory f,Control c,LongConsumer progress){this.base=base;factory=f;control=c;downloaded=progress;}
    private static String describe(Exception e){String m=e.getMessage();if(e instanceof SocketTimeoutException)return "逾時";if(e instanceof InterruptedIOException)return "中止";return m!=null&&m.startsWith("HTTP ")?m:e.getClass().getSimpleName();}
    private static double elapsed(long start){return (System.nanoTime()-start)/1e9;}
    private static double mbps(long bytes,double seconds){return bytes*8.0/Math.max(seconds,0.000001)/1e6;}
    private static double median(List<Double> x){if(x.isEmpty())return Double.NaN;List<Double> a=new ArrayList<>(x);Collections.sort(a);int k=a.size()/2;return a.size()%2==1?a.get(k):(a.get(k-1)+a.get(k))/2;}
    private final class Request implements AutoCloseable {
        final HttpURLConnection conn; final AtomicBoolean timedOut=new AtomicBoolean(); final ScheduledFuture<?> deadline;
        Request(String path,int seconds) throws IOException {
            control.check();conn=factory.open(new URL(base+path));
            try {
                conn.setConnectTimeout(6000);conn.setReadTimeout(8000);conn.setInstanceFollowRedirects(false);conn.setUseCaches(false);
                conn.setRequestProperty("Cache-Control","no-cache");conn.setRequestProperty("Accept-Encoding","identity");
                control.register(conn);
                deadline=control.timer.schedule(()->{timedOut.set(true);control.disconnectAsync(conn);},seconds,TimeUnit.SECONDS);
            } catch(RuntimeException|IOException e){control.unregister(conn);conn.disconnect();throw e;}
        }
        void check() throws IOException {control.check();if(timedOut.get())throw new SocketTimeoutException("deadline");}
        void expect200() throws IOException {check();int code=conn.getResponseCode();if(code!=200)throw new IOException("HTTP "+code);check();}
        @Override public void close(){deadline.cancel(false);control.unregister(conn);conn.disconnect();}
    }
    private double latency() throws IOException {
        try(Request r=new Request("/__down?bytes=0",12)){
            long start=System.nanoTime();r.expect200();double ms=elapsed(start)*1000;
            try(InputStream in=r.conn.getInputStream()){ /* Consume the zero-byte response. */ in.read(); }
            r.check();return ms;
        }
    }
    private Transfer download(int requested){long total=0;try(Request r=new Request("/__down?bytes="+requested,40)){
        r.expect200();
        try(InputStream in=r.conn.getInputStream()){
            byte[] buf=new byte[32768];long start=System.nanoTime();
            while(total<requested){r.check();int n=in.read(buf,0,(int)Math.min(buf.length,requested-total));if(n<0)break;total+=n;if(n>0)downloaded.accept(n);}
            r.check();double secs=elapsed(start);
            if(total!=requested)throw new EOFException("incomplete download");
            return new Transfer(mbps(total,secs),total,secs,null);
        }
    }catch(Exception e){return Transfer.failed(total,e);}}
    private Transfer upload(int requested){long total=0;try(Request r=new Request("/__up?bytes="+requested,40)){
        r.conn.setRequestMethod("POST");r.conn.setDoOutput(true);r.conn.setFixedLengthStreamingMode(requested);r.conn.setRequestProperty("Content-Type","application/octet-stream");
        byte[] buf=new byte[32768];new Random().nextBytes(buf);long start=System.nanoTime();
        try(OutputStream out=r.conn.getOutputStream()){
            while(total<requested){r.check();int n=(int)Math.min(buf.length,requested-total);out.write(buf,0,n);total+=n;}out.flush();
        }
        r.expect200();double secs=elapsed(start);try(InputStream in=r.conn.getInputStream()){in.read();}r.check();
        return new Transfer(mbps(total,secs),total,secs,null);
    }catch(Exception e){return Transfer.failed(total,e);}}
    public Result measure(String label, Plan plan, Consumer<String> progress){return measure(label,plan,progress,()->{});}
    public Result measure(String label, Plan plan, Consumer<String> progress,Runnable beforeDownload){
        List<Double> lat=new ArrayList<>();double diff=0;int pairs=0;Double previous=null;int attempted=0;
        for(int i=0;i<plan.latencySamples&&!control.isCancelled();i++){
            progress.accept("延遲測試 "+(i+1)+"/"+plan.latencySamples);attempted++;
            try{double ms=latency();lat.add(ms);if(previous!=null){diff+=Math.abs(ms-previous);pairs++;}previous=ms;}catch(Exception e){previous=null;}
        }
        if(!control.isCancelled()){progress.accept("等待同步下載");beforeDownload.run();}
        progress.accept("下載測試");Transfer down=control.isCancelled()?Transfer.failed(0,new InterruptedIOException()):download(plan.downBytes);
        progress.accept("上傳測試");Transfer up=control.isCancelled()?Transfer.failed(0,new InterruptedIOException()):upload(plan.upBytes);
        return new Result(label,median(lat),pairs>0?diff/pairs:Double.NaN,lat.size(),attempted,down,up,control.isCancelled());
    }
}
