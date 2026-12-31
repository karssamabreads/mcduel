package com.mcduel.card;

import java.text.CollationKey;
import java.text.Collator;
import java.util.*;
import java.util.function.IntUnaryOperator;

/** Compute pinyin/alphabet keys once per catalogue, not on each search or frame. */
public final class CardOrder {
    private CardOrder() {}
    private static final String[] GROUPS={"通常","效果","仪式","灵摆","融合","同调","超量","连接",
            "通常魔法","装备魔法","场地魔法","仪式魔法","永续魔法","速攻魔法","通常陷阱","永续陷阱","反击陷阱"};
    public static int group(int t) {
        if ((t&4)!=0) return (t&0x100000)!=0?16:(t&0x20000)!=0?15:14;
        if ((t&2)!=0) {
            if ((t&0x40000)!=0) return 9;
            if ((t&0x80000)!=0) return 10;
            if ((t&0x80)!=0) return 11;
            if ((t&0x20000)!=0) return 12;
            if ((t&0x10000)!=0) return 13;
            return 8;
        }
        if ((t&0x4000000)!=0) return 7;
        if ((t&0x800000)!=0) return 6;
        if ((t&0x2000)!=0) return 5;
        if ((t&0x40)!=0) return 4;
        if ((t&0x1000000)!=0) return 3;
        if ((t&0x80)!=0) return 2;
        return (t&0x10)!=0?0:1;
    }
    public static String label(int type) { return GROUPS[group(type)]; }
    private record Key(int rarity,int group,int level,CollationKey name,int id) {}
    public static List<Integer> catalogue(Map<Integer,Deck.Rule> rules,Map<Integer,Deck.Info> details,Map<Integer,String> names) {
        return ordered(rules.keySet(),rules,details,names,id->0);
    }
    /** Sort only the requested IDs. Missing local cards stay at the end of their own rarity tier. */
    public static List<Integer> ordered(Collection<Integer> ids,Map<Integer,Deck.Rule> rules,Map<Integer,Deck.Info> details,
                                        Map<Integer,String> names,IntUnaryOperator rarity) {
        var pinyin=Collator.getInstance(Locale.CHINA);
        pinyin.setStrength(Collator.PRIMARY);
        var keys=new ArrayList<Key>(ids.size());
        for (int id:ids) {
            var rule=rules.get(id);
            var info=details.get(id);
            int type=rule!=null?rule.type():info!=null?info.type():0;
            int category=type==0?GROUPS.length:group(type);
            int level=info==null?0:info.level()&255;
            if ((type&1)==0 || level==0) level=256;
            keys.add(new Key(rarity.applyAsInt(id),category,level,pinyin.getCollationKey(names.getOrDefault(id,"").strip()),id));
        }
        keys.sort(Comparator.comparingInt(Key::rarity).reversed().thenComparingInt(Key::group)
                .thenComparingInt(Key::level).thenComparing(Key::name).thenComparingInt(Key::id));
        return keys.stream().map(Key::id).toList();
    }
}
