package com.mcduel.client.vfx;

import com.mcduel.world.Board;
import java.util.ArrayDeque;

/** A non-blocking, ordered set of actual engine transitions, shared between both cameras. */
public final class PhaseCue {
    private static final String[] NAMES={"抽卡阶段","准备阶段","主要阶段 1","战斗阶段","主要阶段 2","结束阶段"};
    private static final int[] COLORS={0xff73d6ff,0xff84efbb,0xffffdc7c,0xffff7969,0xffbcabff,0xff94b9ec};
    public record Banner(int number,int owner,int turn,float progress) {
        public String title() { return NAMES[number-1]; }
        public int color() { return COLORS[number-1]; }
        public float envelope() { return Math.clamp(Math.min(progress/.14f,(1-progress)/.22f),0f,1f); }
    }
    private final ArrayDeque<Board.Event> queue=new ArrayDeque<>();
    private long start;
    void add(Board.Event event,long now) {
        if (event.count()<1 || event.count()>6 || event.src()<0 || event.src()>=30) return;
        if (queue.isEmpty()) start=now;
        queue.add(event);
    }
    Banner frame(long now) {
        while (!queue.isEmpty()) {
            var head=queue.getFirst();
            long duration=queue.size()>1?810:1460;
            if (now-start<duration) return new Banner(head.count(),head.src()/15,head.dst(),(now-start)/(float)duration);
            start+=duration; queue.removeFirst();
        }
        return null;
    }
}
