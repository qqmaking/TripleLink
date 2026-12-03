package tw.triplelink.boost;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

public final class LocalFlowProxyTest {
    private static final InetAddress LOOP=InetAddress.getLoopbackAddress();
    private static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
    private static final class Route implements LocalFlowProxy.Route {
        final String id;final boolean fail;
        Route(String id,boolean fail){this.id=id;this.fail=fail;}
        public String key(){return id;}
        public String label(){return id;}
        public InetAddress resolve(LocalFlowProxy.Target t)throws IOException{return t.address()!=null?t.address():InetAddress.getByName(t.domain());}
        public Socket connect(LocalFlowProxy.Target t)throws IOException{
            if(fail)throw new IOException("simulated unavailable route");
            Socket s=new Socket();s.connect(new InetSocketAddress(resolve(t),t.port()),2000);return s;
        }
        public DatagramSocket datagram()throws IOException{if(fail)throw new IOException("simulated unavailable route");return new DatagramSocket();}
    }
    private static Socket auth(LocalFlowProxy p,String secret,boolean expected)throws Exception{
        Socket s=new Socket("127.0.0.1",p.port());s.setSoTimeout(4000);
        DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
        out.write(new byte[]{5,1,2});out.flush();check(in.readUnsignedByte()==5&&in.readUnsignedByte()==2,"auth method");
        byte[] u=LocalFlowProxy.USER.getBytes(StandardCharsets.US_ASCII),pw=secret.getBytes(StandardCharsets.US_ASCII);
        out.writeByte(1);out.writeByte(u.length);out.write(u);out.writeByte(pw.length);out.write(pw);out.flush();
        check(in.readUnsignedByte()==1&&in.readUnsignedByte()==(expected?0:1),"authentication result");
        return s;
    }
    private static InetSocketAddress request(Socket s,int command,int port)throws Exception{
        DataOutputStream out=new DataOutputStream(s.getOutputStream());DataInputStream in=new DataInputStream(s.getInputStream());
        out.write(new byte[]{5,(byte)command,0,1,127,0,0,1});out.writeShort(port);out.flush();
        check(in.readUnsignedByte()==5&&in.readUnsignedByte()==0&&in.readUnsignedByte()==0,"SOCKS success reply");
        int t=in.readUnsignedByte();check(t==1||t==4,"address type");
        byte[] ip=new byte[t==1?4:16];in.readFully(ip);return new InetSocketAddress(InetAddress.getByAddress(ip),in.readUnsignedShort());
    }
    private static void tcp(LocalFlowProxy proxy,int port)throws Exception{
        try(Socket s=auth(proxy,proxy.password(),true)){
            request(s,1,port);
            byte[] data={1,2,3,4};s.getOutputStream().write(data);s.getOutputStream().flush();
            byte[] result=new byte[4];new DataInputStream(s.getInputStream()).readFully(result);
            check(Arrays.equals(data,result),"TCP actual payload");
        }
    }
    public static void main(String[] args)throws Exception{
        ExecutorService service=Executors.newCachedThreadPool();
        AtomicReference<List<LocalFlowProxy.Route>> routes=new AtomicReference<>(List.of(new Route("cell",false),new Route("wifi1",false),new Route("wifi2",false)));
        try(ServerSocket echo=new ServerSocket(0,16,InetAddress.getByName("127.0.0.1"));
            DatagramSocket udp=new DatagramSocket(new InetSocketAddress("127.0.0.1",0));
            LocalFlowProxy proxy=new LocalFlowProxy(routes::get)){
            service.submit(()->{while(!echo.isClosed())try(Socket s=echo.accept()){byte[] b=s.getInputStream().readNBytes(4);s.getOutputStream().write(b);}catch(IOException e){break;}});
            service.submit(()->{while(!udp.isClosed())try{byte[] b=new byte[1024];DatagramPacket p=new DatagramPacket(b,b.length);udp.receive(p);udp.send(p);}catch(IOException e){break;}});
            try(Socket invalid=auth(proxy,"wrong",false)){}
            System.out.println("PASS rejects unauthenticated clients");
            for(int i=0;i<3;i++)tcp(proxy,echo.getLocalPort());
            for(String key:List.of("cell","wifi1","wifi2"))check(proxy.usage(key).connections()==1,"independent route selection: "+key);
            System.out.println("PASS three independent TCP flow selections and payload echo");
            routes.set(List.of(new Route("failed",true),new Route("fallback",false)));
            tcp(proxy,echo.getLocalPort());
            check(proxy.usage("fallback").connections()==1,"fallback");
            System.out.println("PASS unavailable route fallback");
            routes.set(List.of(new Route("udp",false)));
            try(Socket ctrl=auth(proxy,proxy.password(),true);DatagramSocket s=new DatagramSocket(new InetSocketAddress("127.0.0.1",0))){
                s.setSoTimeout(4000);
                InetSocketAddress relay=request(ctrl,3,0);
                ByteArrayOutputStream data=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(data);
                out.writeShort(0);out.writeByte(0);out.writeByte(1);out.write(new byte[]{127,0,0,1});out.writeShort(udp.getLocalPort());out.write(new byte[]{5,6,7});
                byte[] packet=data.toByteArray();s.send(new DatagramPacket(packet,packet.length,relay));
                byte[] answer=new byte[1024];DatagramPacket p=new DatagramPacket(answer,answer.length);s.receive(p);
                check(p.getLength()==13&&answer[10]==5&&answer[11]==6&&answer[12]==7,"UDP payload");
                check(proxy.usage("udp").up()==3,"UDP upload counted");
                long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);while(proxy.usage("udp").down()!=3&&System.nanoTime()<limit)Thread.sleep(10);
                check(proxy.usage("udp").down()==3,"UDP download counted");
            }
            System.out.println("PASS UDP relay and real byte counters");
        }finally{service.shutdownNow();}
    }
}
