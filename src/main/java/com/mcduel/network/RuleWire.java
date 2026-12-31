package com.mcduel.network;

import com.mcduel.card.CardRules;
import com.mcduel.card.CardStore;
import com.mcduel.client.RuleClient;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import java.util.*;

/** No names, images, collections or deck contents travel on this channel. */
public final class RuleWire {
    public static final int SYNC=0, LIMITS=1, RARITY=2, RESULT=3, BOOSTERS=4, STRUCTURES=5;
    private static final int PAGE=2048*3;
    public record Page(int mode,boolean first,boolean last,String error,int[] data) implements CustomPacketPayload {
        static final Type<Page> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel","rule_page"));
        static final StreamCodec<FriendlyByteBuf,Page> CODEC=StreamCodec.of((b,p)->{
            b.writeByte(p.mode); b.writeBoolean(p.first); b.writeBoolean(p.last); b.writeUtf(p.error,256); b.writeVarIntArray(p.data);
        },b->new Page(b.readByte(),b.readBoolean(),b.readBoolean(),b.readUtf(256),b.readVarIntArray(PAGE)));
        public Type<Page> type() { return TYPE; }
    }
    public record Save(boolean rarity,int[] changes) implements CustomPacketPayload {
        static final Type<Save> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel","rule_save"));
        static final StreamCodec<FriendlyByteBuf,Save> CODEC=StreamCodec.of((b,p)->{
            b.writeBoolean(p.rarity); b.writeVarIntArray(p.changes);
        },b->new Save(b.readBoolean(),b.readVarIntArray(CardRules.MAX_CHANGES*3)));
        public Type<Save> type() { return TYPE; }
    }
    static void register(PayloadRegistrar registrar) {
        registrar.playToClient(Page.TYPE,Page.CODEC,(p,c)->RuleClient.receive(p));
        registrar.playToServer(Save.TYPE,Save.CODEC,(p,c)->{
            if (!(c.player() instanceof ServerPlayer player)) return;
            String error=player.hasPermissions(2)?CardStore.updateRules(p.rarity,p.changes):"没有管理员权限";
            if (error.isEmpty()) broadcast(player.getServer());
            PacketDistributor.sendToPlayer(player,new Page(RESULT,true,true,error,new int[0]));
        });
    }
    public static int open(ServerPlayer player,int mode) {
        if (!player.hasPermissions(2)) return 0;
        send(player,mode);
        return 1;
    }
    public static void broadcast(MinecraftServer server) {
        BoosterWire.broadcast(server);
        var pages=pages(SYNC);
        for (var player:server.getPlayerList().getPlayers())
            for (var page:pages) PacketDistributor.sendToPlayer(player,page);
    }
    public static void send(ServerPlayer player,int mode) {
        for (var page:pages(mode)) PacketDistributor.sendToPlayer(player,page);
    }
    private static List<Page> pages(int mode) {
        var snap=CardStore.snapshot(); var rules=snap.settings;
        List<Page> out=new ArrayList<>(); int[] page=new int[PAGE]; int n=0;
        for (int id:snap.names.keySet()) {
            int value=rules.packed(id);
            // Include unrestricted cards too: the directory needs the full host card pool.
            if (n==PAGE) {
                out.add(new Page(mode,out.isEmpty(),false,"",page));
                page=new int[PAGE]; n=0;
            }
            page[n++]=id; page[n++]=rules.group(id); page[n++]=value;
        }
        out.add(new Page(mode,out.isEmpty(),true,snap.deckError,Arrays.copyOf(page,n)));
        return out;
    }
}
