package tw.triplelink.boost;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;

/** Authenticated, loopback-only SOCKS5 proxy. Each TCP connection or UDP
 * association is pinned to a real underlying route, never a simulated route. */
final class LocalFlowProxy implements Closeable {
    static final String USER = "triplelink";
    static final int MAX_SESSIONS = 64;
    static final int IDLE_MS = 120_000;
    private static final InetAddress LOOP;
    static {
        try { LOOP=InetAddress.getByAddress(new byte[]{127,0,0,1}); }
        catch(UnknownHostException impossible){ throw new ExceptionInInitializerError(impossible); }
    }

    record Target(InetAddress address,String domain,int port) {}
    interface Route {
        String key();
        String label();
        Socket connect(Target target) throws IOException;
        DatagramSocket datagram() throws IOException;
        InetAddress resolve(Target target) throws IOException;
    }
    record Usage(long up,long down,long connections,int active,long lastTrafficMs) {
        boolean recent(){return lastTrafficMs>0 && System.currentTimeMillis()-lastTrafficMs<5000;}
    }
    private static final class Counter {
        final AtomicLong up=new AtomicLong(),down=new AtomicLong(),connections=new AtomicLong(),last=new AtomicLong();
        final AtomicInteger active=new AtomicInteger();
        void add(AtomicLong direction,int bytes){if(bytes>0){direction.addAndGet(bytes);last.set(System.currentTimeMillis());}}
        Usage snapshot(){return new Usage(up.get(),down.get(),connections.get(),active.get(),last.get());}
    }
    private final Supplier<List<Route>> provider;
    private final String password;
    private final ServerSocket listener;
    private final ExecutorService workers=Executors.newCachedThreadPool();
    private final Semaphore permits=new Semaphore(MAX_SESSIONS);
    private final Set<Closeable> resources=ConcurrentHashMap.newKeySet();
    private final Map<String,Counter> counters=new ConcurrentHashMap<>();
    private final AtomicLong cursor=new AtomicLong();
    private final AtomicBoolean open=new AtomicBoolean(true);

    LocalFlowProxy(Supplier<List<Route>> provider) throws IOException {
        this.provider=provider;
        byte[] key=new byte[32];new SecureRandom().nextBytes(key);
        StringBuilder hex=new StringBuilder(64);for(byte b:key)hex.append(String.format(Locale.ROOT,"%02x",b&255));
        password=hex.toString();
        listener=new ServerSocket();
        try {listener.bind(new InetSocketAddress(LOOP,0),64);}
        catch(IOException e){quiet(listener);workers.shutdownNow();throw e;}
        workers.execute(this::acceptLoop);
    }
    int port(){return listener.getLocalPort();}
    String password(){return password;}
    boolean isOpen(){return open.get();}
    Usage usage(String key){Counter c=counters.get(key);return c==null?new Usage(0,0,0,0,0):c.snapshot();}
    private Counter counter(Route r){return counters.computeIfAbsent(r.key(),k->new Counter());}
    private List<Route> choices(){
        List<Route> list=new ArrayList<>(provider.get());
        if(!list.isEmpty())Collections.rotate(list,-Math.floorMod(cursor.getAndIncrement(),list.size()));
        return list;
    }
    private static void quiet(Closeable c){if(c!=null)try{c.close();}catch(IOException ignored){}}
    private <T extends Closeable> T keep(T c) throws IOException {
        if(!open.get()){quiet(c);throw new IOException("Proxy stopped");}
        resources.add(c);
        if(!open.get()){dispose(c);throw new IOException("Proxy stopped");}
        return c;
    }
    private void dispose(Closeable c){if(c!=null){resources.remove(c);quiet(c);}}
    private void acceptLoop(){
        while(open.get()){
            Socket client=null;
            try{
                client=listener.accept();
                if(!client.getInetAddress().isLoopbackAddress()||!permits.tryAcquire()){quiet(client);continue;}
                try {
                    final Socket admitted=keep(client);
                    workers.execute(()->{try{handle(admitted);}finally{dispose(admitted);permits.release();}});
                }catch(IOException|RejectedExecutionException e){dispose(client);permits.release();}
            }catch(IOException e){quiet(client);if(open.get())close();break;}
        }
    }
    private static byte[] readBytes(DataInputStream in,int len)throws IOException{byte[] b=new byte[len];in.readFully(b);return b;}
    private boolean authenticate(DataInputStream in,DataOutputStream out)throws IOException{
        if(in.readUnsignedByte()!=5)return false;
        int methods=in.readUnsignedByte();boolean auth=false;
        for(int i=0;i<methods;i++)if(in.readUnsignedByte()==2)auth=true;
        out.write(new byte[]{5,(byte)(auth?2:255)});out.flush();if(!auth)return false;
        if(in.readUnsignedByte()!=1)return false;
        byte[] user=readBytes(in,in.readUnsignedByte());
        byte[] pass=readBytes(in,in.readUnsignedByte());
        boolean ok=MessageDigest.isEqual(user,USER.getBytes(StandardCharsets.US_ASCII))&
            MessageDigest.isEqual(pass,password.getBytes(StandardCharsets.US_ASCII));
        out.write(new byte[]{1,(byte)(ok?0:1)});out.flush();
        return ok;
    }
    private static Target readTarget(DataInputStream in)throws IOException{
        int typ=in.readUnsignedByte();InetAddress addr=null;String domain=null;
        if(typ==1||typ==4)addr=InetAddress.getByAddress(readBytes(in,typ==1?4:16));
        else if(typ==3){int len=in.readUnsignedByte();if(len==0)throw new IOException("Empty hostname");domain=new String(readBytes(in,len),StandardCharsets.US_ASCII);}
        else throw new IOException("Invalid SOCKS address");
        return new Target(addr,domain,in.readUnsignedShort());
    }
    private static void putAddress(DataOutputStream out,InetAddress addr,int port)throws IOException{
        byte[] ip=addr.getAddress();out.writeByte(ip.length==4?1:4);out.write(ip);out.writeShort(port);
    }
    private static void reply(DataOutputStream out,int code,InetAddress addr,int port)throws IOException{
        out.writeByte(5);out.writeByte(code);out.writeByte(0);putAddress(out,addr==null?LOOP:addr,port);out.flush();
    }
    private void handle(Socket client){
        try{
            client.setSoTimeout(8000);client.setTcpNoDelay(true);
            DataInputStream in=new DataInputStream(client.getInputStream());
            DataOutputStream out=new DataOutputStream(client.getOutputStream());
            if(!authenticate(in,out)||in.readUnsignedByte()!=5)return;
            int cmd=in.readUnsignedByte();if(in.readUnsignedByte()!=0)return;
            Target target=readTarget(in);
            if(cmd==1&&target.port()>0)tcp(client,in,out,target);
            else if(cmd==3)udp(client,in,out,target);
            else reply(out,7,LOOP,0);
        }catch(IOException|RuntimeException ignored){ /* Never log browsing contents or credentials. */ }
    }
    private void tcp(Socket client,InputStream in,DataOutputStream out,Target target)throws IOException{
        Socket remote=null;Counter count=null;
        for(Route route:choices()){
            if(!open.get())return;
            try{
                remote=keep(route.connect(target));
                remote.setSoTimeout(IDLE_MS);remote.setTcpNoDelay(true);
                count=counter(route);break;
            }catch(IOException|RuntimeException e){dispose(remote);remote=null;}
        }
        if(remote==null){reply(out,4,LOOP,0);return;}
        final Socket connected=remote;final Counter c=count;
        c.connections.incrementAndGet();c.active.incrementAndGet();
        try{
            reply(out,0,connected.getLocalAddress(),connected.getLocalPort());
            client.setSoTimeout(IDLE_MS);
            Future<?> up=workers.submit(()->pump(client,connected,c,c.up));
            pump(connected,client,c,c.down);
            try{up.get(IDLE_MS,TimeUnit.MILLISECONDS);}
            catch(InterruptedException e){Thread.currentThread().interrupt();}
            catch(ExecutionException|TimeoutException ignored){}
            finally{up.cancel(true);}
        }finally{c.active.decrementAndGet();dispose(connected);}
    }
    private void pump(Socket from,Socket to,Counter c,AtomicLong bytes){
        try{
            InputStream in=from.getInputStream();OutputStream out=to.getOutputStream();
            byte[] buf=new byte[32768];int n;
            while(open.get()&&(n=in.read(buf))!=-1){if(n==0)continue;out.write(buf,0,n);c.add(bytes,n);}
            try{to.shutdownOutput();}catch(IOException ignored){}
        }catch(IOException|RuntimeException e){quiet(from);quiet(to);}
    }
    private void udp(Socket control,DataInputStream in,DataOutputStream out,Target request)throws IOException{
        try(UdpSession u=new UdpSession(control,request.port())){
            reply(out,0,LOOP,u.local.getLocalPort());control.setSoTimeout(0);
            workers.execute(u::uplink);
            // The TCP control connection defines the lifetime of the UDP association.
            in.read();
        }
    }
    private final class UdpSession implements Closeable {
        final Socket control;
        final DatagramSocket local;
        final int requestedPort;
        final AtomicBoolean alive=new AtomicBoolean(true);
        final Set<InetSocketAddress> peers=ConcurrentHashMap.newKeySet();
        volatile InetSocketAddress clientAddress;
        volatile DatagramSocket remote;
        volatile Route route;
        volatile Counter c;
        UdpSession(Socket control,int requestedPort)throws IOException{
            this.control=control;this.requestedPort=requestedPort;
            local=keep(new DatagramSocket(new InetSocketAddress(LOOP,0)));
            try{local.setSoTimeout(IDLE_MS);}catch(SocketException e){dispose(local);throw e;}
        }
        void uplink(){
            byte[] buf=new byte[65535];
            try{
                while(open.get()&&alive.get()){
                    DatagramPacket p=new DatagramPacket(buf,buf.length);local.receive(p);
                    if(!p.getAddress().isLoopbackAddress()||(requestedPort!=0&&p.getPort()!=requestedPort))continue;
                    InetSocketAddress src=new InetSocketAddress(p.getAddress(),p.getPort());
                    if(clientAddress!=null&&!clientAddress.equals(src))continue;
                    try{
                        DataInputStream d=new DataInputStream(new ByteArrayInputStream(p.getData(),p.getOffset(),p.getLength()));
                        if(d.readUnsignedShort()!=0||d.readUnsignedByte()!=0)continue;
                        Target t=readTarget(d);if(t.port()==0)continue;
                        byte[] payload=d.readAllBytes();
                        if(payload.length>65507)continue;
                        if(clientAddress==null)clientAddress=src;
                        if(remote==null){
                            if(!connectAndSend(t,payload))continue;
                        }else{
                            InetAddress ip=route.resolve(t);
                            InetSocketAddress dest=new InetSocketAddress(ip,t.port());
                            remember(dest);remote.send(new DatagramPacket(payload,payload.length,dest));
                            c.add(c.up,payload.length);
                        }
                    }catch(EOFException|UnknownHostException ignored){}
                }
            }catch(IOException|RuntimeException ignored){}
            finally{close();}
        }
        void remember(InetSocketAddress dest){if(peers.size()>=128&&!peers.contains(dest))peers.clear();peers.add(dest);}
        boolean connectAndSend(Target t,byte[] payload){
            for(Route r:choices()){
                DatagramSocket d=null;
                try{
                    InetAddress ip=r.resolve(t);InetSocketAddress dest=new InetSocketAddress(ip,t.port());
                    d=keep(r.datagram());d.setSoTimeout(IDLE_MS);
                    remember(dest);d.send(new DatagramPacket(payload,payload.length,dest));
                    synchronized(this){
                        if(!alive.get()){dispose(d);return false;}
                        route=r;remote=d;c=counter(r);c.active.incrementAndGet();c.connections.incrementAndGet();c.add(c.up,payload.length);
                    }
                    workers.execute(this::downlink);return true;
                }catch(IOException|RuntimeException ex){dispose(d);if(!alive.get())return false;if(remote==d&&d!=null){close();return false;}}
            }return false;
        }
        void downlink(){
            byte[] buf=new byte[65535];
            try{
                DatagramSocket sock=remote;
                while(open.get()&&alive.get()&&sock!=null){
                    DatagramPacket p=new DatagramPacket(buf,buf.length);sock.receive(p);
                    if(!peers.contains(new InetSocketAddress(p.getAddress(),p.getPort())))continue;
                    InetSocketAddress to=clientAddress;if(to==null)continue;
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream(p.getLength()+22);
                    DataOutputStream d=new DataOutputStream(bytes);
                    d.writeShort(0);d.writeByte(0);putAddress(d,p.getAddress(),p.getPort());d.write(p.getData(),p.getOffset(),p.getLength());
                    byte[] result=bytes.toByteArray();if(result.length>65507)continue;
                    local.send(new DatagramPacket(result,result.length,to));c.add(c.down,p.getLength());
                }
            }catch(IOException|RuntimeException ignored){}finally{close();}
        }
        @Override public void close(){
            if(!alive.compareAndSet(true,false))return;
            synchronized(this){dispose(remote);if(c!=null)c.active.decrementAndGet();}
            dispose(local);quiet(control);
        }
    }
    @Override public void close(){
        if(!open.compareAndSet(true,false))return;
        quiet(listener);for(Closeable c:resources)dispose(c);workers.shutdownNow();
    }
}
