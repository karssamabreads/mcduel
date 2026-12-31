package com.mcduel.client.vfx;

import com.mcduel.world.Board;
import static java.lang.Math.*;
import static com.mcduel.client.vfx.SummonVfx.ease;

/** The supplied green lens is at local +X (the player mirrors the file's X axis). */
public final class SynchroVfx implements SummonVfx {
    public static final String KEY="fx2153d9cd782a3f4576fb";
    private static final double BASE=3.16-CENTER_Y, TAU=2*PI;
    private final Board.Event event;
    private final long start;
    private final double yaw;
    private final int[] tuners, others;
    private final int rings;

    public SynchroVfx(Board.Event e,long start,double yaw) {
        this.event=e; this.start=start; this.yaw=yaw;
        int[] ids=e.materials(), levels=e.tunerLevels();
        if (levels==null || levels.length!=ids.length) levels=new int[ids.length];
        int n=0,total=0;
        for (int l:levels) if (l!=0) { n++; total+=max(0,l); }
        // No public tuner data (e.g. a substitute): use the authored count.
        rings=total==0?3:min(24,total);
        tuners=new int[n]; others=new int[ids.length-n];
        for (int i=0,a=0,b=0;i<ids.length;i++) {
            if (levels[i]!=0) tuners[a++]=ids[i]; else others[b++]=ids[i];
        }
    }
    public Board.Event event() { return event; }
    public long start() { return start; }
    public double yaw() { return yaw; }
    public String key() { return KEY; }
    public String title() { return "同调"; }
    public int tint() { return 0xff7effcb; }
    public double backgroundDepth() { return 0; }
    public double screenY(double y,double z) { return y-.15*z; }
    public double zoom(double t) { return 1-.55*ease(.41,.87,t)+.27*ease(1.84,2.27,t); }
    public double cameraY(double t) { return 4.52*ease(.41,.87,t)-2.22*ease(1.71,2.23,t); }
    private static double lift(double t) { return 5.04-1.7*ease(1.728,1.911,t); }
    public void cards(double t,CardSink sink) {
        if (t<0 || t>=DURATION) return;
        if (showingResult(t)) {
            double f=ease(2.06,2.32,t), land=ease(2.65,DURATION,t);
            if (f>.005) sink.draw(event.code(),0,2.3+.08*sin(4*t)+.4*(1-f),.42,
                    4.7*f+.33*sin(PI*f),.18*(1-f),land);
        } else {
            group(t,tuners,true,sink);
            group(t,others,false,sink);
        }
    }
    private void group(double t,int[] ids,boolean tuner,CardSink sink) {
        int n=ids.length;
        if (n==0) return;
        double arrive=tuner?0:ease(.41,.85,t), dissolve=tuner?ease(.35,.58,t):ease(1.31,1.73,t);
        double appear=ease(0,.144,t)*(1-dissolve);
        if (appear<.005) return;
        double radius=n==1?0:(.69+1.25*arrive)*appear;
        // A card fits inside the chord to its neighbours even while the group spins.
        double height=n==1?(1.75+1.28*arrive)*appear:min((1.0+1.17*arrive)*appear,1.49*radius*sin(PI/n));
        for (int i=0;i<n;i++) {
            double a=TAU*i/n+(tuner?-1:1)*(t*3.1+1.9*dissolve);
            double x=(tuner?1:-1)*1.68*(1-arrive)+radius*cos(a);
            double y=BASE+lift(t)*arrive+radius*sin(a);
            sink.draw(ids[i],x,y,.24+.10*cos(a)*arrive,height,.09*sin(a)+.34*dissolve,0);
        }
    }

    /** Both views draw the same expanding bands. Each is one ring, including its rim and ticks. */
    public record Band(double x,double y,double z,double radius,double pitch,double roll,double spin,
                       double width,double alpha,double gold) {
        double xx(double a) { return cos(roll)*cos(a)-sin(roll)*cos(pitch)*sin(a); }
        double yy(double a) { return sin(roll)*cos(a)+cos(roll)*cos(pitch)*sin(a); }
        double zz(double a) { return sin(pitch)*sin(a); }
        int color(int rgb,double gain) {
            return ((int)(255*clamp(alpha*gain,0,1))<<24)|(rgb&0xffffff);
        }
    }
    public void bands(double t,java.util.function.Consumer<Band> out) {
        if (t<.342 || t>=2.15) return;
        double turn=ease(.915,1.578,t), tilt=.43*sin(PI*turn), pitch=.21+1.3608*turn;
        double expand=ease(1.818,2.148,t), fade=1-ease(1.917,2.145,t);
        double merge=ease(1.34,1.72,t);
        for (int i=0;i<rings;i++) {
            double j=rings==1?0:2.*i/(rings-1)-1;
            double g=ease(.411+.069*j,.849+.069*j,t);
            if (g*fade<.005) continue;
            double d=j*g*(1.23+3.69*turn+1.06*expand);
            double r=g*(2.7*(2.2+j*.44*(1-turn)-.43*ease(1.533,1.749,t)+.035*sin(9*t+j+1))+5.85*expand);
            double w=g*min(.27,1.12/rings);
            out.accept(new Band(1.68*(1-g)-d*sin(tilt)*sin(pitch),BASE+lift(t)*g+d*cos(tilt)*sin(pitch),
                    -d*cos(pitch),r,pitch,tilt,t*(1.83-.52*j),w,g*fade,0));
            // The non-tuners turn into gold wave fronts that join the green bands, not extra permanent rings.
            if (merge>0 && merge<1 && others.length>0) {
                double wave=sin(PI*merge);
                out.accept(new Band(0,BASE+lift(t)+d*merge,0,r*merge,pitch*merge,tilt,-t*3,w*.66,wave,1));
            }
        }
    }
    private void circle(SparkSink sink,double x,double y,double r,double opacity,int rgb) {
        if (opacity<.01) return;
        int n=(int)(r*48)+16, color=((int)(opacity*255)<<24)|rgb;
        for (int i=0;i<n;i++) {
            double a=TAU*i/n;
            sink.draw(x+r*cos(a),y+r*sin(a),.135,color);
        }
    }
    public void sparks(double t,SparkSink sink) {
        if (t<0 || t>=DURATION) return;
        double open=ease(0,.165,t), vis=open*(1-ease(.315,.615,t));
        for (int sign:new int[]{-1,1}) {
            int rgb=sign==1?0x45ffb4:0xffd260;
            circle(sink,sign*1.68,BASE,1.25*open,vis,rgb);
            circle(sink,sign*1.68,BASE,1.38*open,.55*vis,rgb);
        }
        bands(t,b->{
            int n=clamp(1350/rings,64,216);
            for (int i=0;i<n;i++) {
                double a=TAU*i/n+b.spin, r=b.radius;
                double x=b.x+r*b.xx(a), y=screenY(b.y+r*b.yy(a),b.z+r*b.zz(a));
                sink.draw(x,y,min(.50,1.8*b.width+.1),b.color(b.gold>0?0xffb324:0x00ef92,.64));
                if (i%3==0) sink.draw(x,y,.15,b.color(b.gold>0?0xfff7bf:0xceffef,1));
            }
        });
        double beam=ease(1.57,1.91,t)*(1-ease(1.96,2.16,t));
        if (beam>0) for (int i=0;i<72;i++) {
            double y=-3+i*.22;
            sink.draw(0,y,1.9*beam,0x2412ffa7);
            sink.draw(0,y,.96*beam,0x884affbd);
            sink.draw(0,y,.43*beam,0xf5ffffff);
        }
        double burst=ease(1.9,2.02,t)*(1-ease(2.07,2.18,t));
        if (burst>0) for (int i=0;i<7;i++) sink.draw(0,2.3,burst*(2+i),0x4bddfff9);
        double show=ease(2.005,2.27,t)*(1-ease(2.76,3,t));
        circle(sink,0,2.3,4.38*show,show,0x55ffbd);
        circle(sink,0,2.3,4.75*show,show*.73,0xddfff3);
        for (int i=0;i<85;i++) {
            double a=i*2.4+t*.88, r=(1+(i*29%71)*.074)*ease(.22,.84,t);
            double f=ease(.2,.5,t)*(1-ease(2.61,3,t))*(.5+.5*sin(i+t*6));
            sink.draw(r*cos(a),cameraY(t)+r*sin(a),.12,(int)(f*255)<<24|(i%3==0?0xffdc72:0xaaefff));
        }
    }
}
