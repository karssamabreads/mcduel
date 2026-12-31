package com.mcduel.client.vfx;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

/** Geometry in local field units. No image of the seat UI is used for spectators. */
final class OpeningVfx {
    private static final String ALPHABET="DUELVICTORYFAW";
    private static final int[][] GLYPHS={
            {30,17,17,17,17,17,30},{17,17,17,17,17,17,14},
            {31,16,16,30,16,16,31},{16,16,16,16,16,16,31},
            {17,17,17,17,17,10,4},{31,4,4,4,4,4,31},
            {15,16,16,16,16,16,15},{31,4,4,4,4,4,4},
            {14,17,17,17,17,17,14},{30,17,17,30,20,18,17},
            {17,17,10,4,4,4,4},{31,16,16,30,16,16,16},
            {14,17,17,31,17,17,17},{17,17,17,21,21,21,10}};
    private static final int[] PIPS={0,16,257,273,325,341,365};
    private static final int[] SIDES={1,3,6,4,2,5};
    private static final int[] SHADES={0xfff6fcff,0xffacc1dd,0xffb2c8dc,0xffa1bbd1,0xffedf8ff,0xff86a4c1};
    private static void rect(PoseStack p,VertexConsumer v,float x,float y,float z,float w,float h,int color) {
        var m=p.last().pose();
        v.addVertex(m,x,y,z).setColor(color); v.addVertex(m,x+w,y,z).setColor(color);
        v.addVertex(m,x+w,y+h,z).setColor(color); v.addVertex(m,x,y+h,z).setColor(color);
    }
    static void die(PoseStack p,MultiBufferSource buffers,int roll,int tint,float t,int direction) {
        var v=buffers.getBuffer(RenderType.debugQuads());
        p.pushPose();
        float spin=roll<0?t*direction:0;
        p.mulPose(Axis.YP.rotation(.29f*direction+spin*9));
        p.mulPose(Axis.XP.rotation(.24f+spin*13));
        p.mulPose(Axis.ZP.rotation(spin*4));
        p.scale(.79f,.79f,.79f);
        // The face towards the audience shows the authoritative value, opposites always total seven.
        int front=roll<1?1:roll;
        int side=front==3||front==4?1:3;
        int top=front==2||front==5?(side==1?3:1):2;
        for (int i=0;i<6;i++) {
            p.pushPose();
            if (i<4) p.mulPose(Axis.YP.rotationDegrees(90*i));
            else p.mulPose(Axis.XP.rotationDegrees(i==4?-90:90));
            rect(p,v,-.5f,-.5f,.5f,1,1,0xff132537);
            rect(p,v,-.48f,-.48f,.503f,.96f,.96f,tint);
            rect(p,v,-.445f,-.445f,.506f,.89f,.89f,SHADES[i]);
            if (roll==0) {
                rect(p,v,-.21f,-.034f,.51f,.42f,.068f,0xff465878);
            } else {
                int n=roll<0?SIDES[i]:switch(i) { case 0 -> front; case 1 -> side; case 2 -> 7-front;
                    case 3 -> 7-side; case 4 -> top; default -> 7-top; };
                for (int k=0;k<9;k++) if ((PIPS[n]&(1<<k))!=0) {
                    float x=(k%3-1)*.265f,y=(k/3-1)*.265f;
                    int c=n==1?0xffd53850:0xff11263e;
                    rect(p,v,x-.085f,y-.061f,.511f,.17f,.122f,c);
                    rect(p,v,x-.061f,y-.085f,.512f,.122f,.17f,c);
                }
            }
            p.popPose();
        }
        p.popPose();
    }
    static void letters(PoseStack p,MultiBufferSource buffers,float t) {
        letters(p,buffers,t,"DUEL",0);
    }
    static void letters(PoseStack p,MultiBufferSource buffers,float t,String word,int tint) {
        var v=buffers.getBuffer(RenderType.debugQuads());
        float gap=1.2f*Math.max(0,1-3*t);
        for (int letter=0;letter<word.length();letter++) {
            int[] glyph=GLYPHS[ALPHABET.indexOf(word.charAt(letter))];
            int direction=Integer.compare(2*letter+1,word.length());
            int accent=tint!=0?tint:direction<0?0xff54efff:0xffff9576;
            for (int row=0;row<7;row++) for (int col=0;col<5;col++) {
                if ((glyph[row]&(16>>col))==0) continue;
                float x=(letter*6+col-word.length()*3+.5f)*.143f+(3-row)*.021f+direction*gap, y=(2.5f-row)*.143f;
                rect(p,v,x-.024f,y-.055f,-.01f,.19f,.205f,0xff081728);
                rect(p,v,x-.007f,y-.024f,0,.157f,.157f,accent);
                rect(p,v,x,y,.01f,.144f,.144f,Math.abs(x-(t-.72f)*4)<.26f?0xffffe69a:0xfff4fcff);
            }
        }
    }
}
