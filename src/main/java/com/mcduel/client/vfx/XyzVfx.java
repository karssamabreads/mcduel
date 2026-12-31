package com.mcduel.client.vfx;

import com.mcduel.world.Board;
import static java.lang.Math.*;
import static com.mcduel.client.vfx.SummonVfx.ease;

/** Card choreography for the horizontal galaxy, in spectator-local blocks. */
public record XyzVfx(Board.Event event, long start, double yaw) implements SummonVfx {
    public static final String KEY="fx36c38a150d5935c25ad2";
    private static final double CORE=1.24-CENTER_Y;
    public String key() { return KEY; }
    public String title() { return "超量"; }
    public int tint() { return 0xff81eaff; }
    public double backgroundDepth() { return 0; }
    public double screenY(double y,double depth) { return .76*y-.43*depth+.25; }

    // Match orbitCore in the supplied scene. Extra materials share the same
    // orbit at equal intervals instead of disappearing behind the first pair.
    private static double angle(double t) { return .12+2.35*t+2.94*t*t; }
    private static double radius(double t) {
        return (3.16+1.42*ease(.08,.66,t)-1.12*ease(.72,1.44,t))*(1-ease(1.37,1.93,t));
    }
    private static double altitude(double t,double a) {
        return CORE+(1-ease(1.37,1.93,t))*(1.05+1.52*ease(.1,.76,t)+.85*sin(a+.49)+.46*sin(3.4*t));
    }
    public void cards(double t,CardSink sink) {
        if (t<0 || t>=DURATION) return;
        if (showingResult(t)) {
            double rise=ease(2.06,2.41,t), land=ease(2.64,DURATION,t);
            if (rise>.01) sink.draw(event.code(),0,CORE*(1-rise)+.45*rise,1.58*rise,
                    2.98*rise+.18*sin(PI*rise),0,land);
            return;
        }
        if (t>=1.95) return;
        int[] ids=event.materials();
        double orbit=ease(.5,.98,t), stack=ease(1.37,1.93,t), r=radius(t);
        double pitch=min(1.72,8.4/ids.length);
        for (int i=0;i<ids.length;i++) {
            double f=(i+.5)/ids.length-.5, a=angle(t)+2*PI*i/ids.length;
            double appear=ease(.12*(f+.5),.32+.12*(f+.5),t);
            double h=min(2.08,pitch*1.24)*appear*(1-.43*orbit)*(1-.32*stack)*(1-ease(1.82,1.95,t));
            if (h<.02) continue;
            double x=f*ids.length*pitch*(1-orbit)-r*cos(a)*orbit;
            double y=(.48-.86*abs(f)-1.65*(1-appear))*(1-orbit)+altitude(t,a)*orbit;
            double z=1.18*(1-orbit)+.88*r*sin(a)*orbit+.18+.025*i*stack;
            sink.draw(ids[i],x,y,z,h,(-.34*f*(1-orbit)+.28*sin(a)*orbit)*(1-stack),0);
        }
    }

    private static int fade(int color,double alpha) {
        return (color&0xffffff)|((int)((color>>>24)*clamp(alpha,0,1))<<24);
    }
    // A shallow projection for the flat seat GUI. The world plays the original asset.
    public void sparks(double t,SparkSink sink) {
        if (t<0 || t>=DURATION) return;
        double cy=screenY(CORE,0), open=ease(.18,.93,t)*(1-ease(1.55,2.04,t));
        if (open>.01) {
            for (int i=0;i<225;i++) {
                double f=(i%75)/75., a=2*PI*(i/75)/3+6.1*f+1.8*t;
                double r=(.94+3.77*f)*open, x=r*cos(a), y=cy+.39*r*sin(a);
                sink.draw(x,y,.31*open,fade(0x531458ff,1-f*.7));
                sink.draw(x,y,.14*open,fade(0xe541b9ff,1-f*.85));
                if (i%3==0) sink.draw(x,y+.13*sin(i*5+t*3),.06,fade(0xffe5ffff,open));
            }
            for (int i=0;i<108;i++) {
                double a=2*PI*i/108, r=1.23*open;
                sink.draw(r*cos(a),cy+.39*r*sin(a),.13*open,0xffb7fbff);
            }
        }
        for (int i=0;i<70;i++) {
            double a=i*2.4+t*.47, r=1.2+3.68*((i*29)%71)/71.;
            double light=ease(.03,.47,t)*(1-ease(2.5,2.96,t))*(.66+.33*sin(t*5+i));
            sink.draw(r*cos(a),.31+.62*r*sin(a),.08,fade(0xffb8efff,light));
        }
        int count=event.materials().length;
        int steps=clamp(192/max(1,count),1,32);
        for (int i=0;i<count && t<2.04;i++) for (int k=steps;k>=0;k--) {
            double f=k/(double)steps, u=t-f*.16;
            if (u<=0 || u>=1.95) continue;
            double a=angle(u)+2*PI*i/count, r=radius(u), x=-r*cos(a);
            double y=screenY(altitude(u,a),.88*r*sin(a));
            sink.draw(x,y,.26-.16*f,fade(0xeeffad21,(1-f)*ease(0,.2,t)));
            if (k<3) sink.draw(x,y,.15,0xfffffed7);
        }
        double flash=ease(1.9,2.015,t)*(1-ease(2.035,2.34,t));
        double beam=ease(1.97,2.16,t)*(1-ease(2.32,2.7,t));
        for (int i=0;i<55 && beam>.01;i++) {
            double f=i/55., y=cy+5.19*f*ease(1.97,2.16,t);
            sink.draw(0,y,.94*beam,fade(0x292e99ff,1-f*f));
            sink.draw(0,y,.42*beam,fade(0x994ddfff,1-f*f));
            sink.draw(0,y,.19*beam,fade(0xfff1ffff,1-f*f));
        }
        for (int i=1;i<7 && flash>0;i++) sink.draw(0,cy,.37*i*flash,0x61d6faff);
        double wave=ease(2.01,2.84,t);
        if (wave>0 && wave<1) for (int i=0;i<112;i++) {
            double a=i*2*PI/112+t, r=5.06*sqrt(wave);
            sink.draw(r*cos(a),cy+.39*r*sin(a),.11,fade(0xffa4efff,1-wave));
        }
    }
}
