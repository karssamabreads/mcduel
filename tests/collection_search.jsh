import com.mcduel.card.*;
boolean searchAndFilter() {
    var f=new CardFilter();
    var monster=new Deck.Info(0x21,0,"",8,1<<13,3000,2500,16);
    if (!CardFilter.search("  白龙 ").test(123,"青眼白龙") || !CardFilter.search("Blue").test(123,"BLUE-EYES")) return false;
    if (!CardFilter.search("#123").test(123456,"青眼白龙") || CardFilter.search("777").test(123456,"青眼白龙")) return false;
    if (!CardFilter.search("").test(123,"青眼白龙") || !f.matches(0,null)) return false;
    var draft=f.copy();
    draft.types=1; draft.forms=2; draft.attrs=16; draft.races=1<<13;
    draft.range[0]=8; draft.range[1]=8; draft.range[2]=3000; draft.range[5]=2500;
    if (draft.count()!=7 || !draft.matches(monster.type(),monster) || draft.matches(2,null) || draft.matches(0,null)) return false;
    if (f.count()!=0 || !f.matches(4,null)) return false;
    draft.range[2]=3001;
    if (draft.matches(monster.type(),monster)) return false;
    f.types=2|4;
    return f.matches(2,null) && f.matches(4,null) && !f.matches(monster.type(),monster);
}
boolean searchScopes() {
    var xyz=new Deck.Info(0x800021,0,"攻击宣言时才能发动。",4,1,2500,2000,16);
    var support=new Deck.Info(0x10002,0,"将对象作为超量素材。\nATK +500");
    var both=new Deck.Info(0x1800021,0,"取除1个超量素材。");
    for (int flags=0;flags<4;flags++) {
        boolean categories=(flags&1)!=0, text=(flags&2)!=0;
        var find=new CardFilter.Search(" 超量 ",categories,text);
        if (!find.test(1,"超量宇宙",4,null) || find.test(2,"无资料",0,null)) return false;
        if (find.test(3,"甲",xyz.type(),xyz)!=categories || find.test(4,"乙",support.type(),support)!=text) return false;
        if (find.test(5,"丙",both.type(),both)!=(categories || text)) return false;
        if (!new CardFilter.Search("#123",categories,text).test(12345,"",0,null)) return false;
    }
    for (String term:List.of("超量怪兽","效果怪兽","战士族","光","光属性","超量 / 效果")) {
        if (!new CardFilter.Search(term,true,false).test(3,"甲",xyz.type(),xyz)) return false;
        if (new CardFilter.Search(term,false,true).test(3,"甲",xyz.type(),xyz)) return false;
    }
    return new CardFilter.Search("灵摆",true,false).test(5,"丙",both.type(),both)
            && new CardFilter.Search("速攻魔法",true,false).test(4,"乙",support.type(),support)
            && new CardFilter.Search("反击陷阱",true,false).test(1,"甲",0x100004,null)
            && !new CardFilter.Search("光属性",true,true).test(1,"甲",4,null)
            && new CardFilter.Search("atk",false,true).test(4,"乙",support.type(),support);
}
boolean ok=searchAndFilter() && searchScopes();
if (ok) System.out.println("通过：卡名卡号、四种搜索范围、复合类别、种族属性、效果文本、无资料及组合筛选");
/exit ok?0:1
