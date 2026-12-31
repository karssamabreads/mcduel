package com.mcduel.client;

import com.mcduel.world.Board;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Read-only, already redacted data for exactly one seat and one frame. */
record SeatView(int seat, Map<String,int[]> zones, Region[] regions, Map<String,Menu> menus, int menuSerial) {
    record Menu(int start,String[] labels,int viewRow) {}
    SeatView(int seat,Map<String,int[]> zones,Region[] regions) { this(seat,zones,regions,Map.of(),0); }
    SeatView { if (menus==null) menus=Map.of(); }
    static final SeatView EMPTY=new SeatView(-1,Map.of(),new Region[0]);
    record Region(int x,int y,int w,int h,String key,int code,boolean busy,int level,Board.Combat combat,boolean tuner,
                  Board.Token token,int[] counters) {
        Region(int x,int y,int w,int h,String key,int code,boolean busy) { this(x,y,w,h,key,code,busy,0,null,false,null,null); }
        boolean contains(double u,double v) { return u>=x && u<x+w && v>=y && v<y+h; }
    }
    Region hit(double x,double y) {
        for (int i=regions.length-1;i>=0;i--) if (regions[i].contains(x,y)) return regions[i];
        return null;
    }
    String inspectAt(double x,double y,int button) {
        var r=hit(x,y);
        if (r==null || !zones.containsKey(r.key)) return null;
        // Keep summons, effects and attack selection on the main part of the card.
        boolean badge=r.key.startsWith("field:") && x>=r.x+r.w-34 && y>=r.y+r.h-40 && y<r.y+r.h-18;
        return button==1 || !r.busy || badge?r.key:null;
    }
    static SeatView read(byte[] png) {
        ByteBuffer b=ByteBuffer.wrap(png);
        for (int off=8; off+12<=png.length;) {
            int n=b.getInt(off), type=b.getInt(off+4);
            if (n<0 || n>png.length-off-12 || type==0x49444154) break;
            if (type==0x6d634475 && n<=131072) { // private PNG chunk mcDu
                try {
                    var view=Board.JSON.fromJson(new String(png,off+8,n,StandardCharsets.UTF_8),SeatView.class);
                    if (view!=null && view.zones!=null && view.regions!=null && (view.seat==0 || view.seat==1)) return view;
                } catch (RuntimeException ignored) { /* keep the original frame usable */ }
                break;
            }
            off+=n+12;
        }
        return EMPTY;
    }
}
