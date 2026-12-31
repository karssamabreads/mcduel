package com.mcduel.item;

/** World game ticks, not daylight time. A change of direction retraces the same clip. */
public record DiskMotion(boolean opening, long end, boolean liftOnly) {
    public DiskMotion(boolean opening, long end) { this(opening, end, false); }
    private int duration() { return liftOnly ? LIFT : DURATION; }
    // Each direction takes 1.5 seconds at 20 ticks/s, including raising or lowering the arm.
    public static final int DURATION = 30;
    public static final int LIFT = 5;
    public static final int CLIP = DURATION - LIFT;
    public static final DiskMotion FOLDED = new DiskMotion(false, 0);
    public static final DiskMotion DEPLOYED = new DiskMotion(true, 0);

    public int frame(long now) {
        int remaining = (int)Math.clamp(end - now, 0L, (long)duration());
        return opening ? duration() - remaining : remaining;
    }

    public float progress(long now,float partial) {
        float f=frame(now);
        return now>=end ? f : Math.clamp(f+(opening?partial:-partial),0f,duration());
    }
    public float lift(long now,float partial) {
        float f=Math.min(1f,progress(now,partial)/LIFT);
        return f*f*(3-2*f);
    }
    public float deployment(long now,float partial) {
        return Math.clamp((progress(now,partial)-LIFT)/CLIP,0f,1f);
    }
    public boolean ready(long now) { return opening && now >= end; }

    public DiskMotion aim(boolean open, long now) {
        if (opening == open) return this;
        int progress = frame(now);
        return new DiskMotion(open, now + (open ? duration() - progress : progress), liftOnly);
    }
}
