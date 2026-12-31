package com.mcduel.client;

import com.mcduel.client.vfx.WorldArenaVfx;
import com.mcduel.client.vfx.SummonVfx;
import com.mcduel.client.vfx.RitualVfx;
import com.mcduel.client.vfx.LinkVfx;
import com.mcduel.client.vfx.PendulumVfx;
import static com.mcduel.world.ArenaFit.*;
import net.minecraft.client.renderer.RenderType;
import com.mcduel.client.vfx.DeckRevealVfx;
import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Full-screen 2D presentation of the PNG frames sent by the local Python sidecar.
 *
 * <p>The screenshot sent by the sidecar is 1280x720. It is scaled to fit the current GUI while
 * preserving its aspect ratio. Mouse clicks inside the image are converted back to source-image
 * coordinates and forwarded as {@code CLICK x y button}. Mouse movement inside the image is
 * forwarded as {@code MOVE x y} (task-21, same source-image mapping; throttled in FrameClient;
 * nothing is sent outside the image or while fading out). ESC closes the screen (via the vanilla
 * Screen behaviour) but does not touch the sidecar connection; F9 reopens it (see McDuelClient).
 * If the sidecar is absent the screen shows a waiting/reconnecting message instead of failing.
 */
public final class DuelScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("mcduel/screen");

    private static final int BACKGROUND = 0xFF0B0F18;
    private static final int TEXT = 0xFFE7EEF8;
    private static final int MUTED = 0xFF9FB3C8;
    private static final int ACCENT = 0xFF74A9FF;
    private static final int WARN = 0xFFFFC66D;

    /** Fade-in (black 1 -> 0) and fade-out (black 0 -> 1) duration in milliseconds (task-18). */
    private static final long FADE_MS = 120L;
    private final SeatInspector inspector=new SeatInspector();
    private final DuelChat chat=new DuelChat();
    private String chatRequest;
    private boolean requestChat(String initial) {
        if (!confirming && DuelChat.allowed(minecraft)) {
            hoverValid=false;
            // Open on the next tick so the key's character is not typed into the input.
            chatRequest=initial;
        }
        return true;
    }
    private long clickedAt;
    private boolean confirming;
    private void surrenderPanel(GuiGraphics g,FrameClient frames,int x,int y) {
        if (frames.bestOf()==0) return;
        g.pose().pushPose(); g.pose().translate(0,0,290);
        g.fill(217,1,260,16,0xff492330);
        g.fill(217,1,219,16,0xffff918f);
        g.drawCenteredString(font,"投降",239,4,0xffffb6af);
        if (x>=217 && x<260 && y>=1 && y<16) g.renderOutline(217,1,43,15,0xffff918f);
        if (confirming) {
            g.fill(0,0,640,360,0xb3060b17);
            g.fill(191,124,449,236,0xff101e32);
            g.renderOutline(191,124,258,112,0xff55718e);
            g.drawCenteredString(font,"确定投降吗？",320,140,0xffffb3a9);
            g.drawCenteredString(font,frames.bestOf()==1?"BO1 · 投降后直接输掉整场决斗":"BO3 · 本小局判负，对手增加一胜",320,163,TEXT);
            g.drawCenteredString(font,"操作无法撤销    Esc 取消",320,180,MUTED);
            for (int i=0;i<2;i++) {
                int left=215+i*111;
                g.fill(left,201,left+99,224,i==0?0xff1d4755:0xff873542);
                if (x>=left && x<left+99 && y>=201 && y<224) g.renderOutline(left,201,99,23,TEXT);
                g.drawCenteredString(font,i==0?"继续决斗":"确认投降",left+49,208,TEXT);
            }
        }
        g.pose().popPose();
    }
    private int clickX, clickY;

    private final long openedAtMs;
    private long fadeOutStartMs;
    private boolean closing;
    private boolean closed;
    private boolean fadeInCompleteLogged;
    /**
     * Latest hover position inside the 16:9 image, in source-image coordinates. Used by
     * mouseMoved() for immediate sends and by tick() to flush the final position after
     * FrameClient's 33 ms throttle window. Cleared when the pointer leaves the image or the
     * screen starts fading out; never read/sent while closing.
     */
    private boolean hoverValid;
    private int hoverSourceX = -1;
    private int hoverSourceY = -1;

    public DuelScreen() {
        super(Component.literal("MCDUEL"));
        this.openedAtMs = System.currentTimeMillis();
        LOG.info("DuelScreen fade-in start (black alpha 1.00 -> 0.00 over {} ms)", FADE_MS);
    }

    @Override
    public boolean isPauseScreen() {
        // Keep the integrated server (and therefore the demo world) ticking while the duel UI is
        // open; the sidecar duel is independent of the world anyway.
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, BACKGROUND);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, BACKGROUND);

        // Frames may arrive between ticks; update here as well so the displayed image can refresh
        // at render rate while the screen is open.
        McDuelClient.updateFrameTexture();

        ResourceLocation texture = McDuelClient.frameLocation();
        int sourceW = McDuelClient.frameSourceWidth();
        int sourceH = McDuelClient.frameSourceHeight();
        FrameClient frames = McDuelClient.frames();

        var intro=WorldArenaVfx.intro(frames.match());
        var ending=WorldArenaVfx.ending(frames.match());
        if (ending!=null) {
            confirming=false;
            hoverValid=false;
            inspector.close();
        }
        if (intro!=null) {
            Layout l=layout(1280,720);
            graphics.pose().pushPose();
            graphics.pose().translate(l.x,l.y,0);
            graphics.pose().scale(l.w/640f,l.h/360f,1);
            intro.paint(canvas(graphics),localSeat(intro.board()),(mouseX-l.x)*640/l.w,(mouseY-l.y)*360/l.h);
            graphics.pose().popPose();
        } else if (frames.decodeFailed()) {
            int cx = width / 2, cy = height / 2;
            graphics.drawCenteredString(font, "决斗画面读取失败，正在等待下一张画面", cx, cy - 24, WARN);
            graphics.drawCenteredString(font, "若未恢复，请按 Esc 返回世界，输入 /mcduel leave 后重新邀请", cx, cy, TEXT);
            graphics.drawCenteredString(font, "错误详情已写入本机 logs/latest.log", cx, cy + 24, MUTED);
        } else if (texture != null && sourceW > 0 && sourceH > 0) {
            Layout layout = layout(sourceW, sourceH);
            graphics.blit(texture, layout.x, layout.y, layout.w, layout.h,
                    0.0F, 0.0F, sourceW, sourceH, sourceW, sourceH);
            graphics.pose().pushPose();
            graphics.pose().translate(layout.x,layout.y,0);
            graphics.pose().scale(layout.w/640f,layout.h/360f,1);
            var attack=WorldArenaVfx.attack(frames.match());
            var summon=WorldArenaVfx.summon(frames.match());
            var reveal=WorldArenaVfx.reveal(frames.match());
            if (attack!=null || blocking(summon) || reveal!=null) inspector.close();
            drawProfiles(graphics,frames);
            if (ending==null) inspector.draw(graphics,font,frames.view(),(mouseX-layout.x)*640/layout.w,(mouseY-layout.y)*360/layout.h);
            int tx=(mouseX-layout.x)*640/layout.w, ty=(mouseY-layout.y)*360/layout.h;
            if (!inspector.isOpen()) chat.draw(graphics,chat.contains(tx,ty));
            if (ending==null) {
                boolean on=frames.timing(), hover=timingButton(tx,ty);
                int accent=on?0xff68f6d9:0xffffc181;
                graphics.fill(152,1,215,16,on?0xff154441:0xff483223);
                graphics.fill(152,1,154,16,accent);
                graphics.drawCenteredString(font,on?"时点：开":"时点：关",184,4,accent);
                if (hover) {
                    graphics.renderOutline(152,1,63,15,accent);
                    String tip=on?"点击关闭，自动放弃可选响应":"点击开启，恢复询问可选响应";
                    graphics.fill(152,18,160+font.width(tip),32,0xf5091423);
                    graphics.drawString(font,tip,156,21,accent,false);
                }
            }
            if (attack!=null) attackArrow(graphics,frames.view().seat(),attack);
            if (summon!=null) drawSummon(graphics,frames.view().seat(),summon);
            else if (reveal!=null) drawReveal(graphics,frames.view().seat(),reveal);
            var phase=WorldArenaVfx.phase(frames.match());
            if (phase!=null && ending==null) drawPhase(graphics,frames.view().seat(),phase);
            WorldArenaVfx.life(frames.match(),(pop,row,t)->drawLife(graphics,frames.view().seat(),pop,row,t));
            if (ending==null) surrenderPanel(graphics,frames,tx,ty);
            graphics.pose().popPose();
            if (!frames.isConnected()) {
                drawDisconnectedOverlay(graphics, frames);
            }
            long age=System.currentTimeMillis()-clickedAt;
            if (age>=0 && age<160) {
                int r=2+(int)age/27;
                int color=((int)(200-age)<<24)|0x64ffed;
                graphics.fill(clickX-r,clickY-r,clickX+r+1,clickY-r+1,color);
                graphics.fill(clickX-r,clickY+r,clickX+r+1,clickY+r+1,color);
                graphics.fill(clickX-r,clickY-r+1,clickX-r+1,clickY+r,color);
                graphics.fill(clickX+r,clickY-r+1,clickX+r+1,clickY+r,color);
            }
        } else {
            drawWaiting(graphics);
        }

        if (ending!=null) {
            Layout l=layout(1280,720);
            graphics.pose().pushPose();
            graphics.pose().translate(l.x,l.y,310);
            graphics.pose().scale(l.w/640f,l.h/360f,1);
            DuelIntro.result(canvas(graphics),ending,localSeat(WorldArenaVfx.board(frames.match())),System.nanoTime()/1_000_000L);
            graphics.pose().popPose();
        }
        // Task-18 fade curtain: drawn on top of everything. Fade-in goes black 1 -> 0 over
        // FADE_MS after opening; ESC triggers a 0 -> 1 fade-out and only then a real close.
        int curtainAlpha = Math.round(overlayAlpha() * 255.0F);
        if (curtainAlpha > 0) {
            graphics.fill(0, 0, this.width, this.height, curtainAlpha << 24);
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (chatRequest!=null && !closing && minecraft.screen==this) {
            String initial=chatRequest;
            chatRequest=null;
            minecraft.setScreen(new DuelChat.Input(this,initial));
            return;
        }
        long now = System.currentTimeMillis();
        if (!closing && !fadeInCompleteLogged && now - openedAtMs >= FADE_MS) {
            fadeInCompleteLogged = true;
            LOG.info("DuelScreen fade-in complete (black alpha 0.00)");
        }
        if (closing && !closed && now - fadeOutStartMs >= FADE_MS) {
            finishFadeOut();
        }
        // Flush the last hover position once the 33 ms throttle has expired (the last
        // mouseMoved() may have been dropped). Never while fading out/closed.
        if (!closing && !closed && hoverValid) {
            McDuelClient.frames().sendMove(hoverSourceX, hoverSourceY);
        }
    }

    /** True while the ESC fade-out is running (input/F9 are ignored until the real close). */
    public boolean isFadingOut() {
        return closing && !closed;
    }

    /**
     * ESC (and any programmatic onClose) starts the fade-out instead of closing instantly; the
     * actual close happens in {@link #tick()} once the curtain is fully black. The sidecar
     * connection is owned by McDuelClient and stays open; F9 reopens the screen.
     */
    @Override
    public void onClose() {
        beginFadeOut("onClose");
    }

    private void beginFadeOut(String reason) {
        if (closing || closed) {
            return;
        }
        closing = true;
        hoverValid = false;
        hoverSourceX = -1;
        hoverSourceY = -1;
        fadeOutStartMs = System.currentTimeMillis();
        LOG.info("DuelScreen fade-out start ({}); ignoring mouse/keyboard/F9 until closed ({} ms)",
                reason, FADE_MS);
    }

    private void finishFadeOut() {
        if (closed) {
            return;
        }
        closed = true;
        LOG.info("DuelScreen fade-out complete ({} ms); closing screen", FADE_MS);
        // Drop any key clicks that might have been queued while fading out (F9/F8 must not
        // reopen a screen right after the fade-out closes this one).
        McDuelClient.clearQueuedKeysAfterFade();
        LOG.info("DuelScreen closed; sidecar connection is kept (F9 reopens)");
        super.onClose();
    }

    /** 1.0 = fully black curtain, 0.0 = fully visible. */
    private float overlayAlpha() {
        return Math.max(fadeInAlpha(), fadeOutAlpha());
    }

    private float fadeInAlpha() {
        long elapsed = System.currentTimeMillis() - openedAtMs;
        if (elapsed <= 0L) {
            return 1.0F;
        }
        if (elapsed >= FADE_MS) {
            return 0.0F;
        }
        return 1.0F - (float) elapsed / (float) FADE_MS;
    }

    private float fadeOutAlpha() {
        if (!closing) {
            return 0.0F;
        }
        long elapsed = System.currentTimeMillis() - fadeOutStartMs;
        if (elapsed <= 0L) {
            return 0.0F;
        }
        if (elapsed >= FADE_MS) {
            return 1.0F;
        }
        return (float) elapsed / (float) FADE_MS;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (closing) {
            // Fade-out: ignore every input (including ESC/F9/F10/F8). F2 is still passed through
            // so a screenshot can be taken of the closing fade; it is not a game input.
            if (keyCode == GLFW.GLFW_KEY_F2) {
                return super.keyPressed(keyCode, scanCode, modifiers);
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (confirming) { confirming=false; return true; }
            if (inspector.close()) return true;
            beginFadeOut("ESC");
            return true;
        }
        if (minecraft.options.keyChat.matches(keyCode,scanCode)) return requestChat("");
        if (minecraft.options.keyCommand.matches(keyCode,scanCode)) return requestChat("/");
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseScrolled(double x,double y,double dx,double dy) {
        Layout l=layout(1280,720);
        return inspector.wheel((x-l.x)*640/l.w,dy) || super.mouseScrolled(x,y,dx,dy);
    }

    private DuelIntro.Canvas canvas(GuiGraphics graphics) {
        return new DuelIntro.Canvas() {
            public void box(int x,int y,int w,int h,int color) { graphics.fill(x,y,x+w,y+h,color); }
            public void text(String label,int cx,int cy,float size,int color) {
                graphics.pose().pushPose();
                graphics.pose().translate(cx,cy,0); graphics.pose().scale(size,size,1);
                graphics.drawString(font,label,-font.width(label)/2,-4,color,false);
                graphics.pose().popPose();
            }
        };
    }
    private int localSeat(com.mcduel.world.Board board) {
        if (minecraft==null || minecraft.player==null || board==null) return -1;
        String name=minecraft.player.getScoreboardName();
        return name.equals(board.first())?0:name.equals(board.second())?1:-1;
    }

    private static boolean timingButton(int x,int y) { return x>=152 && x<215 && y>=1 && y<16; }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (closing) {
            // Ignore clicks while fading out: no CLICK is sent to the sidecar.
            return true;
        }
        if (minecraft.options.keyChat.matchesMouse(button)) return requestChat("");
        var frames=McDuelClient.frames();
        if (WorldArenaVfx.ending(frames.match())!=null) return true;
        var intro=WorldArenaVfx.intro(frames.match());
        if (intro!=null) {
            Layout l=layout(1280,720);
            var v=intro.board().state().opening();
            int action=DuelIntro.action(v,localSeat(intro.board()),(int)((mouseX-l.x)*640/l.w),(int)((mouseY-l.y)*360/l.h));
            if (button==0) frames.choose(action,v.round());
            return true;
        }
        ResourceLocation texture = McDuelClient.frameLocation();
        int sourceW = McDuelClient.frameSourceWidth();
        int sourceH = McDuelClient.frameSourceHeight();
        if (texture != null && sourceW > 0 && sourceH > 0) {
            Layout layout = layout(sourceW, sourceH);
            if (mouseX >= layout.x && mouseX < layout.x + layout.w
                    && mouseY >= layout.y && mouseY < layout.y + layout.h) {
                int sourceX = (int) Math.floor((mouseX - layout.x) * sourceW / layout.w);
                int sourceY = (int) Math.floor((mouseY - layout.y) * sourceH / layout.h);
                sourceX = Math.max(0, Math.min(sourceW - 1, sourceX));
                sourceY = Math.max(0, Math.min(sourceH - 1, sourceY));
                int tx=sourceX/2,ty=sourceY/2;
                if (confirming) {
                    if (button==0 && ty>=201 && ty<224) {
                        if (tx>=215 && tx<314) confirming=false;
                        if (tx>=326 && tx<425) { confirming=false; frames.surrender(); }
                    }
                    return true;
                }
                if (tx>=217 && tx<260 && ty>=1 && ty<16 && frames.bestOf()!=0) {
                    if (button==0) { inspector.close(); hoverValid=false; confirming=true; }
                    return true;
                }
                if (!inspector.isOpen() && chat.contains(tx,ty)) {
                    if (button==0) requestChat("");
                    return true;
                }
                if (timingButton(sourceX/2,sourceY/2)) {
                    if (button==0) frames.toggleTiming();
                    return true;
                }
                if (WorldArenaVfx.attack(frames.match())!=null || blocking(WorldArenaVfx.summon(frames.match()))
                        || WorldArenaVfx.reveal(frames.match())!=null) return true;
                if (inspector.click(McDuelClient.frames().view(),sourceX/2.,sourceY/2.,button)) return true;
                if (McDuelClient.frames().sendClick(sourceX, sourceY, button)) {
                    clickX=(int)mouseX; clickY=(int)mouseY; clickedAt=System.currentTimeMillis();
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /**
     * Task-21: hover forwarding. Uses exactly the same GUI-to-source mapping as
     * {@link #mouseClicked(double, double, int)}. Only inside the displayed image, and never
     * while the screen is fading out / closed. FrameClient applies coordinate-change detection
     * and the 33 ms throttle; {@link #tick()} flushes the final position after the throttle.
     */
    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        if (closing || closed || confirming || WorldArenaVfx.ending(McDuelClient.frames().match())!=null) {
            hoverValid = false;
            super.mouseMoved(mouseX, mouseY);
            return;
        }
        ResourceLocation texture = McDuelClient.frameLocation();
        int sourceW = McDuelClient.frameSourceWidth();
        int sourceH = McDuelClient.frameSourceHeight();
        if (texture != null && sourceW > 0 && sourceH > 0) {
            Layout layout = layout(sourceW, sourceH);
            if (mouseX >= layout.x && mouseX < layout.x + layout.w
                    && mouseY >= layout.y && mouseY < layout.y + layout.h) {
                int sourceX = (int) Math.floor((mouseX - layout.x) * sourceW / layout.w);
                int sourceY = (int) Math.floor((mouseY - layout.y) * sourceH / layout.h);
                sourceX = Math.max(0, Math.min(sourceW - 1, sourceX));
                sourceY = Math.max(0, Math.min(sourceH - 1, sourceY));
                hoverValid = true;
                hoverSourceX = sourceX;
                hoverSourceY = sourceY;
                boolean sent = McDuelClient.frames().sendMove(sourceX, sourceY);
                if (sent && McDuelClient.frames().movesSent() <= 3) {
                    LOG.info("hover screen=({},{}) -> source=({},{}) sent={}",
                            (int) mouseX, (int) mouseY, sourceX, sourceY, true);
                }
            } else {
                hoverValid = false;
            }
        } else {
            hoverValid = false;
        }
        super.mouseMoved(mouseX, mouseY);
    }

    /** Computes the destination rectangle (in GUI coordinates) for the source image. */
    private Layout layout(int sourceW, int sourceH) {
        double scale = Math.min((double) this.width / (double) sourceW,
                (double) this.height / (double) sourceH);
        int w = Math.max(1, (int) Math.floor(sourceW * scale));
        int h = Math.max(1, (int) Math.floor(sourceH * scale));
        return new Layout((this.width - w) / 2, (this.height - h) / 2, w, h);
    }

    private void drawProfiles(GuiGraphics g,FrameClient frames) {
        if (minecraft.player==null) return;
        String local=minecraft.player.getScoreboardName();
        var board=WorldArenaVfx.board(frames.match());
        // Use the actual participants, not the turn owner. The two seats can
        // swap when a new game of the same match starts.
        if (board!=null) {
            int seat=local.equals(board.first())?0:local.equals(board.second())?1:frames.view().seat();
            if (seat==0 || seat==1) drawProfile(g,board.name(1-seat),24,0xffff8780,false);
        }
        drawProfile(g,local,297,0xff59e8dc,true);
    }

    private static void clip(GuiGraphics g,DuelClip area) {
        // 1.21.1 scissors use absolute GUI coordinates, not local table units.
        var bounds=area.transform(g.pose().last().pose());
        g.enableScissor(bounds.left(),bounds.top(),bounds.right(),bounds.bottom());
    }

    private void drawProfile(GuiGraphics g,String name,int y,int color,boolean local) {
        if (name==null || name.isBlank()) return;
        var connection=minecraft.getConnection();
        var info=connection==null?null:connection.getPlayerInfo(name);
        // The game resolves and caches skin textures, including the hat layer.
        // Look up the current texture again next frame while the skin loads.
        var face=local?minecraft.player.getSkin().texture():
                info!=null?info.getSkin().texture():DefaultPlayerSkin.getDefaultTexture();
        g.renderOutline(555,y+4,18,18,color);
        PlayerFaceRenderer.draw(g,face,556,y+5,16);

        g.pose().pushPose();
        g.pose().translate(576,y+3,0);
        g.pose().scale(.8f,.8f,1);
        int slotWidth=63, overflow=font.width(name)-slotWidth;
        if (overflow>0) {
            clip(g,new DuelClip(0,0,slotWidth,12));
            g.pose().translate(-nameScroll(overflow,System.currentTimeMillis()-openedAtMs),0,0);
        }
        g.drawString(font,name,0,2,color,false);
        if (overflow>0) g.disableScissor();
        g.pose().popPose();
    }

    // Pause at both ends so the first and last letters are easy to read.
    private static float nameScroll(int overflow,long elapsedMs) {
        long pause=900, travel=Math.max(900,overflow*75L), half=pause+travel;
        long phase=Math.max(0,elapsedMs)%(2*half);
        float progress=Math.max(0,phase%half-pause)/(float)travel;
        return overflow*(phase<half?progress:1-progress);
    }

    private void drawDisconnectedOverlay(GuiGraphics graphics, FrameClient frames) {
        // Keep the last frame visible (it is useful context) but make the reconnect state obvious.
        graphics.fill(0, 0, this.width, this.height, 0x99000000);
        int cx = this.width / 2;
        int cy = this.height / 2;
        graphics.drawCenteredString(this.font, Component.literal("决斗已结束"), cx, cy - 14, WARN);
        graphics.drawCenteredString(this.font,
                Component.literal("按 Esc 返回世界"),
                cx, cy + 6, TEXT);
    }

    private void drawWaiting(GuiGraphics graphics) {
        int cx = this.width / 2;
        int top = Math.max(16, this.height / 2 - 72);
        graphics.drawCenteredString(this.font, Component.literal("MCDUEL"), cx, top, ACCENT);
        graphics.drawCenteredString(this.font, Component.literal("同世界决斗 · 双方已入场"),
                cx, top + 22, MUTED);
        graphics.drawCenteredString(this.font,
                Component.literal("主机正在发牌"),
                cx, top + 62, TEXT);
        graphics.drawCenteredString(this.font, Component.literal("收到牌桌画面后会自动进入对局"),
                cx, top + 84, WARN);
        graphics.drawCenteredString(this.font,
                Component.literal("场边玩家只能看到公开战况"),
                cx, top + 112, MUTED);
        graphics.drawCenteredString(this.font,
                Component.literal("ESC 关闭界面（连接保持）    F9 重新打开"),
                cx, top + 136, MUTED);
    }

    private static int monsterX(int slot,int viewer) {
        int seq=slot%15;
        boolean own=slot/15==viewer;
        if (seq>=5) return (seq==5)==own?285:409;
        return 223+62*(own?seq:4-seq);
    }
    private static int monsterY(int slot,int viewer) {
        return slot%15>=5?161:slot/15==viewer?213:109;
    }
    private static final ResourceLocation BACK=ResourceLocation.fromNamespaceAndPath("mcduel","textures/arena/card_back.png");
    private void drawPhase(GuiGraphics g,int viewer,com.mcduel.client.vfx.PhaseCue.Banner phase) {
        float k=phase.envelope();
        if (k<.025f) return;
        int color=(Math.round(255*k)<<24)|(phase.color()&0xffffff);
        int span=Math.round(108*(1-(1-k)*(1-k)));
        g.pose().pushPose();
        g.pose().translate(347,35-9*(1-k),230);
        g.fill(-span,-15,span,15,(Math.round(k*222)<<24)|0x061224);
        g.fill(-span,-15,span,-14,color);
        if (k>.46f) {
            String who="第 "+phase.turn()+" 回合  /  "+(phase.owner()==viewer?"我方":"对方");
            g.drawString(font,who,-95,-6,(Math.round(k*255)<<24)|0xffffff,false);
            for (int i=0;i<6;i++) g.fill(-91+i*11,6,-82+i*11,8,i+1==phase.number()?color:0xff44617c);
            g.pose().translate(46,-1,0); g.pose().scale(1.48f,1.48f,1);
            g.drawString(font,phase.title(),-font.width(phase.title())/2,-4,color,true);
        }
        g.pose().popPose();
    }
    private void drawLife(GuiGraphics g,int viewer,com.mcduel.client.vfx.LifeChanges.Pop pop,int row,float t) {
        boolean own=pop.side()==viewer;
        int alpha=pop.alpha(t);
        if (alpha<5) return;
        int tint=(alpha<<24)|(pop.tint()&0xffffff);
        // Keep the gauges and the middle interaction area clear. No hit target or input delay.
        g.pose().pushPose();
        g.pose().translate(478, (own?301-row*33:81+row*33)-9*t,245);
        float scale=pop.scale(t); g.pose().scale(scale,scale,1);
        g.fill(-54,-12,54,12,((alpha*7/8)<<24)|0x07111e);
        g.fill(-54,-12,-52,12,tint);
        g.fill(-52,11,-52+Math.round(106*(1-t)),12,tint);
        g.drawString(font,(own?"我方":"对方")+" · "+pop.cause(),-47,-4,(alpha<<24)|0xf3f8ff,false);
        String number=pop.number();
        float s=Math.min(1.72f,46f/font.width(number));
        g.pose().translate(49,0,0); g.pose().scale(s,s,1);
        g.drawString(font,number,-font.width(number),-4,tint,true);
        g.pose().popPose();
    }
    private void drawReveal(GuiGraphics g,int viewer,DeckRevealVfx fx) {
        fx.paint(new DeckRevealVfx.Canvas() {
            public void box(int x,int y,int w,int h,int color) { g.fill(x,y,x+w,y+h,color); }
            public void text(String label,int x,int y,int w,int color) {
                float size=Math.min(1f,w/(float)Math.max(1,font.width(label)));
                g.pose().pushPose();
                g.pose().translate(x,y,0);
                g.pose().scale(size,size,1);
                g.drawString(font,label,-font.width(label)/2,-4,color,false);
                g.pose().popPose();
            }
            public void card(int code,double x,double y,double w,double h,int tint) {
                var art=code==0?null:CollectionArt.texture(code);
                g.pose().pushPose();
                g.pose().translate(x,y,0);
                g.pose().scale((float)(w/118),(float)(h/172),1);
                g.fill(-62,-89,62,89,tint);
                g.blit(art==null?BACK:art,-59,-86,118,172,0f,0f,1,1,1,1);
                g.pose().popPose();
            }
        },viewer,CardNames::name,fx.age());
    }
    private void gateLayer(GuiGraphics g,LinkVfx link,double t,boolean front) {
        double unit=32*link.zoom(t), center=link.cameraY(t);
        LinkVfx.Vertex layer=project(g,347,161+unit*center,unit,-unit,0);
        if (front) link.foreground(t,layer); else link.backdrop(t,layer);
        g.flush();
    }
    private LinkVfx.Vertex project(GuiGraphics g,double cx,double cy,double sx,double sy,double sz) {
        var buffer=g.bufferSource().getBuffer(RenderType.gui());
        var pose=g.pose().last().pose();
        // Flatten the two-sided mesh, orienting mirrored plates towards the GUI.
        return new LinkVfx.Vertex() {
            final float[] x=new float[4], y=new float[4];
            int n;
            public void put(double u,double v,double z,int color) {
                x[n]=(float)(cx+sx*u); y[n]=(float)(cy+sy*v+sz*z);
                if (++n<4) return;
                n=0;
                boolean reverse=(x[2]-x[0])*(y[3]-y[1])>(y[2]-y[0])*(x[3]-x[1]);
                for (int j=0;j<4;j++) {
                    int i=reverse?3-j:j;
                    buffer.addVertex(pose,x[i],y[i],0).setColor(color);
                }
            }
        };
    }
    private static boolean blocking(SummonVfx fx) {
        return fx!=null && !(fx instanceof PendulumVfx p && p.waiting());
    }
    private void drawPendulum(GuiGraphics g,int viewer,PendulumVfx fx,double t) {
        int sign=fx.owner()==viewer?1:-1, row=161+104*sign;
        // Keep the waiting gate above the choice panel. No dimmer or input lock.
        if (fx.waiting() && inspector.isOpen()) return;
        var area=fx.waiting()?DuelClip.PORTAL:DuelClip.PENDULUM;
        clip(g,area);
        if (!fx.waiting()) {
            int alpha=(int)((fx.dropping()?78:185)*Math.clamp(Math.min(t,fx.duration()-t)*6,0,1));
            g.fill(area.left(),area.top(),area.right(),area.bottom(),(alpha<<24)|0x04172a);
        }
        fx.screenGeometry(t,sign,project(g,0,0,1,1,0));
        g.flush();
        g.disableScissor();
        if (fx.waiting()) return;
        fx.display(t,(code,slot,x,y,z,h,scale)->{
            boolean pillar=scale!=null;
            int cx=pillar?347+(int)Math.round(sign*x*62/COLUMN):monsterX(slot,viewer);
            double lift=SummonVfx.ease(.6,1.3,y);
            double land=SummonVfx.ease(8.64,9.4,fx.sourceTime(t));
            double cy=pillar?row-sign*lift*42:monsterY(slot,viewer)-sign*y*41*(1-land);
            float height=(float)(pillar?h*42:Math.min(47,h*51));
            int tint=pillar?PendulumVfx.scaleTint(slot):0xffffdf87;
            var art=CollectionArt.texture(code);
            g.pose().pushPose(); g.pose().translate(cx,cy,0);
            if (!pillar && fx.defense()) g.pose().mulPose(Axis.ZP.rotationDegrees(90));
            g.pose().scale(height/86,height/86,1);
            g.fill(-32,-46,32,46,tint);
            g.blit(art==null?BACK:art,-29,-43,59,86,0f,0f,1,1,1,1);
            g.pose().popPose();
            if (pillar) {
                int top=(int)(cy-sign*(height*.5+12));
                g.pose().pushPose(); g.pose().translate(cx,top,0);
                g.fill(-20,-9,20,9,0xff071526); g.renderOutline(-20,-9,40,18,tint);
                g.pose().scale(1.6f,1.6f,1);
                g.drawCenteredString(font,String.valueOf(scale),0,-4,tint);
                g.pose().popPose();
            }
        });
        g.drawCenteredString(font,(sign==1?"我方":"对方")+"灵摆召唤"+(fx.event().count()>0?" × "+fx.event().count():""),347,row-5,fx.tint());
    }
    private void drawSummon(GuiGraphics g,int viewer,SummonVfx fx) {
        double t=fx.time();
        if (fx instanceof PendulumVfx pendulum) { drawPendulum(g,viewer,pendulum,t); return; }
        int slot=fx.event().src();
        boolean result=fx.showingResult(t);
        int shade=(int)(155*Math.clamp(Math.min(t,fx.duration()-t)*5,0,1));
        g.fill(155,17,542,293,(shade<<24)|0x06061c);
        double unit=32*fx.zoom(t), cameraY=fx.cameraY(t);
        if (fx instanceof RitualVfx ritual) {
            clip(g,DuelClip.FIELD);
            ritual.altar(t,project(g,347,161+unit*cameraY,unit,-unit,0));
            g.flush();
            g.disableScissor();
        }
        if (fx instanceof LinkVfx link) gateLayer(g,link,t,false);
        fx.sparks(t,(x,y,size,color)->{
            int cx=347+(int)Math.round(x*unit),cy=161-(int)Math.round((y-cameraY)*unit);
            int r=Math.max(1,(int)Math.round(size*unit*.5));
            g.fill(cx-r,cy-r,cx+r,cy+r,color);
        });
        if (fx instanceof LinkVfx link) gateLayer(g,link,t,true);
        fx.screenCards(t,(code,x,y,z,h,roll,land)->{
            double cx=(347+unit*x)*(1-land)+monsterX(slot,viewer)*land;
            double cy=(161-unit*(fx.screenY(y,z)-cameraY))*(1-land)+monsterY(slot,viewer)*land;
            float height=(float)(h*unit*(1-land)+52*land);
            var art=code>0?CollectionArt.texture(code):null;
            g.pose().pushPose();
            g.pose().translate(cx,cy,0);
            g.pose().mulPose(Axis.ZP.rotation((float)-roll));
            if (fx instanceof RitualVfx ritual) {
                ritual.frame(t,project(g,0,0,height,-height,0));
                g.flush();
            }
            g.pose().scale(height/86,height/86,1);
            if (!(fx instanceof RitualVfx)) g.fill(-31,-45,32,45,result?0xffffdc71:fx.tint());
            g.blit(art==null?BACK:art,-29,-43,59,86,0f,0f,1,1,1,1);
            g.pose().popPose();
        });
        boolean offering=!result && (!(fx instanceof RitualVfx) || t<RitualVfx.OFFER);
        String label=fx.title()+(offering?"素材 × "+fx.event().materials().length:"召唤");
        g.drawCenteredString(font,label,347,31,result?0xffffe082:fx.tint());
    }
    private void attackArrow(GuiGraphics g,int viewer,WorldArenaVfx.Attack attack) {
        int a=attack.src(), b=attack.dst();
        int x=monsterX(a,viewer),y=monsterY(a,viewer);
        int tx=b<0?347:monsterX(b,viewer),ty=b<0?(a/15==viewer?24:326):monsterY(b,viewer);
        int length=(int)Math.hypot(tx-x,ty-y), tip=(int)(length*attack.tip());
        g.renderOutline(x-19,y-27,38,54,0xff78fffa);
        if (b>=0) g.renderOutline(tx-19,ty-27,38,54,0xffff7350);
        else g.drawCenteredString(font,"直接攻击",tx,ty-5,0xffffda77);
        g.pose().pushPose();
        g.pose().translate(x,y,0);
        g.pose().mulPose(Axis.ZP.rotation((float)Math.atan2(ty-y,tx-x)));
        g.fill(0,-2,length,2,0xa8481520);
        g.fill(0,-1,length,1,0xcfff8244);
        g.fill(0,-4,tip-7,4,0xffff6428);
        g.fill(0,-2,tip-6,2,0xffffefac);
        for (int i=0;i<11;i++) g.fill(tip-i-1,-i-1,tip-i,i+1,i>8?0xffff6828:0xffffdb6a);
        g.pose().popPose();
    }
    private record Layout(int x, int y, int w, int h) {
    }
}
