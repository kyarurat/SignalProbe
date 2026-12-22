package top.kyarurat.signalprobe;

import java.util.Locale;
import top.kyarurat.signalprobe.MotionStats.Reference;

/** An independent track on the equator. One degree of longitude is 111195.08 m here. */
final class MotionCheck {
    private static int assertions;
    private static void check(boolean ok,String message) {
        assertions++;
        if(!ok)throw new AssertionError(message);
    }
    private static void near(double a,double b) {
        check(Math.abs(a-b)<1e-6,"expected "+b+" got "+a);
    }
    private static double east(double m) { return m/111195.0802335329; }
    private static Reference frame(String mode,long tick,double expected) {
        return new Reference(mode,7,1000,500,tick,0,0,5,0,east(expected));
    }
    private static void series() {
        Reference first=frame("drift",0,0);
        MotionStats s=new MotionStats(true,first);
        check(s.durationMs()==0 && !s.diagnostic(true,true,1001).contains(" lat="),"empty series");
        check(!s.add(999,0,0,false,first),"before start");
        check(!s.add(1000,0,Double.NaN,false,first),"NaN");
        check(!s.add(1000,-91,0,false,first),"latitude");
        check(!s.add(1000,0,181,false,first),"longitude");
        check(s.add(1000,0,0,false,first),"first");
        check(!s.add(1000,0,1,false,first),"duplicate stamp");
        check(s.add(1500,0,east(3),false,frame("drift",1,3)),"east");
        check(!s.add(1400,0,0,false,first),"late callback");
        check(s.add(2000,0,east(-5),false,frame("drift",2,-5)),"west");
        check(s.outside==0,"boundary");
        check(s.add(2500,0,east(-5),false,frame("drift",4,1)),"reference has advanced");
        check(s.add(3000,0,east(-6),false,frame("drift",4,-4)),"unexpected observation");
        check(s.durationMs()==2000 && s.count==5 && s.changes==3,"counts");
        check(s.comparisonCount==4 && s.matched==3 && s.outside==1,"matching and bounds");
        near(s.distance,6);
        near(s.max,6);
        near(s.step,8);
        near(s.mean,3.8);
        near(s.maxError,2);
        String out=s.diagnostic(false,true,3051);
        check(out.contains("source=selftest") && out.contains("mode=drift tick=4") && out.contains("ageMs=51")
                && out.contains(" lat=0.0000000000 lon=-0.") && out.contains("distance=6.000000"),"diagnostic fields");
        check(!s.sameSeries(null) && !s.sameSeries(frame("offset",5,0)),"mode changed");
        check(!s.sameSeries(new Reference("drift",8,1000,500,5,0,0,5,0,0)),"revision changed");
        check(!s.sameSeries(new Reference("drift",7,1100,500,5,0,0,5,0,0)),"clock shifted");
        check(!s.sameSeries(new Reference("drift",7,1000,500,5,1,0,5,0,0)),"center changed");
        check(!s.add(3500,0,east(4),false,frame("fixed",5,0)) && s.count==5,"no mixed tracks");
    }
    private static void callbacks() {
        MotionStats local=new MotionStats(false,null);
        check(local.add(200,12,130,false,null),"offline observation");
        check(local.add(300,12+east(40),130,false,null),"new observation");
        near(local.distance,40);
        near(local.mean,20);
        check(local.outside==0 && local.comparisonCount==0 && !local.diagnostic(false,false,301).contains(" lat="),
                "local mode has no radius or exact coordinates in its dump");
        Reference config=frame("offset",0,4);
        MotionStats offset=new MotionStats(false,config);
        check(offset.add(1000,0,east(4),true,config),"tagged fix");
        check(offset.syntheticCount==1 && offset.comparisonCount==1 && offset.matched==1,"tagged comparison");
        check(offset.diagnostic(true,true,1050).contains(" lat="),"tagged location is available");
        check(offset.add(1500,0,east(4),false,frame("offset",1,4)),"unmarked fix");
        check(offset.changes==0 && offset.syntheticCount==1 && offset.comparisonCount==1,"unattributed");
        check(!offset.diagnostic(true,true,1520).contains(" lat="),"no stale coordinates");
        near(offset.max,4);
        near(offset.step,0);
        MotionStats fixed=new MotionStats(true,frame("fixed",0,0));
        for(int i=0;i<1000;i++) {
            check(fixed.add(1000L+i*500L,0,0,false,frame("fixed",i,0)),"stationary");
        }
        check(fixed.changes==0 && fixed.outside==0 && fixed.matched==1000,"fixed remains constant");
        check(fixed.add(501000,0,east(0.02),false,frame("fixed",1000,0)) && fixed.outside==1,"fixed has zero radius");
    }
    public static void main(String[] args) {
        Locale.setDefault(Locale.GERMANY);
        near(MotionStats.meters(0,179.99999,0,-179.99999),2.22390160467);
        near(MotionStats.meters(90,30,90,-90),0);
        near(MotionStats.meters(0,0,0,180),20015114.442036);
        series();
        callbacks();
        System.out.println("PASS "+assertions+" motion checks covering bounds, timing, measurement, privacy and comparison");
    }
}
