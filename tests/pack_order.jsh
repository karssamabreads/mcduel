import com.mcduel.card.*;
import java.util.function.IntUnaryOperator;

boolean packOrder() {
    // 每档 24 张，涵盖所有细类、同星级拼音、同名卡号和缺少资料的卡。
    int[] types={0x11,0x21,0x81,0x1000021,0x41,0x2001,0x800001,0x4000001,
                 2,0x40002,0x80002,0x82,0x20002,0x10002,4,0x20004,0x100004};
    var rules=new HashMap<Integer,Deck.Rule>();
    var details=new HashMap<Integer,Deck.Info>();
    var names=new HashMap<Integer,String>();
    var expected=new ArrayList<Integer>();
    IntUnaryOperator rarity=id->id/100;
    for (int tier=2;tier>=0;tier--) {
        int base=tier*100;
        for (int i=0;i<types.length;i++) {
            int id=base+50-i;
            rules.put(id,new Deck.Rule(types[i],id,3));
            details.put(id,new Deck.Info(types[i],0,"",8,0,0,0,0));
            expected.add(id);
            if (i==0) {
                // 效果怪兽：低星优先，再按卡名、卡号排序，未知星级放最后。
                for (int n:new int[]{5,2,3,1,4}) {
                    int extra=base+n;
                    rules.put(extra,new Deck.Rule(0x21,extra,3));
                    details.put(extra,new Deck.Info(0x21,0,"",n==5?1:4,0,0,0,0));
                    names.put(extra,n==2||n==3?"白龙":"紫龙");
                    expected.add(extra);
                }
            }
            if (i==1) {
                rules.put(base+6,new Deck.Rule(0x21,base+6,3));
                expected.add(base+6);
            }
        }
        expected.add(base+7);
    }
    var shuffled=new ArrayList<>(expected);
    Collections.shuffle(shuffled,new Random(70));
    var sorted=CardOrder.ordered(shuffled,rules,details,names,rarity);
    if (!sorted.equals(expected)) return false;
    for (int tier=0;tier<=2;tier++) {
        int t=tier;
        var visible=sorted.stream().filter(id->rarity.applyAsInt(id)==t && rules.containsKey(id)).toList();
        var subset=new HashMap<>(rules);
        subset.keySet().removeIf(id->rarity.applyAsInt(id)!=t);
        if (!visible.equals(CardOrder.catalogue(subset,details,names))) return false;
    }
    var filtered=sorted.stream().filter(id->rarity.applyAsInt(id)!=1).toList();
    if (!filtered.equals(CardOrder.ordered(filtered.reversed(),rules,details,names,rarity))) return false;
    IntUnaryOperator changed=id->id==34?2:rarity.applyAsInt(id);
    var updated=CardOrder.ordered(sorted,rules,details,names,changed);
    return updated.indexOf(34)<updated.indexOf(234) && updated.size()==72;
}
boolean ok=packOrder();
if (ok) System.out.println("通过：72 张乱序卡、三档罕贵度、17 个细类、星级与同名排序、缺资料、筛选及罕贵度更新");
/exit ok?0:1
