package com.mcduel.card;

import com.mcduel.collection.CollectionData;
import net.minecraft.nbt.CompoundTag;
import java.nio.file.*;
import java.util.*;

final class BoosterCheck {
    private static void expect(boolean condition,String label) { if (!condition) throw new AssertionError(label); }
    private static void invalid(Runnable action) {
        try { action.run(); throw new AssertionError("接受了无效的卡包数据"); }
        catch (IllegalArgumentException expected) { /* rejected */ }
    }
    static void verify(Path root,CardStore.Snapshot cards) throws Exception {
        com.mcduel.client.BoosterCarouselCheck.verify();
        String id=UUID.randomUUID().toString();
        var pool=List.of(10,11,12,13,14,15);
        var pack=new Boosters.Pack(id,"苍穹序曲",10,pool);
        var host=new Boosters(root);
        var limits=Files.readString(CardConfig.limits(root)); var rarity=Files.readString(CardConfig.rarities(root));
        host.save(pack);
        expect(new Boosters(root).get(id).equals(pack),"保存重载后协议不一致");
        var renamed=new Boosters.Pack(id,"星河 · 新章",13,pool); host.save(renamed);
        expect(new Boosters(root).get(id).equals(renamed) && host.all().size()==1,"改名或换封面丢失了旧编号");
        Path copy=root.getParent().resolve("copy"); Files.createDirectories(copy);
        Files.copy(root.resolveSibling(Boosters.FILE),copy.resolve(Boosters.FILE));
        var imported=new Boosters(copy.resolve("cards"));
        expect(imported.get(id).equals(renamed),"分享文件未保留卡包");
        var second=UUID.randomUUID().toString();
        imported.save(new Boosters.Pack(second,"新卡包",11,List.of(10,11,13)));
        expect(Arrays.equals(imported.containing(10,cards.names.keySet()),new int[]{0,1}) && imported.containing(16,cards.names.keySet()).length==0,"多包收录或未收录结果错误");
        imported.save(new Boosters.Pack(second,"新卡包",11,List.of(11,13)));
        expect(Arrays.equals(imported.containing(10,cards.names.keySet()),new int[]{0}) && new Boosters(copy.resolve("cards")).containing(11,cards.names.keySet()).length==2,"保存或重载后未刷新收录查询");
        System.out.println("通过：一张卡收录多包、无收录、主机卡包更新及重载");
        var stale=new Boosters(copy.resolve("cards"));
        imported.delete(id);
        expect(imported.get(id)==null && Arrays.equals(imported.containing(11,cards.names.keySet()),new int[]{0}) &&
               Arrays.equals(imported.unlisted(List.of(10,11,13)),new int[]{10}),"删除后未刷新卡片来源");
        try { stale.delete(second); throw new AssertionError("过期配置覆盖了新目录"); }
        catch (IllegalArgumentException ok) { expect(stale.get(second)!=null,"写入失败不应删除内存数据"); }
        var reopened=new Boosters(copy.resolve("cards"));
        expect(reopened.get(id)==null && reopened.get(second)!=null,"删除后重载错误");
        reopened.save(new Boosters.Pack(UUID.randomUUID().toString(),renamed.name(),10,pool));
        expect(reopened.get(id)==null,"同名新包不能让已删除的旧物品重新生效");
        System.out.println("通过：删除、卡片来源更新、配置冲突保护、重载和同名重建");
        expect(Files.readString(CardConfig.limits(root)).equals(limits) && Files.readString(CardConfig.rarities(root)).equals(rarity),"修改了其他配置");
        invalid(()->new Boosters.Pack(id,"   ",10,pool));
        invalid(()->new Boosters.Pack(id,"卡包",16,pool));
        invalid(()->new Boosters.Pack(id,"卡包",10,List.of(10,10)));
        int number=reopened.number(second);
        reopened.save(Boosters.Pack.full(second,"全卡池"));
        var synced=new Boosters(copy.resolve("cards"));
        var auto=synced.byNumber(number);
        expect(auto.id().equals(second) && auto.fullPool() && auto.cover()==Boosters.ROTATING && auto.cards().isEmpty(),"自动包丢失编号或固化了卡片");
        var changed=new HashSet<>(pool); changed.remove(10); changed.add(987654321);
        expect(Arrays.equals(synced.containing(987654321,changed),new int[]{0}) && synced.containing(10,changed).length==1 &&
                synced.containing(11,changed).length==2,"全卡池收录索引错误");
        expect(Arrays.equals(synced.unlisted(changed),new int[]{987654321}),"全卡池独有卡应显示，普通包已收录的卡应隐藏");
        var another=UUID.randomUUID().toString();
        synced.save(Boosters.Pack.full(another,"第二个全卡池"));
        expect(Arrays.equals(synced.unlisted(changed),new int[]{987654321}) && synced.containing(987654321,changed).length==2,
                "多个全卡池不应改变工坊筛选或单卡来源");
        synced.save(new Boosters.Pack(another,"手动收录",987654321,List.of(987654321)));
        expect(synced.unlisted(changed).length==0,"手动收录后仍显示未收录");
        synced.delete(another);
        expect(Arrays.equals(synced.unlisted(changed),new int[]{987654321}),"删除普通卡包后未恢复未收录状态");
        System.out.println("通过：仅看未收录忽略多个全卡池，手动收录、删除和单卡来源查询独立生效");
        var updated=auto.tiers(cards.settings,changed);
        expect(updated.stream().flatMap(List::stream).collect(java.util.stream.Collectors.toSet()).equals(changed),"开包没有跟随主机增删");
        expect(!auto.problem(Set.of(),auto.tiers(cards.settings,Set.of())).isEmpty(),"主机空库时不应能开包");
        synced.save(new Boosters.Pack(second,"全卡池",11,List.of(11,13)));
        expect(!synced.byNumber(number).fullPool() && synced.containing(987654321,changed).length==0,"取消全卡池后仍在跟随");
        System.out.println("通过：全卡池保存、编号、主机卡库增删、空库、收录来源及切回手动");
        var bins=pack.tiers(cards.settings,cards.names.keySet());
        expect(pack.problem(cards.names.keySet(),bins).isEmpty(),"合法完整卡池被拦截");
        expect(!pack.problem(cards.names.keySet(),pack.tiers(CardRules.EMPTY,cards.names.keySet())).isEmpty(),"缺档应禁止领取和开启");
        expect(!pack.problem(Set.of(10),bins).isEmpty(),"缺卡应禁止开包");
        var zero=new Random(){ @Override public int nextInt(int bound) { return 0; } };
        var stock=new CollectionData(); var a=UUID.randomUUID(); var b=UUID.randomUUID();
        stock.award(a,Boosters.draw(bins,9,0,zero));
        expect(stock.total(a)==45 && stock.dryPacks(a)==9,"九包应有45张");
        var loaded=CollectionData.load(stock.save(new CompoundTag(),null),null);
        stock.addCard(b,10,2);
        expect(stock.clearCards(a)==45 && stock.clearCards(a)==0,"清空收藏没有正确计数");
        var emptied=CollectionData.load(stock.save(new CompoundTag(),null),null);
        expect(emptied.total(a)==0 && emptied.dryPacks(a)==9 && emptied.total(b)==2,"清空后存档、保底或其他玩家数量错误");
        System.out.println("通过：指定玩家清空、重复清空、存档重读、其他玩家和保底隔离");
        expect(loaded.dryPacks(a)==9 && loaded.dryPacks(b)==0,"同一存档的玩家进度未隔离");
        // Same player and exact same pack pool on an independent host, all rolls forced to R.
        var otherWorld=CollectionData.load(new CompoundTag(),null);
        expect(otherWorld.dryPacks(a)==0,"其他存档继承了九包进度");
        otherWorld.award(a,Boosters.draw(bins,1,otherWorld.dryPacks(a),zero));
        expect(otherWorld.dryPacks(a)==1 && otherWorld.count(a,10)==0 && loaded.dryPacks(a)==9,
                "切换世界后错误触发或消耗了原存档保底");
        loaded.award(a,Boosters.draw(bins,1,loaded.dryPacks(a),zero));
        expect(loaded.total(a)==50 && loaded.count(a,10)==1 && loaded.dryPacks(a)==0,"跨批十包保底错误");
        var ten=Boosters.draw(bins,10,0,zero);
        expect(ten.pairs().length==100 && ten.pairs()[99]==2 && ten.misses()==0,"十连保底错误");
        var batch=Boosters.draw(bins,64,0,new Random(213));
        int dry=0; var rng=new Random(213);
        for (int n=0;n<64;n++) {
            var one=Boosters.draw(bins,1,dry,rng); dry=one.misses();
            expect(dry<10 && Arrays.equals(one.pairs(),Arrays.copyOfRange(batch.pairs(),n*10,n*10+10)),"分拆抽取改变了结果");
        }
        expect(Boosters.draw(bins,Boosters.MAX_BATCH,0,zero).pairs().length==Boosters.MAX_BATCH*10,"跨组开包被截断");
        invalid(()->Boosters.draw(bins,Boosters.MAX_BATCH+1,0,zero)); invalid(()->Boosters.draw(bins,0,0,zero));
        int[] counts=new int[3];
        for (int n=0;n<100000;n++) {
            var draw=Boosters.draw(bins,1,0,rng);
            for (int i=0;i<10;i+=2) {
                int tier=draw.pairs()[i+1],card=draw.pairs()[i]; counts[tier]++;
                expect(pool.contains(card) && cards.settings.rarity(card)==tier,"抽到池外卡或错误档位");
            }
        }
        expect(Math.abs(counts[0]-450000)<1200 && Math.abs(counts[1]-37500)<1000 && Math.abs(counts[2]-12500)<650,"基础出率异常");
        System.out.println("通过：卡包配置、改名、分享、档位校验、连续开包、保底仅限本存档本人和五十万次基础抽样 "+Arrays.toString(counts));
    }
}
