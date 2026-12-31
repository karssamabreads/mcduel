package com.mcduel.client.vfx;

import com.mcduel.world.Board;
import java.util.function.IntFunction;

/** One short public page shared by the seat overlay and the in-world table. */
public record DeckRevealVfx(Board.Reveal page, long start) {
    public static final int TARGET=0xffff609f;
    public double age() { return (System.nanoTime()-start)/1_000_000.; }
    public boolean active() { return age()<page.durationMs(); }
    public int size() { return page.cards().length; }
    public String title(IntFunction<String> side) {
        int owner=page.cards()[0].owner();
        for (var c:page.cards()) if (c.owner()!=owner) { owner=-1; break; }
        if (page.drawn()>0) return side.apply(owner)+"  ·  抽牌 ×"+page.drawn();
        if (page.targeting()) return "C"+page.chainNumber()+"   ·   取对象     "+page.number()+" / "+page.total();
        if (page.chainNumber()>0) {
            String step=switch(page.cards()[0].route()) {
                case "ACTIVATE" -> "效果发动";
                case "NEGATED" -> "发动无效";
                case "DISABLED" -> "效果无效";
                default -> "效果处理中";
            };
            return "C"+page.chainNumber()+"   ·   "+step+"   /   连锁 "+page.chainNumber();
        }
        if (page.battleRound()>0) return "亚空间战斗  ·  双方确认  "+page.battleRound()+" / 3";
        return (owner<0?"双方":side.apply(owner))+(page.cards()[0].confirmed()?" · 出示确认":" · 卡组展示")+
                (page.total()>1?"    "+page.number()+" / "+page.total():"");
    }
    public static String route(Board.Transfer c,IntFunction<String> side) {
        if (c.confirmed()) return side.apply(c.owner())+" · 从"+c.source()+"出示"+
                (c.printedAttack()==null?"":"  ·  原攻 "+c.printedAttack());
        if (c.source()!=null) return side.apply(c.owner())+" · "+c.source();
        String destination=switch(c.route()) {
            case "HAND" -> "检索入手";
            case "SET" -> "盖放到场上";
            case "PLACE" -> "放置到场上";
            case "GRAVE" -> "送入墓地";
            case "EXTRA" -> "加入额外卡组";
            case "BANISH" -> "除外";
            case "HIDDEN_BANISH" -> "里侧除外";
            default -> "卡组移出";
        };
        return (c.owner()!=c.recipient()?side.apply(c.recipient())+" · ":"")+destination;
    }
    public static int tint(Board.Transfer c) {
        return switch(c.route()) {
            case "TARGET" -> TARGET;
            case "CONFIRM" -> c.owner()==0?0xff62ede2:0xffffba8b;
            case "HAND", "ACTIVATE" -> 0xff61f5d4;
            case "RESOLVE" -> 0xffffcf71;
            case "SET", "PLACE" -> 0xffffcf71;
            case "GRAVE" -> 0xff94c9ff;
            case "EXTRA" -> 0xffdaa4ff;
            default -> 0xffff9486;
        };
    }
    private static double ease(double t) {
        t=Math.clamp(t,0,1);
        return t*t*(3-2*t);
    }
    public record Flight(double in,double out,double width,boolean back) {
        public double hold() { return in*(1-out); }
        public boolean settled() { return in>.98 && out<.02; }
        public double position(double src,double center,double dst) {
            return src*(1-in)+center*hold()+dst*out;
        }
    }
    public Flight flight(double ms,int index) {
        double in=ease((ms-(page.battleRound()>0?0:index*38))/310), out=1-ease((page.durationMs()-ms)/280);
        var card=page.cards()[index];
        if (page.chainNumber()>0) return new Flight(in,out,1,card.code()==0);
        boolean conceal=switch(card.route()) {
            case "HAND", "SET", "EXTRA", "CONFIRM" -> true;
            default -> false;
        };
        double flip=Math.cos(Math.PI*(in-(conceal?out:0)));
        return new Flight(in,out,Math.max(.025,Math.abs(flip)),card.code()==0 || flip>0);
    }
    public interface Canvas {
        void box(int x,int y,int w,int h,int color);
        void text(String text,int x,int y,int maxWidth,int color);
        void card(int code,double x,double y,double w,double h,int tint);
    }
    private void paintTarget(Canvas canvas,int viewer,IntFunction<String> name,IntFunction<String> side,double ms) {
        var c=page.cards()[0];
        boolean own=c.owner()==viewer;
        int sign=own?1:-1, slot=page.targetSlot(), k=slot%15;
        // Mirror the seat's five columns and shared extra monster zones. Never aim
        // for an individual hand card or imply the target was on top of a pile.
        int sx=347+171*sign, sy=161;
        if (slot>=0 && slot<30) {
            if (k==12) { sx=347-171*sign; sy+=52*sign; }
            else {
                int col=k<5?k:k<7?1+2*(k-5):k<12?k-7:(k-13)*4;
                sx=347+(col-2)*62*sign;
                sy+=sign*(k<5?52:k<7?0:104);
            }
        } else switch(c.source()) {
            case "墓地" -> sy+=52*sign;
            case "主卡组" -> sy+=104*sign;
            case "额外卡组" -> { sx=347-171*sign; sy+=104*sign; }
            case "手牌" -> { sx=347; sy=own?326:25; }
            case "超量素材" -> { sx=347; sy+=52*sign; }
        }
        var f=flight(ms,0);
        int cx=slot<0?347:sx<347?423:271;
        canvas.box(155,17,387,280,((int)(135*f.hold())<<24)|0x070e21);
        if (f.hold()>.15) {
            // A dotted lead and closing corners distinguish a target from a yellow action prompt.
            int arm=12, radius=(int)(24+9*(1-f.in())+2*Math.cos(ms*.012));
            if (!"手牌".equals(c.source()) && !"超量素材".equals(c.source())) {
                for (int dx:new int[]{-1,1}) for (int dy:new int[]{-1,1}) {
                    int x=sx+dx*radius, y=sy+dy*(radius+3);
                    canvas.box(dx<0?x:x-arm+2,y,arm,2,TARGET);
                    canvas.box(x,dy<0?y:y-arm+2,2,arm,TARGET);
                }
            }
            for (int i=1;i<17;i++) {
                double t=(i+ms/100%1)/18;
                canvas.box((int)(sx+(cx-sx)*t)-1,(int)(sy+(153-sy)*t)-1,3,3,0xffff99c5);
            }
            canvas.box(cx-91,40,182,20,0xfa24142a);
            canvas.box(cx-91,40,2,20,TARGET);
            canvas.box(cx+89,40,2,20,TARGET);
            canvas.text(title(side),cx,50,171,0xffff95c3);
        }
        double h=f.position(26,158,26);
        if (f.hold()>.01) canvas.card(c.code(),f.position(sx,cx,sx),f.position(sy,153,sy),h*59/86,h,TARGET);
        if (f.hold()>.8) {
            canvas.box(cx-92,240,184,34,0xf8081427);
            canvas.box(cx-92,240,184,1,TARGET);
            canvas.text(c.code()>0?name.apply(c.code()):"未公开卡片",cx,250,176,0xfff5f8ff);
            canvas.text(route(c,side),cx,264,176,0xffff99c5);
        }
    }
    // A short staggered fan, independent of hand indices. Large draws keep the exact count in the label.
    public int backs() { return Math.min(5,page.drawn()); }
    public record DrawFlight(double progress,double lift,double offset) {}
    public DrawFlight drawFlight(double ms,int i) {
        double t=ease((ms-i*90)/720);
        if (t<=0 || t>=1) return null;
        return new DrawFlight(t,Math.sin(Math.PI*t),i-(backs()-1)*.5);
    }
    private void paintDraw(Canvas canvas,int viewer,IntFunction<String> side,double ms) {
        boolean own=page.cards()[0].owner()==viewer;
        int sign=own?1:-1, tint=own?0xff65f5df:0xffffaa84;
        int sx=347+171*sign, sy=161+104*sign, ty=own?326:25;
        for (int i=0;i<backs();i++) {
            DrawFlight f=drawFlight(ms,i);
            if (f==null) continue;
            double t=f.progress(), arc=f.lift();
            double x=sx+(347-sx)*t+sign*f.offset()*11*t;
            double y=sy+(ty-sy)*t-sign*66*arc;
            double h=50+(own?-4:-25)*t+34*arc;
            canvas.card(0,x,y,h*59/86,h,tint);
        }
        if (ms>45 && ms<page.durationMs()-42) {
            int y=161+sign*8;
            canvas.box(291,y-10,112,20,0xef08172a);
            canvas.box(291,y-10,2,20,tint);
            canvas.box(293,y+9,(int)(110*ms/page.durationMs()),1,tint);
            canvas.text(title(side),347,y,104,tint);
        }
    }
    public void paint(Canvas canvas,int viewer,IntFunction<String> name,double ms) {
        IntFunction<String> side=i->i==viewer?"我方":"对方";
        if (page.drawn()>0) { paintDraw(canvas,viewer,side,ms); return; }
        if (page.targeting()) { paintTarget(canvas,viewer,name,side,ms); return; }
        int n=size(), pitch=switch(n){case 1 -> 260; case 2 -> 154; case 3 -> 120; default -> 94;};
        int h=switch(n){case 1 -> 172; case 2 -> 156; case 3 -> 136; default -> 112;};
        int y=153, top=y-h/2-23, base=y+h/2+10;
        int alpha=(int)(188*ease(Math.min(ms,page.durationMs()-ms)/210));
        canvas.box(155,17,387,280,(alpha<<24)|0x04101f);
        if (ms>140 && ms<page.durationMs()-130) {
            canvas.box(244,top-9,206,18,0xf00c1b30);
            int accent=page.chainNumber()>0?tint(page.cards()[0]):0xffffdf91;
            canvas.box(244,top-9,2,18,accent);
            canvas.box(448,top-9,2,18,accent);
            canvas.text(title(side),347,top,196,accent);
        }
        for (int i=0;i<n;i++) {
            Board.Transfer c=page.cards()[i];
            Flight f=flight(ms,i);
            boolean own=c.owner()==viewer, target=c.recipient()==viewer;
            int cx=347+(2*i+1-n)*pitch/2;
            // Aim for the row, not a particular hidden hand or set-card index.
            int tx=switch(c.route()) {
                case "EXTRA" -> target?176:518;
                case "HAND", "SET", "PLACE" -> 347;
                default -> target?518:176;
            };
            int ty=switch(c.route()) {
                case "HAND" -> target?326:25;
                case "SET", "PLACE", "EXTRA" -> target?265:57;
                case "GRAVE" -> target?213:109;
                default -> 161;
            };
            int sx=own?518:176, sy=own?265:57;
            if (c.confirmed()) {
                switch(c.source()) {
                    case "手牌" -> { sx=347; sy=own?326:25; }
                    case "额外卡组", "额外卡组顶" -> sx=own?176:518;
                    case "墓地" -> sy=own?213:109;
                    case "除外区" -> sy=161;
                    case "魔法陷阱区" -> sx=347;
                    case "怪兽区", "超量素材" -> { sx=347; sy=own?213:109; }
                }
                tx=sx; ty=sy;
            }
            double x=f.position(sx,cx,tx), cy=f.position(sy,y,ty);
            boolean chain=page.chainNumber()>0;
            if (chain) { x=cx; cy=y; }
            double height=chain?f.position(0,h,0):f.position(52,h,32);
            if (height<1) continue;
            int color=tint(c);
            canvas.card(f.back()?0:c.code(),x,cy,height*59/86*f.width(),height,color);
            if (f.settled()) {
                int w=Math.min(pitch-4,204);
                canvas.box(cx-w/2,base-7,w,30,0xf2081427);
                canvas.box(cx-w/2,base-7,w,1,color);
                canvas.text(c.code()==0?"未公开卡片":name.apply(c.code()),cx,base+1,w-6,0xfff5f8ff);
                canvas.text(route(c,side),cx,base+15,w-6,color);
            }
        }
    }
}
