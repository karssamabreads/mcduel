package com.mcduel.card;

import com.mcduel.collection.CollectionData;
import com.mcduel.collection.DeckData;
import net.minecraft.nbt.CompoundTag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Runs on a temporary pack only. No real Minecraft profile or save is required. */
public final class RuleFileCheck {
    private static void expect(boolean ok,String message) { if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        Path temp=Files.createTempDirectory(Path.of("build"),"rule-check-");
        try {
            Path cards=temp.resolve("cards"), file=temp.resolve("deck_limits.json"), tiers=temp.resolve("card_rarities.json");
            System.setProperty("mcduel.cardsdir",cards.toAbsolutePath().toString());
            CardConfig.initialize();
            expect(Files.readString(file).contains("\"limits\"") && Files.readString(tiers).contains("\"rarities\""),"首次启动未生成两份配置");
            Files.writeString(cards.resolve("cards.json"),"""
                [{"id":10,"name":"甲","type":17},{"id":11,"name":"乙","type":2},
                 {"id":12,"name":"丙","type":4},{"id":13,"name":"另一版","type":17,"alias":10},
                 {"id":14,"name":"甲","type":17},{"id":15,"name":"无类型"}]
                """);
            var initial=CardStore.reload();
            expect(initial.settings.packed(10)==3 && initial.rules.get(10).limit()==3,"默认应为无限制和 R");
            Files.writeString(file,"{\"14\":1,\"11\":0,\"999\":2}");
            var old=CardStore.reload();
            expect(old.rules.get(13).limit()==1 && old.rules.get(11).limit()==0,"旧表同名与异画");
            String originalLimits=Files.readString(file);
            expect(CardStore.updateRules(true,new int[]{10,0,2,13,0,1,15,0,1}).isEmpty(),"修改罕贵度失败");
            expect(originalLimits.equals(Files.readString(file)),"修改罕贵度重写了禁限表");
            String originalTiers=Files.readString(tiers)+"\n";
            Files.writeString(tiers,originalTiers);
            expect(CardStore.updateRules(false,new int[]{14,1,2,12,3,1}).isEmpty(),"修改禁限失败");
            expect(originalTiers.equals(Files.readString(tiers)),"修改禁限重写了罕贵度");
            expect(!Files.readString(file).contains("rarities") && !originalTiers.contains("limits"),"两表混存");
            var current=CardStore.reload(); var r=current.settings;
            BoosterCheck.verify(cards,current);
            RewardNumberCheck.verify(temp);
            com.mcduel.world.ArenaWorkCheck.verify(temp.resolve("cleanup"));
            var recipe=new Deck(List.of(11,11,12),List.of(18),List.of(11,15));
            var templates=new DeckBook(List.of(new DeckBook.Entry(UUID.randomUUID(),"测试",11,recipe)),DeckBook.NONE);
            var all=StructureDeck.containing(templates,0).getFirst();
            var match=StructureDeck.containing(templates,11).getFirst();
            expect(all.total()==6 && all.deck().equals(recipe) && match.main()==2 && match.extra()==0 && match.side()==1
                    && match.deck().equals(recipe) && StructureDeck.containing(templates,13).isEmpty(),"预组只读目录与单卡来源不一致");
            DeckShareCheck.verify(temp);
            expect(r.limit(10)==2 && r.limit(13)==2 && r.limit(12)==1 && r.limit(11)==0 && r.limit(999)==2,"禁限未保留");
            expect(r.rarity(10)==2 && r.rarity(13)==1 && r.rarity(14)==0 && r.rarity(15)==1,"各卡号罕贵度未独立保存");
            expect(old.rules.get(10).limit()==1,"影响已开局的规则");
            expect(new Deck(List.of(10),List.of(),List.of(13)).check(current.rules,true).isEmpty(),"准限制允许两张");
            expect(!new Deck(List.of(10,14),List.of(),List.of(13)).check(current.rules,true).isEmpty(),"同名跨区域不能超过两张");
            expect(!new Deck(List.of(11),List.of(),List.of()).check(current.rules,true).isEmpty(),"禁止卡不应加入");
            String before=Files.readString(file);
            expect(!CardStore.updateRules(true,new int[]{11,0,1,10,0,1}).isEmpty(),"并发旧值覆盖");
            expect(!CardStore.updateRules(false,new int[]{10,2,1,13,2,0}).isEmpty(),"同组重复");
            expect(!CardStore.updateRules(true,new int[]{10,2,3}).isEmpty(),"非法罕贵度");
            expect(!CardStore.updateRules(false,new int[]{999,2,0}).isEmpty(),"越过主机卡池");
            expect(before.equals(Files.readString(file)),"未通过的修改写到了磁盘");
            var f=new CardFilter(); f.limits=1|4; f.rarities=2|4;
            var copy=f.copy(); expect(copy.count()==4 && copy.accepts(2,2) && copy.accepts(0,1) && !copy.accepts(3,2) && !copy.accepts(2,0),"筛选交集");
            expect(CardStore.updateRules(true,new int[]{10,2,0}).isEmpty(),"恢复 R");
            expect(CardStore.updateRules(false,new int[]{13,2,3}).isEmpty(),"恢复无限制");
            expect(CardStore.reload().settings.packed(10)==3,"恢复默认后重读失败");
            // Simulate upgrading a host, including cards not present in the current pack.
            Files.delete(tiers);
            String combined="{\"limits\":{\"14\":1,\"888\":0},\"rarities\":{\"13\":\"UR\",\"999\":\"SR\"}}";
            Files.writeString(file,combined);
            CardConfig.initialize();
            expect(!Files.readString(file).contains("rarities") && Files.readString(tiers).contains("UR"),"升级未拆分旧文件");
            var migrated=CardStore.reload().settings;
            expect(migrated.limit(10)==1 && migrated.limit(888)==0 && migrated.rarity(13)==2 && migrated.rarity(999)==1,"升级导致丢失");
            Files.writeString(file,"{\"limits\":{\"11\":0}}");
            expect(!CardStore.updateRules(false,new int[]{10,1,2}).isEmpty(),"覆盖了刚导入的禁限表");
            var importedLimits=CardStore.reload().settings;
            expect(importedLimits.limit(11)==0 && importedLimits.limit(10)==3 && importedLimits.rarities().equals(migrated.rarities()),"单独分享禁限失败");
            Files.writeString(tiers,"{\"rarities\":{\"10\":\"SR\"}}");
            expect(!CardStore.updateRules(true,new int[]{13,2,0}).isEmpty(),"覆盖了刚导入的罕贵度");
            var importedTiers=CardStore.reload().settings;
            expect(importedTiers.rarity(10)==1 && importedTiers.rarity(13)==0 && importedTiers.limits().equals(importedLimits.limits()),"单独分享罕贵度失败");
            Files.writeString(file,combined);
            var mixed=CardStore.reload().settings;
            expect(mixed.rarities().equals(importedTiers.rarities()) && mixed.limits().equals(migrated.limits()),"旧表覆盖独立罕贵度");
            try (var backups=Files.newDirectoryStream(temp,"*.bak")) {
                expect(combined.equals(Files.readString(backups.iterator().next())),"未保留冲突的旧版原件");
            }
            Files.delete(tiers);
            Files.writeString(file,"{\"limits\":{\"10\":0},\"rarities\":{\"10\":\"X\"}}");
            try {
                CardRules.read(cards,r.groups());
                throw new AssertionError("接受了非法罕贵度");
            } catch (java.io.IOException expected) { expect(expected.getMessage().contains("罕贵度"),"应拒绝无效档位"); }
            expect(!Files.exists(tiers) && Files.readString(file).contains("\"X\""),"旧表校验失败后仍进行了拆分");
            var a=UUID.randomUUID(); var b=UUID.randomUUID();
            var stock=new CollectionData();
            stock.addCard(a,10,2);stock.addCard(b,10,1);
            var loadedStock=CollectionData.load(stock.save(new CompoundTag(),null),null);
            expect(loadedStock.count(a,10)==2 && loadedStock.count(b,10)==1 && new CollectionData().count(a,10)==0,"持有卡片存档隔离");
            var libraries=new DeckData();
            var deck=new Deck(List.of(10),List.of(),List.of(13));
            UUID id=UUID.randomUUID();
            libraries.store(a,DeckBook.EMPTY.save(DeckBook.Entry.saved(id,"出战",10,deck),true));
            var loadedBooks=DeckData.load(libraries.save(new CompoundTag(),null),null);
            expect(loadedBooks.book(a).active().equals(id) && loadedBooks.book(a).find(id).deck().equals(deck),"出战卡组重读");
            expect(loadedBooks.book(b).entries().isEmpty() && new DeckData().book(a).entries().isEmpty(),"卡组存档隔离");
            // A fresh host import, with the same numeric key used in the invitation regression.
            Files.writeString(cards.resolve("cards.json"),"[{\"id\":32807846,\"name\":\"增援\",\"type\":2}]");
            Files.writeString(file,"{\"limits\":{\"32807846\":1}}");
            var restricted=CardStore.reload();
            var duplicate=new Deck(List.of(32807846),List.of(),List.of(32807846));
            String warning="「增援」同名卡三区合计最多 1 张";
            expect(warning.equals(duplicate.check(restricted.rules,false)),"接受邀请时应显示卡名");
            expect(warning.equals(duplicate.check(restricted.rules,true)),"草稿检查时应显示卡名");
            expect(CardStore.messageName(777).equals("「未知卡片」"),"未知名称不能退回卡号");
            expect(duplicate.ydk().contains("32807846"),"显示名不能替换卡组数据");
            System.out.println("通过：禁限提示卡名、禁限和罕贵度文件读写、旧表兼容、冲突保护、组卡检查、筛选、玩家持卡和卡组存档隔离");
        } finally {
            try (var paths=Files.walk(temp)) {
                for (var path:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
