package com.mcduel;

import com.mcduel.client.McDuelClient;
import com.mcduel.collection.CollectionCommands;
import com.mcduel.collection.CollectionEvents;
import com.mcduel.item.McDuelItems;
import com.mcduel.network.McDuelNetwork;
import com.mcduel.world.WorldDuels;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

@Mod("mcduel")
public final class McDuelMod {
    public McDuelMod(IEventBus modBus) {
        com.mcduel.amfx.AmFx.init("mcduel");   // AutoMods 特效播放器：注册网络和渲染（安装器加的，别删）
        com.mcduel.card.CardConfig.initialize();
        McDuelItems.register(modBus);
        modBus.addListener(net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent.class,
                e -> e.enqueueWork(com.mcduel.collection.DeckData::registerRule));
        modBus.addListener(RegisterPayloadHandlersEvent.class, McDuelNetwork::register);
        NeoForge.EVENT_BUS.addListener(RegisterCommandsEvent.class, CollectionCommands::register);
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class, CollectionEvents::onPlayerLogin);
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.server.ServerStartingEvent.class,
                e -> com.mcduel.network.BoosterWire.reload());
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.server.ServerStartedEvent.class,
                e -> com.mcduel.collection.DeckData.structures(e.getServer()).reloadStructures());
        WorldDuels.init();
        if (FMLEnvironment.dist == Dist.CLIENT) McDuelClient.init(modBus);
    }
}
