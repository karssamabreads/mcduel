package com.mcduel.client;

import com.mcduel.card.CardRules;
import com.mcduel.network.RuleWire;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import java.util.*;

/** Only the current host determines badges. Publish complete snapshots, never partial pages. */
public final class RuleClient {
    private static final Map<Integer,Integer> incoming=new HashMap<>(), groups=new HashMap<>();
    static Map<Integer,Integer> values=Map.of();
    private static List<Integer> sortedIds;
    static List<Integer> library() {
        if (sortedIds==null) sortedIds=values.keySet().stream().sorted().toList();
        return sortedIds;
    }
    static String error="";
    static int revision;
    static boolean synced;
    static int limit(int id) { return values.getOrDefault(id,3)&3; }
    static int rarity(int id) { return values.getOrDefault(id,3)>>2; }
    static String label(int id) { return CardRules.LIMITS.get(limit(id))+"  ·  "+CardRules.RARITIES.get(rarity(id)); }
    static void clear() {
        synced=false; values=Map.of(); incoming.clear(); groups.clear(); error=""; revision++; sortedIds=null;
    }
    public static void receive(RuleWire.Page p) {
        var mc=Minecraft.getInstance();
        if (p.mode()==RuleWire.RESULT) {
            if (mc.screen instanceof RuleEditor s) s.saved(p.error());
            else if (mc.player!=null) mc.player.displayClientMessage(Component.literal(p.error().isEmpty()?"规则已保存":p.error()),false);
            return;
        }
        if (p.first()) { incoming.clear(); groups.clear(); }
        int[] data=p.data();
        for (int i=0;i+2<data.length;i+=3) {
            if (p.mode()!=RuleWire.SYNC) groups.put(data[i],data[i+1]);
            incoming.put(data[i],data[i+2]);
        }
        if (!p.last()) return;
        synced=true; values=Map.copyOf(incoming); error=p.error(); revision++; sortedIds=null;
        if (p.mode()!=RuleWire.SYNC && mc.player!=null) {
            if (!error.isEmpty()) mc.player.displayClientMessage(Component.literal(error),false);
            else if (p.mode()==RuleWire.BOOSTERS) mc.setScreen(new BoosterEditor());
            else if (p.mode()==RuleWire.STRUCTURES) mc.setScreen(new DeckScreen(null,true));
            else mc.setScreen(new RuleEditor(p.mode()==RuleWire.RARITY,Map.copyOf(groups)));
        }
        incoming.clear(); groups.clear();
    }
}
