package com.mcduel.card;

import java.util.*;

/** One box always awards all three zones, including repeated copies. */
public final class StructureDeck {
    private StructureDeck() {}
    public static String label(String name) {
        String base=name.replaceFirst("(?:卡组|预组)$","").strip();
        return base+"预组";
    }
    /** Card zero is the terminal's whole catalogue. Other queries count that exact printing. */
    public record Hit(String name,int cover,Deck deck,int card) {
        private int count(List<Integer> zone) { return card==0?zone.size():Collections.frequency(zone,card); }
        public int main() { return count(deck.main()); }
        public int extra() { return count(deck.extra()); }
        public int side() { return count(deck.side()); }
        public int total() { return main()+extra()+side(); }
    }
    public static List<Hit> containing(DeckBook templates,int card) {
        var hits=new ArrayList<Hit>();
        for (var entry:templates.entries()) {
            var hit=new Hit(entry.name(),entry.cover(),entry.deck(),card);
            if (card==0 || hit.total()>0) hits.add(hit);
        }
        return List.copyOf(hits);
    }
    public record Claim(DeckBook library,Map<Integer,Integer> cards,boolean created) {}
    public static Claim claim(DeckBook library, DeckBook.Entry template) {
        boolean create=library.entries().stream().noneMatch(e->e.name().equals(template.name()));
        if (create && library.entries().size()>=DeckBook.MAX)
            throw new IllegalStateException("卡组库已满，请先腾出一个位置，预组盒未消耗");
        var cards=new LinkedHashMap<Integer,Integer>();
        DeckBook.addCounts(cards,template.deck());
        if (create) {
            var copy=new DeckBook.Entry(UUID.randomUUID(),template.name(),template.cover(),template.deck());
            library=library.save(copy,false);
        }
        return new Claim(library,Map.copyOf(cards),create);
    }
}
