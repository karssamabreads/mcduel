import com.mcduel.world.Board;
import com.mcduel.client.vfx.DeckRevealVfx;
import java.nio.file.*;
import java.util.*;
import java.io.*;
void check(boolean ok) { if (!ok) throw new AssertionError(); }
class Output implements DeckRevealVfx.Canvas {
    ArrayList<Object[]> ops=new ArrayList<>();
    ArrayList<Integer> ids=new ArrayList<>();
    double right=0;
    public void box(int x,int y,int w,int h,int color) { ops.add(new Object[]{"box",x,y,w,h,color}); }
    public void text(String label,int x,int y,int w,int color) {
        check(x-w*.5>=155 && x+w*.5<=542 && y>25 && y<290);
        ops.add(new Object[]{"text",label,x,y,w,color});
    }
    public void card(int code,double x,double y,double w,double h,int tint) {
        check(w>0 && h>0 && x-w/2>right && x+w/2<542);
        right=x+w/2;
        ids.add(code);
        ops.add(new Object[]{"card",code,x,y,w,h,tint});
    }
}
void verify() throws Exception {
    Path dir=Path.of("build/review");
    var boards=Board.JSON.fromJson(Files.readString(dir.resolve("reveals.json")),Board.State[].class);
    check(boards.length==2);
    for(var board:boards) {
        check(board.resting().events().length==0 && !Board.JSON.toJson(board.resting()).contains("reveal"));
        var page=board.events()[board.events().length-1].reveal();
        var fx=new DeckRevealVfx(page,System.nanoTime());
        check(fx.active());
        for (int i=0;i<fx.size();i++) {
            var card=page.cards()[i];
            check(fx.flight(0,i).back());
            for(int ms=0;ms<=page.durationMs();ms+=10) {
                var f=fx.flight(ms,i);
                check(f.hold()>=0 && f.hold()<=1 && f.width()>0 && f.width()<=1);
                if(card.code()==0) check(f.back());
            }
            var mid=fx.flight(900,i);
            check(mid.settled() && mid.back()==(card.code()==0));
            check(fx.flight(page.durationMs(),i).back()==Set.of("HAND","SET","EXTRA","HIDDEN_BANISH").contains(card.route()));
        }
        for(int viewer=0;viewer<2;viewer++) {
            var out=new Output();
            fx.paint(out,viewer,id->"#"+id,900);
            check(out.ids.equals(Arrays.stream(page.cards()).map(Board.Transfer::code).toList()));
            Files.writeString(dir.resolve("show-"+page.number()+"-"+viewer+".json"),Board.JSON.toJson(out.ops));
        }
    }
    for(int n=1;n<=4;n++) {
        var cards=Arrays.copyOf(boards[0].events()[0].reveal().cards(),n);
        var show=new DeckRevealVfx(new Board.Reveal(1,1,1900,cards),0);
        var out=new Output();
        show.paint(out,1,id->"#"+id,800);
        check(out.ids.size()==n);
        if(n==1) Files.writeString(dir.resolve("single.json"),Board.JSON.toJson(out.ops));
    }
    System.out.println("PASS: 双方视角、翻面与收起、卡背保护、分页、牌间距、迟到观众不重播");
}
boolean passed=false;
try { verify();passed=true; } catch(Throwable t) {t.printStackTrace();}
/exit passed?0:1
