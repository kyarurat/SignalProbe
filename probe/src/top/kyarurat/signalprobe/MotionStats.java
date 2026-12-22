package top.kyarurat.signalprobe;

import java.util.Locale;

/** Constant-space statistics for a single uninterrupted series of Location readings. */
final class MotionStats {
    private static final double EARTH_M=6371008.8;
    private static final double MATCH_M=0.001;

    /** The reference is optional. Neither the count nor the measured position comes from it. */
    static final class Reference {
        final String mode;
        final long revision, start, intervalMs, tick;
        final double centerLat, centerLon, radius, expectedLat, expectedLon;

        Reference(String mode,long revision,long start,long intervalMs,long tick,
                  double centerLat,double centerLon,double radius,double expectedLat,double expectedLon) {
            if(!("fixed".equals(mode) || "offset".equals(mode) || "drift".equals(mode)) ||
                    revision<0 || start<0 || tick<0 || intervalMs<=0 ||
                    !valid(centerLat,centerLon) || !valid(expectedLat,expectedLon) ||
                    !(radius>=0 && radius<=1000))throw new IllegalArgumentException();
            this.mode=mode;
            this.revision=revision;
            this.start=start;
            this.intervalMs=intervalMs;
            this.tick=tick;
            this.centerLat=centerLat;
            this.centerLon=centerLon;
            this.radius="fixed".equals(mode) ? 0 : radius;
            this.expectedLat=expectedLat;
            this.expectedLon=expectedLon;
        }
        boolean sameSeries(Reference other) {
            return other!=null && revision==other.revision && start==other.start && mode.equals(other.mode)
                    && intervalMs==other.intervalMs && radius==other.radius
                    && centerLat==other.centerLat && centerLon==other.centerLon;
        }
    }

    private final boolean selftest;
    final Reference reference;
    long count, changes, outside, syntheticCount, comparisonCount, matched;
    long tick=-1, firstMs=-1, lastMs=-1;
    double distance, max, mean, step, maxError;
    private double originLat, originLon, lastLat, lastLon;
    private boolean tagged;

    MotionStats(boolean selftest,Reference reference) {
        this.selftest=selftest;
        this.reference=reference;
    }
    boolean sameSeries(Reference next) {
        return reference==null ? next==null : reference.sameSeries(next);
    }
    private static boolean valid(double lat,double lon) {
        return lat>=-90 && lat<=90 && lon>=-180 && lon<=180;
    }
    static double meters(double a,double b,double c,double d) {
        double dy=Math.sin(Math.toRadians(c-a)/2), dx=Math.sin(Math.toRadians(d-b)/2);
        double chord=dy*dy+Math.cos(Math.toRadians(a))*Math.cos(Math.toRadians(c))*dx*dx;
        return 2*EARTH_M*Math.asin(Math.sqrt(Math.min(1,chord)));
    }
    boolean add(long measuredMs,double lat,double lon,boolean signalLabTag,Reference now) {
        if(!sameSeries(now) || !valid(lat,lon) || measuredMs<0 || measuredMs<=lastMs ||
                (now!=null && measuredMs<now.start))return false;
        if(count==0) {
            firstMs=measuredMs;
            originLat=now==null ? lat : now.centerLat;
            originLon=now==null ? lon : now.centerLon;
        } else {
            double jump=meters(lastLat,lastLon,lat,lon);
            step=Math.max(step,jump);
            if(lastLat!=lat || lastLon!=lon)changes++;
        }
        lastMs=measuredMs;
        lastLat=lat;
        lastLon=lon;
        tagged=!selftest && signalLabTag;
        if(tagged)syntheticCount++;
        count++;
        distance=meters(originLat,originLon,lat,lon);
        max=Math.max(max,distance);
        mean+=(distance-mean)/count;
        if(now!=null) {
            if(distance>now.radius+1e-6)outside++;
            tick=(measuredMs-now.start)/now.intervalMs;
            // The provider may already have moved to another output by the time we query it.
            // Unmarked Android callbacks have no reliable attribution to SignalLab.
            if((selftest || tagged) && tick==now.tick) {
                comparisonCount++;
                double error=meters(lat,lon,now.expectedLat,now.expectedLon);
                maxError=Math.max(maxError,error);
                if(error<=MATCH_M)matched++;
            }
        }
        return true;
    }
    long durationMs() { return lastMs-firstMs; }
    String diagnostic(boolean running,boolean confirmed,long now) {
        long age=count==0 ? -1 : Math.max(0,now-lastMs);
        return "running="+running+" source="+(selftest ? "selftest" : "gps")
                +" confirmed="+(confirmed && reference!=null)
                +" revision="+(reference==null ? -1 : reference.revision)
                +" mode="+(reference==null ? "local" : reference.mode)
                +" tick="+tick+" count="+count+" durationMs="+durationMs()
                +" changes="+changes+" syntheticCount="+syntheticCount
                +" comparisonCount="+comparisonCount+" matched="+matched+" outside="+outside+" ageMs="+age
                +String.format(Locale.US," distance=%.6f max=%.6f mean=%.6f step=%.6f maxError=%.6f",
                    distance,max,mean,step,maxError)
                +(count!=0 && (selftest || tagged) ? String.format(Locale.US," lat=%.10f lon=%.10f",lastLat,lastLon) : "");
    }
}
