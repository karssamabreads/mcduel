package com.mcduel.client.vfx;

import com.mcduel.world.Board;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

final class DuelDisplayCheck {
    private static void check(boolean ok,String message) { if (!ok) throw new AssertionError(message); }
    static void run() throws Exception {
        var field=new FieldCards();
        var chain=new Board.Link[]{new Board.Link(1,7,42,0,0,"","pending",false)};
        var face=new Board.Card(7,42,false,false);
        var activated=new Board.Event[]{new Board.Event("CHAINING",7,-1,42,1)};
        field.update(new Board.State(new int[]{8000,8000},1,0,"",-1,1,new Board.Card[]{face},activated,chain,null,null),12);
        check(field.at(7,12)==face && field.activating(7,12),"发动卡应留在实际占用的格子");
        var removed=new Board.State(new int[]{8000,8000},1,0,"",-1,1,new Board.Card[0],
                new Board.Event[]{new Board.Event("CHAIN_SOLVED",-1,-1,0,2)},chain,
                new Board.Piles[]{new Board.Piles(30,1,1,42),new Board.Piles(30,1,0,0)},null);
        for (var state:new Board.State[]{removed,removed.resting()}) {
            field.update(state,13);
            check(field.at(7,13)==null && !field.activating(7,13) && state.links()[0].code()==42,
                    "C2 破坏 C1 后只能保留效果记录，不能重画卡片");
        }
        var replacement=new Board.Card(7,0,true,false);
        field.update(new Board.State(null,1,0,"",-1,1,new Board.Card[]{replacement},activated,chain,null,null),14);
        check(field.at(7,14)==replacement && !field.matches(7,42),"旧连锁不能覆盖新盖卡");
        var samples=new ArrayList<Object>();
        for (int viewer=0;viewer<=1;viewer++) {
            var page=Board.JSON.fromJson("""
                    {"number":1,"total":1,"durationMs":890,"drawn":2,
                     "cards":[{"owner":0,"recipient":0,"code":0,"route":"DRAW"}]}
                    """,Board.Reveal.class);
            var fx=new DeckRevealVfx(page,0);
            check(fx.drawFlight(40,1)==null && fx.drawFlight(450,1)!=null && fx.drawFlight(890,1)==null,"多抽错时或收尾错误");
            for (int ms:new int[]{115,405,665}) {
                var frame=new ArrayList<Object>();
                fx.paint(new DeckRevealVfx.Canvas() {
                    public void box(int x,int y,int w,int h,int color) { frame.add(new Object[]{"box",x,y,w,h,color}); }
                    public void text(String text,int x,int y,int width,int color) { frame.add(new Object[]{"text",text,x,y,width,color}); }
                    public void card(int id,double x,double y,double w,double h,int color) {
                        check(id==0 && w>0 && h>0 && x>155 && x<545 && y>0 && y<360,"抽牌只能展示卡背并留在画面内");
                        frame.add(new Object[]{"card",x,y,w,h,color});
                    }
                },viewer,id->{ throw new AssertionError("抽牌不得查询牌面"); },ms);
                check(frame.size()==6,"双抽应有两张卡和完整的张数提示");
                samples.add(frame);
            }
        }
        var dst=Files.createDirectories(Path.of("build/review"));
        Files.writeString(dst.resolve("draw-check.json"),Board.JSON.toJson(samples));
        System.out.println("通过：抽牌动画双向轨迹、卡背保护、连锁移除与替换");
    }
}
