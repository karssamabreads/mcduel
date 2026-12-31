import com.mcduel.world.DuelOpening;
import com.mcduel.client.DuelIntro;
import static com.mcduel.world.DuelOpening.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;
void check(boolean ok) { if (!ok) throw new AssertionError(); }
class Canvas implements DuelIntro.Canvas {
    BufferedImage img=new BufferedImage(1280,720,BufferedImage.TYPE_INT_RGB);
    Graphics2D g=img.createGraphics();
    Font font=new Font("SansSerif",0,18);
    Canvas() throws Exception {
        Path root=Path.of("build/review/font");
        if (Files.exists(root)) try(var files=Files.walk(root)) {
            var file=files.filter(p->p.toString().endsWith(".ttc")).findFirst();
            if (file.isPresent()) font=Font.createFonts(file.get().toFile())[0];
        }
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }
    public void box(int x,int y,int w,int h,int color) { g.setColor(new Color(color)); g.fillRect(x*2,y*2,w*2,h*2); }
    public void text(String s,int x,int y,float size,int color) {
        g.setFont(font.deriveFont(Font.BOLD,18f*size)); g.setColor(new Color(color));
        g.drawString(s,x*2-g.getFontMetrics().stringWidth(s)/2,y*2+Math.round(6*size));
    }
    void save(View v,int seat,String name,int time) throws Exception {
        DuelIntro.paint(this,v,"Dog_of_surtr","222",seat,265,280,time);
        Files.createDirectories(Path.of("build/review"));
        ImageIO.write(img,"PNG",Path.of("build/review/"+name+".png").toFile());
    }
}
void verify() throws Exception {
    var c=new Canvas();
    var rolls=new java.util.ArrayDeque<>(java.util.List.of(4,4,2,6));
    var duel=new DuelOpening(rolls::removeFirst);
    c.save(duel.view(),0,"roll",0);
    check(DuelIntro.action(duel.view(),0,290,284)==ROLL);
    check(duel.input(0,0,ROLL,1) && !duel.input(1,0,ROLL,1));
    check(duel.input(2,1,ROLL,1) && !duel.tick(24));
    c.save(duel.view(),-1,"rolling",350);
    check(duel.tick(25) && duel.view().stage()==Stage.TIE && !duel.input(26,0,FIRST,1));
    c.save(duel.view(),-1,"tie",100);
    check(duel.tick(52) && !duel.input(53,0,ROLL,1));
    check(duel.input(53,1,ROLL,2) && duel.input(60,0,ROLL,2));
    check(duel.tick(83) && duel.view().winner()==1);
    check(DuelIntro.action(duel.view(),0,430,288)==0);
    check(DuelIntro.action(duel.view(),1,430,288)==SECOND);
    c.save(duel.view(),1,"choose",0);
    check(!duel.input(84,0,FIRST,2) && duel.input(85,1,SECOND,2));
    check(duel.view().first()==0 && !duel.ready(120) && duel.ready(121));
    c.save(duel.view(),0,"duel",940);
    for (int win=0;win<2;win++) for(int choice:new int[]{FIRST,SECOND}) {
        var dice=new java.util.ArrayDeque<>(java.util.List.of(win==0?6:1,win==0?1:6));
        var game=new DuelOpening(dice::removeFirst);
        game.input(0,0,ROLL,1); game.input(0,1,ROLL,1); game.tick(23);
        check(!game.input(24,1-win,choice,1)); check(game.input(25,win,choice,1));
        check(game.view().first()==(choice==FIRST?win:1-win));
        check(!game.input(26,win,choice,1));
    }
    System.out.println("PASS: independent rolls, ties, stale clicks, four seat choices and DUEL delay");
}
boolean passed=false;
try { verify(); passed=true; } catch (Throwable t) { t.printStackTrace(); }
/exit passed?0:1
