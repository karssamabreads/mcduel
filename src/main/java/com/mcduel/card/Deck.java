package com.mcduel.card;

import java.util.*;

/** Immutable deck snapshot. The same checks drive the editor, save and start of play. */
public record Deck(List<Integer> main, List<Integer> extra, List<Integer> side) {
    public static final Deck EMPTY = new Deck(List.of(), List.of(), List.of());
    public Deck {
        main = List.copyOf(main);
        extra = List.copyOf(extra);
        side = List.copyOf(side);
    }
    public List<Integer> zone(int index) {
        return switch (index) { case 0 -> main; case 1 -> extra; case 2 -> side; default -> throw new IllegalArgumentException(); };
    }
    public record Rule(int type, int group, int limit) {
        public boolean extra() { return (type & (0x40 | 0x2000 | 0x800000 | 0x4000000)) != 0; }
        public boolean playable() {
            // Monster, spell or trap, never token, skill or non-deck marker.
            return ((type & 7) == 1 || (type & 7) == 2 || (type & 7) == 4)
                    && (type & (0x4000 | 0x8000000 | 0x10000000)) == 0;
        }
        public String kind() {
            if ((type & 2) != 0) return "魔法";
            if ((type & 4) != 0) return "陷阱";
            if ((type & 0x40) != 0) return "融合";
            if ((type & 0x2000) != 0) return "同调";
            if ((type & 0x800000) != 0) return "超量";
            if ((type & 0x4000000) != 0) return "连接";
            if ((type & 0x80) != 0) return "仪式";
            if ((type & 0x1000000) != 0) return "灵摆";
            return (type & 0x20) != 0 ? "效果" : "通常";
        }
    }
    public record Info(int type, int alias, String description, int level, int race, int attack, int defense, int attribute) {
        public Info(int type, int alias, String description) { this(type, alias, description, 0, 0, 0, 0, 0); }
        public String levelText(int current) {
            if ((type&1)==0) return "";
            String label=(type&0x4000000)!=0?"连接值 ":(type&0x800000)!=0?"阶级 ":"星级 ";
            int value=current>0 && (type&0x4800000)==0?current:level&255;
            return label+(value>0?Integer.toString(value):"?");
        }
    }

    // Merge names and aliases transitively, including alternate art whose original is not installed.
    private static int root(Map<Integer,Integer> parents, int id) {
        int current = id;
        while (parents.containsKey(current)) current = parents.get(current);
        if (id != current) parents.put(id, current);
        return current;
    }
    private static void merge(Map<Integer,Integer> parents, int a, int b) {
        int x = root(parents,a), y = root(parents,b);
        if (x != y) parents.put(Math.max(x,y), Math.min(x,y));
    }
    static Map<Integer,Integer> groups(Map<Integer,String> names, Map<Integer,Info> details) {
        var parents = new HashMap<Integer,Integer>();
        var byName = new HashMap<String,Integer>();
        for (int id : names.keySet()) {
            var info = details.get(id);
            if (info != null && info.alias > 0) merge(parents,id,info.alias);
            Integer other = byName.putIfAbsent(names.get(id),id);
            if (other != null) merge(parents,id,other);
        }
        for (int id : parents.keySet()) root(parents,id);
        return Map.copyOf(parents);
    }
    static Map<Integer,Rule> rules(Map<Integer,Info> details, CardRules settings) {
        var result = new TreeMap<Integer,Rule>();
        details.forEach((id, info) -> {
            var rule = new Rule(info.type, settings.group(id), settings.limit(id));
            if (rule.playable()) result.put(id,rule);
        });
        return Collections.unmodifiableMap(result);
    }

    public String check(Map<Integer,Rule> rules, boolean draft) {
        if (main.size() > 60) return "主卡组最多 60 张";
        if (extra.size() > 15) return "额外卡组最多 15 张";
        if (side.size() > 15) return "副卡组最多 15 张";
        var counts = new HashMap<Integer,Integer>();
        for (int i=0; i<3; i++) {
            for (int id : zone(i)) {
                Rule rule = rules.get(id);
                if (rule == null || !rule.playable()) return CardStore.messageName(id)+"不在主机可组卡表中";
                if (i != 2 && rule.extra() != (i == 1)) return CardStore.messageName(id)+"应放入"+(rule.extra()?"额外":"主")+"卡组";
                if (rule.limit == 0) return CardStore.messageName(id)+"是主机禁卡";
                if (counts.merge(rule.group,1,Integer::sum) > rule.limit) return CardStore.messageName(id)+"同名卡三区合计最多 "+rule.limit+" 张";
            }
        }
        if (!draft && main.size() < 40) return "主卡组还差 "+(40-main.size())+" 张";
        return "";
    }
    public String ydk() {
        var text = new StringBuilder();
        for (int i=0; i<3; i++) {
            text.append(i==0 ? "#main\n" : i==1 ? "#extra\n" : "!side\n");
            for (int id : zone(i)) text.append(id).append('\n');
        }
        return text.toString();
    }
}
