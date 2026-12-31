package com.mcduel.client;

import com.mcduel.card.CardStore;
import com.mcduel.client.vfx.WorldArenaVfx;
import com.mcduel.item.CardItem;
import com.mcduel.item.DuelDiskHooks;
import com.mcduel.item.DuelDiskItem;
import com.mcduel.item.McDuelItems;
import com.mcduel.network.DuelWire;
import com.mcduel.world.Board;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static com.mcduel.network.DuelWire.*;

public final class McDuelClient {
    private static final FrameClient FRAMES=new FrameClient();
    private static final ResourceLocation FRAME_ID=ResourceLocation.fromNamespaceAndPath("mcduel","frame");
    private static DynamicTexture frameTexture;
    private static MatchScreen seriesMenu;
    private static final KeyMapping DISK_KEY=key("disk",GLFW.GLFW_KEY_G);
    private static final KeyMapping OPEN_KEY=key("open",GLFW.GLFW_KEY_F9);
    private static final KeyMapping VFX_KEY=key("vfx",GLFW.GLFW_KEY_F10);
    private static KeyMapping key(String name,int key) {
        return new KeyMapping("key.mcduel."+name,InputConstants.Type.KEYSYM,key,"key.categories.mcduel");
    }
    public static void init(IEventBus modBus) {
        GxDiskRenderer.register(modBus);
        TerminalRenderer.register(modBus);
        BoosterRenderer.register(modBus);
        com.mcduel.item.BoosterItem.label=BoosterClient::name;
        HeldCardRenderer.register(modBus);
        modBus.addListener(RegisterItemDecorationsEvent.class, e -> e.register(McDuelItems.CARD.get(), new CardItemIcon()));
        if (DuelDiskItem.HAS_CURIOS) CuriosDiskRenderer.register(modBus);
        modBus.addListener(RegisterKeyMappingsEvent.class,e->{e.register(DISK_KEY);e.register(OPEN_KEY);e.register(VFX_KEY);});
        var bus=NeoForge.EVENT_BUS;
        bus.addListener(ClientTickEvent.Post.class,McDuelClient::tick);
        bus.addListener(RenderLevelStageEvent.class,WorldArenaVfx::render);
        bus.addListener(RenderGuiEvent.Post.class,com.mcduel.client.vfx.ArenaLabels::render);
        bus.addListener(InputEvent.InteractionKeyMappingTriggered.class,WorldArenaVfx::inspect);
        bus.addListener(ClientPlayerNetworkEvent.LoggingOut.class,e->{
            closeSeat(); WorldArenaVfx.clear(); CollectionArt.reload(); RuleClient.clear(); BoosterClient.clear(); CollectionClient.clear();
        });
        DuelDiskHooks.setOpener(()->{ if (FRAMES.isConnected()) open(); });
        CardItem.setCollectionOpener(()->openLibrary(false));
        com.mcduel.item.DuelistTerminalItem.setOpener(()->openLibrary(true));
    }
    private static void openLibrary(boolean terminal) {
        var mc=Minecraft.getInstance();
        if (mc.screen!=null || mc.player==null) return;
        CardNames.reload(); CollectionArt.reload(); mc.setScreen(terminal?new TerminalScreen():new CollectionScreen(null));
    }
    private static void open() {
        var mc=Minecraft.getInstance();
        if (mc.screen!=null || mc.player==null) return;
        if (FRAMES.isConnected()) { mc.setScreen(seriesMenu!=null?seriesMenu:new DuelScreen()); return; }
        if (!DuelDiskItem.worn(mc.player)) { hint("请先佩戴决斗盘"); return; }
        var motion=DuelDiskItem.visual(DuelDiskItem.equipped(mc.player));
        long now=mc.level.getGameTime();
        if (!motion.ready(now)) {
            hint(now<motion.end()?"请等决斗盘动作完成":"先按 "+DISK_KEY.getTranslatedKeyMessage().getString()+" 举起决斗盘");
            return;
        }
        var look=mc.player.getViewVector(1);
        Player closest=null;
        double dot=0.985;
        for (var p:mc.level.players()) {
            if (p==mc.player || p.isSpectator() || p.distanceToSqr(mc.player)>576 || !mc.player.hasLineOfSight(p)) continue;
            double d=p.position().add(0,1,0).subtract(mc.player.getEyePosition()).normalize().dot(look);
            if (d>dot) { dot=d; closest=p; }
        }
        if (closest!=null) mc.player.connection.sendCommand("mcduel invite "+closest.getScoreboardName());
        else hint("对准 24 格内的玩家按 F9 邀战，或输入 /mcduel invite 玩家名");
    }
    private static void hint(String text) {
        var p=Minecraft.getInstance().player;
        if (p!=null) p.displayClientMessage(Component.literal(text),true);
    }
    private static void tick(ClientTickEvent.Post event) {
        var mc=Minecraft.getInstance();
        if (mc.player==null || mc.level==null) return;
        while (DISK_KEY.consumeClick()) if (mc.screen==null) {
            if (!DuelDiskItem.worn(mc.player)) hint("请先佩戴决斗盘");
            else mc.player.connection.sendCommand("mcduel disk");
        }
        while (OPEN_KEY.consumeClick()) open();
        while (VFX_KEY.consumeClick()) hint(WorldArenaVfx.toggle()?"已显示附近的决斗场":"已在本机隐藏决斗场");
        WorldArenaVfx.tick();
    }
    public static void receive(DuelWire.Update p) {
        var mc=Minecraft.getInstance();
        switch (p.kind()) {
            case CHECK -> {
                int[] required=Board.JSON.fromJson(new String(p.data(),StandardCharsets.UTF_8),int[].class);
                CardStore.reload();
                int missing=(int)Arrays.stream(required).filter(i->!CardStore.hasCard(i)).count();
                if (missing>0) hint("本地缺少本局需要的 "+missing+" 种卡片");
                PacketDistributor.sendToServer(new Input(p.match(),READY,missing,0));
            }
            case SERIES -> {
                if (!FRAMES.owns(p.match())) { closeSeat(); FRAMES.reset(p.match()); }
                var view=Board.JSON.fromJson(new String(p.data(),StandardCharsets.UTF_8),com.mcduel.world.MatchSeries.View.class);
                if (seriesMenu==null) seriesMenu=new MatchScreen(p.match(),view);
                else seriesMenu.update(view);
                if (mc.screen==null || mc.screen instanceof DuelScreen || mc.screen instanceof DuelChat.Input) mc.setScreen(seriesMenu);
                else if (mc.screen!=seriesMenu) hint("按 F9 返回决斗菜单");
            }
            case OPEN -> {
                closeSeat(); FRAMES.reset(p.match());
                FRAMES.gameInfo(p.data());
                if (mc.screen==null) open();
                else hint("决斗已开始，关闭当前菜单后按 F9 进入");
            }
            case FRAME -> FRAMES.part(p);
            case BOARD -> WorldArenaVfx.update(p.match(),Board.JSON.fromJson(new String(p.data(),StandardCharsets.UTF_8),Board.class));
            case REMOVE -> {
                WorldArenaVfx.remove(p.match());
                if (FRAMES.owns(p.match())) closeSeat();
            }
        }
    }
    private static void closeSeat() {
        var mc=Minecraft.getInstance();
        FRAMES.reset(null);
        seriesMenu=null;
        if (mc.screen instanceof DuelScreen || mc.screen instanceof DuelChat.Input || mc.screen instanceof MatchScreen) mc.setScreen(null);
        if (frameTexture!=null) { mc.getTextureManager().release(FRAME_ID); frameTexture=null; }
    }
    public static void updateFrameTexture() {
        NativeImage image=FRAMES.takePendingImage();
        if (image==null) return;
        if (frameTexture==null) {
            frameTexture=new DynamicTexture(image);
            Minecraft.getInstance().getTextureManager().register(FRAME_ID,frameTexture);
        } else { frameTexture.setPixels(image); frameTexture.upload(); }
    }
    public static void clearQueuedKeysAfterFade() {
        while (OPEN_KEY.consumeClick()) {}
    }
    public static FrameClient frames() { return FRAMES; }
    public static ResourceLocation frameLocation() { return frameTexture==null?null:FRAME_ID; }
    public static int frameSourceWidth() { return 1280; }
    public static int frameSourceHeight() { return 720; }
}
