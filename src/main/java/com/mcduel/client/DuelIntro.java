package com.mcduel.client;

import com.mcduel.world.DuelOpening;
import com.mcduel.world.DuelEnding;
import static com.mcduel.world.DuelOpening.*;

/** Shared 640x360 intro design for the seat screen and the floating arena scoreboard. */
public final class DuelIntro {
    private DuelIntro() {}
    public interface Canvas {
        void box(int x,int y,int w,int h,int color);
        void text(String label,int cx,int cy,float size,int color);
    }
    private static final int NAVY=0xff091422, BLUE=0xff11243a, AQUA=0xff5af6ed, RED=0xffff987b,
        DIM=0xffb5c9df, WHITE=0xfff5faff, GOLD=0xffffd37c;
    public static int action(View v,int seat,int x,int y) {
        if (seat<0 || y<270 || y>=305) return 0;
        if (v.stage()==Stage.WAIT && v.die(seat)==0 && x>=246 && x<394) return ROLL;
        if (v.stage()==Stage.CHOOSE && v.winner()==seat) {
            if (x>=187 && x<313) return FIRST;
            if (x>=327 && x<453) return SECOND;
        }
        return 0;
    }
    private static void button(Canvas c,int x,int w,String title,int color,boolean hover) {
        c.box(x,270,w,35,color);
        if (!hover) c.box(x+1,271,w-2,33,BLUE);
        c.text(title,x+w/2,288,1.35f,hover?NAVY:color);
    }
    public static void paint(Canvas c,View v,String left,String right,int seat,int mx,int my,long elapsed) {
        String[] names={left,right};
        int[] colors={AQUA,RED};
        c.box(0,0,640,360,NAVY);
        c.box(0,0,320,3,AQUA); c.box(320,0,320,3,RED);
        for (int i=0;i<18;i++) {
            c.box(13,12+i*20,2,6,0xff204064); c.box(625,12+i*20,2,6,0xff204064);
        }
        c.text("MCDUEL",64,23,1.35f,AQUA);
        c.text("第 "+v.round()+" 轮",579,23,1.1f,DIM);
        if (v.stage()==Stage.DUEL) {
            double p=Math.min(1,elapsed/650.);
            int reach=(int)(260*(1-Math.pow(1-p,3)));
            c.box(320-reach,120,reach*2,1,AQUA); c.box(320-reach,235,reach*2,1,RED);
            float scale=(float)(7.7+4*Math.exp(-elapsed/155.)+.38*Math.sin(p*Math.PI));
            c.text("DUEL",322,184,scale,0xff1a5266); c.text("DUEL",320,180,scale,WHITE);
            c.text(names[v.first()]+"  ·  先攻",320,271,1.6f,colors[v.first()]);
            c.text(names[1-v.first()]+"  ·  后攻",320,299,1.15f,DIM);
            return;
        }
        c.text("决定先后攻",320,42,2.1f,WHITE);
        c.text("双方各掷一枚骰子  ·  点数高的一方选择",320,68,1.05f,DIM);
        for (int i=0;i<2;i++) {
            int x=183+274*i, color=colors[i], n=v.die(i);
            boolean spin=n<0, won=v.winner()==i;
            c.box(x-111,90,222,158,BLUE);
            c.box(x-111,90,222,2,won?GOLD:color);
            c.text(names[i]+(i==seat?"  ·  你":""),x,110,1.2f,color);
            int bounce=spin?(int)(Math.abs(Math.sin(elapsed/98.))*10):0;
            if (spin) n=(int)((elapsed/78+i*2)%6)+1;
            die(c,x,173-bounce,n,won?GOLD:color);
            c.text(spin?"掷骰中…":n==0?"等待掷骰":n+" 点"+(won?"  ·  胜出":""),x,228,1.2f,won?GOLD:DIM);
        }
        c.text(v.stage()==Stage.TIE?"=":v.winner()<0?"VS":v.winner()==0?">":"<",320,169,2.1f,GOLD);
        int action=action(v,seat,mx,my);
        if (v.stage()==Stage.WAIT && seat>=0 && v.die(seat)==0) button(c,246,148,"掷骰子",AQUA,action==ROLL);
        else if (v.stage()==Stage.CHOOSE && seat==v.winner()) {
            button(c,187,126,"我要先攻",AQUA,action==FIRST);
            button(c,327,126,"我要后攻",GOLD,action==SECOND);
        } else {
            String message=switch(v.stage()) {
                case TIE -> "点数相同  ·  双方重新掷骰";
                case CHOOSE -> "等待 "+names[v.winner()]+" 选择先后攻";
                case ROLLING -> "正在比点…";
                default -> seat<0?"等待双方掷骰":"已掷骰，等待对方";
            };
            c.text(message,320,287,1.35f,GOLD);
        }
        c.text(seat<0?"场边观战":"Esc 返回场边   ·   F9 继续决斗",320,335,1,DIM);
    }
    /** The same double-struck title and racing rails as DUEL, over the last play. */
    public static void result(Canvas c,DuelEnding end,int seat,long now) {
        if (!end.visible(now) || seat<0 || seat>1) return;
        long ms=end.elapsed(now);
        float fade=Math.min(1,Math.min(ms/180f,(DuelEnding.DURATION_MS-ms)/300f));
        if (fade<.03f) return;
        float sweep=1-(float)Math.pow(1-Math.min(1,ms/510f),3);
        int accent=end.tint(seat)&0xffffff, alpha=Math.round(255*fade)<<24;
        int ink=alpha|accent, white=alpha|(WHITE&0xffffff);
        c.box(0,0,640,360,Math.round(138*fade)<<24|0x030914);
        int reach=Math.round(258*sweep);
        c.box(320-reach,112,reach*2,136,Math.round(192*fade)<<24|0x08182c);
        for (int sign:new int[]{-1,1}) {
            int x=320+sign*reach, y=sign<0?111:248;
            c.box(320-reach,y,reach*2,2,ink);
            c.box(x-2,y-3,5,8,white);
            for (int i=0;i<3;i++) c.box(x-sign*(9+7*i),y+sign*6,4,2,ink);
        }
        if (ms<90) return;
        String word=end.word(seat);
        float scale=(float)(7.4+3.1*Math.exp(-(ms-90)/140.)+.24*Math.sin(sweep*Math.PI));
        c.text(word,322,180,scale,alpha|0x10283f);
        c.text(word,321,178,scale,ink);
        c.text(word,320,175,scale,white);
        if (ms>300) {
            int subAlpha=Math.round(255*fade*Math.min(1,(ms-300)/210f))<<24;
            if ((subAlpha>>>24)>4) c.text("—  "+end.title(seat)+"  —",320,226,1.45f,subAlpha|accent);
            int flare=(int)((ms-300)*.54);
            if (flare<480) {
                c.box(74+flare,111,12,2,white);
                c.box(554-flare,248,12,2,white);
            }
        }
    }
    private static void die(Canvas c,int x,int y,int n,int color) {
        c.box(x-30,y-29,60,64,0xff071020);
        c.box(x-32,y-28,64,56,color); c.box(x-28,y-32,56,64,color);
        c.box(x-29,y-26,58,52,WHITE); c.box(x-26,y-29,52,58,WHITE);
        if (n==0) { c.text("?",x,y,3.2f,NAVY); return; }
        for (int i=0;i<9;i++) {
            boolean pip=switch(i) {
                case 0,8 -> n>1; case 2,6 -> n>=4; case 3,5 -> n==6; case 4 -> n%2==1; default -> false;
            };
            if (!pip) continue;
            int px=x+16*(i%3-1),py=y+16*(i/3-1),ink=n==1?0xffde4f42:NAVY;
            c.box(px-5,py-3,10,6,ink); c.box(px-3,py-5,6,10,ink);
        }
    }
}
