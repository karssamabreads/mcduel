package com.mcduel.card;

import java.nio.file.*;
import java.util.*;

/** Upgrade the two pre-1.0.3 JSON formats without touching a real host. */
final class RewardNumberCheck {
    private static void expect(boolean value,String message) { if (!value) throw new AssertionError(message); }
    static void verify(Path temp) throws Exception {
        Path dir=Files.createDirectory(temp.resolve("rewards")), cards=dir.resolve("cards");
        var a=UUID.randomUUID(); var b=UUID.randomUUID(); var c=UUID.randomUUID();
        Files.writeString(dir.resolve(Boosters.FILE),"""
            {"packs":[{"id":"%s","name":"甲","cover":10,"cards":[10,11]},
                      {"id":"%s","name":"乙","cover":11,"cards":[11]}]}
            """.formatted(a,b));
        Files.writeString(dir.resolve(StructureFile.FILE),"""
            {"structures":[{"id":"%s","name":"预组甲","cover":10,"main":[10,10],"extra":[],"side":[]}]}
            """.formatted(c));
        var packs=new Boosters(cards);
        expect(packs.number(a.toString())==1 && packs.byNumber(2).id().equals(b.toString()),"旧卡包分配编号失败");
        var templates=new StructureFile(cards);
        var library=templates.load(DeckBook.EMPTY,false);
        expect(templates.number(c)==1 && templates.byNumber(1).equals(c),"预组编号没有独立分配");
        var other=new Boosters(cards);
        packs.delete(a.toString());
        try { other.delete(b.toString()); throw new AssertionError("旧配置覆盖了最新编号"); }
        catch (IllegalArgumentException expected) { expect(other.byNumber(2)!=null,"失败时不应改动编号"); }
        packs.save(new Boosters.Pack(b.toString(),"乙改",10,List.of(10,11)));
        packs=new Boosters(cards);
        expect(packs.byNumber(1)==null && packs.byNumber(2).name().equals("乙改"),"删除、改名或重载引起错发");
        packs.delete(b.toString());
        packs=new Boosters(cards);
        packs.save(new Boosters.Pack(c.toString(),"甲",11,List.of(11)));
        expect(packs.number(c.toString())==3 && packs.byNumber(2)==null,"清空重载后复用了卡包编号");
        var deck=library.find(c).deck();
        templates.save(library.save(new DeckBook.Entry(c,"改名",10,deck),false));
        templates=new StructureFile(cards);
        expect(templates.load(DeckBook.EMPTY,false).find(c).deck().main().size()==2 && templates.number(c)==1,"预组改名后丢失内容或编号");
        templates.save(DeckBook.EMPTY);
        templates=new StructureFile(cards);
        templates.load(DeckBook.EMPTY,false);
        templates.save(DeckBook.EMPTY.save(new DeckBook.Entry(a,"预组甲",10,deck),false));
        expect(templates.byNumber(1)==null && templates.number(a)==2,"重建预组复用了已删除编号");
        try { new RewardNumbers(1,Map.of(a,1,b,1)); throw new AssertionError("接受了重复的任务编号"); }
        catch (IllegalArgumentException expected) { /* never guess which reward to issue */ }
        System.out.println("通过：旧卡包和预组迁移、两套独立编号、改名、写入冲突、清空重载和同名重建");
    }
}
