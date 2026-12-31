package com.mcduel.card;

import com.mcduel.collection.DeckData;
import net.minecraft.nbt.CompoundTag;
import java.nio.file.*;
import java.util.*;

final class DeckShareCheck {
    private static void expect(boolean ok,String message) { if (!ok) throw new AssertionError(message); }
    private static void verifyStructureFiles(Path temp,DeckBook.Entry first) throws Exception {
        var file=temp.resolve(StructureFile.FILE);
        var data=new DeckData();
        var old=DeckBook.EMPTY.save(first,false);
        data.store(DeckBook.NONE,old);
        expect(data.reloadStructures().isEmpty() && Files.exists(file),"旧版世界未导出预组");
        var receiver=Files.createDirectories(temp.resolve("structure-copy"));
        var copy=receiver.resolve(StructureFile.FILE);
        Files.copy(file,copy);
        var imported=new StructureFile(receiver.resolve("cards"));
        expect(imported.load(DeckBook.EMPTY,false).equals(old),"分享后预组编号、名称、封面或卡片有变化");
        var second=DeckBook.Entry.saved(UUID.randomUUID(),"第二套",5914858,first.deck());
        var both=old.save(second,false);
        expect(data.saveStructures(both).isEmpty(),"预组新增失败");
        String complete=Files.readString(file);
        expect(!complete.contains("active") && !complete.contains("plan"),"分享文件混入了个人卡组状态");
        var edited=both.save(DeckBook.Entry.saved(first.id(),"改名",66247039,first.deck()),false);
        expect(data.saveStructures(edited).isEmpty() && new StructureFile(temp.resolve("cards")).load(old,false).equals(edited),"未保留编辑后的预组");
        expect(data.saveStructures(edited.remove(first.id())).isEmpty(),"预组删除失败");
        expect(new StructureFile(temp.resolve("cards")).load(old,false).equals(edited.remove(first.id())),"已删除的预组仍在文件里");
        Files.writeString(file,complete);
        expect(!data.saveStructures(old).isEmpty() && Files.readString(file).equals(complete),"覆盖了刚收到的预组文件");
        expect(data.reloadStructures().isEmpty() && data.book(DeckBook.NONE).equals(both),"重载没有采用接收的预组库");
        for (String broken:List.of("{",complete.replace(second.id().toString(),first.id().toString()),complete.replace("第二套",first.name()),complete.replace("54577949","-1"))) {
            Files.writeString(file,broken);
            expect(!data.reloadStructures().isEmpty() && data.book(DeckBook.NONE).equals(both),"损坏的文件替换了原预组");
            expect(!data.saveStructures(old).isEmpty() && Files.readString(file).equals(broken),"错误重载后仍可写入");
        }
        Files.writeString(file,"{\"structures\":[]}");
        var restarted=DeckData.load(data.save(new CompoundTag(),null),null);
        expect(restarted.reloadStructures().isEmpty() && restarted.book(DeckBook.NONE).equals(DeckBook.EMPTY),"重启后已清空的预组不应复活");
        System.out.println("通过：预组旧存档导出、跨主机分享、编辑与删除、重载和错误保护");
    }
    static void verify(Path temp) throws Exception {
        Deck deck=Ydk.read(Path.of("src/test/resources/share.ydk"));
        expect(deck.main().size()==40 && deck.extra().size()==15 && deck.side().size()==15,"分区张数不符");
        expect(deck.main().getFirst()==54577949 && deck.extra().getFirst()==5914858 && deck.side().getLast()==66247039,"卡号顺序不符");
        expect(Ydk.parse("\uFEFF"+Ydk.encode(deck).replace("\n","\r\n")).equals(deck),"多行复制粘贴有损");
        Path exports=temp.resolve("mcduel/decks");
        Path a=Ydk.export(exports,"耀圣王棋",deck),b=Ydk.export(exports,"耀圣王棋",deck);
        expect(!a.equals(b) && Ydk.read(a).equals(deck) && Ydk.read(b).equals(deck),"文件重名覆盖或丢卡");
        expect(Ydk.export(exports,"../坏:名字",deck).getParent().equals(exports),"导出路径不正确");
        for (var bad:List.of("","#main\n0","#main\nabc","#main\n1\n#main\n2","#main\n"+"1\n".repeat(61),"#main\n!side\n"+"1\n".repeat(16))) {
            try { Ydk.parse(bad); throw new AssertionError("应拒绝损坏的卡组码"); }
            catch (IllegalArgumentException expected) { }
        }
        var template=DeckBook.Entry.saved(UUID.randomUUID(),"英雄卡组",54577949,deck);
        verifyStructureFiles(temp,template);
        expect(StructureDeck.label(template.name()).equals("英雄预组") && StructureDeck.label("英雄预组").equals("英雄预组"),"预组名后缀");
        var plan=DeckBook.Entry.saved(UUID.randomUUID(),"导入卡组",54577949,deck).asPlan();
        var book=DeckBook.EMPTY.save(plan,false);
        var owner=UUID.randomUUID(); var data=new DeckData(); data.store(owner,book);
        var loaded=DeckData.load(data.save(new CompoundTag(),null),null).book(owner);
        expect(loaded.equals(book) && loaded.reservations(DeckBook.NONE).isEmpty() && loaded.active().equals(DeckBook.NONE),"草稿占用了卡片或被设为出战");
        expect(!DeckBook.shortage(deck,loaded.reservations(plan.id()),id->0).isEmpty(),"缺卡不应出战");
        var first=StructureDeck.claim(loaded,template);
        expect(first.created() && first.library().entries().size()==2 && first.library().entries().getLast().cover()==template.cover(),"首次领盒");
        expect(first.cards().values().stream().mapToInt(Integer::intValue).sum()==70 && first.cards().get(66247039)==3 && first.cards().get(55393975)==2,"副卡、额外或重复份数丢失");
        expect(DeckBook.shortage(deck,loaded.reservations(plan.id()),id->first.cards().getOrDefault(id,0)).isEmpty(),"持有量已补齐");
        var existing=first.library().entries().getLast();
        var edited=first.library().save(DeckBook.Entry.saved(existing.id(),existing.name(),10,new Deck(List.of(10),List.of(),List.of())),false);
        var repeat=StructureDeck.claim(edited,template);
        expect(!repeat.created() && repeat.library().equals(edited) && repeat.cards().equals(first.cards()),"重复领取覆盖了同名卡组，或未给足卡片");
        expect(StructureDeck.claim(edited.remove(existing.id()),template).created(),"删除同名卡组后应该重新建组");
        var full=DeckBook.EMPTY;
        for (int i=0;i<DeckBook.MAX;i++) full=full.save(DeckBook.Entry.saved(UUID.randomUUID(),"卡组"+i,10,deck),false);
        try { StructureDeck.claim(full,template); throw new AssertionError("卡组库已满时不应新增"); }
        catch (IllegalStateException expected) { }
        expect(!StructureDeck.claim(full,full.entries().getFirst()).created(),"卡组库满但同名时仍可领卡");
        System.out.println("通过：YDK 40/15/15 往返、缺卡草稿存档、预组领卡、保留同名构筑和满库处理");
    }
}
