package com.mcduel.client;

import com.mcduel.mixin.ChatMessages;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.ChatVisiblity;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/** Nothing is forwarded to the duel host. Reflow only the local player's visible chat. */
final class DuelChat {
    static final int TOP=294;
    private final List<GuiMessage> recent=new ArrayList<>();
    private final List<FormattedCharSequence> lines=new ArrayList<>();
    private static final int ROWS=6;

    boolean contains(int x,int y) { return x>=4 && x<150 && y>=TOP && y<355; }
    static boolean allowed(Minecraft mc) {
        return mc.getChatStatus().isChatAllowed(mc.isLocalServer());
    }
    void draw(GuiGraphics g,boolean hover) {
        var mc=Minecraft.getInstance();
        var font=mc.font;
        boolean hidden=mc.options.chatVisibility().get()==ChatVisiblity.HIDDEN;
        boolean enabled=allowed(mc) && !hidden;
        g.fill(5,TOP,150,352,0xff091524);
        g.fill(5,TOP,150,TOP+12,hover && enabled?0xff1f4757:0xff142b43);
        g.fill(5,TOP,7,TOP+12,0xff59e8dc);
        g.pose().pushPose();
        g.pose().translate(10,TOP+3,0);
        g.pose().scale(.70f,.70f,1);
        g.drawString(font,"服务器聊天",0,0,0xff73f3e5,false);
        String hint=hidden?"聊天已隐藏":enabled?"["+mc.options.keyChat.getTranslatedKeyMessage().getString()+"] 聊天":"只读";
        hint=font.plainSubstrByWidth(hint,111);
        g.drawString(font,hint,192-font.width(hint),0,0xffb2cce6,false);
        if (!hidden) {
            List<GuiMessage> all=((ChatMessages)mc.gui.getChat()).mcduel$messages();
            var latest=all.subList(0,Math.min(ROWS,all.size()));
            if (!recent.equals(latest)) {
                recent.clear(); recent.addAll(latest); lines.clear();
                for (var msg:recent) {
                    var wrapped=font.split(msg.content(),192);
                    for (int i=wrapped.size()-1;i>=0 && lines.size()<ROWS;i--) lines.add(wrapped.get(i));
                    if (lines.size()==ROWS) break;
                }
            }
            if (lines.isEmpty()) g.drawString(font,"暂无消息",0,18,0xff829bb5,false);
            for (int i=0;i<lines.size();i++) g.drawString(font,lines.get(i),0,68-i*10,0xffe7effa,false);
        }
        g.pose().popPose();
    }

    /** Use the normal chat input, history, autocomplete, signing and scroll handling. */
    static final class Input extends ChatScreen {
        private final DuelScreen parent;
        Input(DuelScreen parent,String initial) { super(initial); this.parent=parent; }
        @Override public void render(GuiGraphics g,int x,int y,float dt) {
            parent.render(g,-1,-1,dt);
            g.fill(0,0,width,height,0x70020a16);
            minecraft.gui.getChat().render(g,minecraft.gui.getGuiTicks(),x,y,true);
            super.render(g,x,y,dt);
        }
        @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
            // While typing, never pass the wheel to the card viewer underneath.
            var chat=minecraft.gui.getChat();
            int step=hasShiftDown()?1:Math.max(1,chat.getLinesPerPage()-1);
            if (dy!=0) chat.scrollChat(dy>0?step:-step);
            return true;
        }
        @Override public boolean keyPressed(int key,int scan,int mods) {
            boolean handled=super.keyPressed(key,scan,mods);
            if ((key==GLFW.GLFW_KEY_ESCAPE || key==GLFW.GLFW_KEY_ENTER || key==GLFW.GLFW_KEY_KP_ENTER)
                    && minecraft.screen==null && McDuelClient.frames().isConnected()) minecraft.setScreen(parent);
            return handled;
        }
        @Override public void resize(Minecraft mc,int w,int h) {
            parent.resize(mc,w,h);
            super.resize(mc,w,h);
        }
    }
}
