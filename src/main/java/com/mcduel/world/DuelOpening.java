package com.mcduel.world;

import java.util.function.IntSupplier;

/** Server-only decisions. Clients send one action, never a roll, seat or coin result. */
public final class DuelOpening {
    public static final int ROLL=-3, FIRST=-4, SECOND=-5;
    public enum Stage { WAIT, ROLLING, TIE, CHOOSE, DUEL }
    public record View(Stage stage,int round,int a,int b,int winner,int first) {
        public int die(int seat) { return seat==0?a:b; }
    }
    private final IntSupplier die;
    private Stage stage=Stage.WAIT;
    private int a,b,round=1,winner=-1,first=-1,until;
    public DuelOpening(IntSupplier die) { this.die=die; }
    static DuelOpening decided(int tick,int first) {
        var opening=new DuelOpening(()->1);
        opening.first=first;
        opening.stage=Stage.DUEL;
        opening.until=tick+36;
        return opening;
    }
    public View view() { return new View(stage,round,a,b,winner,first); }
    public boolean input(int tick,int seat,int action,int expectedRound) {
        if (expectedRound!=round || (seat!=0 && seat!=1)) return false;
        if (stage==Stage.WAIT && action==ROLL) {
            if ((seat==0?a:b)!=0) return false;
            if (seat==0) a=-1; else b=-1;
            if (a!=0 && b!=0) { stage=Stage.ROLLING; until=tick+23; }
            return true;
        }
        if (stage!=Stage.CHOOSE || seat!=winner || (action!=FIRST && action!=SECOND)) return false;
        first=action==FIRST?seat:1-seat;
        stage=Stage.DUEL; until=tick+36;
        return true;
    }
    public boolean tick(int tick) {
        if (tick<until) return false;
        if (stage==Stage.ROLLING) {
            a=die.getAsInt(); b=die.getAsInt();
            if (a==b) { stage=Stage.TIE; until=tick+27; }
            else { winner=a>b?0:1; stage=Stage.CHOOSE; }
            return true;
        }
        if (stage==Stage.TIE) { a=b=0; round++; stage=Stage.WAIT; return true; }
        return false;
    }
    public boolean ready(int tick) { return stage==Stage.DUEL && tick>=until; }
}
