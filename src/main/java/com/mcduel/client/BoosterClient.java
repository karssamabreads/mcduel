package com.mcduel.client;

import com.mcduel.network.BoosterWire;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.*;

public final class BoosterClient {
    static final Map<String,BoosterWire.Header> packs=new LinkedHashMap<>();
    static final BoosterCarousel carousel=new BoosterCarousel();
    static int revision;
    static void clear() { packs.clear(); revision=0; }
    static String name(String id) { var h=packs.get(id); return h==null?null:h.name(); }
    static int cover(String id) { var h=packs.get(id); return h==null?0:h.cover(); }
    public static void catalogue(BoosterWire.Catalogue msg) {
        clear(); revision=msg.revision();
        for (var header:msg.headers()) packs.put(header.id(),header);
    }
    static void request(int action,String id,int value) {
        PacketDistributor.sendToServer(new BoosterWire.Request(action,revision,id,"",value,0,true,new int[0]));
    }
    public static void structures(BoosterWire.Structures result) {
        if (Minecraft.getInstance().screen instanceof PackLookup lookup) lookup.receive(result);
    }
    public static void receive(BoosterWire.Reply msg) {
        var mc=Minecraft.getInstance();
        if (mc.player==null) return;
        if (msg.action()==BoosterWire.LOOKUP || msg.action()==BoosterWire.CONTENTS) {
            if (mc.screen instanceof PackLookup lookup) lookup.receive(msg);
            return;
        }
        if (msg.action()==BoosterWire.MENU) mc.setScreen(new BoosterOpening(msg.id(),msg.misses()));
        else if (mc.screen instanceof BoosterPanel panel) panel.receive(msg);
        else if (msg.action()==BoosterWire.OPEN || !msg.message().isEmpty())
            mc.player.displayClientMessage(Component.literal(msg.action()==BoosterWire.OPEN?"已加入收藏："+msg.data().length/2+" 张卡":msg.message()),false);
    }
}
