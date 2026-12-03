package tw.triplelink.boost;

import java.util.*;

/** App-layer download progress in shared one-second monotonic time windows.
 * No inference about the physical radio or other apps' traffic. */
final class DownloadOverlap {
    record Summary(int maxRoutes, boolean bothSims){}
    private final Map<Long,Set<String>> windows=new HashMap<>();
    synchronized void record(String route,long bytes,long nowNanos){
        if(bytes<=0)return;
        long bucket=Math.floorDiv(nowNanos,1_000_000_000L);
        windows.computeIfAbsent(bucket,k->new HashSet<>()).add(route);
    }
    synchronized Summary summarize(Set<String> completeRoutes){
        int max=0;boolean both=false;
        for(Set<String> seen:windows.values()){
            Set<String> valid=new HashSet<>(seen);valid.retainAll(completeRoutes);
            max=Math.max(max,valid.size());
            boolean s1=valid.stream().anyMatch(s->s.startsWith("SIM 1 ·"));
            boolean s2=valid.stream().anyMatch(s->s.startsWith("SIM 2 ·"));
            both|=s1&&s2;
        }
        return new Summary(max,both);
    }
}
