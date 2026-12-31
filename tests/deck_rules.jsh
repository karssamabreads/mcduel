import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import com.mcduel.card.*;

void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
}
List<Integer> ids(int start, int n) {
    return IntStream.range(start,start+n).boxed().toList();
}
void test() throws Exception {
    Path dir=Files.createTempDirectory(Path.of("build"),"deck-check-");
    try {
        Path cards=dir.resolve("cards"), limits=dir.resolve("deck_limits.json");
        System.setProperty("mcduel.cardsdir",cards.toAbsolutePath().toString());
        CardConfig.initialize();
        check(Files.isDirectory(cards) && Files.exists(cards.resolve("卡包放这里.txt")) && Files.exists(limits),"未生成目录或配置");
        check(CardStore.reload().packs.isEmpty(),"示例不应被加载为卡包");
        String contents="{\"10\": 1, \"11\": 0, \"12\": 2}";
        Files.writeString(limits,contents);
        var file=cards.resolve("cards.json");
        Files.writeString(file,"""
            [{"id":10,"name":"A","type":17},{"id":11,"name":"B","type":2},
             {"id":12,"name":"C","type":4},{"id":13,"name":"D","type":17,"alias":10},
             {"id":14,"name":"A","type":17},{"id":15,"name":"T","type":16401}]
            """);
        CardConfig.initialize();
        check(Files.readString(limits).equals(contents),"覆盖了用户配置");
        var config=CardStore.reload();
        check(config.rules.size()==5 && !config.rules.containsKey(15),"衍生物不可投入");
        check(config.rules.get(14).limit()==1 && config.rules.get(13).limit()==1 && config.rules.get(12).limit()==2,"禁限表未按同名合并");
        check(!new Deck(List.of(11),List.of(),List.of()).check(config.rules,true).isEmpty(),"禁卡");
        check(!new Deck(List.of(10),List.of(),List.of(13)).check(config.rules,true).isEmpty(),"别名跨区");
        Files.writeString(limits,"{\"10\": 4}");
        check(!CardStore.reload().deckError.isEmpty(),"无效限制不应放行");
        System.setProperty("mcduel.cardsdir",Path.of("original/MCDUEL-工程文件/backups/closeup-pack-stage/baseline").toAbsolutePath().toString());
        var baseline=CardStore.reload();
        var sorted=CardOrder.catalogue(baseline.rules,baseline.details,baseline.names);
        check(sorted.size()==baseline.rules.size(),"丢失卡片");
        var f=new CardFilter(); f.types=1; f.races=8192; f.attrs=16; f.range[0]=8; f.range[1]=8; f.range[2]=3000;
        var dragon=baseline.details.get(89631139);
        check(f.matches(dragon.type(),dragon),"多条件匹配失败");
        f.range[3]=2999; check(!f.matches(dragon.type(),dragon),"攻击力超上限");
        var one=new Deck(List.of(10),List.of(),List.of());
        var two=new Deck(List.of(10),List.of(),List.of(10));
        var a=UUID.randomUUID();var b=UUID.randomUUID();
        var first=DeckBook.Entry.saved(a,"第一组",0,one);
        check(first.cover()==10,"随机封面错误");
        var book=DeckBook.EMPTY.save(first,false);
        check(!DeckBook.shortage(two,book.reservations(a),id->1).isEmpty(),"一张不能放两张");
        check(DeckBook.shortage(two,book.reservations(a),id->2).isEmpty(),"编辑时不应重复计数");
        check(DeckBook.shortage(one,book.reservations(b),id->2).isEmpty(),"二张分开放");
        check(!DeckBook.shortage(two,book.reservations(b),id->2).isEmpty(),"主副卡跨组超额");
        book=book.save(DeckBook.Entry.saved(b,"第二组",0,one),false);
        check(book.reservations(DeckBook.NONE).get(10)==2,"总占用不符");
        check(book.remove(a).remove(b).reservations(DeckBook.NONE).isEmpty(),"删除未释放");
        check(DeckBook.Entry.saved(a,"第一组",10,new Deck(List.of(11),List.of(20),List.of(10))).cover()==10,"封面没有保持");
        check(DeckBook.Entry.saved(a,"第一组",11,one).cover()==10,"旧封面不存在时未重选");
        check(CardOrder.catalogue(Map.of(1,new Deck.Rule(17,1,3),2,new Deck.Rule(17,2,3),3,new Deck.Rule(17,3,3),4,new Deck.Rule(33,4,3),5,new Deck.Rule(2,5,3),6,new Deck.Rule(4,6,3)),Map.of(1,dragon,2,dragon,3,new Deck.Info(17,0,"",1,0,0,0,0)),Map.of(1,"白",2,"爱",3,"雪",4,"暗")).equals(List.of(3,2,1,4,5,6)),"分类、星级或拼音错误");
        Map<Integer,Deck.Rule> rules=new HashMap<>();
        for(int i=1;i<=120;i++) rules.put(i,new Deck.Rule(i<=90?17:0x41,i,3));
        for(int type:new int[]{0x41,0x2001,0x800001,0x4000001,0x1800001}) check(new Deck.Rule(type,1,3).extra(),"额外类型错误");
        for(int type:new int[]{17,0x81,0x1000021,2,4}) check(!new Deck.Rule(type,1,3).extra(),"主卡类型错误");
        for(int n:new int[]{39,40,60,61}) {
            var deck=new Deck(ids(1,n),List.of(),List.of());
            check(deck.check(rules,false).isEmpty()==(n==40||n==60),"主卡数量："+n);
            check(deck.check(rules,true).isEmpty()==(n<=60),"草稿数量："+n);
        }
        for(int n:new int[]{0,15,16}) {
            check(new Deck(ids(1,40),ids(91,n),List.of()).check(rules,false).isEmpty()==(n<=15),"额外数量："+n);
            check(new Deck(ids(1,40),List.of(),ids(91,n)).check(rules,false).isEmpty()==(n<=15),"副卡数量："+n);
        }
        check(!new Deck(ids(1,40),List.of(2),List.of()).check(rules,false).isEmpty(),"错误分区");
        check(!new Deck(ids(1,40),List.of(),List.of(999)).check(rules,false).isEmpty(),"主机没有的卡");
        check(new Deck(ids(1,40),List.of(91),List.of(91,91)).check(rules,false).isEmpty(),"同名三张");
        check(!new Deck(ids(1,40),List.of(91),List.of(91,91,91)).check(rules,false).isEmpty(),"同名四张");
        System.out.println("PASS: 配置首次生成及保留、禁限表、同名和别名、个人卡组占用归还、封面、排序及筛选、卡种、数量边界、草稿和主机卡表检查");
    } finally {
        try (var paths=Files.walk(dir)) { for (Path p:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
    }
}
boolean ok=false;
try { test(); ok=true; } catch(Throwable e) {e.printStackTrace();}
/exit ok?0:1
