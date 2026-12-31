import com.mcduel.world.Board;
import com.mcduel.client.vfx.DeckRevealVfx;
import com.mcduel.card.*;
import java.nio.file.*;
import java.util.*;
void check(boolean ok,String reason) { if (!ok) throw new AssertionError(reason); }
class Canvas implements DeckRevealVfx.Canvas {
    List<Object[]> ops=new ArrayList<>();
    List<String> labels=new ArrayList<>();
    int art=-1;
    public void box(int x,int y,int w,int h,int color) { ops.add(new Object[]{"box",x,y,w,h,color}); }
    public void text(String label,int x,int y,int w,int color) {
        check(x-w/2>=155 && x+w/2<=542 && y>25 && y<290,"标签越界");
        labels.add(label); ops.add(new Object[]{"text",label,x,y,w,color});
    }
    public void card(int code,double x,double y,double w,double h,int tint) {
        check(art==-1 && tint==DeckRevealVfx.TARGET,"不得同时演出两张对象");
        art=code; ops.add(new Object[]{"card",code,x,y,w,h,tint});
    }
}
void testTargets() throws Exception {
    var dir=Path.of("build/review");
    var boards=Board.JSON.fromJson(Files.readString(dir.resolve("targets.json")),Board.State[].class);
    check(boards.length==3,"三张对象");
    for (int n=1;n<=3;n++) {
        var b=boards[n-1];
        var page=b.events()[b.events().length-1].reveal();
        var fx=new DeckRevealVfx(page,0);
        check(page.targeting() && b.resting().events().length==0 && b.links()[0].targets().length==n,"新观众不补播，标记逐张加入");
        for (int viewer=0;viewer<2;viewer++) {
            var canvas=new Canvas();
            fx.paint(canvas,viewer,id->"#"+id,710);
            check(canvas.labels.getFirst().contains("C2") && canvas.labels.getFirst().contains(n+" / 3"),"缺少连锁序号或目标序号");
            check(canvas.labels.getLast().startsWith(page.cards()[0].owner()==viewer?"我方":"对方"),"区域视角错误");
            check(canvas.art==page.cards()[0].code() && (n<3 || canvas.art==0),"对象身份错误");
            Files.writeString(dir.resolve("target-"+n+"-"+viewer+".json"),Board.JSON.toJson(canvas.ops));
        }
    }
    System.out.println("通过：双方视角、三个独立目标、先后顺序、隐藏卡背、连锁编号与公开标记");
}
void testSources() throws Exception {
    var d1=new Deck(List.of(5,5,6),List.of(7),List.of(5));
    var d2=new Deck(List.of(8),List.of(7,7),List.of(5));
    var book=new DeckBook(List.of(new DeckBook.Entry(UUID.randomUUID(),"甲",6,d1),new DeckBook.Entry(UUID.randomUUID(),"乙",8,d2)),DeckBook.NONE);
    var hits=StructureDeck.containing(book,5);
    check(hits.size()==2 && hits.get(0).total()==3 && hits.get(0).main()==2 && hits.get(1).side()==1,"预组重复或跨区数量错误");
    check(StructureDeck.containing(book,7).get(1).extra()==2 && StructureDeck.containing(book,9).isEmpty(),"额外卡组或空结果错误");
    var dir=Files.createTempDirectory(Path.of("build/review"),"packs");
    var packs=new Boosters(dir.resolve("cards"));
    var all=List.of(5,6,7,8,9);
    check(packs.unlisted(all).length==5,"无卡包");
    String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();
    packs.save(new Boosters.Pack(a,"一",5,List.of(5,6)));
    packs.save(new Boosters.Pack(b,"二",6,List.of(6,8)));
    check(Arrays.equals(packs.unlisted(all),new int[]{7,9}),"多个卡包交叉收录、只有预组收录");
    packs.save(new Boosters.Pack(a,"一",7,List.of(7,9)));
    check(Arrays.equals(packs.unlisted(all),new int[]{5}),"修改后索引未更新");
    check(Arrays.equals(new Boosters(dir.resolve("cards")).unlisted(all),new int[]{5}),"重新加载丢失");
    Files.delete(dir.resolve(Boosters.FILE)); Files.delete(dir);
    System.out.println("通过：预组三区与副本数、主机全卡包筛选、空目录、多包交集、预组不影响筛选、保存与重读");
}
boolean passed=false;
try { testTargets(); testSources(); passed=true; } catch (Throwable t) { t.printStackTrace(); }
/exit passed?0:1
