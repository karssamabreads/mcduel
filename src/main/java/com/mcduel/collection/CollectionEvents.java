package com.mcduel.collection;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/** Preserve the per-world starter ledger without opening screens or prompting non-duelists. */
public final class CollectionEvents {
    private CollectionEvents() {}

    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer joining) {
            com.mcduel.network.RuleWire.send(joining,com.mcduel.network.RuleWire.SYNC);
            com.mcduel.network.BoosterWire.sync(joining);
            com.mcduel.network.DeckWire.syncStructures(joining);
        }
        if (CollectionData.AUTO_SEED_ON_JOIN && event.getEntity() instanceof ServerPlayer player
                && player.getServer() != null && CollectionData.allowedStarterIds().length > 0) {
            CollectionData.get(player.getServer()).seedStarter(player.getUUID());
        }
    }
}
