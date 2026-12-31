package com.mcduel.item;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Common (side-agnostic) hook between the Duel Disk item and a client-side opener.
 *
 * <p>The item itself lives in common code and must not reference client-only classes
 * ({@code McDuelClient}, {@code DuelScreen}, VFX), otherwise a dedicated server or a
 * non-client class load could fail. Instead the client entry point registers a
 * {@link Runnable} opener once via {@link #setOpener(Runnable)}; {@link DuelDiskItem#use}
 * calls {@link #open()} on the client and the opener does the actual work (open the F9
 * {@code DuelScreen} + enable the world arena). On a non-client side no opener is
 * registered and {@link #open()} simply returns {@code false}.
 *
 * <p>Prototype scope: no networking, no custom packets; the hook is in-process only.
 */
public final class DuelDiskHooks {
    private static final AtomicReference<Runnable> OPENER = new AtomicReference<>();

    private DuelDiskHooks() {
    }

    /** Register the client opener (called from McDuelClient.init on the client). */
    public static void setOpener(Runnable opener) {
        OPENER.set(opener);
    }

    /** Remove the opener (client teardown / tests). Safe to call when none is set. */
    public static void clearOpener() {
        OPENER.set(null);
    }

    public static boolean hasOpener() {
        return OPENER.get() != null;
    }

    /**
     * Ask the client opener to open the duel UI and enable the world arena at the player.
     *
     * @return true when an opener was registered and ran; false when there is no client
     *         opener (e.g. on a non-client side, or before McDuelClient.init).
     */
    public static boolean open() {
        Runnable opener = OPENER.get();
        if (opener == null) {
            return false;
        }
        opener.run();
        return true;
    }
}
