package com.mcduel.client;

import com.mcduel.card.CardStore;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import java.util.*;

/** Local, read-only layer in a 640 x 360 coordinate system, independent of the prompt owner. */
final class SeatInspector {
    private static final int INK=0xff091423, PANEL=0xff142942, AQUA=0xff65f5df, GOLD=0xffffd477,
            MUTED=0xffacc3dc, WHITE=0xfff0f7ff;
    private static final String[] PILES={"grave","opp_grave","removed","opp_removed","extra","opp_extra","opp_public","opp_check"};
    private static final ResourceLocation BACK=ResourceLocation.fromNamespaceAndPath("mcduel","textures/arena/card_back.png");
    private String zone;
    private int page, selected, scroll, lastCode;
    private boolean open;
    private SeatView.Region menuCard, lastPreview;
    private SeatView.Menu menu;
    private int menuX,menuY,menuWidth,menuScroll;
    private static final int MENU_ROWS=10, ROW_HEIGHT=16;
    private SeatView last=SeatView.EMPTY;
    private List<String> keys=List.of();
    private int wrappedCode;
    private List<net.minecraft.util.FormattedCharSequence> lines=List.of();
    private static String label(String key) {
        return switch(key) {
            case "grave" -> "我方墓地"; case "opp_grave" -> "对方墓地";
            case "removed" -> "我方除外"; case "opp_removed" -> "对方除外";
            case "extra" -> "我方额外"; case "opp_extra" -> "对方表侧额外";
            case "opp_public" -> "对方公开手牌"; case "opp_check" -> "临时查看手牌";
            default -> "超量素材";
        };
    }
    private void sync(SeatView v) {
        if (v==last) return;
        menu=null;
        lastPreview=null;
        if (!open) lastCode=scroll=0;
        var list=new ArrayList<String>();
        for (String k:PILES) if (v.zones().containsKey(k)) list.add(k);
        v.zones().keySet().stream().filter(k->k.startsWith("field:")).sorted().forEach(list::add);
        keys=list;
        // Warm only identities the player can already see, not entire private piles.
        for (var r:v.regions()) if (r.code()>0 && CardStore.hasCard(r.code())) CollectionArt.ensure(r.code());
        if (keys.isEmpty() || !v.zones().containsKey(zone==null?"":zone)) open=false;
        if (open && !Arrays.equals(last.zones().get(zone),v.zones().get(zone))) show(zone);
        last=v;
    }
    private void show(String key) { zone=key; page=selected=scroll=0; open=true; }
    boolean isOpen() { return open; }
    boolean close() { boolean active=open || menu!=null; open=false; menu=null; return active; }
    private int menuRows() { return Math.min(MENU_ROWS,menu.labels().length); }
    private int rowAt(double x,double y) {
        if (x<menuX || x>=menuX+menuWidth || y<menuY || y>=menuY+menuRows()*ROW_HEIGHT) return -1;
        return menuScroll+(int)((y-menuY)/ROW_HEIGHT);
    }
    private void openMenu(SeatView.Region card,SeatView.Menu choices) {
        menu=choices; menuCard=card; menuScroll=0;
        var font=net.minecraft.client.Minecraft.getInstance().font;
        int widest=0;
        for (String label:choices.labels()) widest=Math.max(widest,font.width(label));
        menuWidth=Math.clamp(widest+18,86,204);
        int right=(card.x()+card.w())/2+5;
        menuX=Math.clamp(right+menuWidth<=539?right:card.x()/2-5-menuWidth,159,539-menuWidth);
        int height=ROW_HEIGHT*menuRows();
        menuY=Math.clamp(card.y()/2+(card.h()/2-height)/2,26,348-height);
        com.mcduel.client.vfx.DuelAudio.tap();
    }
    private void drawMenu(GuiGraphics g,Font f,int mx,int my) {
        int bottom=menuY+ROW_HEIGHT*menuRows(), right=menuX+menuWidth;
        g.pose().pushPose(); g.pose().translate(0,0,180);
        g.fill(menuX-2,menuY-2,right+5,bottom+6,0x88030610);
        g.fill(menuX-3,menuY-4,right+3,bottom+4,0xff071324);
        g.renderOutline(menuX-3,menuY-4,menuWidth+6,bottom-menuY+8,0xff699cc6);
        int hover=rowAt(mx,my);
        for (int i=0;i<menuRows();i++) {
            int index=menuScroll+i, y=menuY+i*ROW_HEIGHT;
            boolean hot=index==hover;
            String label=menu.labels()[index];
            int color=label.startsWith("发动")?0xffffe14b:index==menu.viewRow()?GOLD:WHITE;
            g.fill(menuX,y,right,y+ROW_HEIGHT-1,hot?0xff22536e:0xff122a43);
            g.fill(menuX,y,menuX+2,y+ROW_HEIGHT-1,hot?AQUA:0xff426287);
            if (f.width(label)>menuWidth-12) label=f.plainSubstrByWidth(label,menuWidth-12-f.width("…"))+"…";
            g.drawString(f,label,menuX+6,y+4,color,false);
        }
        if (menuScroll>0) g.fill(menuX,menuY-3,right,menuY-1,GOLD);
        if (menuScroll+menuRows()<menu.labels().length) g.fill(menuX,bottom+1,right,bottom+3,GOLD);
        g.pose().popPose();
    }
    private int pages() { return Math.max(1,(last.zones().get(zone).length+9)/10); }
    private boolean turn(int step) {
        int next=Math.clamp(page+step,0,pages()-1);
        if (next==page) return false;
        page=next; selected=page*10; scroll=0;
        return true;
    }
    boolean wheel(double x,double dy) {
        if (dy==0) return open;
        int step=dy<0?1:-1;
        if (menu!=null && menu.labels().length>MENU_ROWS && x>=menuX && x<menuX+menuWidth) {
            int next=Math.clamp(menuScroll+step,0,menu.labels().length-MENU_ROWS);
            if (next!=menuScroll) { menuScroll=next; return true; }
        }
        if (open && x>=152 && turn(step)) return true;
        if (lastCode>0) { scroll=Math.max(0,scroll+step*3); return true; }
        return open;
    }
    private static int cell(double x,double y) {
        if (x<245 || x>=610 || y<65 || y>=301) return -1;
        return (int)((x-245)/73)+5*(int)((y-65)/118);
    }
    boolean click(SeatView v,double x,double y,int button) {
        sync(v);
        if (open) {
            if (button==1 || x<5 || x>=630 || y<22 || y>=345 || (x>=581 && y<52)) { close(); return true; }
            if (x>=158 && x<240 && y>=51) {
                int i=(int)((y-51)/14);
                if (i<keys.size()) show(keys.get(i));
            } else if (y>=310 && y<=338) {
                if (x>=249 && x<325) turn(-1);
                if (x>=538 && x<=614) turn(1);
            } else {
                int index=cell(x,y);
                if (index>=0 && page*10+index<last.zones().get(zone).length) selected=page*10+index;
            }
            return true;
        }
        boolean closing=menu!=null;
        if (menu!=null) {
            int row=rowAt(x,y);
            var previous=menu;
            menu=null;
            if (button!=0) return true;
            if (row>=0) {
                com.mcduel.client.vfx.DuelAudio.tap();
                if (row==previous.viewRow() && v.zones().containsKey(menuCard.key())) show(menuCard.key());
                else McDuelClient.frames().pickMenu(v,previous.start()+row);
                return true;
            }
        }
        if (!keys.isEmpty() && y<17 && x>=462 && x<521) { show(keys.getFirst()); return true; }
        String key=v.inspectAt(2*x,2*y,button);
        if (key!=null) { show(key); return true; }
        if (button==0) {
            var card=v.hit(2*x,2*y);
            var choices=card==null?null:v.menus().get(card.key());
            if (choices!=null && choices.labels().length>0 && v.menuSerial()>0) {
                openMenu(card,choices);
                return true;
            }
        }
        return closing;
    }
    void draw(GuiGraphics g,Font f,SeatView v,int mx,int my) {
        sync(v);
        if (keys.isEmpty() && v.menus().isEmpty() && v.regions().length==0) return;
        if (!keys.isEmpty()) button(g,f,462,1,59,15,"查阅区域",mx>=462 && mx<521 && my<17);
        if (open) { panel(g,f,mx,my); return; }
        for (var r:v.regions()) {
            int x=(r.x()+r.w())/2, y=(r.y()+r.h())/2;
            boolean materials=r.key().startsWith("field:") && v.zones().containsKey(r.key());
            if (materials) {
                // The bottom eight GUI units are reserved for the live ATK/DEF strip.
                g.fill(x-17,y-20,x,y-9,0xff533c18);
                g.drawCenteredString(f,"×"+v.zones().get(r.key()).length,x-9,y-19,GOLD);
            }
        }
        var hit=menu==null?v.hit(mx*2,my*2):menuCard;
        if (hit==null) {
            // Crossing the gap to the left panel must not reset a long effect's
            // scroll position. Never keep a card from an older private frame.
            if (lastPreview!=null && mx>=4 && mx<150 && my>=34 && my<DuelChat.TOP)
                detail(g,f,lastPreview.code(),false,false,lastPreview);
            return;
        }
        lastPreview=hit.code()>0?hit:null;
        int x=hit.x()/2, y=hit.y()/2, w=hit.w()/2, h=hit.h()/2;
        g.fill(x,y,x+w,y+h,0x2469ffef);
        g.renderOutline(x-1,y-1,w+2,h+2,AQUA);
        if (hit.code()>0) detail(g,f,hit.code(),false,false,hit);
        if (menu!=null) { drawMenu(g,f,mx,my); return; }
        if (v.zones().containsKey(hit.key()) && y>=32) {
            String text=(hit.busy()?"右键查看":"点击查看")+label(hit.key());
            int tx=Math.clamp(x+w/2,210,567);
            g.fill(tx-f.width(text)/2-4,y-14,tx+f.width(text)/2+4,y-1,INK);
            g.drawCenteredString(f,text,tx,y-12,AQUA);
        }
    }
    private void panel(GuiGraphics g,Font f,int mx,int my) {
        g.fill(0,17,640,360,0xc4040911);
        g.fill(5,22,630,345,INK);
        g.renderOutline(5,22,625,323,0xff305475);
        g.fill(155,23,629,47,PANEL);
        int[] cards=last.zones().get(zone);
        String title=label(zone);
        if (zone.startsWith("field:")) for (var r:last.regions()) if (r.key().equals(zone) && r.code()>0) { title+=" · "+CardStore.name(r.code()); break; }
        g.drawString(f,f.plainSubstrByWidth(title,245),164,31,WHITE,false);
        g.drawString(f,"共 "+cards.length+" 张   ·   只读",440,31,MUTED,false);
        button(g,f,581,27,41,16,"关闭",mx>=581 && my<=47);
        for (int i=0;i<keys.size();i++) {
            String k=keys.get(i), name=label(k);
            if (k.startsWith("field:")) name=(k.startsWith("field:"+last.seat()+":")?"我方":"对方")+"素材 "+(Integer.parseInt(k.substring(k.lastIndexOf(':')+1))+1);
            int y=51+i*14;
            button(g,f,158,y,81,13,name,k.equals(zone) || (mx>=158 && mx<239 && my>=y && my<y+14));
        }
        page=Math.min(page,pages()-1);
        if (selected>=cards.length) selected=page*10;
        int hovered=cell(mx,my);
        if (hovered>=0 && page*10+hovered<cards.length) selected=page*10+hovered;
        for (int i=0;i<10 && i+page*10<cards.length;i++) {
            int index=i+page*10, raw=cards[index], x=250+i%5*73, y=65+i/5*118;
            int tint=i+page*10==selected?AQUA:0xff345274;
            g.fill(x-2,y-2,x+65,y+108,PANEL);
            picture(g,f,Math.abs(raw),x,y,63,92);
            g.renderOutline(x-2,y-2,67,110,tint);
            String caption=raw==0?"未公开":raw<0?"里侧 · 本人":(index==0 && zone.endsWith("grave")?"顶牌":"#"+(index+1));
            g.drawCenteredString(f,caption,x+31,y+95,raw<0?GOLD:MUTED);
        }
        if (cards.length>0) detail(g,f,Math.abs(cards[selected]),true,cards[selected]<0,null);
        else g.drawCenteredString(f,"没有可查看的卡片",425,168,MUTED);
        button(g,f,249,311,76,19,"上一页",page>0);
        button(g,f,538,311,76,19,"下一页",page+1<pages());
        String hint=pages()>1?"滚轮翻页  ·  ":"";
        g.drawCenteredString(f,(page+1)+" / "+pages()+"    "+hint+"右键返回",430,316,MUTED);
    }
    private void button(GuiGraphics g,Font f,int x,int y,int w,int h,String text,boolean lit) {
        g.fill(x,y,x+w,y+h,lit?0xff205459:0xff172e46);
        if (lit) g.fill(x,y,x+2,y+h,AQUA);
        g.drawCenteredString(f,text,x+w/2,y+(h-9)/2,lit?AQUA:WHITE);
    }
    private void picture(GuiGraphics g,Font f,int id,int x,int y,int w,int h) {
        if (id==0) { g.blit(BACK,x,y,w,h,0f,0f,1,1,1,1); return; }
        boolean known=CardStore.hasCard(id);
        if (known) CollectionArt.ensure(id);
        var art=known?CollectionArt.texture(id):null;
        if (art!=null) {
            int tw=CollectionArt.width(id),th=CollectionArt.height(id);
            g.blit(art,x,y,w,h,0f,0f,tw,th,tw,th);
        } else {
            g.fill(x,y,x+w,y+h,PANEL);
            g.drawCenteredString(f,f.plainSubstrByWidth(known?CardStore.name(id):"未知卡片",w-2),x+w/2,y+h/2-5,MUTED);
        }
    }
    private void detail(GuiGraphics g,Font f,int id,boolean list,boolean privateCard,SeatView.Region region) {
        if (id!=lastCode) { scroll=0; lastCode=id; }
        int shift=list?0:343-DuelChat.TOP;
        g.fill(6,34,150,343-shift,INK);
        int artWidth=list?126:93;
        var token=region==null?null:region.token();
        int[] counters=region==null?null:region.counters();
        if (token!=null && (!CardStore.hasCard(id) || CollectionArt.texture(id)==null))
            g.blit(FieldInfo.TOKEN,78-artWidth/2,37,artWidth,184-shift,0f,0f,1,1,1,1);
        else picture(g,f,id,78-artWidth/2,37,artWidth,184-shift);
        if (id==0) { g.drawCenteredString(f,"里侧卡片 · 未公开",78,231-shift,MUTED); return; }
        // Keep the same scrollable text area below the proportionally smaller art.
        g.pose().pushPose();
        g.pose().translate(0,-shift,0);
        g.drawString(f,f.plainSubstrByWidth(token==null?CardStore.name(id):token.name(),135),11,227,WHITE,false);
        var info=CardStore.snapshot().details.get(id);
        var combat=region==null?null:region.combat();
        int level=region==null?0:region.level();
        boolean monster=combat!=null || info!=null && (info.type()&1)!=0;
        boolean tuner=region!=null?region.tuner():!privateCard && info!=null && (info.type()&0x1000)!=0;
        if (tuner) {
            g.fill(118,238,145,250,0xff09353e);
            g.renderOutline(118,238,27,12,AQUA);
            g.drawCenteredString(f,"调整",131,240,AQUA);
        }
        if (combat!=null) {
            String title=token!=null?FieldInfo.level(token):"当前攻守"+(info==null?"":"  ·  "+info.levelText(level));
            g.drawString(f,f.plainSubstrByWidth(title,tuner?105:135),11,240,GOLD,false);
            var stats=CombatText.format(combat,false);
            var pose=g.pose(); pose.pushPose(); pose.translate(11,252,0);
            pose.scale(Math.min(1f,135f/f.width(stats)),1,1);
            g.drawString(f,stats,0,0,WHITE,false);
            pose.popPose();
        } else if (monster) {
            g.drawString(f,privateCard?"卡面数值  ·  仅本人可见":"卡面数值",11,240,GOLD,false);
            String stats=info.levelText(level)+"  攻 "+(info.attack()<0?"?":info.attack());
            if ((info.type()&0x4000000)==0) stats+="  守 "+(info.defense()<0?"?":info.defense());
            g.drawString(f,f.plainSubstrByWidth(stats,135),11,252,AQUA,false);
        }
        if (wrappedCode!=id) {
            lines=info==null?List.of():f.split(Component.literal(info.description().replace("\r\n","\n").replace('\r','\n')),135);
            wrappedCode=id;
        }
        int rows=monster?7:8;
        if (token!=null) {
            g.drawString(f,f.plainSubstrByWidth(FieldInfo.traits(token),135),11,333-rows*10,AQUA,false);
            rows--;
        }
        if (counters!=null && counters.length>0) {
            g.drawString(f,f.plainSubstrByWidth(FieldInfo.counters(counters),135),11,333-rows*10,FieldInfo.COUNTER_COLOR,false);
            rows--;
        }
        scroll=Math.min(scroll,Math.max(0,lines.size()-rows));
        for (int i=scroll;i<Math.min(lines.size(),scroll+rows);i++) g.drawString(f,lines.get(i),11,333-rows*10+(i-scroll)*10,MUTED,false);
        if (lines.size()>rows) g.drawString(f,list && pages()>1?"在此滚动查看效果":"滚轮查看效果",11,333,AQUA,false);
        g.pose().popPose();
    }
}
