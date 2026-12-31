package com.mcduel.client;

import java.util.List;
import java.util.function.IntFunction;

/** One shared timeline for every visible full-pool window, independent of frame rate or item count. */
final class BoosterCarousel {
    enum State { READY, LOADING, MISSING }
    record Slide(int card,int next,float blend) {}
    private static final int HOLD=2300, FADE=700;
    private int index,offset;
    private long since,probeAfter;
    private List<Integer> library;

    void clear() { library=null; }

    Slide sample(List<Integer> ids,long now,IntFunction<State> probe) {
        int size=ids.size();
        if (size==0) return new Slide(0,0,0);
        if (library!=ids) {
            library=ids; index=Math.floorMod(now/(HOLD+FADE),size); offset=1; since=probeAfter=now;
        }
        int card=ids.get(index);
        if (offset>=size || now<probeAfter) return new Slide(card,0,0);
        int target=(index+offset)%size, next=ids.get(target);
        State current=probe.apply(card), upcoming=probe.apply(next);
        if (upcoming==State.MISSING) {
            // A client may be missing part of the host's artwork. Never scan the entire library in a frame.
            offset++; probeAfter=now+50;
            return new Slide(card,0,0);
        }
        if (upcoming==State.LOADING) {
            since=Math.max(since,now-HOLD);
            return new Slide(card,0,0);
        }
        if (current==State.MISSING || now-since>=HOLD+FADE) {
            index=target; offset=1; since=now;
            return new Slide(next,0,0);
        }
        float t=Math.clamp((now-since-HOLD)/(float)FADE,0f,1f);
        return new Slide(card,next,t*t*(3-2*t));
    }
}
