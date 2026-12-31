package com.mcduel.card;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Two independently shareable host files. Limits follow the same name/alias groups as deck checks;
 * rarity describes an individual printing, not the whole name group. */
public record CardRules(Map<Integer,Integer> groups, Map<Integer,Integer> limits, Map<Integer,Integer> rarities) {
    public static final CardRules EMPTY=new CardRules(Map.of(),Map.of(),Map.of());
    public static final List<String> LIMITS=List.of("禁止","限制","准限制","无限制");
    public static final List<String> RARITIES=List.of("R","SR","UR");
    public static final int MAX_CHANGES=2048;
    public CardRules {
        groups=Map.copyOf(groups); limits=Map.copyOf(limits); rarities=Map.copyOf(rarities);
    }
    public int group(int id) { return groups.getOrDefault(id,id); }
    public int limit(int id) { return limits.getOrDefault(group(id),3); }
    public int rarity(int id) { return rarities.getOrDefault(id,0); }
    public int packed(int id) { return limit(id) | (rarity(id)<<2); }
    private static JsonObject load(Path file) throws IOException {
        try (var reader=Files.newBufferedReader(file)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException | RuntimeException ex) {
            throw new IOException(file.getFileName()+" 读取失败",ex);
        }
    }

    private static Map<Integer,Integer> parse(JsonObject obj,boolean rarity,Map<Integer,Integer> groups) throws IOException {
        String key=rarity?"rarities":"limits";
        String file=rarity?CardConfig.RARITIES_FILE:CardConfig.LIMITS_FILE;
        // Pre-editor versions stored a flat map of card IDs to limits.
        boolean flat=!rarity && !obj.has("limits") && !obj.has("rarities");
        if (!flat && (obj.size()!=1 || !obj.has(key) || !obj.get(key).isJsonObject()))
            throw new IOException(file+" 需要单独的 "+key+" 表");
        var table=flat?obj:obj.getAsJsonObject(key);
        var values=new HashMap<Integer,Integer>();
        try {
            for (var e:table.entrySet()) {
                int id=Integer.parseInt(e.getKey());
                if (id<=0 || !e.getValue().isJsonPrimitive()) throw new IllegalArgumentException();
                String value=e.getValue().getAsString();
                int n=rarity?RARITIES.indexOf(value):Integer.parseInt(value);
                if (n<0 || n>(rarity?2:3)) throw new IllegalArgumentException();
                if (rarity) {
                    if (n!=0) values.put(id,n);
                } else if (n<3) values.merge(groups.getOrDefault(id,id),n,Math::min);
            }
        } catch (IllegalArgumentException ex) {
            throw new IOException(file+(rarity?" 罕贵度须为正卡号和 R、SR 或 UR":" 禁限表须为正卡号和 0 至 3 的数量"),ex);
        }
        return values;
    }

    static synchronized CardRules read(Path cards,Map<Integer,Integer> groups) throws IOException {
        Path limitFile=CardConfig.limits(cards), rarityFile=CardConfig.rarities(cards);
        boolean newLimits=Files.notExists(limitFile), newRarities=Files.notExists(rarityFile);
        var counts=newLimits?wrapped("limits",new JsonObject()):load(limitFile);
        var tiers=newRarities?wrapped("rarities",new JsonObject()):load(rarityFile);
        boolean combined=counts.has("limits") && counts.has("rarities");
        JsonObject embedded=null;
        if (combined) {
            embedded=new JsonObject();
            embedded.add("rarities",counts.remove("rarities"));
            try { parse(embedded,true,groups); }
            catch (IOException ex) { throw new IOException(CardConfig.LIMITS_FILE+" 旧版罕贵度格式错误",ex); }
            if (newRarities) tiers=embedded;
        }
        var rules=new CardRules(groups,parse(counts,false,groups),parse(tiers,true,groups));
        // Validate both before migrating. Write tiers first so a failed split is retryable.
        // Preserve the original combined file if a different standalone table already exists.
        if (combined && !tiers.equals(embedded)) {
            Path backup=Files.createTempFile(limitFile.getParent(),"deck_limits-old-",".bak");
            Files.copy(limitFile,backup,StandardCopyOption.REPLACE_EXISTING);
        }
        if (newRarities) write(rarityFile,tiers);
        if (newLimits || combined) write(limitFile,counts);
        return rules;
    }

    boolean unchanged(Path cards,boolean rarity) throws IOException {
        Path file=rarity?CardConfig.rarities(cards):CardConfig.limits(cards);
        return (rarity?rarities:limits).equals(parse(load(file),rarity,groups));
    }
    // Each triple is a real card ID, its old value and its requested value.
    // Validate the entire patch before publishing any part of it.
    CardRules patch(boolean rarity, int[] changes,Set<Integer> pool) {
        if (changes.length==0 || changes.length%3!=0 || changes.length>MAX_CHANGES*3)
            throw new IllegalArgumentException("修改数量不正确");
        var result=new HashMap<>(rarity?rarities:limits);
        var seen=new HashSet<Integer>();
        for (int i=0;i<changes.length;i+=3) {
            int id=changes[i], key=rarity?id:group(id), next=changes[i+2];
            if (!pool.contains(id) || !seen.add(key) || next<0 || next>(rarity?2:3))
                throw new IllegalArgumentException("卡号或档位无效，请重新打开");
            if (changes[i+1]!=(rarity?rarity(id):limit(id)))
                throw new IllegalArgumentException("其他管理员已修改该卡，请重新打开");
            if (next==(rarity?0:3)) result.remove(key); else result.put(key,next);
        }
        return rarity?new CardRules(groups,limits,result):new CardRules(groups,result,rarities);
    }
    private static JsonObject wrapped(String key,JsonObject table) {
        var obj=new JsonObject();
        obj.add(key,table);
        return obj;
    }
    void save(Path cards,boolean rarity) throws IOException {
        var table=new JsonObject();
        if (rarity) {
            new TreeMap<>(rarities).forEach((id,n)->table.addProperty(id.toString(),RARITIES.get(n)));
            write(CardConfig.rarities(cards),wrapped("rarities",table));
        } else {
            new TreeMap<>(limits).forEach((id,n)->table.addProperty(id.toString(),n));
            write(CardConfig.limits(cards),wrapped("limits",table));
        }
    }
    private static void write(Path dest,JsonObject obj) throws IOException {
        Path temp=Files.createTempFile(dest.getParent(),"mcduel-",".tmp");
        try {
            Files.writeString(temp,new GsonBuilder().setPrettyPrinting().create().toJson(obj)+"\n");
            try { Files.move(temp,dest,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp,dest,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }
}
