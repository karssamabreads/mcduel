package com.mcduel.client.vfx;

import com.mcduel.amfx.FxScene;
import com.mcduel.world.Board;
import static com.mcduel.world.ArenaFit.*;
import static com.mcduel.client.vfx.SummonVfx.ease;
import static java.lang.Math.*;

/** Local axes: X along the caster's back row, +Z towards the caster, Y up.
 * No camera coordinates or physical arena scale enter this timeline. */
public final class PendulumVfx implements SummonVfx {
    public static final String KEY="fx64385f675a1c37da0ce6";
    public static final double UNIT=2*COLUMN/3.65;
    private static final double[] SIGNALS=new double[8];
    private final Board.Event event;
    private final long start;
    private final FxScene.Machine machine=new FxScene.Machine();
    private final FxScene.Group[] layers;
    private final int[] slots;
    private final Board.Card[] pillars=new Board.Card[2];
    public PendulumVfx(Board.Event event,long start,FxScene scene) {
        this.event=event; this.start=start;
        slots=event.pendulum().slots();
        for (var c:event.pendulum().pillars()) if (!c.hidden() && c.scale()!=null && c.code()>0)
            pillars[left(c.slot())?0:1]=c;
        layers=scene==null?new FxScene.Group[0]:scene.layers.clone();
        // The V1 file uses m=5 for the sample stream count. Only specialize
        // local copies; never modify the asset cached for other duels.
        for (int i=0;i<layers.length;i++) {
            var g=layers[i];
            if (!g.id.startsWith("flow") && !g.id.startsWith("hit")) continue;
            var copy=new FxScene.Group();
            copy.kind=g.kind; copy.id=g.id; copy.count=g.count; copy.salt=g.salt;
            copy.out=g.out; copy.colors=g.colors; copy.code=g.code.clone();
            for (int k=0;k<copy.code.length;k+=4) if (copy.code[k]==0 && copy.code[k+1]==5) {
                copy.code[k+1]=slots.length;
                break;
            }
            layers[i]=copy;
        }
    }
    public static Board.Event hold(int owner) {
        return new Board.Event("PENDULUM_HOLD",owner*15,-1,0,0,new int[0],null,null,null,
                new Board.Pendulum(new int[0],new Board.Card[0]));
    }
    public static boolean valid(Board.Event e) {
        var p=e.pendulum();
        if (e.src()<0 || e.src()>=30 || p==null || p.slots()==null || p.pillars()==null || e.materials()==null
                || p.slots().length!=e.materials().length || p.slots().length>7) return false;
        if (e.kind().equals("PENDULUM_OPEN") || e.kind().equals("PENDULUM_HOLD")) return p.slots().length==0;
        if (p.slots().length==0 || e.kind().equals("PENDULUM_DROP") && (p.slots().length!=1 || p.slots()[0]!=e.src())) return false;
        for (int i:p.slots()) if (i<0 || i>=30 || i%15>=7 || i/15!=e.src()/15) return false;
        return true;
    }
    public static boolean left(int slot) { return slot%15==7 || slot%15==13; }
    public static int scaleTint(int slot) { return left(slot)?0xff67daff:0xffff878d; }
    public Board.Event event() { return event; }
    public long start() { return start; }
    public double yaw() { return 0; }
    public int owner() { return event.src()/15; }
    public String title() { return "灵摆"; }
    public String key() { return KEY; }
    public int tint() { return 0xff83ffda; }
    public double backgroundDepth() { return 0; }
    public boolean waiting() { return event.kind().equals("PENDULUM_HOLD"); }
    public boolean dropping() { return event.kind().equals("PENDULUM_DROP"); }
    public boolean defense() { return event.pendulum().defense(); }
    public double duration() {
        return switch(event.kind()) {
            case "PENDULUM_OPEN" -> 2.95;
            case "PENDULUM_HOLD" -> Double.POSITIVE_INFINITY;
            case "PENDULUM_DROP" -> 1.20;
            default -> 4;
        };
    }
    public boolean showingResult(double t) { return slots.length>0 && sourceTime(t)>=7; }
    public double sourceTime(double t) {
        if (waiting()) return 7.04+.13*sin(t*2.2);
        // Keep the settled card visible until the authoritative board packet
        // takes it over. A slow next frame must not cause a one-tick blink.
        if (dropping()) return min(9.399,5.35+4.05*t/duration());
        return t*(slots.length==0?7.04:9.4)/duration();
    }
    public boolean replaces(int slot) {
        for (int s:slots) if (slot==s) return true;
        for (var c:pillars) if (c!=null && c.slot()==slot) return true;
        return false;
    }
    public static double targetX(int slot) {
        int i=slot%15;
        return COLUMN*(i<5?i-2:i==5?-1:1);
    }
    public static double targetZ(int slot) { return -ROW*(slot%15<5?1:2); }
    public double lift(double time) {
        double t=sourceTime(time);
        return ease(.18,1.58,t)*(1-ease(5.75,6.85,t));
    }
    public interface CardDraw { void put(int code,int slot,double x,double y,double z,double h,Integer scale); }
    public void display(double time,CardDraw out) {
        double t=sourceTime(time);
        if (t<0 || t>=9.4) return;
        double lift=lift(time);
        for (int i=0;i<2;i++) {
            var c=pillars[i];
            if (c!=null) out.put(c.code(),c.slot(),(2*i-1)*2*COLUMN,.56+(2.50*UNIT-.56)*lift,0,1.08+.20*lift,c.scale());
        }
        for (int i=0;i<slots.length;i++) {
            double age=t-7.04-.045*i;
            double grow=ease(-.08,.37,age);
            if (grow<=.01) continue;
            double settle=ease(8.64,9.4,t);
            out.put(event.materials()[i],slots[i],targetX(slots[i]),1.24*UNIT-.19*settle,targetZ(slots[i]),
                    grow*(1.28-.36*settle+.12*sin(PI*grow)),null);
        }
    }
    public void cards(double t,CardSink out) { display(t,(id,slot,x,y,z,h,s)->out.draw(id,x,y,z,h,0,0)); }
    public void sparks(double t,SparkSink out) { /* included in geometry so depth is preserved */ }
    private static int stream(String id,int i,int count) {
        return switch(id) {
            case "flowGreenGold" -> 3*(i/80);
            case "flowBlueViolet" -> 1+3*(i/80);
            case "flowRedCyan" -> 2+3*(i/80);
            case "flowCore" -> i/40;
            case "flowGlowGreen" -> 3*(i/48);
            case "flowGlowBlue" -> 1+3*(i/48);
            case "flowGlowRed" -> 2+3*(i/48);
            default -> i/(count/6);
        };
    }
    /** Project into the 640x360 seat layout. The sky portal has a shallower
     * pitch than the floor; the beams still land on the exact monster slots. */
    public void screenGeometry(double time,int sign,LinkVfx.Vertex out) {
        if (waiting()) {
            geometry(time,(x,y,z,c)->out.put(347+sign*19*x,27.5+sign*3.1*z,0,c));
            return;
        }
        int row=161+104*sign;
        geometry(time,(x,y,z,c)->{
            // Flatten the low rings on the back row just enough to clear the
            // hand. Monster slots (negative z) and the sky gate stay fixed.
            double depth=z*(1-.76*ease(1,3.4,y));
            if (z>0 && y<1) depth*=.76+.24*ease(0,1,y);
            out.put(347+sign*62*x/COLUMN,row+sign*(52*depth/ROW-41*y),0,c);
        });
    }

    // Emit in table-local units. Adjust the endpoints gradually, keeping the
    // authored spiral unmodified at the gate. A shared edge uses the same v.
    public void geometry(double time,LinkVfx.Vertex out) {
        double t=sourceTime(time);
        if (t<0 || t>=9.4) return;
        for (var g:layers) {
            String id=g.id;
            boolean flow=id.startsWith("flow"), hit=id.startsWith("hit"), scale=id.startsWith("scale");
            boolean gate=id.startsWith("gate") || id.startsWith("skyGate");
            // Continue the portal independently of each projectile's clock.
            if (waiting() && !gate || dropping() && !(gate || flow || hit)) continue;
            if (slots.length==0 && (flow || hit || id.equals("finalShock"))) continue;
            double layerTime=gate && dropping()?7.04+.13*sin(time*2.2):t;
            if (id.endsWith("Sockets") || flow && (t<5.35 || t>8.3) || hit && t<6.7 || scale && t>=6.86) continue;
            if (t>6.85 && (id.startsWith("pendulum") || id.startsWith("swing"))) continue;
            int limit=g.count;
            if (slots.length==7) {
                // A seventh slot can be available with both extra monster zones.
                if (hit || id.equals("flowCore")) limit+=g.count/6;
                if (id.equals("flowGreenGold") || id.equals("flowGlowGreen")) limit+=g.count/2;
            }
            for (int i=0;i<limit;i++) {
                int j=flow || hit?stream(id,i,g.count):-1;
                if (j>=slots.length) continue;
                machine.run(g,layerTime,9.4,i,SIGNALS);
                double[] a=machine.a;
                if (a[3]<.006) continue;
                if (scale && pillars[a[0]<0?0:1]==null) continue;
                int color=machine.color(g);
                double dx=0,dz=0;
                if (j>=0) {
                    dx=targetX(slots[j])-(j-(slots.length-1)*.5)*1.23*UNIT;
                    dz=targetZ(slots[j])+1.80*UNIT;
                }
                double x=a[0]*UNIT,y=a[1]*UNIT,z=(a[2]-.55)*UNIT;
                if (id.startsWith("pendulum") && !g.particle()) z=0;
                if (g.kind.equals("quad")) {
                    for (int k=13;k<25;k+=3) {
                        double v=flow?(i%40+(k>=19?1:0))/40.:1;
                        out.put(x+a[k]*UNIT+dx*ease(.55,.97,v),y+a[k+1]*UNIT,z+a[k+2]*UNIT+dz*ease(0,1,v),color);
                    }
                } else {
                    double v=flow?(i%48+.5)/48.:1;
                    x+=dx*ease(.55,.97,v); z+=dz*ease(0,1,v);
                    double r=a[5]*UNIT*.5;
                    if (g.particle()) {
                        if (g.kind.equals("halo")) {
                            diamond(out,x,y,z,r,(color&0xffffff)|((color>>>26)<<24));
                            r*=.45;
                        }
                        diamond(out,x,y,z,r,color);
                    } else if (id.equals("hitPillars")) {
                        for (int n=0;n<8;n++) {
                            double u=n*PI/4,w=.14*r;
                            out.put(x,0,z,color); out.put(x+w*cos(u),y,z+w*sin(u),color);
                            out.put(x,y+r*2.3,z,color); out.put(x-w*cos(u),y,z-w*sin(u),color);
                        }
                    } else {
                        for (int n=0;n<64;n++) {
                            double u=n*PI/32,b=u+PI/32;
                            out.put(x+r*cos(u),y,z+r*sin(u),color); out.put(x+r*cos(b),y,z+r*sin(b),color);
                            out.put(x+.94*r*cos(b),y,z+.94*r*sin(b),color); out.put(x+.94*r*cos(u),y,z+.94*r*sin(u),color);
                        }
                    }
                }
            }
        }
    }
    private static void diamond(LinkVfx.Vertex out,double x,double y,double z,double r,int color) {
        out.put(x-r,y,z,color); out.put(x,y+r,z,color); out.put(x+r,y,z,color); out.put(x,y-r,z,color);
    }
}
