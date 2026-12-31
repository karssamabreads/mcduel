package com.mcduel.card;

import java.util.*;

/** One sequence per shared catalogue. Only the high-water mark survives a deletion. */
record RewardNumbers(int last, Map<UUID,Integer> assigned) {
    static final RewardNumbers EMPTY=new RewardNumbers(0,Map.of());

    RewardNumbers {
        assigned=Collections.unmodifiableMap(new LinkedHashMap<>(assigned));
        if (last<0 || assigned.containsKey(null) || new HashSet<>(assigned.values()).size()!=assigned.size()
                || assigned.values().stream().anyMatch(n->n==null || n<1 || n>last))
            throw new IllegalArgumentException("奖励编号无效或重复");
    }

    // Stage changes until both the definitions and their numbers have been written together.
    RewardNumbers update(Collection<UUID> ids) {
        int high=last;
        var next=new LinkedHashMap<UUID,Integer>();
        for (var id:ids) {
            Integer number=assigned.get(id);
            if (number==null) {
                if (high==Integer.MAX_VALUE) throw new IllegalArgumentException("奖励编号已用尽");
                number=++high;
            }
            next.put(id,number);
        }
        return new RewardNumbers(high,next);
    }
    int number(UUID id) { return assigned.getOrDefault(id,0); }
    UUID find(int number) {
        for (var entry:assigned.entrySet()) if (entry.getValue()==number) return entry.getKey();
        return null;
    }
}
