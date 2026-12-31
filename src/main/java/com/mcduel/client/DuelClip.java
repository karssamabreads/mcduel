package com.mcduel.client;

import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** Absolute GUI bounds for a translated and scaled (unrotated) part of the table. */
public record DuelClip(int left, int top, int right, int bottom) {
    public static final DuelClip FIELD = new DuelClip(155, 17, 542, 293);
    public static final DuelClip PENDULUM = new DuelClip(154, 17, 542, 294);
    public static final DuelClip PORTAL = new DuelClip(288, 17, 406, 38);

    public DuelClip transform(Matrix4fc pose) {
        var start = pose.transformPosition(left, top, 0, new Vector3f());
        var end = pose.transformPosition(right, bottom, 0, new Vector3f());
        return new DuelClip((int)Math.floor(start.x), (int)Math.floor(start.y),
                (int)Math.ceil(end.x), (int)Math.ceil(end.y));
    }
}
