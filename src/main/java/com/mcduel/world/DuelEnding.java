package com.mcduel.world;

/** One short, read-only beat between the last play and the series menu. */
public record DuelEnding(int winner, long startMs) {
    public static final int SHOW_TICKS=52;
    public static final int DURATION_MS=SHOW_TICKS*50;
    public static final String CUE="DUEL_RESULT";

    public static int delayTicks(boolean surrender, int[] lp) {
        if (surrender) return 6;
        return lp[0]<=0 || lp[1]<=0 ? 30 : 12;
    }
    public long elapsed(long now) { return now-startMs; }
    public boolean visible(long now) { return elapsed(now)>=0 && elapsed(now)<DURATION_MS; }
    public String word(int side) { return winner>=2?"DRAW":winner==side?"VICTORY":"DEFEAT"; }
    public int tint(int side) { return winner>=2?0xff69edea:winner==side?0xffffd37c:0xffff8278; }
    public String title(int side) { return winner>=2?"平局":winner==side?"胜利":"败北"; }
}
