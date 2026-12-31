package com.mcduel.client.vfx;

import com.mcduel.amfx.FxScene;
import com.mcduel.world.Board;
import static com.mcduel.client.vfx.SummonVfx.ease;
import static java.lang.Math.*;

/** The file supplies the altar and two invisible card anchors. Only the duel
 * knows the identities, multiplicity and destination of the actual cards. */
public final class RitualVfx implements SummonVfx {
    public static final String KEY="fx3e25d976d5c48bac41fd";
    public static final double OFFER=.60, REVEAL=2.75;
    private static final double[] SIGNALS=new double[8];
    private final Board.Event event;
    private final long start;
    private final double yaw;
    private final FxScene scene;
    private final FxScene.Machine machine=new FxScene.Machine();

    public RitualVfx(Board.Event event,long start,double yaw,FxScene scene) {
        this.event=event; this.start=start; this.yaw=yaw; this.scene=scene;
    }
    public Board.Event event() { return event; }
    public long start() { return start; }
    public double yaw() { return yaw; }
    public String title() { return "仪式"; }
    public String key() { return KEY; }
    public int tint() { return 0xff75ccff; }
    public double backgroundDepth() { return 0; }
    public double duration() { return 4; }
    public boolean showingResult(double t) { return t>=REVEAL; }
    // Reserve space below the tilted outer ring, above the hand. GUI only.
    public double zoom(double t) { return .85; }
    public double cameraY(double t) { return 1.04; }
    public void cards(double t,CardSink sink) { cards(t,false,sink); }
    public void screenCards(double t,CardSink sink) { cards(t,true,sink); }
    public void sparks(double t,SparkSink sink) { /* projected with the altar */ }

    private void cards(double t,boolean gui,CardSink out) {
        if (t<0 || t>=duration()) return;
        if (showingResult(t)) {
            double rise=ease(REVEAL,3.175,t), grow=ease(REVEAL,3.05,t);
            double height=(gui?4.86:2.51)*(grow+.065*sin(PI*rise));
            if (height>.01) out.draw(event.code(),0,gui?.52+1.17*rise:1.2+1.35*rise-CENTER_Y,0,
                    height,0,ease(3.66,4,t));
            return;
        }
        if (t>=OFFER) return;
        int[] cards=event.materials();
        int cols=min(cards.length,(int)ceil(sqrt(2.35*cards.length))), rows=(cards.length+cols-1)/cols;
        double enter=ease(0,.115,t), gather=ease(.425,OFFER,t), open=1-gather;
        double h=min(6.35/(1+(rows-1)*1.16),12.1/(cols*.81))*(gui?1:.65);
        double size=h*open*(.72+.28*enter+.032*sin(PI*enter));
        if (size<.01) return;
        for (int i=0;i<cards.length;i++) {
            int row=i/cols, count=min(cols,cards.length-row*cols);
            double u=i%cols-(count-1)*.5, v=(rows-1)*.5-row;
            double x=u*.81*h*open;
            double y=(gui?1.32:2.96-CENTER_Y)+v*1.16*h-.22*(1-enter)+.05*sin(7*t);
            y=y*open+(gui?.55:1.25-CENTER_Y)*gather;
            out.draw(cards[i],x,y,0,size,open*(.026*cos(6*t)-.019*u),0);
        }
    }

    // Local card coordinates, height = 1. Thin blue light leaks past the rim;
    // the same face-on frame is used on the table and in both seat views.
    public void frame(double t,LinkVfx.Vertex out) {
        boolean result=showingResult(t);
        double intensity=(result?1-ease(3.62,3.93,t):1)*(.87+.13*sin(t*16));
        if (intensity<.01) return;
        int rgb=result?0xffc349:0x1384ff;
        for (int i=7;i>=0;i--) {
            double d=.009+i*.009;
            int alpha=(int)(intensity*(i==0?240:85*(1-i/8.)));
            box(out,0,0,.343+d,.5+d,alpha<<24|rgb);
        }
        box(out,0,0,.347,.504,((int)(222*intensity)<<24)|(result?0xfff4b6:0xbcefff));
        if (!result) for (int i=0;i<24;i++) {
            double u=(t*2.15+i*.618)%1, x=(i%2==0?-1:1)*(.356+.038*sin(i*17.)+.027);
            double y=u*1.18-.59;
            int alpha=(int)(200*sin(PI*u));
            box(out,x,y,.002,.009+.024*u,alpha<<24|0x72dfff);
        }
    }
    private static void box(LinkVfx.Vertex v,double x,double y,double w,double h,int color) {
        v.put(x-w,y-h,-.004,color); v.put(x+w,y-h,-.004,color);
        v.put(x+w,y+h,-.004,color); v.put(x-w,y+h,-.004,color);
    }

    // The world plays the unmodified file. Flatten those same layers for the
    // seat view, keeping the engraved floor tilted and particles facing us.
    public void altar(double t,LinkVfx.Vertex out) {
        if (scene==null || t<0 || t>=duration()) return;
        for (var g:scene.layers) {
            if (g.id.equals("cardIn") || g.id.equals("cardOut")) continue;
            for (int i=0;i<g.count;i++) {
                machine.run(g,t,duration(),i,SIGNALS);
                double[] a=machine.a;
                if (a[3]<.006) continue;
                int color=machine.color(g);
                double x=a[0],y=.86*a[1]+.54*a[2];
                if (g.kind.equals("quad")) {
                    for (int j=13;j<25;j+=3) out.put(x+a[j],y+.86*a[j+1]+.54*a[j+2],0,color);
                } else if (g.particle()) {
                    double r=max(.022,.5*a[5]);
                    if (g.kind.equals("halo")) {
                        diamond(out,x,y,r*1.32,(color&0xffffff)|((color>>>27)<<24));
                        diamond(out,x,y,r*.83,(color&0xffffff)|((color>>>26)<<24));
                        r*=.46;
                    }
                    diamond(out,x,y,r,color);
                } else if (g.kind.equals("field")) {
                    double r=a[5]*.5;
                    for (int j=0;j<64;j++) {
                        double u=j*PI/32, v=u+PI/32;
                        out.put(x+r*cos(u),y+.54*r*sin(u),0,color);
                        out.put(x+r*cos(v),y+.54*r*sin(v),0,color);
                        out.put(x+.96*r*cos(v),y+.54*.96*r*sin(v),0,color);
                        out.put(x+.96*r*cos(u),y+.54*.96*r*sin(u),0,color);
                    }
                }
            }
        }
    }
    private static void diamond(LinkVfx.Vertex out,double x,double y,double r,int color) {
        out.put(x-r,y,0,color); out.put(x,y+r,0,color);
        out.put(x+r,y,0,color); out.put(x,y-r,0,color);
    }
}
