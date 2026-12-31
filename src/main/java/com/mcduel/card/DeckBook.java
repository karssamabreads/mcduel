package com.mcduel.card;

import java.util.*;
import java.util.function.IntUnaryOperator;
import java.util.concurrent.ThreadLocalRandom;

/** Ordered per-player library. The active deck is a pointer, never a second reservation. */
public record DeckBook(List<Entry> entries, UUID active) {
    public static final UUID NONE = new UUID(0,0);
    public static final DeckBook EMPTY = new DeckBook(List.of(),NONE);
    public static final int MAX = 100;
    public DeckBook { entries = List.copyOf(entries); }
    public record Entry(UUID id, String name, int cover, Deck deck, boolean plan) {
        public Entry(UUID id,String name,int cover,Deck deck) { this(id,name,cover,deck,false); }
        public Entry asPlan() { return new Entry(id,name,cover,deck,true); }
        public static Entry saved(UUID id, String name, int cover, Deck deck) {
            String label = name.replaceAll("[\\p{Cc}§]", "").strip();
            if (label.isEmpty()) label="未命名卡组";
            var cards = new ArrayList<Integer>();
            for (int i=0;i<3;i++) cards.addAll(deck.zone(i));
            if (!cards.contains(cover)) cover=cards.isEmpty()?0:cards.get(ThreadLocalRandom.current().nextInt(cards.size()));
            return new Entry(id,label,cover,deck);
        }
    }
    public Entry find(UUID id) {
        for (var entry:entries) if (entry.id.equals(id)) return entry;
        return null;
    }
    public DeckBook remove(UUID id) {
        return new DeckBook(entries.stream().filter(e->!e.id.equals(id)).toList(),active.equals(id)?NONE:active);
    }
    public DeckBook save(Entry entry, boolean equip) {
        var next=new ArrayList<>(entries);
        int pos=next.indexOf(find(entry.id));
        if (pos<0) next.add(entry); else next.set(pos,entry);
        UUID selected=equip && !entry.plan ? entry.id : active.equals(entry.id) && (entry.plan || entry.deck.main().size()<40) ? NONE : active;
        return new DeckBook(next,selected);
    }
    public Map<Integer,Integer> reservations(UUID except) {
        var used=new HashMap<Integer,Integer>();
        for (var entry:entries) if (!entry.plan && !entry.id.equals(except)) addCounts(used,entry.deck);
        return used;
    }
    public static void addCounts(Map<Integer,Integer> used, Deck deck) {
        for (int i=0;i<3;i++) for (int card:deck.zone(i)) used.merge(card,1,Integer::sum);
    }
    public static String shortage(Deck deck, Map<Integer,Integer> elsewhere, IntUnaryOperator owned) {
        var counts=new LinkedHashMap<Integer,Integer>();
        addCounts(counts,deck);
        for (var e:counts.entrySet()) {
            int id=e.getKey(), have=owned.applyAsInt(id), other=elsewhere.getOrDefault(id,0);
            if (have-other<e.getValue()) return CardStore.messageName(id)+"持有 "+have+"，其他卡组占用 "+other+"，本组需要 "+e.getValue();
        }
        return "";
    }
}
