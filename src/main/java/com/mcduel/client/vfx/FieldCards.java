package com.mcduel.client.vfx;

import com.mcduel.world.Board;
import java.util.Arrays;

/** Only occupied slots render cards. An activation can highlight a face, never create one. */
final class FieldCards {
    static final int SLOTS=30;
    private static final int REVEAL_TICKS=50;
    private final Board.Card[] live=new Board.Card[SLOTS];
    private final long[] highlightUntil=new long[SLOTS];

    void update(Board.State state,long now) {
        Arrays.fill(live,null);
        for (var card:state.cards()) live[card.slot()]=card;
        Arrays.fill(highlightUntil,0);
        // Rebuild the active badges from this snapshot, including for late spectators.
        // The chain panel still owns the effect even when its source is gone.
        for (var link:state.links()) {
            int slot=link.src();
            if (slot>=0 && slot<SLOTS && slot%15>=7 && matches(slot,link.code()))
                highlightUntil[slot]=now+REVEAL_TICKS;
        }
    }

    boolean matches(int slot,int code) {
        var card=live[slot];
        return card!=null && !card.hidden() && code>0 && card.code()==code;
    }

    boolean activating(int slot,long now) { return now<highlightUntil[slot]; }
    Board.Card at(int slot,long now) { return live[slot]; }
}
