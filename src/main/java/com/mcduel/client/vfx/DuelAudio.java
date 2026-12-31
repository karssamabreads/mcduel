package com.mcduel.client.vfx;

import com.mcduel.client.McDuelClient;
import com.mcduel.world.Board;
import java.util.HashSet;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;

/** One mix per public board packet, never per rendered frame or per screen. */
public final class DuelAudio {
    private SimpleSoundInstance animation;
    private long lastTap;
    private static SimpleSoundInstance play(String cue,float volume,Board b) {
        var at=b==null?SoundInstance.Attenuation.NONE:SoundInstance.Attenuation.LINEAR;
        var sound=new SimpleSoundInstance(ResourceLocation.fromNamespaceAndPath("mcduel","duel."+cue),
                SoundSource.PLAYERS,volume,1,RandomSource.create(),false,0,at,
                b==null?0:b.x(),b==null?0:b.y()+1,b==null?0:b.z(),b==null);
        Minecraft.getInstance().getSoundManager().play(sound);
        return sound;
    }
    public static void tap() { play("tap",.33f,null); }
    public void stop() {
        if (animation!=null) Minecraft.getInstance().getSoundManager().stop(animation);
        animation=null;
    }
    void result(UUID id,Board board,boolean visible) {
        var player=Minecraft.getInstance().player;
        boolean seat=McDuelClient.frames().owns(id);
        if (player==null || !seat && !visible) return;
        int winner=board.state().winner();
        boolean lost=winner<2 && board.name(1-winner).equals(player.getScoreboardName());
        play(winner>=2?"resolve":lost?"lose":"win",.67f,seat?null:board);
    }
    void update(UUID id,Board next,boolean visible) {
        var mc=Minecraft.getInstance();
        boolean seat=McDuelClient.frames().owns(id);
        if (mc.player==null || !seat && !visible) return;
        Board location=seat?null:next;
        int winner=next.state().winner();
        if (winner>=0) {
            stop();
            for (var event:next.state().events()) if (event.kind().equals("DAMAGE")) {
                play("damage",.61f,location);
                break;
            }
            return;
        }
        var mixed=new HashSet<String>();
        for (var e:next.state().events()) {
            String cue=switch(e.kind()) {
                case "FUSION","XYZ","SYNCHRO","LINK","PENDULUM" -> e.kind().toLowerCase(Locale.ROOT);
                case "SUMMONING" -> "summon";
                case "TRIBUTE_SUMMON" -> "tribute";
                case "RITUAL_SUMMON" -> "ritual";
                case "FLIPSUMMONING" -> "flip";
                case "PENDULUM_OPEN" -> "pendulum";
                case "SPSUMMONING","PENDULUM_DROP" -> "special";
                case "DECK_REVEAL","DRAW" -> "draw";
                case "SET" -> "set";
                case "TARGET" -> "tap";
                case "CHAINING" -> "chain";
                case "CHAIN_SOLVING" -> "resolve";
                case "CHAIN_NEGATED","CHAIN_DISABLED","ATTACK_DISABLED" -> "negate";
                case "ATTACK" -> "attack";
                case "DAMAGE","PAY_LPCOST" -> "damage";
                case "RECOVER" -> "recover";
                case "PHASE" -> "phase";
                default -> null;
            };
            if (cue==null || !mixed.add(cue)) continue;
            if (e.materials()!=null) {
                stop(); animation=play(cue,.74f,location);
            } else {
                boolean soft=cue.equals("phase") || cue.equals("draw") || cue.equals("set") || cue.equals("tap");
                long now=System.nanoTime();
                if (soft && now-lastTap<85_000_000L) continue;
                if (soft) lastTap=now;
                play(cue,soft?.39f:.61f,location);
            }
        }
    }
}
