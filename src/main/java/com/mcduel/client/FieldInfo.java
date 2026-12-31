package com.mcduel.client;

import com.mcduel.card.CardFilter;
import com.mcduel.world.Board;
import net.minecraft.resources.ResourceLocation;
import java.util.StringJoiner;

/** Only used for verified, face-up cards. No synthetic entries in the collection. */
public final class FieldInfo {
    public static final ResourceLocation TOKEN = ResourceLocation.fromNamespaceAndPath("mcduel", "textures/arena/token.png");
    public static final int COUNTER_COLOR = 0xffdfafff;

    public static String counters(int[] values) {
        var text=new StringJoiner(" / ");
        for (int value:values) text.add(Integer.toString(value));
        return "指示物  "+text;
    }
    private static String labels(int bits,String[] names) {
        var text=new StringJoiner("/");
        for (int i=0;i<names.length;i++) if ((bits & 1<<i)!=0) text.add(names[i]);
        return text.length()==0?"?":text.toString();
    }
    public static String traits(Board.Token token) {
        return labels(token.attribute(),CardFilter.ATTRS)+"属性  ·  "+labels(token.race(),CardFilter.RACES);
    }
    public static String level(Board.Token token) {
        return "衍生物  ·  "+(token.level()>0?token.level()+" 星":"等级未知");
    }
}
