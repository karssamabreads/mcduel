package com.mcduel.client.vfx;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Project anchors with the same camera as the arena, but draw glyphs only in the GUI pass.
 * This avoids depth fighting between the background, different font atlases and the tabletop. */
public final class ArenaLabels {
    private record Label(float x,float y,float scale,Component text,int color,int priority) {}
    private record Box(float l,float t,float r,float b) {
        boolean overlaps(Box o) { return r>o.l && l<o.r && b>o.t && t<o.b; }
    }
    private static final List<Label> labels=new ArrayList<>();
    private static final Matrix4f view=new Matrix4f();
    private static int width,height;
    private static float focal;
    static void begin(RenderLevelStageEvent e) {
        labels.clear();
        var window=Minecraft.getInstance().getWindow();
        width=window.getGuiScaledWidth(); height=window.getGuiScaledHeight();
        view.set(e.getProjectionMatrix()).mul(e.getModelViewMatrix());
        focal=Math.abs(e.getProjectionMatrix().m11())*height*.5f;
    }
    static void add(PoseStack pose,Vec3 at,String text,int color,float size,int priority) {
        if (!text.isBlank() && color>>>24>=5) add(pose,at,Component.literal(text),color,size,priority);
    }
    static void add(PoseStack pose,Vec3 at,Component text,int color,float size,int priority) {
        var p=new Vector4f((float)at.x,(float)at.y,(float)at.z,1);
        var world=pose.last().pose();
        world.transform(p); view.transform(p);
        if (p.w<=.1f || Math.abs(p.x)>p.w || Math.abs(p.y)>p.w || Math.abs(p.z)>p.w) return;
        float k=size*world.getScale(new org.joml.Vector3f()).y*focal/p.w;
        float scale=Math.clamp(k,priority>=2?.90f:.68f,priority>=2?1.6f:1.20f);
        labels.add(new Label((p.x/p.w+1)*width/2,(1-p.y/p.w)*height/2,scale,text,color,priority));
    }
    static void inspect(String subject) {
        String hint="右键查看  ·  "+Minecraft.getInstance().font.plainSubstrByWidth(subject,width/2);
        labels.add(new Label(width*.5f,height*.5f+22,1,Component.literal(hint),0xff8ffdec,2));
    }
    public static void render(RenderGuiEvent.Post e) {
        var mc=Minecraft.getInstance();
        if (labels.isEmpty() || mc.options.hideGui || mc.screen!=null || mc.level==null) return;
        var g=e.getGuiGraphics(); var font=mc.font;
        labels.sort(Comparator.comparingInt(Label::priority).reversed());
        List<Box> placed=new ArrayList<>();
        for (var l:labels) {
            int w=font.width(l.text);
            float scale=Math.min(l.scale,(width-10f)/(w+6));
            float half=(w*.5f+3)*scale, h=6.5f*scale;
            float x=Math.clamp(l.x,half+1,width-half-1);
            Box bounds=null;
            // Keep adjacent piles, long player names and stacked hits from covering one another.
            for (int i=0;i<11;i++) {
                float y=Math.clamp(l.y+(i%2==0?1:-1)*((i+1)/2)*(2*h+1),h+1,height-h-1);
                Box candidate=new Box(x-half,y-h,x+half,y+h);
                if (placed.stream().noneMatch(candidate::overlaps)) { bounds=candidate; break; }
            }
            if (bounds==null) continue;
            placed.add(bounds);
            var poses=g.pose(); poses.pushPose();
            poses.translate(Math.round(x),Math.round((bounds.t+bounds.b)*.5f),0);
            poses.scale(scale,scale,1);
            int alpha=l.color>>>24;
            g.fill(-w/2-3,-6,(w+1)/2+3,6,((alpha*4/5)<<24)|0x071223);
            g.drawString(font,l.text,-w/2,-4,l.color,true);
            poses.popPose();
        }
        labels.clear();
    }
}
