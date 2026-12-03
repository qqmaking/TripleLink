package tw.triplelink.boost;
import java.util.Set;
public final class DownloadOverlapTest {
    private static void check(boolean v){if(!v)throw new AssertionError();}
    public static void main(String[] a){
        DownloadOverlap o=new DownloadOverlap();
        String s1="SIM 1 · 4G/5G",s2="SIM 2 · 4G/5G",w1="Wi-Fi 1",w2="Wi-Fi 2";
        Set<String> all=Set.of(s1,s2,w1,w2);
        o.record(s1,20,100);o.record(s2,20,1_000_000_001L);
        check(!o.summarize(all).bothSims());
        o.record(s2,0,200);check(!o.summarize(all).bothSims());
        o.record(s2,20,300);o.record(w1,10,400);o.record(w2,1,500);
        check(o.summarize(all).maxRoutes()==4&&o.summarize(all).bothSims());
        check(o.summarize(Set.of(s1,w1,w2)).maxRoutes()==3&&!o.summarize(Set.of(s1,w1,w2)).bothSims());
        System.out.println("PASS download overlap windows, zero-byte exclusion, completed-route filter");
    }
}
