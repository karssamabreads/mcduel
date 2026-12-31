import com.mcduel.world.DuelEnding;
import com.mcduel.client.DuelIntro;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;
void check(boolean ok) { if (!ok) throw new AssertionError(); }
class Preview implements DuelIntro.Canvas {
    BufferedImage img=new BufferedImage(1280,720,BufferedImage.TYPE_INT_RGB);
    Graphics2D g=img.createGraphics();
    String word="";
    Font chinese=new Font("SansSerif",Font.BOLD,18);
    Preview() throws Exception {
        var fonts=Path.of("build/review/font");
        if (Files.exists(fonts)) try (var files=Files.walk(fonts)) {
            var file=files.filter(p->p.toString().endsWith(".ttc")).findFirst();
            if (file.isPresent()) chinese=Font.createFonts(file.get().toFile())[0];
        }
        var bg=Path.of("build/review/battle-stats.png");
        if (Files.exists(bg)) g.drawImage(ImageIO.read(bg.toFile()),0,0,null);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }
    public void box(int x,int y,int w,int h,int color) {
        check(x>=0 && y>=0 && x+w<=640 && y+h<=360);
        g.setColor(new Color(color,true)); g.fillRect(x*2,y*2,w*2,h*2);
    }
    public void text(String label,int x,int y,float size,int color) {
        if (size>4) word=label;
        g.setColor(new Color(color,true));
        g.setFont(size>4?new Font("SansSerif",Font.BOLD,Math.round(17*size)):chinese.deriveFont(18*size));
        g.drawString(label,x*2-g.getFontMetrics().stringWidth(label)/2,y*2+Math.round(6*size));
    }
}
void verify() throws Exception {
    Files.createDirectories(Path.of("build/review"));
    for (int winner=0;winner<=2;winner++) for(int side=0;side<2;side++) {
        int[] lp={winner==0?1100:0,winner==1?500:0};
        long pause=50L*DuelEnding.delayTicks(false,lp);
        check(pause==1500 && DuelEnding.delayTicks(true,lp)==6);
        var result=new DuelEnding(winner,pause);
        String expected=winner==2?"DRAW":winner==side?"VICTORY":"DEFEAT";
        check(result.word(side).equals(expected));
        check(!result.visible(1499) && result.visible(1500));
        check(!result.visible(1500+DuelEnding.DURATION_MS));
        var c=new Preview();
        DuelIntro.result(c,result,side,1499);
        check(c.word.isEmpty());
        DuelIntro.result(c,result,side,2320);
        check(c.word.equals(expected));
        ImageIO.write(c.img,"PNG",Path.of("build/review/"+expected+".png").toFile());
        c.g.dispose();
    }
    check(DuelEnding.delayTicks(false,new int[]{4500,3900})==12);
    System.out.println("通过：胜利、败北、平局的两侧视角，致命伤害停顿、投降停顿和动画结束时间");
}
boolean ok=false;
try {verify();ok=true;}catch(Throwable t){t.printStackTrace();}
/exit ok?0:1
