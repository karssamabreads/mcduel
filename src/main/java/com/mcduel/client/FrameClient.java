package com.mcduel.client;

import com.mcduel.network.DuelWire;
import com.mojang.blaze3d.platform.NativeImage;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.LoggerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.Executors;

/** Reassembles only the private seat stream, discarding stale work on a world/match change. */
public final class FrameClient {
    private final java.util.concurrent.ExecutorService decoder=Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("mcduel-frame").factory());
    private UUID match;
    private static final int PATCH=0x4d434431;
    private byte[] partial, anchor, next;
    // Accessed only by the single decoder thread. Never share pixels with the render thread.
    private byte[] cachedAnchor;
    private NativeImage cachedImage;
    private int offset, lastX=-1, lastY=-1, moves;
    private long lastMove;
    private boolean decoding;
    private volatile boolean decodeFailed;
    private NativeImage pending;
    private SeatView pendingView=SeatView.EMPTY, view=SeatView.EMPTY, cachedView=SeatView.EMPTY;
    SeatView view() { return view; }
    UUID match() { return match; }
    private boolean timing=true;
    private int duelNumber, bestOf;
    void gameInfo(byte[] bytes) {
        if (bytes.length!=5) return;
        var b=ByteBuffer.wrap(bytes);
        duelNumber=b.getInt(); bestOf=b.get();
    }
    int bestOf() { return bestOf; }
    void surrender() {
        if (duelNumber>0 && match!=null) choose(DuelWire.SURRENDER,duelNumber);
    }
    boolean timing() { return timing; }
    void toggleTiming() {
        if (match==null || decodeFailed) return;
        com.mcduel.client.vfx.DuelAudio.tap();
        timing=!timing;
        choose(DuelWire.TIMING,timing?1:0);
    }

    public synchronized void reset(UUID id) {
        timing=true; duelNumber=bestOf=0;
        match=id; partial=next=anchor=null; offset=moves=0; lastX=lastY=-1; lastMove=0;
        decodeFailed=false;
        view=pendingView=SeatView.EMPTY;
        decoder.execute(()->{
            cachedView=SeatView.EMPTY;
            if (cachedImage!=null) cachedImage.close();
            cachedImage=null; cachedAnchor=null;
        });
        if (pending!=null) pending.close();
        pending=null;
    }
    public boolean owns(UUID id) { return id.equals(match); }
    public boolean isConnected() { return match!=null; }
    public boolean decodeFailed() { return decodeFailed; }
    public int movesSent() { return moves; }
    public boolean sendMove(int x,int y) {
        long now=System.currentTimeMillis();
        // Current frames contain redacted hit boxes. Hover is painted locally every render,
        // without a network round trip or a competing background image upload.
        if (match==null || view!=SeatView.EMPTY || (lastX==x && lastY==y) || now-lastMove<40) return false;
        lastX=x; lastY=y; lastMove=now; moves++;
        PacketDistributor.sendToServer(new DuelWire.Input(match,DuelWire.MOVE,x,y));
        return true;
    }
    void choose(int action,int round) {
        if (match!=null && action!=0) PacketDistributor.sendToServer(new DuelWire.Input(match,action,round,0));
    }
    void pickMenu(SeatView origin,int row) {
        if (match!=null && !decodeFailed && view==origin && view.menuSerial()>0)
            PacketDistributor.sendToServer(new DuelWire.Input(match,DuelWire.MENU_PICK,view.menuSerial(),row));
    }
    public boolean sendClick(int x,int y,int button) {
        if (match==null || decodeFailed || button<0 || button>1) return false;
        PacketDistributor.sendToServer(new DuelWire.Input(match,button,x,y));
        return true;
    }
    public synchronized void part(DuelWire.Update p) {
        if (!owns(p.match()) || p.size()<4 || p.size()>DuelWire.MAX_FRAME) return;
        if (p.offset()==0) { partial=new byte[p.size()]; offset=0; }
        if (partial==null || partial.length!=p.size() || p.offset()!=offset || offset+p.data().length>partial.length) return;
        System.arraycopy(p.data(),0,partial,offset,p.data().length);
        offset+=p.data().length;
        if (offset==partial.length) {
            ByteBuffer header=ByteBuffer.wrap(partial);
            boolean full=validPng(header,1280,720);
            if (full) anchor=partial;
            if (full || (header.getInt(0)==PATCH && anchor!=null)) {
                next=partial;
                if (!decoding) { decoding=true; decoder.execute(this::decode); }
            }
            partial=null;
        }
    }
    private static boolean validPng(ByteBuffer png,int width,int height) {
        return png.remaining()>=24 && png.getLong(0)==0x89504e470d0a1a0aL
                && png.getInt(16)==width && png.getInt(20)==height;
    }
    // In 1.21.1 read(byte[]) puts the whole compressed PNG on the small LWJGL
    // thread stack. Even one hand of cards can exceed it. The stream overload
    // uses a growable native buffer instead, for both full frames and patches.
    private static NativeImage readPng(byte[] bytes,int start,int length) throws IOException {
        return NativeImage.read(new ByteArrayInputStream(bytes,start,length));
    }
    private NativeImage compose(byte[] base,byte[] data) throws IOException {
        if (cachedAnchor!=base) {
            NativeImage fresh=readPng(base,0,base.length);
            if (cachedImage!=null) cachedImage.close();
            cachedImage=fresh; cachedAnchor=base;
            cachedView=SeatView.read(base);
        }
        NativeImage result=new NativeImage(1280,720,false);
        try {
            result.copyFrom(cachedImage);
            if (data!=base) {
                ByteBuffer packet=ByteBuffer.wrap(data);
                packet.position(4);
                int count=0;
                while (packet.hasRemaining()) {
                    if (++count>3 || packet.remaining()<8) throw new IOException("Bad patch count");
                    int x=Short.toUnsignedInt(packet.getShort()), y=Short.toUnsignedInt(packet.getShort());
                    int len=packet.getInt(), pos=packet.position();
                    if (len<24 || len>packet.remaining()) throw new IOException("Bad patch length");
                    var png=packet.slice(pos,len);
                    int w=png.getInt(16),h=png.getInt(20);
                    if (!validPng(png,w,h) || w<=0 || h<=0 || w>1280-x || h>720-y) throw new IOException("Bad patch bounds");
                    try (var patch=readPng(data,pos,len)) {
                        patch.copyRect(result,0,0,x,y,w,h,false,false);
                    }
                    packet.position(pos+len);
                }
            }
            return result;
        } catch (IOException | RuntimeException ex) {
            result.close(); throw ex;
        }
    }
    private void decode() {
        byte[] data,base; UUID id;
        synchronized(this) {
            if (next==null) { decoding=false; return; }
            data=next; base=anchor; next=null; id=match;
        }
        try {
            NativeImage image=compose(base,data);
            synchronized(this) {
                if (!id.equals(match)) { image.close(); return; }
                if (pending!=null) pending.close();
                pending=image; pendingView=cachedView;
                decodeFailed=false;
            }
        } catch (IOException | RuntimeException ex) {
            synchronized(this) {
                if (id.equals(match) && !decodeFailed) {
                    decodeFailed=true;
                    LoggerFactory.getLogger("mcduel/frame").warn("Duel {} failed to decode frame ({} bytes)",id,data.length,ex);
                }
            }
        } finally {
            // A failed frame must never leave all later frames stuck behind it.
            synchronized(this) {
                decoding=next!=null;
                if (decoding) decoder.execute(this::decode);
            }
        }
    }
    public synchronized NativeImage takePendingImage() {
        NativeImage image=pending; pending=null;
        if (image!=null) view=pendingView;
        return image;
    }
}
