package com.mcduel.card;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.random.RandomGenerator;

/** Shareable definitions only. Neither player progress nor a second rarity table belongs here. */
public final class Boosters {
    public static final String FILE="booster_packs.json";
    // 36 inventory slots plus the off hand; issuance is still limited to one stack at a time.
    public static final int MAX_PACKS=512, MAX_CARDS=65536, MAX_BATCH=37*64, NAME=32;
    // Card IDs are positive. Keep 0 for the empty preview; -1 denotes a rotating window on the wire.
    public static final int ROTATING=-1;
    public record Pack(String id,String name,int cover,List<Integer> cards,boolean fullPool) {
        public Pack(String id,String name,int cover,List<Integer> cards) { this(id,name,cover,cards,false); }
        public static Pack full(String id,String name) { return new Pack(id,name,ROTATING,List.of(),true); }
        public Pack {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("卡包编号无效");
            name=name.strip();
            if (name.isEmpty() || name.length()>NAME || name.codePoints().anyMatch(c->c=='§' || Character.isISOControl(c)))
                throw new IllegalArgumentException("请输入 1 至 32 字的卡包名称");
            if (fullPool) {
                // Persist the policy, never a stale copy of the host's card IDs.
                cover=ROTATING; cards=List.of();
            } else {
                cards=List.copyOf(cards);
                if (cards.isEmpty() || cards.size()>MAX_CARDS || cards.stream().anyMatch(i->i<=0) || new HashSet<>(cards).size()!=cards.size())
                    throw new IllegalArgumentException("卡池为空、超限或有重复卡号");
                if (!cards.contains(cover)) throw new IllegalArgumentException("请选择卡池中的一张标志卡");
            }
        }
        public Collection<Integer> pool(Set<Integer> available) { return fullPool?available:cards; }
        public List<List<Integer>> tiers(CardRules rules,Set<Integer> available) {
            List<List<Integer>> bins=List.of(new ArrayList<>(),new ArrayList<>(),new ArrayList<>());
            for (int id:pool(available)) bins.get(rules.rarity(id)).add(id);
            return bins;
        }
        public String problem(Set<Integer> available,List<List<Integer>> bins) {
            if (fullPool && available.isEmpty()) return "主机卡库为空";
            if (!available.containsAll(cards)) return "主机缺卡，请检查导入的卡库";
            for (int i=0;i<3;i++) if (bins.get(i).isEmpty()) return "卡池缺少 "+CardRules.RARITIES.get(i)+" 卡";
            return "";
        }
    }
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Path file;
    private final Map<String,Pack> packs=new LinkedHashMap<>();
    private record Library(Collection<Pack> packs,RewardNumbers rewards) {}
    private RewardNumbers rewards=RewardNumbers.EMPTY;
    private String source;
    private final Map<Integer,BitSet> contents=new HashMap<>();
    private final BitSet fullPools=new BitSet();
    private void index() {
        contents.clear(); fullPools.clear();
        int n=0;
        for (var pack:packs.values()) {
            if (pack.fullPool()) fullPools.set(n);
            else for (int id:pack.cards()) contents.computeIfAbsent(id,unused->new BitSet()).set(n);
            n++;
        }
    }
    /** Indices in the same insertion order as the public catalogue. */
    public int[] containing(int card,Set<Integer> library) {
        var found=new BitSet();
        if (library.contains(card)) found.or(fullPools);
        var fixed=contents.get(card);
        if (fixed!=null) found.or(fixed);
        return found.stream().toArray();
    }
    /** Editor coverage counts explicit picks only. Source lookups still include automatic packs. */
    public int[] unlisted(Collection<Integer> library) {
        return library.stream().filter(id->!contents.containsKey(id)).mapToInt(Integer::intValue).toArray();
    }
    public Boosters(Path cards) throws IOException {
        file=cards.resolveSibling(FILE);
        if (Files.notExists(file)) {
            Files.createDirectories(file.getParent());
            Files.writeString(file,"{\"packs\": []}\n",StandardOpenOption.CREATE_NEW);
        }
        source=Files.readString(file);
        var library=JSON.fromJson(source,Library.class);
        for (var pack:library.packs()) {
            check(pack);
            if (packs.putIfAbsent(pack.id,pack)!=null) throw new IllegalArgumentException("卡包编号重复");
        }
        if (library.rewards()!=null) rewards=library.rewards();
        if (!numbered(packs).equals(rewards)) commit(new LinkedHashMap<>(packs));
        else index();
    }
    private RewardNumbers numbered(Map<String,Pack> next) {
        return rewards.update(next.keySet().stream().map(UUID::fromString).toList());
    }
    public int number(String id) { return rewards.number(UUID.fromString(id)); }
    public Pack byNumber(int number) {
        var id=rewards.find(number);
        return id==null?null:get(id.toString());
    }
    public Collection<Pack> all() { return Collections.unmodifiableCollection(packs.values()); }
    public Pack get(String id) { return packs.get(id); }
    private void check(Pack pack) {
        if (!packs.containsKey(pack.id) && packs.size()>=MAX_PACKS) throw new IllegalArgumentException("已达卡包种类上限");
        for (var other:packs.values()) if (!other.id.equals(pack.id) && other.name.equalsIgnoreCase(pack.name))
            throw new IllegalArgumentException("已有同名卡包");
    }
    public void save(Pack pack) throws IOException {
        check(pack);
        var next=new LinkedHashMap<>(packs); next.put(pack.id,pack);
        commit(next);
    }
    public void delete(String id) throws IOException {
        var next=new LinkedHashMap<>(packs);
        if (next.remove(id)==null) throw new IllegalArgumentException("卡包不存在");
        commit(next);
    }
    private void commit(Map<String,Pack> next) throws IOException {
        if (!Files.readString(file).equals(source)) throw new IllegalArgumentException("配置已变化，请执行 /mcduel cards reload");
        var numbers=numbered(next);
        String json=JSON.toJson(new Library(next.values(),numbers))+"\n";
        Path temp=Files.createTempFile(file.getParent(),"boosters-",".tmp");
        try {
            Files.writeString(temp,json);
            try { Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
        source=json; rewards=numbers; packs.clear(); packs.putAll(next); index();
    }

    /** Pairs of (card ID, rarity at draw time). Ten singles and one batch use exactly the same loop. */
    public record Draw(int[] pairs,int misses) {}
    public static Draw draw(List<List<Integer>> bins,int count,int misses,RandomGenerator rng) {
        if (count<1 || count>MAX_BATCH || misses<0 || misses>9 || bins.size()!=3 || bins.stream().anyMatch(List::isEmpty))
            throw new IllegalArgumentException("卡池或开包数量无效");
        int[] pairs=new int[count*10];
        for (int pack=0;pack<count;pack++) {
            boolean ur=false;
            for (int i=0;i<5;i++) {
                int roll=rng.nextInt(40);
                int tier=(roll==39 || i==4 && misses==9 && !ur)?2:roll>=36?1:0;
                var bin=bins.get(tier); int n=pack*10+i*2;
                pairs[n]=bin.get(rng.nextInt(bin.size())); pairs[n+1]=tier;
                ur|=tier==2;
            }
            misses=ur?0:misses+1;
        }
        return new Draw(pairs,misses);
    }
}
