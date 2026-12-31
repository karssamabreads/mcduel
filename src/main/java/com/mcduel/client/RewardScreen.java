package com.mcduel.client;

import com.mcduel.item.RewardItem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import java.util.UUID;

/** Read-only view of a saved definition. Previewing a reward never issues an item. */
final class RewardScreen extends TerminalPanel {
    private final UUID id;
    private final int number;
    private final String name;
    private RewardItem type;
    private enum Format {
        COMPONENTS("FTB 直贴"), CUSTOM("自定义标签"), STACK("完整物品 NBT");
        final String label;
        Format(String label) { this.label=label; }
    }
    private Format format=Format.COMPONENTS;
    private String components,custom,stackTag,command,template,feedback="";

    private com.mcduel.card.DeckBook.Entry recipe;
    RewardScreen(Screen parent,com.mcduel.card.DeckBook.Entry recipe,int number) {
        this(parent,recipe.id(),number,recipe.name(),RewardItem.STRUCTURE);
        this.recipe=recipe;
    }
    RewardScreen(Screen parent,UUID id,int number,String name,RewardItem type) {
        super("任务奖励",parent);
        this.id=id; this.number=number; this.name=name; this.type=type;
    }
    @Override protected void init() { select(type); }
    private void select(RewardItem item) {
        type=item; feedback="";
        var stack=item.create(id,1);
        var registries=minecraft.level.registryAccess();
        template=stack.getItem().getDescription().getString();
        components=RewardItem.componentTag(stack,registries);
        custom=RewardItem.customTag(stack);
        stackTag=stack.save(registries).toString();
        command="/mcduel "+item.command+" "+number+" @s";
    }
    private void copy(String label,String value) {
        minecraft.keyboardHandler.setClipboard(value);
        feedback="已复制"+label;
    }
    private void tab(GuiGraphics g,int x,int w,Format choice) {
        button(g,x,top+83,w,17,choice.label,format==choice,()->{format=choice;feedback="";});
    }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        begin(g,x,y,dt,428,226);
        int a=left+10,b=right-10;
        text(g,fit("任务奖励  /  "+name,b-a-48),a,top+9,WHITE);
        button(g,b-40,top+5,40,17,"返回",false,this::onClose);
        text(g,"编号  "+number,a,top+37,GOLD);
        button(g,a+94,top+32,54,18,"复制编号",false,()->copy("编号",Integer.toString(number)));
        if (type==RewardItem.STRUCTURE) button(g,b-83,top+32,83,18,"查看预组卡片",true,
                recipe==null?null:()->minecraft.setScreen(new StructurePreview(this,recipe)));
        else {
            button(g,b-99,top+32,47,18,"卡包",type==RewardItem.PACK,()->select(RewardItem.PACK));
            button(g,b-47,top+32,47,18,"卡盒",type==RewardItem.BOX,()->select(RewardItem.BOX));
        }
        box(g,a,top+56,b-65,top+75,EDGE,PANEL);
        text(g,command,a+5,top+62,CYAN);
        button(g,b-60,top+56,60,19,"复制指令",true,()->copy(type.label+"发奖指令",command));
        tab(g,a,60,Format.COMPONENTS);
        tab(g,a+64,64,Format.CUSTOM);
        tab(g,a+132,82,Format.STACK);
        String value=switch (format) {
            case COMPONENTS -> components;
            case CUSTOM -> custom;
            case STACK -> stackTag;
        };
        button(g,b-60,top+83,60,17,"复制标签",true,()->copy(type.label+" · "+format.label,value));
        box(g,a,top+103,b,top+188,EDGE,0xff07111e);
        String rest=value;
        for (int row=0;!rest.isEmpty() && row<7;row++) {
            String line=row==6?fit(rest,b-a-12):font.plainSubstrByWidth(rest,b-a-12);
            text(g,line,a+6,top+109+row*11,WHITE);
            rest=rest.substring(line.length());
        }
        String hint=switch (format) {
            case COMPONENTS -> "FTB 任务：先选「"+template+"」，在 NBT 框全选后粘贴。";
            case CUSTOM -> "仅用于单独填写 minecraft:custom_data 的输入框。";
            case STACK -> "含物品 ID 和数量，用于要求完整物品数据的输入框。";
        };
        center(g,fit(hint,b-a),width/2,top+194,CYAN);
        String help="@s 指执行玩家，可换成玩家名或 @a，末尾可加数量。";
        if (inside(a,top+32,148,18))
            help=type==RewardItem.STRUCTURE?"预组独立编号，改名后编号不变。":"卡包与卡盒共用编号，请在任务中选择对应的物品。";
        center(g,feedback.isEmpty()?help:feedback,width/2,top+209,feedback.isEmpty()?SOFT:GOLD);
    }
}
