package com.mcduel.client.vfx;

import com.mcduel.world.Board;
import static java.lang.Math.*;
import static com.mcduel.client.vfx.SummonVfx.ease;

public record FusionVfx(Board.Event event, long start, double yaw) implements SummonVfx {
    public String key() { return "fx5840a2bee73beb52076f"; }
    public String title() { return "融合"; }
    public int tint() { return 0xffbb79ff; }
    public double backgroundDepth() { return .55; }
    public void cards(double t,CardSink sink) {
        if (t<0 || t>=3) return;
        int[] ids=event.materials();
        if (t<2.06) {
            for (int i=0;i<ids.length;i++) {
                double shift=.19*i/max(1,ids.length-1);
                double draw=ease(shift,.26+shift,t), pull=ease(.48+shift,1.86+shift,t);
                double angle=2*PI*i/ids.length+.56*t+6.8*pull*pull;
                double radius=(2.45+.46*(1-draw))*(1-pull);
                double h=min(1.54,12.0/ids.length)*draw*(1-pull*.88)*(1-ease(.90,1,pull));
                if (h>.02) sink.draw(ids[i],radius*cos(angle),radius*sin(angle),
                        .98-.77*pull,h,.14*sin(angle)+pull*pull*2*PI,0);
            }
        } else {
            double rise=ease(2.06,2.43,t), land=ease(2.63,3,t);
            if (rise>.01) sink.draw(event.code(),0,0,.2+1.1*rise,2.64*rise,-.36*(1-rise),land);
        }
    }
    /** A compact two-arm spiral and shock ring for the flat duel screen. */
    public void sparks(double t,SparkSink sink) {
        double open=ease(0,.3,t)*(1-ease(1.72,2.13,t));
        if (open>.01) for (int arm=0;arm<2;arm++) for (int i=0;i<96;i++) {
            double f=i/96., a=arm*PI+8*f+4*f*f+1.42*t+.72*t*t;
            double r=3.04*open*(1-f), x=r*cos(a), y=r*sin(a);
            double s=(.21+.18*(1-f))*open;
            sink.draw(x,y,s*1.8,arm==0?0x392047ff:0x39ff6500);
            sink.draw(x,y,s,arm==0?0xe34186ff:0xe3ff9137);
            if (i%4==0) sink.draw(x,y,s*.36,arm==0?0xffa7faff:0xffffed94);
        }
        double burst=ease(1.98,2.24,t), fade=1-ease(2.34,2.92,t);
        if (burst>0 && fade>0) for (int i=0;i<88;i++) {
            double a=2*PI*i/88+t, r=2.92*burst+.28*(t-2.24);
            sink.draw(r*cos(a),r*sin(a),.14*fade,i%4==0?0xffffdc82:0xffba87ff);
        }
        double flash=ease(1.60,2.09,t)*(1-ease(2.09,2.38,t));
        for (int i=1;i<=5 && flash>0;i++) sink.draw(0,0,i*.55*flash,0x55fff6dd);
    }
}
