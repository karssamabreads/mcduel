package com.mcduel.client.vfx;

import com.mcduel.amfx.FxScene;
import com.mcduel.world.Board;
import java.util.Arrays;
import static java.lang.Math.*;
import static com.mcduel.client.vfx.SummonVfx.ease;

/** All coordinates are from the spectator's front view of the finished card. */
public final class LinkVfx implements SummonVfx {
    public static final String KEY="fx2ae8de4e1c56ed4d2768";
    static final double Y=5.7-CENTER_Y;
    // Right, upper right, up, ... counter-clockwise. Bit 4 is not a marker.
    private static final int[] MARKER={32,256,128,64,8,1,2,4};
    private static final int[] LEFT_TO_RIGHT={4,3,5,2,6,1,7,0};
    private final Board.Event event;
    private final long start;
    private final double yaw;
    private final FxScene scene;
    private final FxScene.Machine machine=new FxScene.Machine();
    private static final double[] SIGNALS=new double[8];
    private final int[] directions;
    private final double[] hit=new double[8];
    private final double unit;

    public LinkVfx(Board.Event e,long start,double yaw,FxScene scene) {
        this.event=e; this.start=start; this.yaw=yaw; this.scene=scene;
        // Remove only the sample choreography, once. Never put a duel's mask,
        // counts or timing in the cached scene shared by neighbouring tables.
        if (scene!=null && Arrays.stream(scene.layers).anyMatch(g->g.id.equals("arrowFace"))) {
            scene.layers=Arrays.stream(scene.layers).filter(g->!switch (g.id) {
                case "arrowFace","matPins","matTwist","matTail","matHead","matBits","matBraid",
                     "hitGlow","hitSpark","lockBurst","connectRays","resultPins" -> true;
                default -> false;
            }).toArray(FxScene.Group[]::new);
        }
        var pattern=e.linkPattern();
        int mask=pattern==null?0:pattern.markers()&0x1ef;
        int n=e.materials().length, arrows=Integer.bitCount(mask);
        unit=min(1,3.0/n);
        directions=new int[n];
        int[] targets=Arrays.stream(LEFT_TO_RIGHT).filter(j->(mask&MARKER[j])!=0).toArray();
        int[] weights=pattern==null?null:pattern.weights();
        boolean exact=weights!=null && weights.length==n && Arrays.stream(weights).allMatch(w->w>=1 && w<=8)
                && Arrays.stream(weights).sum()==arrows;
        Arrays.fill(hit,Double.POSITIVE_INFINITY);
        for (int i=0,k=0;i<n && arrows>0;i++) {
            int end=exact?k+weights[i]:(i+1)*arrows/n;
            // Alternate procedures can also have MORE cards than markers.
            for (int j=k;j<max(end,k+1);j++) {
                int dir=targets[j];
                directions[i]|=1<<dir;
                hit[dir]=min(hit[dir],begin(i)+.74);
            }
            k=end;
        }
    }
    public Board.Event event() { return event; }
    public long start() { return start; }
    public double yaw() { return yaw; }
    public String key() { return KEY; }
    public String title() { return "连接"; }
    public int tint() { return 0xff61edff; }
    public double backgroundDepth() { return 0; }
    public double duration() { return 4; }
    public double cameraY(double t) { return Y; }
    public double zoom(double t) { return .76; }
    public boolean showingResult(double t) { return t>=3.02; }
    private double begin(int i) { return .78+.72*i/max(1,directions.length-1); }
    private double source(int i) { return (i-(directions.length-1)*.5)*2.14*unit; }
    private double size(int i,double t) { return unit*ease(.24,.46,t)*(1-ease(begin(i),begin(i)+.2,t)); }
    private double result(double t) { return ease(3.02,3.28,t)+.08*sin(PI*ease(3.14,3.46,t)); }
    public void cards(double t,CardSink out) {
        if (t<0 || t>=duration()) return;
        if (showingResult(t)) {
            double f=result(t);
            if (f>.005) out.draw(event.code(),0,Y,.54+1.26*ease(3.02,3.28,t),3.57*f,0,ease(3.68,4,t));
        } else for (int i=0;i<directions.length;i++) {
            double f=size(i,t);
            if (f>.005) out.draw(event.materials()[i],source(i),Y,1.62,1.96*f,0,0);
        }
    }

    public interface Vertex { void put(double x,double y,double z,int color); }
    // The duel GUI has no world camera. Project the same original plate geometry
    // in its drawing order, skipping the reverse faces and using flat particles.
    public void backdrop(double t,Vertex out) {
        if (scene==null) return;
        for (var g:scene.layers) {
            if (!g.kind.equals("quad")) continue;
            for (int i=0;i<g.count;i++) {
                machine.run(g,t,duration(),i,SIGNALS);
                double[] a=machine.a;
                if (a[3]<.005 || a[2]>.001) continue;
                int color=machine.color(g);
                for (int j=13;j<25;j+=3) out.put(a[0]+a[j],a[1]+a[j+1]-CENTER_Y,0,color);
            }
        }
    }
    public void sparks(double t,SparkSink out) {
        if (scene==null) return;
        for (var g:scene.layers) {
            if (!g.particle()) continue;
            for (int i=0;i<g.count;i+=2) {
                machine.run(g,t,duration(),i,SIGNALS);
                double[] a=machine.a;
                if (a[3]>.015 && a[5]>.01 && abs(a[1]-5.7)<4.98 && abs(a[0])<7.3)
                    out.draw(a[0],a[1]-CENTER_Y,min(.8,a[5]),machine.color(g));
            }
        }
    }
    public void foreground(double t,Vertex out) {
        if (t<0 || t>=duration()) return;
        LinkGate gate=new LinkGate(out,t);
        for (int j=0;j<8;j++) gate.arrow(j,hit[j]);
        for (int i=0;i<directions.length;i++) {
            double d=t-begin(i);
            gate.pins(source(i),1.62,size(i,t),false);
            if (d<=0 || d>=.91) continue;
            // Only one vortex per real card, even if its energy later branches.
            if (directions[i]==0) gate.flight(source(i),unit,d,-1,true);
            for (int bits=directions[i];bits!=0;bits&=bits-1)
                gate.flight(source(i),unit,d,Integer.numberOfTrailingZeros(bits),bits==directions[i]);
        }
        if (showingResult(t)) gate.pins(0,.54+1.26*ease(3.02,3.28,t),result(t)*(1-ease(3.68,3.87,t)),true);
    }
}
