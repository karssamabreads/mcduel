package com.mcduel.client.vfx;

import com.mcduel.world.Board;
import java.util.ArrayDeque;
import java.util.Deque;

/** One public timeline per table. Both views use it, even when the local player switches views. */
public final class LifeChanges {
    public static final long LIFE=1900;
    public record Pop(int side,String cause,int delta,long start) {
        public String number() { return (delta>0?"+":"")+delta; }
        public int tint() { return delta>0?0xff67ffbc:0xffff7074; }
        public float scale(float t) {
            // A short overshoot, then a long steady interval for reading four-digit amounts.
            return t<.08f?.68f+6.5f*t:t<.20f?1.2f-(t-.08f)*1.667f:1f;
        }
        public int alpha(float t) { return Math.clamp(Math.round(255*(1-t)/.22f),0,255); }
    }
    public interface Painter { void paint(Pop pop,int row,float progress); }
    private final Deque<Pop> active=new ArrayDeque<>();
    private final long[] next={Long.MIN_VALUE,Long.MIN_VALUE};
    private int[] last;
    public static boolean known(String kind) {
        return "DAMAGE".equals(kind) || "PAY_LPCOST".equals(kind) || "RECOVER".equals(kind) || "LPUPDATE".equals(kind);
    }
    private void add(int side,String label,int delta,long now) {
        if (delta==0) return;
        long start=Math.max(next[side],now);
        // Stagger hits independently for the two LP gauges. Never merge damage with healing.
        next[side]=start+650;
        active.addLast(new Pop(side,label,delta,start));
    }
    public void update(Board.State state,long now) {
        if (state.opening()!=null) { last=null; return; }
        boolean[] reported=new boolean[2];
        int[] running=last==null?state.lp().clone():last.clone();
        for (var e:state.events()) {
            if (!known(e.kind()) || e.src()<0 || e.src()>=30 || e.count()<0) continue;
            int side=e.src()/15;
            reported[side]=true;
            int delta=switch(e.kind()) {
                case "LPUPDATE" -> e.count()-running[side];
                case "RECOVER" -> e.count();
                default -> -e.count();
            };
            running[side]=Math.clamp((long)running[side]+delta,0,Integer.MAX_VALUE);
            String label=switch(e.kind()) {
                case "DAMAGE" -> "伤害";
                case "PAY_LPCOST" -> "支付";
                case "RECOVER" -> "回复";
                default -> "变化";
            };
            add(side,label,delta,now);
        }
        // Direct LP setters, swaps, or older engines may send just the new score.
        // A spectator's first snapshot is a baseline, never a loss from 8000.
        if (last!=null) for (int i=0;i<2;i++) if (!reported[i])
            add(i,"变化",state.lp()[i]-last[i],now);
        last=state.lp().clone();
    }
    public void prune(long now) { active.removeIf(p->now-p.start()>=LIFE); }
    public void draw(long now,Painter painter) {
        int a=0,b=0;
        for (var pop:active) {
            long age=now-pop.start();
            if (age>=0 && age<LIFE) painter.paint(pop,pop.side()==0?a++:b++,age/(float)LIFE);
        }
    }
}
