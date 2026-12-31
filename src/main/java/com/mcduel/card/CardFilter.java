package com.mcduel.card;

/** Options in one row are alternatives. Different rows, ownership and text are intersected. */
public final class CardFilter {
    public static final String[] TYPES={"怪兽","魔法","陷阱"};
    public static final String[] FORMS={"通常","效果","仪式","融合","同调","超量","连接","灵摆","调整"};
    private static final int[] FORM_BITS={0x10,0x20,0x80,0x40,0x2000,0x800000,0x4000000,0x1000000,0x1000};
    public static final String[] ATTRS={"地","水","炎","风","光","暗","神"};
    public static final String[] RACES={"战士族","魔法师族","天使族","恶魔族","不死族","机械族","水族","炎族","岩石族","鸟兽族","植物族","昆虫族","雷族","龙族","兽族","兽战士族","恐龙族","鱼族","海龙族","爬虫类族","念动力族","幻神兽族","创造神族","幻龙族","电子界族","幻想魔族"};
    // Keep subtype masks in the same order as the catalogue labels.
    private static final int SPELL_START=CardOrder.group(2), TRAP_START=CardOrder.group(4);
    public static final String[] SPELLS={"通常魔法","装备魔法","场地魔法","仪式魔法","永续魔法","速攻魔法"};
    public static final String[] TRAPS={"通常陷阱","永续陷阱","反击陷阱"};
    public int types,forms,spells,traps,attrs,races,limits,rarities;
    public boolean accepts(int limit,int rarity) {
        return (limits==0 || (limits & (1<<limit))!=0) && (rarities==0 || (rarities & (1<<rarity))!=0);
    }
    public final int[] range={-1,-1,-1,-1,-1,-1};
    public CardFilter copy() {
        var f=new CardFilter(); f.types=types; f.forms=forms; f.spells=spells; f.traps=traps; f.attrs=attrs; f.races=races;
        f.limits=limits; f.rarities=rarities;
        System.arraycopy(range,0,f.range,0,range.length); return f;
    }
    public int count() {
        int n=Integer.bitCount(types)+Integer.bitCount(forms)+Integer.bitCount(attrs)+Integer.bitCount(races)
                +Integer.bitCount(spells)+Integer.bitCount(traps)+Integer.bitCount(limits)+Integer.bitCount(rarities);
        for (int i=0;i<6;i+=2) if (range[i]>=0 || range[i+1]>=0) n++;
        return n;
    }
    private boolean within(int i,int v) {
        if (range[i]<0 && range[i+1]<0) return true;
        return v>=0 && v>=range[i] && (range[i+1]<0 || v<=range[i+1]);
    }
    /** The same category line is used in the detail view and in keyword search. */
    public static String category(int type) {
        String label=CardOrder.label(type);
        if ((type&1)==0) return label;
        if ((type&0x1000000)!=0 && !label.equals("灵摆")) label+=" / 灵摆";
        if ((type&0x1000)!=0) label+=" / 调整";
        if ((type&0x20)!=0 && !label.equals("效果")) label+=" / 效果";
        return label+"怪兽";
    }
    public static Search search(String query) { return new Search(query,false,false); }

    /** Compile once per edit; the optional fields widen text search, not the other filters. */
    public static final class Search {
        private final String term;
        private final boolean categories, descriptions, foldCase;
        private final java.util.Map<Integer,Boolean> typeHits=new java.util.HashMap<>();
        private final int attributes, races;

        public Search(String query,boolean categories,boolean descriptions) {
            String input=query.strip().toLowerCase(java.util.Locale.ROOT);
            term=input.startsWith("#") ? input.substring(1).strip() : input;
            foldCase=!term.equals(term.toUpperCase(java.util.Locale.ROOT));
            this.categories=categories;
            this.descriptions=descriptions;
            attributes=categories?matchingLabels(ATTRS,"属性"):0;
            races=categories?matchingLabels(RACES,""):0;
        }
        private int matchingLabels(String[] labels,String suffix) {
            int mask=0;
            for (int i=0;i<labels.length;i++) if ((labels[i]+suffix).contains(term)) mask|=1<<i;
            return mask;
        }
        private boolean matchesType(int type) {
            if ((type&7)==0) return false;
            if (category(type).contains(term)) return true;
            // A compound category such as 超量 / 效果怪兽 is also an 超量怪兽.
            if ((type&1)!=0) for (int i=0;i<FORM_BITS.length;i++) {
                if ((type&FORM_BITS[i])!=0 && (FORMS[i]+"怪兽").contains(term)) return true;
            }
            return false;
        }
        private boolean contains(String value) {
            return value.contains(term) || foldCase && value.toLowerCase(java.util.Locale.ROOT).contains(term);
        }
        public boolean test(int id,String name) {
            return term.isEmpty() || Integer.toString(id).contains(term) || contains(name);
        }
        public boolean test(int id,String name,int type,Deck.Info info) {
            if (test(id,name)) return true;
            if (categories && typeHits.computeIfAbsent(type,this::matchesType)) return true;
            if (info==null) return false;
            if (categories && (type&1)!=0 && ((info.attribute()&attributes)!=0 || (info.race()&races)!=0)) return true;
            return descriptions && contains(info.description());
        }
    }
    public boolean matches(int type,Deck.Info info) {
        if (types!=0 && (type&types)==0) return false;
        // Subtypes across families are alternatives (e.g. quick-play OR counter).
        // Check the family first: continuous spells and traps share the same flag.
        if ((forms|spells|traps)!=0) {
            boolean ok=false;
            if ((type&1)!=0) {
                for (int i=0;i<FORM_BITS.length;i++) if ((forms&(1<<i))!=0 && (type&FORM_BITS[i])!=0) ok=true;
            } else if ((type&2)!=0) ok=(spells & (1<<(CardOrder.group(type)-SPELL_START)))!=0;
            else if ((type&4)!=0) ok=(traps & (1<<(CardOrder.group(type)-TRAP_START)))!=0;
            if (!ok) return false;
        }
        if (attrs==0 && races==0 && within(0,-1) && within(2,-1) && within(4,-1)) return true;
        if ((type&1)==0 || info==null) return false;
        if (attrs!=0 && (attrs&info.attribute())==0 || races!=0 && (races&info.race())==0) return false;
        boolean link=(type&0x4000000)!=0;
        int level=info.level()&255;
        return within(0,level==0?-1:level) && within(2,info.attack()) && within(4,link?-1:info.defense());
    }
    public static String label(int mask,String[] names) {
        int i=Integer.numberOfTrailingZeros(mask); return i<names.length?names[i]:"";
    }
}
