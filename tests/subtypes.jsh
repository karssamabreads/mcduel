import com.mcduel.card.*;
boolean checkTypes() {
    int[] types={2,0x40002,0x80002,0x82,0x20002,0x10002,4,0x20004,0x100004};
    for (int i=0;i<types.length;i++) {
        CardFilter f=new CardFilter();
        if (i<6) f.spells=1<<i; else f.traps=1<<(i-6);
        if (f.copy().count()!=1 || !CardOrder.label(types[i]).equals(i<6?CardFilter.SPELLS[i]:CardFilter.TRAPS[i-6])) return false;
        for (int j=0;j<types.length;j++) if (f.copy().matches(types[j],null)!=(i==j)) return false;
        if (f.matches(0x81,null)) return false;
    }
    CardFilter f=new CardFilter(); f.spells=32; f.traps=4;
    if (!f.matches(0x10002,null) || !f.matches(0x100004,null) || f.matches(4,null)) return false;
    f.types=4;
    return !f.matches(0x10002,null) && f.matches(0x100004,null) && f.copy().count()==3;
}
boolean ok=checkTypes();
if(ok) System.out.println("通过：九种魔法陷阱的独立筛选、混选、条件计数与大类限制");
/exit ok?0:1
