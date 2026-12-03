package tw.triplelink.boost;

/** JNI entry points registered by the pinned MIT-licensed HevSocks5Tunnel. */
final class LocalTunnelEngine {
    static {System.loadLibrary("hev-socks5-tunnel");}
    static native boolean TProxyStartService(String path,int fd);
    static native boolean TProxyStopService();
    static native boolean TProxyIsRunning();
    static native long[] TProxyGetStats();
    private LocalTunnelEngine(){}
}
