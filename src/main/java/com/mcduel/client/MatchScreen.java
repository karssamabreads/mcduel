package com.mcduel.client;

import com.mcduel.network.DuelWire;
import com.mcduel.world.MatchSeries;
import com.mcduel.client.vfx.WorldArenaVfx;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import static com.mcduel.world.MatchSeries.*;

/** Private, table-specific controls. There is no client-side authority over scores or card identities. */
final class MatchScreen extends TerminalPanel {
    private final UUID match;
    private View v;
    private int tab,mainPage,sidePage,mainPages,sidePages,split;
    private int outgoing=-1,incoming=-1;
    private com.mcduel.card.CardFilter filter=new com.mcduel.card.CardFilter();
    private CardFilterDialog dialog;
    private boolean sent;
    private String hovered;
    private final Set<Integer> previews=new HashSet<>();
    MatchScreen(UUID match,View view) {
        super("决斗赛制",null);
        this.match=match; v=view;
    }
    void update(View next) {
        if (next.stage()!=v.stage()) { mainPage=sidePage=tab=0; outgoing=incoming=-1; dialog=null; clearTargets(); }
        if (next.revision()!=v.revision()) sent=false;
        v=next;
    }
    private void pick(int choice) {
        if (sent && choice!=EXIT) return;
        sent=true;
        PacketDistributor.sendToServer(new DuelWire.Input(match,DuelWire.SERIES_PICK,choice,v.revision()));
    }
    private void leave(GuiGraphics g,int x,int y,int w) {
        button(g,x,y,w,19,"离开决斗",false,()->pick(EXIT));
    }
    private void option(GuiGraphics g,int x,int y,int w,String text,boolean highlight,int value,boolean enabled) {
        button(g,x,y,w,19,text,highlight,enabled && !sent?()->pick(value):null);
    }
    private static String format(int choice) {
        return switch(choice) { case 1 -> "单局 BO1"; case 3 -> "OCG BO3"; default -> "尚未选择"; };
    }
    private String result(int winner) { return winner==2?"平局":winner==v.seat()?"你赢了！":"对手获胜"; }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        boolean siding=v.stage()==Stage.SIDE;
        begin(g,x,y,dt,siding?590:330,siding?392:191);
        int cx=width/2,cy=top+45,by=bottom-39;
        String title=switch(v.stage()) {
            case FORMAT -> "选择对局形式";
            case ORDER -> "选择先后攻";
            case START -> "正在准备牌桌";
            case RESULT -> v.champion()<0?"本局结束":"对局结束";
            case SIDE -> "局间换备";
            default -> "决斗";
        };
        text(g,title,left+10,top+9,WHITE);
        String score=v.bestOf()==0?"MCDUEL":"BO"+v.bestOf()+"    第 "+v.game()+" 局    "+v.wins()+" : "+v.losses();
        text(g,score,right-10-font.width(score),top+9,CYAN);
        if (siding) {
            side(g);
            if (dialog!=null) {
                clearTargets();g.fill(0,0,width,height,0xd0030914);dialog.render(g,width,height,x,y,dt);
            }
            return;
        }
        if (v.stage()==Stage.RESULT) {
            boolean done=v.champion()>=0;
            int winner=done?v.champion():v.winner();
            g.pose().pushPose(); g.pose().translate(cx,cy,0); g.pose().scale(1.8f,1.8f,1);
            center(g,result(winner),0,0,winner==v.seat()?GOLD:WHITE); g.pose().popPose();
            center(g,v.bestOf()==1?"单局决斗  ·  BO1":"本局："+result(v.winner())+"     比分  "+v.wins()+" : "+v.losses()+"  （我方 : 对方）",cx,cy+25,CYAN);
            String next=done?(v.bestOf()==3?"再来一场 BO3":"再来一局"):"进入换备";
            center(g,v.choice()>0?"已确认，等待对方…":v.otherChoice()>0?"对方已确认，等待你的选择":done?"双方确认后，将用原始卡组重新开始 BO"+v.bestOf():"双方确认后可用副卡组换备",cx,by-19,SOFT);
            leave(g,cx-126,by,120);
            option(g,cx+6,by,120,v.choice()>0?"等待对方":next,true,CONFIRM,v.choice()==0);
            WorldArenaVfx.life(match,(pop,row,t)->{
                if (pop.alpha(t)>5) center(g,(pop.side()==v.seat()?"我方":"对方")+pop.cause()+"  "+pop.number(),
                        cx+(pop.side()==v.seat()?-70:70),cy+40+row*12,(pop.alpha(t)<<24)|(pop.tint()&0xffffff));
            });
            return;
        }
        switch(v.stage()) {
            case FORMAT -> {
                option(g,cx-137,cy,129,"单局  BO1",v.choice()==1,1,true);
                option(g,cx+8,cy,129,"OCG  BO3",v.choice()==3,3,true);
                center(g,"一局定胜负",cx-72,cy+27,SOFT);
                center(g,"三局两胜  /  局间换备",cx+72,cy+27,SOFT);
                box(g,cx-137,cy+43,cx+137,cy+65,EDGE,PANEL);
                g.fill(cx,cy+48,cx+1,cy+60,EDGE);
                center(g,"我方："+format(v.choice()),cx-69,cy+50,v.choice()==0?SOFT:CYAN);
                center(g,"对方："+format(v.otherChoice()),cx+69,cy+50,v.otherChoice()==0?SOFT:GOLD);
                boolean disagree=v.choice()!=0 && v.otherChoice()!=0 && v.choice()!=v.otherChoice();
                center(g,disagree?"赛制不同，任一方都可以改选":"双方选好相同赛制后，掷骰决定先后攻",cx,cy+72,disagree?GOLD:WHITE);
            }
            case ORDER -> {
                boolean mine=v.chooser()==v.seat();
                center(g,v.notice(),cx,cy,GOLD);
                center(g,mine?"请选择本局的出场顺序":"等待对方选择先后攻…",cx,cy+21,WHITE);
                if (mine) {
                    option(g,cx-105,cy+43,98,"我先攻",true,1,true);
                    option(g,cx+7,cy+43,98,"我后攻",false,2,true);
                }
            }
            case START -> center(g,"双方已确认，正在核对新一局的卡组…",cx,cy+20,WHITE);
            default -> { }
        }
        center(g,"对方额外卡组 "+v.theirExtra()+" 张   /   副卡组 "+v.theirSide()+" 张",cx,by-16,SOFT);
        leave(g,cx-48,by,96);
    }
    private void side(GuiGraphics g) {
        hovered=null;
        split=left+(right-left)*62/100;
        var d=v.deck();
        int y=top+32;
        button(g,left+7,y,78,16,"主卡组 "+d.main().size(),tab==0,()->{tab=0;mainPage=0;});
        button(g,left+90,y,78,16,"额外 "+d.extra().size(),tab==1,()->{tab=1;mainPage=0;});
        text(g,"副卡组 "+d.side().size(),split+5,y+4,GOLD);
        button(g,right-60,y,54,16,filter.count()==0?"筛选":"筛选 "+filter.count(),filter.count()>0,()->{
            dialog=new CardFilterDialog(font,filter,next->{filter=next;mainPage=sidePage=0;outgoing=incoming=-1;dialog=null;},()->dialog=null);
        });
        g.fill(split,y,split+1,bottom-60,EDGE);
        mainPages=grid(g,left+6,split-4,tab,mainPage);
        sidePages=grid(g,split+4,right-6,2,sidePage);
        mainPage=Math.min(mainPage,mainPages-1); sidePage=Math.min(sidePage,sidePages-1);
        String status=v.choice()>0?"已确认换备，等待对方…":v.notice().isEmpty()?"从两边各点一张交换，可用滚轮翻页":v.notice();
        center(g,fit(hovered==null?status:hovered,right-left-20),width/2,bottom-52,hovered!=null?WHITE:GOLD);
        leave(g,left+8,bottom-31,72);
        option(g,right-181,bottom-31,76,"还原",false,RESET,v.choice()==0);
        option(g,right-99,bottom-31,91,v.choice()==0?"确认换备":"等待对方",true,CONFIRM,v.choice()==0);
    }
    private int grid(GuiGraphics g,int l,int r,int zone,int page) {
        var cards=v.deck().zone(zone);
        int y=top+54,avail=bottom-73-y,cols=zone==2?4:7;
        int rows=Math.max(2,avail/49),per=rows*cols,cell=(r-l)/cols;
        var indices=new java.util.ArrayList<Integer>();
        for (int i=0;i<cards.size();i++) {
            int id=cards.get(i);var info=com.mcduel.card.CardStore.snapshot().details.get(id);
            if (filter.accepts(RuleClient.limit(id),RuleClient.rarity(id)) && filter.matches(info==null?0:info.type(),info)) indices.add(i);
        }
        int pages=Math.max(1,(indices.size()+per-1)/per);
        int step=avail/rows,aw=Math.min(cell-4,(step-4)*50/72),ah=aw*72/50;
        for (int i=0;i<per && page*per+i<indices.size();i++) {
            int index=indices.get(page*per+i),id=cards.get(index);
            int x=l+i%cols*cell+(cell-aw)/2,ty=y+i/cols*step+(step-ah)/2;
            boolean hover=inside(x,ty,aw,ah);
            boolean chosen=zone==2?incoming==index:outgoing==zone*60+index;
            if (hover) {
                var info=com.mcduel.card.CardStore.snapshot().details.get(id);
                String stars=info==null?"":info.levelText(0);
                hovered=CardNames.name(id)+(stars.isEmpty()?"":"  ·  "+stars)+"  #"+id;
            }
            box(g,x-2,ty-2,x+aw+2,ty+ah+2,chosen?GOLD:hover?CYAN:EDGE,chosen?GOLD:PANEL);
            CollectionArt.ensurePreview(id); previews.add(id);
            var tex=CollectionArt.texture(id);
            if (tex!=null) {
                int w=CollectionArt.width(id),h=CollectionArt.height(id);
                g.blit(tex,x,ty,aw,ah,0,0,w,h,w,h);
            } else center(g,fit(CardNames.name(id),aw),x+aw/2,ty+ah/2-4,SOFT);
            CardBadges.draw(g,font,id,x,ty,aw,ah);
            if (v.choice()==0 && !sent) hit(x,ty,aw,ah,()->{
                if (zone==2) incoming=incoming==index?-1:index;
                else outgoing=outgoing==zone*60+index?-1:zone*60+index;
                if (incoming>=0 && outgoing>=0) { pick(SWAP+outgoing*16+incoming); outgoing=incoming=-1; }
            });
        }
        if (indices.isEmpty()) center(g,cards.isEmpty()?"没有卡片":"无匹配卡片",(l+r)/2,y+avail/2,SOFT);
        center(g,(Math.min(page+1,pages))+" / "+pages,(l+r)/2,bottom-71,SOFT);
        return pages;
    }
    @Override public boolean mouseClicked(double x,double y,int b) {
        return dialog!=null?dialog.click(x,y,b):super.mouseClicked(x,y,b);
    }
    @Override public boolean keyPressed(int key,int scan,int mods) {
        return dialog!=null?dialog.key(key,scan,mods):super.keyPressed(key,scan,mods);
    }
    @Override public boolean charTyped(char c,int mods) {
        return dialog!=null?dialog.typed(c,mods):super.charTyped(c,mods);
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if (dialog!=null) return dialog.scroll(dy);
        if (v.stage()!=Stage.SIDE || dy==0) return false;
        int d=dy<0?1:-1;
        if (x<split) mainPage=Math.clamp(mainPage+d,0,Math.max(0,mainPages-1));
        else sidePage=Math.clamp(sidePage+d,0,Math.max(0,sidePages-1));
        return true;
    }
    @Override public void removed() { previews.forEach(CollectionArt::releasePreview); previews.clear(); }
}
