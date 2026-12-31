package com.mcduel.client;

import com.mcduel.card.Boosters;
import com.mcduel.card.CardRules;
import com.mcduel.item.BoosterItem;
import com.mcduel.network.BoosterWire;
import com.mojang.math.Axis;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;
import java.util.*;

/** Only presentation happens after the OPEN acknowledgement. Skipping never sends a second request. */
final class BoosterOpening extends BoosterPanel {
    private enum Stage { CHOOSE, TEAR, STACK, SUMMARY }
    private Stage stage=Stage.CHOOSE;
    private record Card(int id,int tier) {}
    private final List<Card> drawn=new ArrayList<>(),sorted=new ArrayList<>();
    private final Map<String,Integer> inventory=new LinkedHashMap<>();
    private final int[] counts=new int[3];
    private final Page page=new Page();
    private String id,packName="";
    private int misses,offset,maxOffset,index,sealX,sealY,sealW,drag,cover,tearShift;
    private float progress;
    private boolean skip;
    private long started;
    BoosterOpening(String id,int dry) { super("开启卡包"); this.id=id; misses=dry; }
    @Override protected void init() { scan(); drag=0; progress=0; }
    @Override public void tick() { if (stage==Stage.CHOOSE && !waiting) scan(); }
    private void scan() {
        inventory.clear(); var inv=minecraft.player.getInventory();
        for (int i=0;i<inv.getContainerSize();i++) {
            var stack=inv.getItem(i); String key=BoosterItem.id(stack);
            if (BoosterClient.packs.containsKey(key)) inventory.merge(key,stack.getCount(),Integer::sum);
        }
        if (!inventory.containsKey(id) && !inventory.isEmpty()) select(inventory.keySet().iterator().next());
    }
    private void select(String key) { id=key; status=""; amount=1; drag=0; progress=0; }
    private void open(boolean instant) {
        if (waiting || stage!=Stage.CHOOSE || inventory.getOrDefault(id,0)<amount) return;
        var h=BoosterClient.packs.get(id);
        if (h==null || !h.problem().isEmpty()) return;
        tearShift=sealX+sealW/2-width/2;
        cover=h.cover(); packName=h.name(); skip=instant; drag=0; progress=0;
        request(BoosterWire.OPEN,id,amount);
    }
    @Override void receive(BoosterWire.Reply msg) {
        waiting=false;
        if (msg.action()!=BoosterWire.OPEN) { status=msg.message(); return; }
        misses=msg.misses(); drawn.clear(); sorted.clear(); Arrays.fill(counts,0);
        for (int i=0;i+1<msg.data().length;i+=2) {
            var card=new Card(msg.data()[i],msg.data()[i+1]);
            drawn.add(card); counts[card.tier]++;
        }
        sorted.addAll(drawn); sorted.sort(Comparator.comparingInt(Card::tier).reversed());
        page.index=0; index=-1; started=Util.getMillis(); stage=Stage.TEAR;
        if (skip) summary();
        else minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BOOK_PAGE_TURN,.65f));
    }
    private void summary() {
        stage=Stage.SUMMARY; clearTargets(); scan(); started=Util.getMillis();
        if (counts[2]>0) minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.AMETHYST_BLOCK_CHIME,1.1f));
    }
    private void next() {
        if (index+1>=drawn.size()) { summary(); return; }
        index++; started=Util.getMillis();
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BOOK_PAGE_TURN,1.15f));
        if (drawn.get(index).tier==2) minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.PLAYER_LEVELUP,1.45f,.45f));
    }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        begin(g,x,y,dt,636,432); hover="";
        g.fillGradient(left+1,top+26,right-1,bottom-1,0xff132641,0xff070d1e);
        long elapsed=Util.getMillis()-started;
        if (stage==Stage.TEAR && elapsed>=540) stage=Stage.STACK;
        if (stage==Stage.CHOOSE) choose(g);
        else if (stage==Stage.SUMMARY) results(g);
        else {
            text(g,fit(packName,right-left-170),left+9,top+9,GOLD);
            center(g,Math.max(0,index+1)+" / "+drawn.size(),right-113,top+9,WHITE);
            button(g,right-73,top+5,65,17,"跳过动画",false,this::summary);
            int cx=width/2,cy=height/2;
            if (stage==Stage.TEAR) tear(g,cx,cy,elapsed/540f);
            else stack(g,cx,cy,elapsed);
        }
        if (waiting) waitOverlay(g);
    }
    private void choose(GuiGraphics g) {
        text(g,"开启卡包",left+9,top+9,WHITE);
        text(g,"本存档 · 最多再开 "+(10-misses)+" 包必出 UR",left+65,top+9,GOLD);
        button(g,right-46,top+5,39,17,"关闭",false,this::onClose);
        var h=BoosterClient.packs.get(id);
        sealW=0;
        if (inventory.isEmpty() || h==null) { center(g,"背包里没有可开启的卡包",width/2,height/2,SOFT); return; }
        int rail=inventory.size()>1?Math.clamp((right-left)/4,88,145):0;
        if (rail>0) rail(g,rail);
        int cx=(left+rail+right)/2,available=right-left-rail;
        int ph=bottom-top-107,pw=Math.round(ph*760f/1500),px=cx-pw/2,py=top+47;
        aura(g,cx,py+ph/2,ph,false,0);
        center(g,fit(h.name()+"   ×"+inventory.get(id),available-10),cx,top+33,WHITE);
        BoosterRenderer.front(g,h.cover(),px,py,pw,ph);
        boolean ok=h.problem().isEmpty();
        if (ok) {
            sealX=px; sealY=py+Math.round(ph*.083f); sealW=pw;
            int end=sealX+pw;
            g.fill(px-12,sealY-2,end+13,sealY+3,0x99061928);
            for (int j=px-10;j<end+10;j+=9) g.fill(j,sealY-1,j+5,sealY+1,0xffc4ff69);
            int tip=drag<0?end-(int)(progress*pw):px+(int)(progress*pw);
            if (drag!=0) g.fill(drag<0?tip:px,sealY-1,drag<0?end:tip,sealY+1,WHITE);
            else tip=px+(int)((Util.getMillis()%1450)/1450f*pw);
            star(g,tip,sealY,4,WHITE);
            center(g,">",px-17,sealY-4,0xffc4ff69); center(g,"<",end+17,sealY-4,0xffc4ff69);
        }
        int max=Math.min(Boosters.MAX_BATCH,inventory.get(id));
        quantity(g,cx-96-(max>=100?12:0),bottom-27,max);
        button(g,cx+28,bottom-27,69,17,"开包并跳过",false,ok?()->open(true):null);
        String hint=!status.isEmpty()?status:!ok?h.problem():"按住左键沿虚线横划   ·   "+amount+" 包 / "+(amount*5)+" 张";
        center(g,fit(hint,available-6),cx,bottom-46,!ok || !status.isEmpty()?GOLD:CYAN);
        if (available>390) {
            int ax=left+rail+14,ay=py+ph/2-36;
            text(g,"单卡基础概率",ax,ay,SOFT);
            for (int i=0;i<3;i++) text(g,new String[]{"R    90%","SR   7.5%","UR   2.5%"}[i],ax,ay+18+i*16,CardBadges.color(i));
        }
    }
    private void rail(GuiGraphics g,int w) {
        int x=left+6; box(g,x,top+32,left+w,bottom-6,EDGE,INK);
        center(g,"持有  /  "+inventory.size()+" 种",left+w/2+3,top+40,SOFT);
        int rows=Math.max(1,(bottom-top-83)/39); maxOffset=Math.max(0,inventory.size()-rows);
        offset=Math.clamp(offset,0,maxOffset);
        int row=-offset;
        for (var e:inventory.entrySet()) {
            if (row>=rows) break;
            if (row>=0) {
                String key=e.getKey(); int y=top+55+39*row; var h=BoosterClient.packs.get(key);
                if (h==null) continue;
                boolean active=key.equals(id);
                box(g,x+3,y,left+w-3,y+36,active?CYAN:EDGE,active?0xff19445e:PANEL);
                BoosterRenderer.front(g,h.cover(),x+6,y+3,15,30);
                text(g,fit(h.name(),w-39),x+25,y+7,WHITE);
                text(g,"×"+e.getValue(),x+25,y+21,GOLD);
                hit(x+3,y,w-12,36,()->select(key));
            }
            row++;
        }
        if (maxOffset>0) center(g,"滚轮切换",left+w/2+3,bottom-20,CYAN);
    }
    private void tear(GuiGraphics g,int cx,int cy,float t) {
        cx+=Math.round(tearShift*(1-t)*(1-t));
        int h=bottom-top-107,w=Math.round(h*760f/1500),x=cx-w/2,y=top+47,cut=Math.round(h*.083f);
        aura(g,cx,cy,h,false,t);
        if (t>.18f) {
            int ch=(int)(h*Math.min(1,(t-.18f)*2.4f));
            if (ch>1) back(g,cx,cy,ch*59/86,ch);
        }
        int tx=x+(int)(w*t*t),ty=y-(int)(h*t*.45f);
        if (ty+cut>top+26) {
            g.enableScissor(tx,Math.max(ty,top+26),tx+w,ty+cut);
            BoosterRenderer.front(g,cover,tx,ty,w,h); g.disableScissor();
        }
        int by=y+(int)(t*t*h*1.5);
        if (by+cut<bottom-2) {
            g.enableScissor(x,by+cut,x+w,bottom-2); BoosterRenderer.front(g,cover,x,by,w,h); g.disableScissor();
        }
        if (t<.42f) {
            int s=(int)(w*(.6+t)); g.fill(cx-s,y+cut-1,cx+s,y+cut+1,WHITE);
            star(g,cx,y+cut,6,GOLD);
        }
    }
    private void back(GuiGraphics g,int cx,int cy,int w,int h) {
        g.blit(BACK,cx-w/2,cy-h/2,w,h,0f,0f,1,1,1,1);
    }
    private void stack(GuiGraphics g,int cx,int cy,long elapsed) {
        Card card=index<0?null:drawn.get(index);
        boolean ur=card!=null && card.tier==2;
        float flip=card==null?0:Math.min(1,elapsed/245f);
        int h=bottom-top-92,w=h*59/86;
        aura(g,cx,cy,h,ur && flip>.46f,elapsed/1000f);
        for (int i=Math.min(4,drawn.size()-Math.max(index,0)-1);i>=1;i--) back(g,cx+i*2,cy-i*2,w,h);
        int fw=Math.max(1,Math.round(w*Math.abs((float)Math.cos(flip*Math.PI))));
        if (card==null || flip<.5f) back(g,cx,cy,fw,h);
        else {
            int x=cx-fw/2,y=cy-h/2,tint=CardBadges.color(card.tier);
            g.renderOutline(x-2,y-2,fw+4,h+4,tint);
            picture(g,card.id,x,y,fw,h);
            if (ur && elapsed<1100) {
                int shine=x+(int)((elapsed-120)*fw/940);
                g.fill(Math.max(x,shine-fw/10),y,Math.min(x+fw,shine+fw/10),y+h,0x55fff7c2);
                star(g,shine,y+4,5,WHITE);
            }
            center(g,fit(CardRules.RARITIES.get(card.tier)+"   "+cardName(card.id),right-left-24),cx,bottom-35,tint);
            hit(x,y,fw,h,1,()->inspect(card.id));
        }
        if (index+1<drawn.size()) CollectionArt.HELD.texture(drawn.get(index+1).id);
        String label=index<0?"点击翻开第一张":index+1==drawn.size()?"点击查看全部收获":"点击翻开下一张   ·   右键查看详情";
        center(g,label,cx,bottom-18,SOFT);
        hit(left,top+26,right-left,bottom-top-26,this::next);
    }
    private void star(GuiGraphics g,int x,int y,int r,int color) {
        g.fill(x-r,y,x+r+1,y+1,color); g.fill(x,y-r,x+1,y+r+1,color);
        if (r>=4) g.fill(x-1,y-1,x+2,y+2,color);
    }
    private void aura(GuiGraphics g,int cx,int cy,int h,boolean ur,float age) {
        double time=(Util.getMillis()%60000)*.001;
        g.enableScissor(left+1,top+27,right-1,bottom-1);
        for (int i=0;i<(ur?36:18);i++) {
            double a=i*2.39996+time*.22;
            int radius=(int)(h*(.35+.28*((i*31%19)/19.0)));
            int sx=cx+(int)(Math.cos(a)*radius),sy=cy+(int)(Math.sin(a)*radius);
            if (ur) {
                int tint=switch(i%4) { case 0->0x55ffc655; case 1->0x42ffeaba; case 2->0x4065efff; default->0x44c594ff; };
                var pose=g.pose(); pose.pushPose(); pose.translate(cx,cy,0); pose.mulPose(Axis.ZP.rotation((float)a));
                g.fill(h/5,-1,radius+(int)(h*.3*Math.max(0,1-age)),1+i%4,tint); pose.popPose();
            }
            if (sy>top+31 && sy<bottom-44) star(g,sx,sy,1+(int)((1+Math.sin(time*3+i))*(ur?2:1)),ur?(i%2==0?GOLD:WHITE):0x8a78dbe8);
        }
        g.disableScissor();
    }
    private void results(GuiGraphics g) {
        text(g,"已加入收藏  /  "+drawn.size()+" 张",left+8,top+9,WHITE);
        button(g,right-117,top+5,61,17,"继续开包",true,inventory.isEmpty()?null:()->{stage=Stage.CHOOSE; status=""; scan();});
        button(g,right-51,top+5,43,17,"完成",false,this::onClose);
        int cx=width/2;
        for (int i=0;i<3;i++) center(g,CardRules.RARITIES.get(i)+"  ×"+counts[i],cx+(1-i)*77,top+34,CardBadges.color(i));
        int width=right-left-14,height=bottom-top-92;
        // Fit a ten-pack opening into a single spread when the screen permits it.
        int cols=Math.max(1,width/44),rows=Math.max(1,height/62);
        if (sorted.size()<=50 && width>=320 && height>=190) {
            int need=Math.min(50,sorted.size());
            if (cols*rows<need) {
                cols=Math.max(cols,Math.min(10,width/32)); rows=Math.max(rows,Math.min(Math.ceilDiv(need,cols),height/43));
            }
        }
        int cw=width/cols,ch=height/rows;
        int ah=Math.min(ch-7,(cw-7)*86/59),aw=ah*59/86,cap=cols*rows,start=page.start(sorted.size(),cap);
        for (int i=0;i<cap && start+i<sorted.size();i++) {
            var c=sorted.get(start+i); int x=left+7+i%cols*cw+(cw-aw)/2,y=top+48+i/cols*ch+(ch-ah)/2;
            boolean over=inside(x,y,aw,ah);
            g.renderOutline(x-2,y-2,aw+4,ah+4,over?WHITE:CardBadges.color(c.tier));
            picture(g,c.id,x,y,aw,ah);
            CardBadges.draw(g,font,x,y,aw,ah,RuleClient.limit(c.id),c.tier);
            if (c.tier==2) star(g,x+aw-2,y+1,3+(int)(2*Math.sin(Util.getMillis()*.005+i)),GOLD);
            if (over) hover=cardName(c.id)+"  ·  #"+c.id;
            hit(x,y,aw,ah,()->inspect(c.id)); hit(x,y,aw,ah,1,()->inspect(c.id));
        }
        center(g,fit(hover.isEmpty()?"点击卡片查看详情   ·   最多再开 "+(10-misses)+" 包必出 UR":hover,width),cx,bottom-37,SOFT);
        page.draw(this,g,cx,bottom-22);
    }
    @Override public boolean mouseClicked(double x,double y,int b) {
        if (waiting) return true;
        if (b==0 && stage==Stage.CHOOSE && sealW>0 && Math.abs(y-sealY)<=10 && x>=sealX-24 && x<=sealX+sealW+24) {
            drag=x<sealX+sealW*.5?1:-1; progress=0; return true;
        }
        return super.mouseClicked(x,y,b);
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
        if (drag==0 || button!=0) return super.mouseDragged(x,y,button,dx,dy);
        if (Math.abs(y-sealY)>Math.max(14,sealW*.17) || sealW==0) { drag=0;progress=0;return true; }
        progress=Math.clamp((float)((drag>0?x-sealX:sealX+sealW-x)/sealW),0f,1f);
        if (progress>=.94f) open(false);
        return true;
    }
    @Override public boolean mouseReleased(double x,double y,int button) {
        drag=0;progress=0;return super.mouseReleased(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if (waiting || dy==0) return true;
        int step=dy<0?1:-1;
        if (stage==Stage.CHOOSE) offset=Math.clamp(offset+step,0,maxOffset);
        if (stage==Stage.SUMMARY) page.turn(step);
        clearTargets(); return true;
    }
}
