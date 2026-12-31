package com.mcduel.client.vfx;

import static java.lang.Math.*;
import static com.mcduel.client.vfx.SummonVfx.ease;

/** Variable parts of the four-second V2 gate, shared by both views. */
final class LinkGate {
    private final LinkVfx.Vertex out;
    private final double t;
    LinkGate(LinkVfx.Vertex out,double t) { this.out=out; this.t=t; }
    private void v(double x,double y,double z,int c) { out.put(x,LinkVfx.Y+y,z,c); }
    private static int color(int rgb,double opacity) { return rgb|((int)(255*clamp(opacity,0,1))<<24); }
    private static double reach(int dir) { return dir<0?0:4.092+.8184*(dir&1); }
    private void strip(double x,double y,double u,double w,double z,double dx,double dy,int c) {
        v(x-dx,y-dy,z,c); v(u-dx,w-dy,z,c); v(u+dx,w+dy,z,c); v(x+dx,y+dy,z,c);
    }
    private void glow(double x,double y,double z,double radius,int rgb,double alpha) {
        for (int j=1;j<=3;j++) {
            double r=radius*j/3;
            int c=color(rgb,alpha/(j*j));
            v(x-r,y,z,c); v(x,y-r,z,c); v(x+r,y,z,c); v(x,y+r,z,c);
        }
    }
    void pins(double x,double z,double mag,boolean result) {
        if (mag<.005) return;
        double w=(result?1.36:.78)*mag,h=(result?1.93:1.09)*mag;
        double len=(result?.42:.31)*mag,thick=.033*mag;
        int c=color(0x9efaff,min(1,mag*3));
        for (int i=0;i<4;i++) {
            int sx=i<2?1:-1, sy=1-2*(i&1);
            double a=x+w*sx,b=h*sy;
            strip(a,b,a-len*sx,b,z,0,thick,c);
            strip(a,b,a,b-len*sy,z,thick,0,c);
        }
    }
    void arrow(int dir,double hit) {
        double open=ease(0,.46,t), close=ease(3.68,4,t);
        double a=dir*PI/4-.52*(1-open)+.24*close, dx=cos(a),dy=sin(a);
        double g=.0132*(.58+.42*open-.36*close), tip=(347+62*(dir&1))*g, base=tip-53*g;
        double d=t-hit, on=ease(-.035,.045,d), vis=ease(.07,.36,t)*(1-ease(3.62,4,t));
        int c=color(((146+(int)(109*on))<<16)|((146-(int)(128*on))<<8)|(149-(int)(95*on)),vis);
        double x=dx*(tip-4.6*g),y=dy*(tip-4.6*g),half=48.5*g;
        double z=58*g;
        v(x,y,z,c); v(dx*base-dy*half,dy*base+dx*half,z,c);
        v(dx*base+dy*half,dy*base-dx*half,z,c); v(x,y,z,c);
        if (d<-.055 || t>=3.91) return;
        double r=reach(dir), flash=1-ease(.055,.4,d);
        x=dx*r*g/.0132; y=dy*r*g/.0132;
        glow(x,y,z+.04,.78+.30*flash,0xff082f,(.34+.53*flash)*(1-close));
        if (d<.4) {
            double life=clamp((d+.025)/.34,0,1), f=sin(PI*life);
            glow(x,y,z+.06,.63,0xfff3d8,f);
            for (int i=0;i<16;i++) {
                double b=i*PI/8, u=cos(b),w=sin(b), from=.16+.57*life, to=from+(.25+.5*(i%2))*f;
                strip(x+from*u,y+from*w,x+to*u,y+to*w,z+.09,-.038*f*w,.038*f*u,color(i%2==0?0xff2754:0xfff9df,f));
            }
        }
        double ray=ease(2.27,2.35,t)*(1-ease(2.75,2.92,t));
        if (ray>0) {
            double p=1-ease(2.28,2.7,t), tail=1-ease(2.69,2.91,t);
            strip(x*p,y*p,x*tail,y*tail,.87,-dy*.15,dx*.15,color(0xff143e,ray*.83));
            strip(x*p,y*p,x*tail,y*tail,.89,-dy*.045,dx*.045,color(0xfff7db,ray));
        }
    }

    void flight(double sx,double unit,double d,int dir,boolean primary) {
        double a=dir*PI/4, r=reach(dir), dx=cos(a),dy=sin(a), ex=r*dx,ey=r*dy;
        double p=ease(.14,.74,d), arch=sin(PI*p);
        double x=sx+(ex-sx)*p, y=ey*p+.48*arch, z=1.62+1.05*arch-.8*p;
        double vis=ease(0,.065,d)*(1-ease(.65,.77,d));
        double e=unit*(.15+.85*ease(0,.12,d))*(1-.94*ease(.32,.74,d));
        // One funnel at the original source. Its secondary branches separate
        // only after the card has begun to dissolve.
        if (!primary) vis*=ease(.16,.38,d);
        if (vis>.005) {
            for (int strand=0;strand<2;strand++) {
                for (int i=0;i<32;i++) {
                    double f=i/32., next=f+1./32, u=f*3.6*PI+strand*PI-22*d, w=u+3.6*PI/32;
                    double ra=(.16+1.12*f)*e, rb=(.16+1.12*next)*e, width=(.069+.14*f)*e;
                    double ax=x+ra*cos(u),ay=y+(2.05*f-1.025)*e,az=z+ra*sin(u);
                    double bx=x+rb*cos(w),by=y+(2.05*next-1.025)*e,bz=z+rb*sin(w);
                    int c=color(strand==0?0xff103c:0xfffdf4,vis*(.68+.32*f));
                    v(ax,ay-width,az,c); v(bx,by-width,bz,c); v(bx,by+width,bz,c); v(ax,ay+width,az,c);
                }
            }
            glow(x,y,z,.72*unit,0xff2044,vis);
            glow(x,y,z+.03,.4*unit,0xfff6ed,vis);
            for (int i=0;i<22;i++) {
                double b=i*2.4+d*14, rad=(.41+(i*7%17)/14.)*e;
                glow(x+rad*cos(b),y+rad*sin(b)*1.3,z+.12,.065,i%3==0?0xfffbea:0xff2251,vis);
            }
        }
        double fade=ease(.14,.24,d)*(1-ease(.74,.9,d));
        if (fade<=0) return;
        for (int strand=0;strand<2;strand++) {
            double px=x,py=y,pz=z;
            for (int i=1;i<=28;i++) {
                double f=i/28., q=ease(.14,.74,d-.34*f*(1-ease(.64,.88,d))), h=sin(PI*q);
                double b=f*18-d*22+strand*PI, rad=(.075+.16*f)*h;
                double u=sx+(ex-sx)*q-dy*rad*cos(b), w=ey*q+.48*h+dx*rad*cos(b), depth=1.62+1.05*h-.8*q+rad*sin(b);
                double width=(.098-.053*strand)*(1-.65*f);
                int c=color(strand==0?0xff143b:0xffffff,fade*(1-.42*f));
                v(px+dy*width,py-dx*width,pz,c); v(u+dy*width,w-dx*width,depth,c);
                v(u-dy*width,w+dx*width,depth,c); v(px-dy*width,py+dx*width,pz,c);
                if (i%2==0) glow(u,w,depth,.21*(1-.65*f),strand==0?0xff0c37:0xfff9f2,fade*.6);
                px=u; py=w; pz=depth;
            }
        }
    }
}
