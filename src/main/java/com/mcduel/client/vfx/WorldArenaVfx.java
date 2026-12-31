package com.mcduel.client.vfx;

import com.mcduel.card.CardStore;
import com.mcduel.client.CollectionArt;
import com.mcduel.client.DuelIntro;
import com.mcduel.client.FieldInfo;
import com.mcduel.world.Board;
import com.mcduel.world.DuelEnding;
import static com.mcduel.world.ArenaFit.*;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import java.util.*;

/** A client draws only server-issued arenas. Nothing here reads the private seat texture. */
public final class WorldArenaVfx {
    private static final int CYAN=0xff54efff, CORAL=0xffff9576, GOLD=0xffffdf7d;
    private static final ResourceLocation BACK=ResourceLocation.fromNamespaceAndPath("mcduel","textures/arena/card_back.png");
    private static final ResourceLocation UNKNOWN=ResourceLocation.fromNamespaceAndPath("mcduel","textures/item/card.png");
    private static final float RATIO=59f/86f, CARD_H=.92f, CARD_W=CARD_H*RATIO;
    private static final Map<UUID,Arena> arenas=new HashMap<>();
    private static final Set<String> MATERIAL_SUMMONS=Set.of("FUSION","XYZ","SYNCHRO","LINK","PENDULUM","RITUAL_SUMMON");
    private static boolean visible=true;
    private static long clock;
    private record Target(Arena arena,double distance,String title,int id,int[] cards,long time,int slot) {
        boolean valid() {
            if (slot==-2 || slot==-3) return Arrays.equals(cards,arena.board.state().zones()[-2-slot].hand());
            return slot<0 || current()!=null;
        }
        Board.Card current() {
            if (slot<0) return null;
            var card=arena.field.at(slot,clock);
            return card!=null && !card.hidden() && card.code()==id ? card : null;
        }
    }
    private static Target target;
    private static void offer(Arena arena,double hit,String title,int id,int[] cards) {
        offer(arena,hit,title,id,cards,-1);
    }
    private static void offer(Arena arena,double hit,String title,int id,int[] cards,int slot) {
        double distance=hit*arena.board.scale();
        if (distance<=0 || distance>32 || target!=null && distance>=target.distance) return;
        target=new Target(arena,distance,title,id,cards,millis(),slot);
    }
    public static void inspect(net.neoforged.neoforge.client.event.InputEvent.InteractionKeyMappingTriggered e) {
        if (!e.isUseItem() || e.getHand()!=net.minecraft.world.InteractionHand.MAIN_HAND || !visible) return;
        var mc=Minecraft.getInstance(); var t=target;
        if (mc.screen!=null || mc.player==null || mc.player.isShiftKeyDown() || t==null || millis()-t.time>220
                || !arenas.containsValue(t.arena) || !here(t.arena.board) || !t.valid()) return;
        e.setSwingHand(false); e.setCanceled(true);
        mc.setScreen(new com.mcduel.client.CollectionScreen(t.title,t.id,t.cards,()->
                visible && arenas.containsValue(t.arena) && here(t.arena.board) && t.valid(), t::current));
    }
    public record Attack(int src,int dst,long start) {
        public double progress() { return (System.nanoTime()-start)/1_200_000_000.; }
        public double tip() { return .22+.78*Math.min(1, (progress()*3%1)*1.22); }
    }
    private static long millis() { return System.nanoTime()/1_000_000L; }
    public static void life(UUID match,LifeChanges.Painter painter) {
        Arena a=arenas.get(match);
        if (a!=null) a.life.draw(millis(),painter);
    }
    public static PhaseCue.Banner phase(UUID match) {
        var arena=arenas.get(match);
        return arena==null?null:arena.phases.frame(millis());
    }
    public static Attack attack(UUID match) {
        Arena a=arenas.get(match);
        return a!=null && a.attack!=null && a.attack.progress()<1?a.attack:null;
    }
    public static SummonVfx summon(UUID match) {
        Arena a=arenas.get(match);
        return a==null?null:a.playing();
    }
    public static DeckRevealVfx reveal(UUID match) {
        Arena a=arenas.get(match);
        return a==null?null:a.showing();
    }
    public record Intro(Board board,long since) {
        public long elapsed() { return Math.max(0,(System.nanoTime()-since)/1_000_000); }
        public void paint(DuelIntro.Canvas canvas,int seat,int mx,int my) {
            DuelIntro.paint(canvas,board.state().opening(),board.first(),board.second(),seat,mx,my,elapsed());
        }
    }
    public static Intro intro(UUID match) {
        Arena a=arenas.get(match);
        return a==null?null:a.intro;
    }
    public static DuelEnding ending(UUID match) {
        Arena a=arenas.get(match);
        return a==null?null:a.ending;
    }
    public static Board board(UUID match) {
        Arena a=arenas.get(match);
        return a==null?null:a.board;
    }
    private static final class Arena {
        Board board;
        Intro intro;
        DuelEnding ending;
        boolean announced;
        final Deque<Board.Event> queue=new ArrayDeque<>();
        Board.Event current;
        int age;
        Attack attack;
        SummonVfx summon;
        DeckRevealVfx reveal;
        final Deque<Board.Reveal> waiting=new ArrayDeque<>();
        DeckRevealVfx showing() {
            if (reveal!=null && !reveal.active()) reveal=null;
            if (reveal==null && !waiting.isEmpty()) reveal=new DeckRevealVfx(waiting.removeFirst(),System.nanoTime());
            return reveal;
        }
        void startReveal(Board.Reveal page) {
            if (page==null || page.cards()==null || page.cards().length<1 || page.cards().length>4) return;
            for (var card:page.cards()) if (card.code()>0) CollectionArt.ensure(card.code());
            if (showing()==null) reveal=new DeckRevealVfx(page,System.nanoTime());
            else waiting.addLast(page);
        }
        SummonVfx playing() {
            Integer gate=board.state().gate();
            if (summon!=null && summon.time()>=summon.duration()) {
                // The drop packet intentionally still has the old field. Hand
                // off to the next board atomically rather than blinking out.
                if (summon instanceof PendulumVfx p && p.dropping() && p.time()<1.75)
                    for (var event:board.state().events()) if (event==p.event()) return p;
                summon=null;
            }
            if (summon instanceof PendulumVfx p && p.waiting() && !Objects.equals(gate,p.owner())) summon=null;
            // The resting board carries only the gate owner. Joining mid-choice
            // must not replay the swing or reveal the player's candidates.
            if (summon==null && gate!=null && (gate==0 || gate==1) && board.state().winner()<0)
                startSummon(PendulumVfx.hold(gate));
            return summon;
        }
        double vortexY() { return SummonVfx.CENTER_Y+Math.max(0,board.scale()-1)*1.45; }
        void startSummon(Board.Event event) {
            if (event.kind().startsWith("PENDULUM")) {
                if (!PendulumVfx.valid(event)) return;
                for (int id:event.materials()) if (id>0) CollectionArt.ensure(id);
                for (var c:event.pendulum().pillars()) if (c.code()>0) CollectionArt.ensure(c.code());
                var scene=com.mcduel.amfx.AmFxClient.scene(PendulumVfx.KEY);
                summon=new PendulumVfx(event,System.nanoTime(),scene);
                return;
            }
            var mc=Minecraft.getInstance();
            Vec3 eye=mc.gameRenderer.getMainCamera().getPosition().subtract(origin());
            // Face each spectator at the moment of summoning, then stay fixed in the world.
            double yaw=Math.atan2(-eye.x,eye.z);
            for (int id:event.materials()) if (id>0) CollectionArt.ensure(id);
            CollectionArt.ensure(event.code());
            var sceneData=switch(event.kind()) {
                case "LINK" -> com.mcduel.amfx.AmFxClient.scene(LinkVfx.KEY);
                case "RITUAL_SUMMON" -> com.mcduel.amfx.AmFxClient.scene(RitualVfx.KEY);
                default -> null;
            };
            long start=System.nanoTime();
            summon=switch(event.kind()) {
                case "LINK" -> new LinkVfx(event,start,yaw,sceneData);
                case "RITUAL_SUMMON" -> new RitualVfx(event,start,yaw,sceneData);
                case "XYZ" -> new XyzVfx(event,start,yaw);
                case "SYNCHRO" -> new SynchroVfx(event,start,yaw);
                default -> new FusionVfx(event,start,yaw);
            };
            if (visible && here(board)) {
                if (summon instanceof SynchroVfx) {
                    // This resource is exclusive to the duel. Keep its background, beams,
                    // rush and arrival; replace only the fixed triple band with per-table geometry.
                    var scene=com.mcduel.amfx.AmFxClient.scene(summon.key());
                    if (scene!=null && Arrays.stream(scene.layers).anyMatch(l->l.id.equals("tuningBelt")))
                        scene.layers=Arrays.stream(scene.layers).filter(l->!switch(l.id) {
                            case "tuningBelt","tuningWalls","tuningRails","tuningIndices","tuningBloom" -> true;
                            default -> false;
                        }).toArray(com.mcduel.amfx.FxScene.Group[]::new);
                }
                double depth=summon.backgroundDepth();
                // The gate and altar are authored looking along +Z. Match the seat view.
                float rotation=(float)Math.toDegrees(yaw)+(summon instanceof LinkVfx || summon instanceof RitualVfx?180:0);
                com.mcduel.amfx.AmFx.play(mc.level,summon.key(),board.x()+depth*Math.sin(yaw),
                        board.y()+vortexY()-SummonVfx.CENTER_Y,board.z()-depth*Math.cos(yaw),rotation);
            }
        }
        final DuelAudio audio=new DuelAudio();
        final LifeChanges life=new LifeChanges();
        final PhaseCue phases=new PhaseCue();
        final FieldCards field=new FieldCards();
        // All geometry, labels and picking use the same table-local units. Only
        // Minecraft particles and the outer pose need world coordinates.
        Vec3 origin() { return new Vec3(board.x(),board.y(),board.z()); }
        Vec3 world(Vec3 local) { return origin().add(local.scale(board.scale())); }
        Vec3 point(double side,double y,double forward) {
            return new Vec3(side*board.dz()+forward*board.dx(),y,-side*board.dx()+forward*board.dz());
        }
        Vec3 cell(int owner,int column,int row) {
            int sign=owner==0?-1:1;
            return point(column*COLUMN*sign,.12,row*ROW*sign);
        }
        // Same column as this player's grave and deck, on the shared centre row.
        Vec3 banished(int owner) { return cell(owner,3,0); }
        Vec3 place(int slot) {
            int k=slot%15;
            // The older rules with separate pendulum zones have no extra monster
            // zones. Keep their right scale off the banished pile at column 3.
            int col=k<5?k-2:k<7?(k==5?-1:1):k<12?k-9:k==12?-3:k==13?-2:1;
            int row=k<5?1:k<7?0:k<12?2:k==12?1:0;
            return cell(slot/15,col,row);
        }
        void advance(UUID id) {
            life.prune(millis()); phases.frame(millis());
            if (ending!=null && !announced && ending.elapsed(millis())>=0) {
                announced=true;
                if (here(board) && ending.visible(millis())) audio.result(id,board,visible);
            }
            if (current==null || ++age>=(queue.size()>3?8:23)) {
                current=queue.poll(); age=0;
            }
            if (!visible || current==null || current.src()<0 || !here(board)) return;
            var world=Minecraft.getInstance().level;
            Vec3 from=place(current.src()).add(0,.6,0);
            if (current.kind().equals("ATTACK")) {
                Vec3 target=current.dst()<0?point(0,1,current.src()<15?3.1:-3.1):place(current.dst()).add(0,.6,0);
                for(int j=0;j<5;j++) {
                    double t=Math.min(1,(age+j*.2)/7);
                    Vec3 v=world(from.lerp(target,t).add(0,.8*Math.sin(Math.PI*t),0));
                    if(age<=7) world.addParticle(ParticleTypes.ELECTRIC_SPARK,v.x,v.y,v.z,0,.02,0);
                    else if(age==8) world.addParticle(ParticleTypes.CRIT,v.x,v.y,v.z,Math.cos(j*1.26)*.3,.15,Math.sin(j*1.26)*.3);
                }
            } else if (age<10 && (current.kind().contains("SUMMON") || current.kind().equals("CHAINING"))) {
                for(int i=0;i<6;i++) {
                    double a=i*Math.PI/3+age*.4;
                    Vec3 v=world(from.add(.51*Math.cos(a),-.5+age*.13,.51*Math.sin(a)));
                    world.addParticle(ParticleTypes.END_ROD,v.x,v.y,v.z,0,.023,0);
                }
            }
        }
    }
    private static boolean here(Board board) {
        var level=Minecraft.getInstance().level;
        return level!=null && level.dimension().location().toString().equals(board.dimension());
    }
    public static void update(UUID id,Board board) {
        Arena a=arenas.get(id);
        if (a==null || board.state().turn()<a.board.state().turn() || (a.board.state().winner()>=0 && board.state().winner()<0)) {
            if (a!=null) a.audio.stop();
            a=new Arena();
            arenas.put(id,a);
        }
        if (here(board)) a.audio.update(id,board,visible);
        a.board=board;
        if (board.state().winner()>=0) {
            a.summon=null; a.reveal=null; a.waiting.clear(); a.attack=null; a.queue.clear(); a.current=null;
            for (var event:board.state().events()) {
                if (a.ending==null && DuelEnding.CUE.equals(event.kind()))
                    a.ending=new DuelEnding(board.state().winner(),millis()+50L*event.count());
            }
        }
        a.intro=board.state().opening()==null?null:new Intro(board,System.nanoTime());
        a.field.update(board.state(),clock);
        a.life.update(board.state(),millis());
        for (var event:board.state().events()) {
            if (LifeChanges.known(event.kind()) || board.state().winner()>=0) continue;
            if (event.kind().equals("PHASE")) { a.phases.add(event,millis()); continue; }
            if (event.reveal()!=null) a.startReveal(event.reveal());
            if (event.kind().equals("DRAW") || event.kind().equals("DECK_REVEAL") || event.kind().equals("TARGET")) continue;
            if (event.kind().equals("PENDULUM_OPEN") || event.kind().equals("PENDULUM_DROP")) {
                a.startSummon(event);
                continue;
            }
            if (MATERIAL_SUMMONS.contains(event.kind())) {
                if (event.code()>0 && event.materials()!=null && event.materials().length>0
                        && event.src()>=0 && event.src()<30 && event.src()%15<7) a.startSummon(event);
                continue;
            }
            // Chain messages already arrive on the paced timeline. Never queue a second playback.
            if (event.kind().equals("ATTACK") && event.src()>=0) {
                a.attack=new Attack(event.src(),event.dst(),System.nanoTime());
                a.current=event; a.age=0;
                continue;
            }
            if (event.kind().equals("CHAINING")) {
                a.current=event; a.age=0;
                continue;
            }
            if (event.kind().startsWith("CHAIN_")) continue;
            if (a.queue.size()>=20) a.queue.removeFirst();
            a.queue.addLast(event);
        }
    }
    public static boolean toggle() { return visible=!visible; }
    public static void remove(UUID id) { var a=arenas.remove(id); if (a!=null) a.audio.stop(); }
    public static void clear() { for (var a:arenas.values()) a.audio.stop(); arenas.clear(); visible=true; }
    public static void tick() { clock++; arenas.forEach((id,a)->a.advance(id)); }
    public static void render(RenderLevelStageEvent event) {
        if (event.getStage()!=RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        target=null;
        ArenaLabels.begin(event);
        if (!visible || arenas.isEmpty()) return;
        var buffers=Minecraft.getInstance().renderBuffers().bufferSource();
        var pose=event.getPoseStack();
        var cam=event.getCamera();
        for (Arena a:arenas.values()) if (here(a.board)) {
            Vec3 offset=a.origin().subtract(cam.getPosition());
            float scale=(float)a.board.scale();
            pose.pushPose();
            try {
                pose.translate(offset.x,offset.y,offset.z);
                pose.scale(scale,scale,scale);
                new Painter(pose,cam,buffers,offset.scale(-1.0/scale)).draw(a);
            } finally { pose.popPose(); }
        }
        buffers.endBatch();
        if (target!=null) {
            var mc=Minecraft.getInstance();
            if (mc.screen!=null || mc.level==null || mc.player==null || mc.player.isShiftKeyDown()) { target=null; return; }
            Vec3 from=cam.getPosition(), to=from.add(new Vec3(cam.getLookVector()).scale(target.distance));
            var obstruction=mc.level.clip(new net.minecraft.world.level.ClipContext(from,to,
                    net.minecraft.world.level.ClipContext.Block.COLLIDER,net.minecraft.world.level.ClipContext.Fluid.NONE,mc.player));
            if (obstruction.getType()!=net.minecraft.world.phys.HitResult.Type.MISS) target=null;
            else ArenaLabels.inspect(target.id>0?name(target.id):target.title);
        }
    }
    private static String name(int code) { return CardStore.hasCard(code)?CardStore.name(code):"未知卡片"; }
    private static String action(Board.Event e) {
        return switch(e.kind()) {
            case "SUMMONING" -> "通常召唤";
            case "RITUAL_SUMMON" -> "仪式召唤";
            case "TRIBUTE_SUMMON" -> "上级召唤";
            case "SPSUMMONING" -> "特殊召唤";
            case "FLIPSUMMONING" -> "反转召唤";
            case "SET" -> "盖放卡片";
            case "ATTACK" -> e.dst()<0?"直接攻击":"攻击宣言";
            case "ATTACK_DISABLED" -> "攻击无效";
            default -> "";
        }+(e.code()>0?"  ·  "+name(e.code()):"");
    }
    private record Painter(PoseStack pose,Camera camera,MultiBufferSource.BufferSource buffers,Vec3 eye) {
        void intro(Arena a) {
            var view=a.board.state().opening();
            float seconds=a.intro.elapsed()/1000f;
            if (view.first()>=0) {
                float k=Math.min(1,seconds/.40f), fade=Math.min(1,Math.max(0,(1.80f-seconds)/.32f));
                float grow=(1-(1-k)*(1-k))*fade;
                // Twin sweeps travel along the actual midline; only the letters face the viewer.
                for (int sign:new int[]{-1,1}) {
                    double tip=sign*(.08+3.5*Math.min(1,seconds*1.7));
                    pad(a,a.point(tip/2,.17,0),Math.abs(tip),.075*grow,sign<0?CYAN:CORAL);
                    pad(a,a.point(tip,.18,0),.06,.6*grow,GOLD);
                }
                if (grow>.001) {
                    face(a.point(0,.68+.78*k,0));
                    pose.scale(grow,grow,grow);
                    OpeningVfx.letters(pose,buffers,seconds);
                    pose.popPose();
                }
                for (int i=0;i<2;i++) text(a.point(0,.62,i==0?-1.67:1.67),
                        a.board.name(i)+(i==view.first()?" · 先攻":" · 后攻"),i==view.first()?GOLD:i==0?CYAN:CORAL,.022f);
                return;
            }
            for (int i=0;i<2;i++) {
                int tint=i==0?CYAN:CORAL, roll=view.die(i);
                double sign=i==0?-1:1;
                double jump=roll<0?Math.abs(Math.sin(seconds*7.9))*.51:.046*Math.sin(seconds*3.5+i);
                double y=.99+jump;
                Vec3 foot=a.point(0,.18,sign*1.61);
                int accent=view.winner()==i?GOLD:tint;
                for (int j=0;j<24;j++) {
                    double angle=j*Math.PI/12+seconds*sign*.42;
                    double radius=.61-jump*.25;
                    pad(a,foot.add(Math.cos(angle)*radius,0,Math.sin(angle)*radius),.064,.064,accent);
                }
                face(foot.add(0,y-.18,0));
                OpeningVfx.die(pose,buffers,roll,tint,seconds,(int)sign);
                pose.popPose();
                String result=roll<0?"掷骰中":roll==0?"待掷骰":roll+" 点";
                text(foot.add(0,y+.50,0),a.board.name(i)+"  ·  "+result,accent,.019f);
            }
            if (view.winner()>=0) text(a.point(0,2.49,0),a.board.name(view.winner())+" 选择先后攻",GOLD,.021f);
            else if (view.a()>0 && view.a()==view.b()) text(a.point(0,2.49,0),"平局 · 重新掷骰",GOLD,.021f);
        }
        void result(Arena a,long now) {
            var end=a.ending;
            float t=end.elapsed(now)/1000f;
            float enter=Math.min(1,t/.38f), exit=Math.min(1,(DuelEnding.DURATION_MS-end.elapsed(now))/320f);
            float grow=(1-(1-enter)*(1-enter))*exit;
            if (grow<.01f) return;
            Vec3 up=new Vec3(camera.getUpVector()), left=new Vec3(camera.getLeftVector());
            Vec3 axis=a.point(0,0,1.68);
            // From the ends of the table the two half-fields can project onto
            // each other. Lift the farther word instead of hiding it behind the near one.
            double sideView=Math.abs(axis.dot(left))/1.68;
            double lift=Math.max(0,1.42-2*Math.abs(axis.dot(up)))*Math.min(1,(1-sideView)*5);
            for (int side=0;side<2;side++) {
                int sign=side==0?-1:1, tint=end.tint(side);
                String word=end.word(side);
                double z=sign*1.68;
                double length=(.12+5.6*Math.min(1,t*1.9))*exit;
                for (int edge:new int[]{-1,1}) {
                    pad(a,a.point(0,.19,z+edge*.59),length,.052*grow,tint);
                    pad(a,a.point(edge*length*.5,.20,z),.04,1.21*grow,tint);
                }
                Vec3 anchor=a.point(0,1.82+.44*enter,z);
                if (sign*axis.dot(eye)<0) anchor=anchor.add(up.scale(lift));
                face(anchor);
                float scale=grow*(float)(.68-.20*sideView);
                pose.scale(scale,scale,scale);
                OpeningVfx.letters(pose,buffers,t,word,tint);
                pose.popPose();
                if (grow>.45f) text(anchor.add(up.scale(-.63*scale-.14)),
                        a.board.name(side)+"  ·  "+end.title(side),tint,.021f*grow);
            }
        }
        void draw(Arena a) {
            var board=a.board; var state=board.state();
            long now=millis();
            boolean result=a.ending!=null && a.ending.visible(now);
            var summon=a.playing();
            boolean canInspect=summon==null || summon instanceof PendulumVfx p && p.waiting();
            var reveal=a.showing();
            var ray=new Vec3(camera.getLookVector());
            // Low translucent playing surface; the split colours identify the two owners.
            for (int side=0;side<2;side++) {
                int tint=side==0?CYAN:CORAL, sign=side==0?-1:1;
                pad(a,a.point(0,.06,sign*HALF_LENGTH*.5),2*HALF_WIDTH,HALF_LENGTH-.01,side==0?0x98203551:0x98432842);
                pad(a,a.point(0,.075,sign*(HALF_LENGTH-.02)),2*HALF_WIDTH,.04,tint);
                for (int i=0;i<15;i++) {
                    boolean shared=i==5 || i==6;
                    if (side==1 && shared) continue;
                    int slot=side*15+i;
                    var card=a.field.at(slot,clock);
                    if (shared && card==null) card=a.field.at(15+11-i,clock);
                    if (shared && card==null && a.field.at(i==5?29:14,clock)!=null) continue;
                    if (i>=13 && card==null) continue;
                    frame(a,a.place(slot),i<7 && card!=null && card.defense(),shared?GOLD:tint);
                }
                var piles=state.piles()[side];
                pile(a,side,3,2,piles.deck(),"主卡组",tint,BACK);
                var zones=state.zones()[side];
                // The public list is already ordered from the top, without face-down cards.
                int[] faceUp=zones.extra();
                if (faceUp.length==0 || piles.extra()==0) {
                    pile(a,side,-3,2,piles.extra(),"额外",tint,BACK);
                } else {
                    int id=faceUp[0];
                    boolean known=CardStore.hasCard(id);
                    var cover=known?art(id):null;
                    Vec3 extra=pile(a,side,-3,2,piles.extra(),"额外 · 公开 "+faceUp.length+" /",tint,cover!=null?cover:UNKNOWN);
                    double hit=surfaceHit(board,extra,false,eye,ray);
                    if (a.intro==null && canInspect && reveal==null)
                        offer(a,hit,board.name(side)+" · 公开额外",0,faceUp);
                    if (known && cover==null) text(extra.add(0,.18,0),name(id),tint,.011f);
                }
                if (zones.removed().length>0) {
                    int removedId=zones.removed()[0];
                    var frontArt=CardStore.hasCard(removedId)?art(removedId):null;
                    Vec3 removed=pile(a,side,a.banished(side),zones.removed().length,"表侧除外",tint,frontArt==null?UNKNOWN:frontArt);
                    if (a.intro==null && canInspect && reveal==null)
                        offer(a,surfaceHit(board,removed,false,eye,ray),board.name(side)+" · 表侧除外",0,zones.removed());
                }
                int top=piles.graveTop();
                boolean known=top>0 && CardStore.hasCard(top);
                ResourceLocation front=known?art(top):null;
                Vec3 grave=pile(a,side,3,1,piles.grave(),"墓地",tint,front!=null?front:UNKNOWN);
                if (a.intro==null && canInspect && reveal==null)
                    offer(a,surfaceHit(board,grave,false,eye,ray),board.name(side)+" · 墓地",0,zones.grave());
                if (known) {
                    if (front==null) text(grave.add(0,.18,0),name(top),tint,.011f);
                }
                if (a.intro!=null || summon!=null || reveal!=null || result) continue;
                if (zones.hand().length>0 && state.winner()<0) publicHand(a,side,zones.hand(),tint);
                String score=(state.active()==side?"▶  ":"")+board.name(side)+"   LP "+state.lp()[side];
                // The score ribbon faces each viewer, so two end labels cannot eclipse each other.
                Vec3 screenLeft=new Vec3(camera.getLeftVector());
                text(a.point(0,3.04,0).add(screenLeft.scale(-sign*1.59)),score,tint,.018f);
            }
            if (a.intro!=null) { intro(a); return; }
            a.life.draw(millis(),(pop,row,t)->{
                int alpha=pop.alpha(t);
                if (alpha<5) return;
                Vec3 left=new Vec3(camera.getLeftVector());
                Vec3 at=a.point(0,3.66+.27*t+row*.43,0).add(left.scale(pop.side()==0?1.59:-1.59));
                String msg=board.name(pop.side())+"  ·  "+pop.cause()+"  "+pop.number();
                var font=Minecraft.getInstance().font;
                float size=Math.min(.031f,2.58f/font.width(msg))*pop.scale(t);
                ArenaLabels.add(pose,at,msg,(alpha<<24)|(pop.tint()&0xffffff),size,3);
            });
            String status=state.turn()==0?"准备决斗":"第 "+state.turn()+" 回合   ·   "+state.phase();
            if (state.chain()>0) status+="   连锁 ×"+state.chain();
            if (state.winner()>=0 && (a.ending==null || a.ending.elapsed(now)>=0))
                status=state.winner()<2?board.name(state.winner())+" 获胜":"平局";
            var banner=a.phases.frame(millis());
            if (banner!=null && state.winner()<0) {
                float k=banner.envelope(), sweep=Math.min(1,banner.progress()*2.6f);
                int color=(Math.round(255*k)<<24)|(banner.color()&0xffffff);
                String title="第 "+banner.turn()+" 回合  ·  "+board.name(banner.owner())+"  /  "+banner.title();
                ArenaLabels.add(pose,a.point(0,3.46+.17*(1-k),0),title,color,.029f+.006f*k,3);
                for (int sign:new int[]{-1,1}) {
                    pad(a,a.point(0,.102,sign*HALF_LENGTH*sweep),HALF_WIDTH*2,.05*k,color);
                    for (int i=0;i<6;i++) pad(a,a.point((i-2.5)*.36,.108,sign*(HALF_LENGTH-.10)),
                            .29,i+1==banner.number()?.14:.044,i+1==banner.number()?color:0x99abbed0);
                }
            } else if (!result && summon==null && reveal==null) text(a.point(0,3.44,0),status,GOLD,.023f);
            if (summon instanceof PendulumVfx pendulum) {
                if (pendulum.showingResult(pendulum.time())) for (int i:pendulum.event().pendulum().slots())
                    cardPad(a,a.place(i).add(0,.03,0),pendulum.defense(),1.05,0xa368ffda);
            } else if (summon!=null) {
                int slot=summon.event().src();
                cardPad(a,a.place(slot).add(0,.03,0),false,1.05,0xb7000000|(summon.tint()&0xffffff));
            } else if (reveal==null && state.links().length>0) {
                drawChain(a,state.links());
            } else if (reveal==null && a.current!=null && !a.current.kind().equals("CHAINING")) {
                text(a.point(0,2.63,0),action(a.current),0xfff4f7ff,.018f);
            }
            for (int slot=0;slot<FieldCards.SLOTS;slot++) {
                if (summon instanceof PendulumVfx pendulum && pendulum.replaces(slot)) continue;
                Board.Card card=a.field.at(slot,clock);
                if (card==null || summon!=null && !(summon instanceof PendulumVfx)
                        && summon.event().src()==slot && card.code()==summon.event().code()) continue;
                boolean monster=slot%15<7, sideways=monster && card.defense();
                Vec3 base=a.place(slot), surface=base.add(0,.038,0);
                if (a.field.activating(slot,clock) || (a.current!=null && a.current.src()==slot))
                    cardPad(a,base.add(0,.025,0),sideways,.98,0x99ffcc51);
                // A set card is just a back. Never fetch art, create a label or allow inspection.
                if (card.hidden()) {
                    flat(board,surface,slot,sideways,BACK,0xffffffff);
                    continue;
                }
                int code=card.code();
                if (code>0 && canInspect && reveal==null) {
                    double distance=surfaceHit(board,surface,sideways,eye,ray);
                    double h=monster?1.36:1.08;
                    if (!monster || CollectionArt.width(-code)>0) {
                        Vec3 toward=surface.subtract(eye).multiply(1,0,1);
                        double dot=ray.dot(toward);
                        if (dot>1e-6) {
                            double t=toward.lengthSqr()/dot;
                            Vec3 d=eye.add(ray.scale(t)).subtract(surface);
                            if (d.y>=0 && d.y<=h && d.horizontalDistance()<(monster?.57:.38)) distance=Math.min(t,distance);
                        }
                    }
                    if (distance<18) for (var live:state.cards()) {
                        if (live.slot()==slot && !live.hidden() && live.code()==code)
                            offer(a,distance,board.name(slot/15)+" · 场上公开卡",code,state.zones()[slot/15].attached(slot%15),slot);
                    }
                }
                boolean known=code>0 && CardStore.hasCard(code);
                ResourceLocation front=known?art(code):null;
                if (front==null && card.token()!=null) front=FieldInfo.TOKEN;
                ResourceLocation face=front!=null?front:UNKNOWN;
                String counts=card.counters()!=null && card.counters().length>0?FieldInfo.counters(card.counters()):null;
                int color=front!=null?0xffffffff:0xff73829c;
                if (!monster) {
                    Vec3 center=surface.add(0,.56,0);
                    upright(center,face,1.08f*RATIO,1.08f,color);
                    if (card.scale()!=null) text(center.add(0,.82,0),"刻度 "+card.scale(),PendulumVfx.scaleTint(slot),.029f);
                    if (card.disabled()) disabled(center.add(0,card.scale()==null?.8:1.13,0));
                    if (front==null) text(center.add(0,.65,0),name(code),slot<15?CYAN:CORAL,.011f);
                    if (counts!=null) text(center.add(0,.29,0),counts,FieldInfo.COUNTER_COLOR,.016f);
                    continue;
                }
                flat(board,surface,slot,sideways,face,color);

                // Only a transparent monster portrait stands above the physical card.
                ResourceLocation portrait=known?art(-code):null;
                // Keep both values together at the portrait's feet, above the flat card.
                if (card.combat()!=null) {
                    var line=com.mcduel.client.CombatText.format(card.combat(),true);
                    float size=Math.min(.0165f,1.08f/Minecraft.getInstance().font.width(line));
                    ArenaLabels.add(pose,surface.add(0,.115,0),line,0xffffffff,size,3);
                }
                double labelHeight=card.combat()==null?.19:.36;
                if (portrait!=null) {
                    float ratio=CollectionArt.width(-code)/(float)Math.max(1,CollectionArt.height(-code));
                    float h=Math.min(1.24f,1.36f/ratio), w=h*ratio;
                    Vec3 pos=surface.add(0,h*.5+.12+.03*Math.sin(clock*.12+slot),0);
                    upright(pos,portrait,w,h,0xffffffff);
                    labelHeight=pos.y-surface.y+h*.5+.12;
                }
                if (card.disabled()) disabled(surface.add(0,labelHeight+.21,0));
                if (counts!=null) text(surface.add(0,labelHeight+(card.disabled()?.45:.22),0),counts,FieldInfo.COUNTER_COLOR,.016f);
                String label=(card.token()==null?name(code):card.token().name())+(sideways?" · 守":"");
                text(surface.add(0,labelHeight,0),label,slot<15?CYAN:CORAL,.011f);
            }
            if (result) { result(a,now); return; }
            if (summon!=null) { drawSummon(a,summon); return; }
            if (state.chain()>0) markTargets(a,state.links());
            if (reveal!=null) { drawReveal(a,reveal); return; }
            if (a.attack!=null && a.attack.progress()<1) arrow(a,a.attack);
        }
        // The same camera plane and exact displayed size as image(). The aim ray
        // is in table-local units; offer() scales its depth back to world distance.
        void inspectImage(Arena arena,Vec3 center,float w,float h,int code,String title) {
            if (code<=0 || w<=0 || h<=0) return;
            Vec3 delta=center.subtract(eye);
            if (Math.abs(delta.dot(new Vec3(camera.getLeftVector())))>w*.5 ||
                    Math.abs(delta.dot(new Vec3(camera.getUpVector())))>h*.5) return;
            offer(arena,delta.dot(new Vec3(camera.getLookVector())),title,code,new int[0]);
        }
        void disabled(Vec3 at) {
            text(at,"× 效果无效",0xffff5868,.018f);
        }
        void markTargets(Arena a,Board.Link[] links) {
            Map<Integer,String> labels=new LinkedHashMap<>();
            for (var link:links) for (var t:link.targets()) {
                if (t.slot()<0 || t.slot()>=FieldCards.SLOTS) continue;
                labels.merge(t.slot(),"C"+link.number(),(s,n)->s+" / "+n);
            }
            labels.forEach((slot,numbers)->{
                var card=a.field.at(slot,clock);
                if (card==null) return;
                var base=a.place(slot);
                boolean monster=slot%15<7;
                cardPad(a,base.add(0,.034,0),monster && card.defense(),1.10+.05*Math.sin(clock*.34),0xd9ff458e);
                String label=numbers+" · 对象";
                text(base.add(0,card.hidden()?.33:monster?1.75:1.36,0),label,DeckRevealVfx.TARGET,
                        Math.min(.021f,1.24f/Minecraft.getInstance().font.width(label)));
            });
        }
        void publicHand(Arena a,int owner,int[] cards,int color) {
            Vec3 base=a.point(0,.62,owner==0?-3.18:3.18);
            Vec3 toward=base.subtract(eye);
            Vec3 left=new Vec3(toward.z,0,-toward.x).normalize();
            if (left.lengthSqr()<.1) left=new Vec3(1,0,0);
            int n=Math.min(cards.length,8);
            String title=a.board.name(owner)+" · 公开手牌 ×"+cards.length;
            text(base.add(0,.56,0),title,color,.016f);
            for (int i=0;i<n;i++) {
                Vec3 at=base.add(left.scale(((n-1)*.5-i)*.47));
                var front=CardStore.hasCard(cards[i])?art(cards[i]):null;
                image(at,front==null?UNKNOWN:front,.43f,.63f);
                Vec3 delta=at.subtract(eye);
                if (Math.abs(delta.dot(new Vec3(camera.getLeftVector())))<=.22 &&
                        Math.abs(delta.dot(new Vec3(camera.getUpVector())))<=.32)
                    offer(a,delta.dot(new Vec3(camera.getLookVector())),title,0,cards,-2-owner);
            }
        }
        void drawBacks(Arena a,DeckRevealVfx fx,double ms) {
            int owner=fx.page().cards()[0].owner(), sign=owner==0?-1:1;
            Vec3 from=a.cell(owner,3,2).add(0,.24+.008*a.board.state().piles()[owner].deck(),0);
            for (int i=0;i<fx.backs();i++) {
                var f=fx.drawFlight(ms,i);
                if (f==null) continue;
                Vec3 to=a.point(sign*.23*f.offset(),1.05,sign*3.18);
                Vec3 at=from.lerp(to,f.progress()).add(0,1.24*f.lift(),0);
                float h=(float)(.70+.62*f.lift()-.32*f.progress());
                image(at,BACK,h*RATIO,h);
            }
            text(a.point(0,2.98,0),fx.title(a.board::name),owner==0?CYAN:CORAL,.029f);
        }
        void drawReveal(Arena a,DeckRevealVfx fx) {
            double ms=fx.age();
            if (fx.page().drawn()>0) { drawBacks(a,fx,ms); return; }
            int n=fx.size();
            boolean target=fx.page().targeting(), chain=fx.page().chainNumber()>0 && !target;
            float h=chain?2.55f:n==1?2.20f:n==2?1.95f:1.72f;
            double pitch=h*RATIO+.36;
            Vec3 left=new Vec3(camera.getLeftVector()), up=new Vec3(camera.getUpVector());
            Vec3 center=a.point(0,2.82,0);
            if (ms>140 && ms<fx.page().durationMs()-130)
                text(center.add(up.scale(h*.5+.28)),fx.title(a.board::name),chain || target?DeckRevealVfx.tint(fx.page().cards()[0]):GOLD,.024f);
            var font=Minecraft.getInstance().font;
            for (int i=0;i<n;i++) {
                var card=fx.page().cards()[i];
                var f=fx.flight(ms,i);
                int player=card.recipient(), owner=card.owner();
                Vec3 from=a.cell(owner,3,2).add(0,.21+.008*a.board.state().piles()[owner].deck(),0);
                Vec3 stage=center.add(left.scale(((n-1)*.5-i)*pitch));
                Vec3 to=switch(card.route()) {
                    case "HAND" -> a.point(0,.8,player==0?-3.18:3.18);
                    case "EXTRA" -> a.cell(player,-3,2);
                    case "GRAVE" -> a.cell(player,3,1);
                    case "SET", "PLACE" -> a.cell(player,0,2);
                    default -> a.banished(player);
                };
                if (card.confirmed() || target) {
                    from=switch(card.source()) {
                        case "手牌" -> a.point(0,1,owner==0?-3.18:3.18);
                        case "额外卡组", "额外卡组顶" -> a.cell(owner,-3,2).add(0,.22,0);
                        case "墓地" -> a.cell(owner,3,1).add(0,.22,0);
                        case "除外区" -> a.banished(owner).add(0,.22,0);
                        case "魔法陷阱区" -> a.cell(owner,0,2).add(0,.22,0);
                        case "怪兽区", "超量素材" -> a.cell(owner,0,1).add(0,.22,0);
                        default -> from;
                    };
                }
                if (target && fx.page().targetSlot()>=0 && fx.page().targetSlot()<FieldCards.SLOTS)
                    from=a.place(fx.page().targetSlot()).add(0,.36,0);
                Vec3 at=from.lerp(stage,f.in()).lerp(card.confirmed() || target?from:to.add(0,.2,0),f.out());
                if (chain) at=stage;
                float height=chain?(float)(h*f.hold()):(float)f.position(.64,h,.29);
                if (height<.01f) continue;
                var texture=f.back()?BACK:art(card.code());
                float widthNow=(float)(height*RATIO*f.width());
                image(at,texture==null?UNKNOWN:texture,widthNow,height);
                if (!f.back()) inspectImage(a,at,widthNow,height,card.code(),fx.title(a.board::name));
                if (!f.settled()) continue;
                String label=card.code()==0?"未公开卡片":name(card.code());
                String route=DeckRevealVfx.route(card,a.board::name);
                float width=n==1?4.4f:(float)pitch-.09f;
                text(stage.add(up.scale(-h*.5-.18)),label,0xfff5f8ff,Math.min(.020f,width/Math.max(1,font.width(label))));
                text(stage.add(up.scale(-h*.5-.45)),route,DeckRevealVfx.tint(card),Math.min(.021f,width/Math.max(1,font.width(route))));
            }
        }
        void band(SynchroVfx.Band b) {
            pose.pushPose();
            pose.translate(b.x(),b.y(),b.z());
            pose.mulPose(Axis.ZP.rotation((float)b.roll()));
            pose.mulPose(Axis.XP.rotation((float)b.pitch()));
            pose.mulPose(Axis.ZP.rotation((float)b.spin()));
            var v=buffers.getBuffer(RenderType.debugQuads());
            double r=b.radius(), w=b.width();
            boolean gold=b.gold()>0;
            int body=gold?0xffbf34:0x16f99c, rim=gold?0xfff5ac:0xbcffed;
            for (int i=0;i<72;i++) {
                double a=i*Math.PI/36, end=a+Math.PI/36;
                arc(v,a,end,r-1.65*w,r+1.65*w,0,0,b.color(body,.19));
                arc(v,a,end,r-w,r+w,0,0,b.color(body,.71+.14*Math.sin(a*6+b.spin()*5)));
                arc(v,a,end,r+w,r+w,-.54*w,.54*w,b.color(body,.61));
                arc(v,a,end,r+w,r+1.24*w,0,0,b.color(rim,.95));
                arc(v,a,end,r-1.19*w,r-w,0,0,b.color(rim,.84));
                if (i%2==0) arc(v,a,a+.028,r+1.4*w,r+(i%6==0?2.7:2)*w,0,0,b.color(rim,.94));
            }
            pose.popPose();
        }
        void arc(VertexConsumer v,double a,double b,double r,double s,double z,double h,int color) {
            var m=pose.last().pose();
            float x=(float)Math.cos(a),y=(float)Math.sin(a),u=(float)Math.cos(b),w=(float)Math.sin(b);
            v.addVertex(m,x*(float)r,y*(float)r,(float)z).setColor(color);
            v.addVertex(m,x*(float)s,y*(float)s,(float)h).setColor(color);
            v.addVertex(m,u*(float)s,w*(float)s,(float)h).setColor(color);
            v.addVertex(m,u*(float)r,w*(float)r,(float)z).setColor(color);
        }
        void drawPendulum(Arena a,PendulumVfx fx) {
            double t=fx.time();
            int sign=fx.owner()==0?-1:1;
            Vec3 base=a.cell(fx.owner(),0,2);
            pose.pushPose();
            pose.translate(base.x,base.y+.04,base.z);
            pose.mulPose(Axis.YP.rotation((float)Math.atan2(sign*a.board.dx(),sign*a.board.dz())));
            var v=buffers.getBuffer(RenderType.debugQuads());
            var matrix=pose.last().pose();
            fx.geometry(t,(x,y,z,c)->v.addVertex(matrix,(float)x,(float)y,(float)z).setColor(c));
            pose.popPose();
            fx.display(t,(code,slot,x,y,z,h,s)->{
                var center=base.add(a.point(sign*x,y+.04,sign*z));
                var tex=art(code);
                if (s!=null) {
                    // Draw the real scale on the near surface of the light column.
                    // Moving along the sight line keeps it centered in projection,
                    // without letting the translucent shell depth-mask the card.
                    Vec3 toward=eye.subtract(center);
                    double reach=Math.min(toward.length()*.35,.64*fx.lift(t));
                    Vec3 front=center.add(toward.normalize().scale(reach));
                    image(front,tex==null?UNKNOWN:tex,(float)h*RATIO,(float)h);
                    ArenaLabels.add(pose,front.add(0,h*.5+.25,0),"刻度 "+s,PendulumVfx.scaleTint(slot),.036f,4);
                    return;
                }
                // Reverse the UV direction on the back so text isn't mirrored.
                pose.pushPose();
                pose.translate(center.x,center.y,center.z);
                pose.mulPose(Axis.YP.rotation((float)Math.atan2(sign*a.board.dx(),sign*a.board.dz())));
                if (fx.defense()) pose.mulPose(Axis.ZP.rotationDegrees(90));
                boolean back=eye.subtract(center).dot(a.point(0,0,sign))<0;
                quad(tex==null?UNKNOWN:tex,(float)h*RATIO*(back?-1:1),(float)h,0xffffffff);
                pose.popPose();
            });
            if (fx.showingResult(t)) text(base.add(0,3.15,0),"灵摆召唤 × "+fx.event().count(),GOLD,.028f);
        }
        void drawSummon(Arena a,SummonVfx summon) {
            if (summon instanceof PendulumVfx fx) { drawPendulum(a,fx); return; }
            double scale=a.board.scale(), sin=Math.sin(summon.yaw()), cos=Math.cos(summon.yaw());
            Vec3 target=a.place(summon.event().src()).add(0,.53,0);
            double time=summon.time();
            if (summon instanceof SynchroVfx || summon instanceof LinkVfx) {
                pose.pushPose();
                float inv=(float)(1/scale);
                pose.scale(inv,inv,inv);
                pose.translate(0,a.vortexY(),0);
                pose.mulPose(Axis.YP.rotation((float)-summon.yaw()));
                if (summon instanceof SynchroVfx syn) syn.bands(time,this::band);
                if (summon instanceof LinkVfx link) {
                    var v=buffers.getBuffer(RenderType.debugQuads());
                    var m=pose.last().pose();
                    link.foreground(time,(x,y,z,c)->v.addVertex(m,(float)x,(float)y,(float)z).setColor(c));
                }
                pose.popPose();
            }
            summon.cards(time,(code,x,y,z,h,roll,land)->{
                Vec3 p=new Vec3(x*cos-z*sin,a.vortexY()+y,x*sin+z*cos).scale(1/scale);
                float height=(float)(h/scale*(1-land)+CARD_H*land);
                ResourceLocation texture=code>0?art(code):null;
                face(p.lerp(target,land));
                pose.mulPose(Axis.ZP.rotation((float)roll));
                if (summon instanceof RitualVfx ritual) {
                    var v=buffers.getBuffer(RenderType.debugQuads());
                    var m=pose.last().pose();
                    ritual.frame(time,(u,w,d,c)->v.addVertex(m,(float)u*height,(float)w*height,(float)d*height).setColor(c));
                }
                quad(texture==null?BACK:texture,height*RATIO,height,0xffffffff);
                pose.popPose();
            });
            if (time>summon.duration()-.72 && time<summon.duration()-.24) {
                double lift=summon instanceof LinkVfx?LinkVfx.Y+2.42:summon instanceof SynchroVfx?5.15:summon instanceof XyzVfx?2.29:summon instanceof RitualVfx?.82:1.65;
                text(new Vec3(0,(a.vortexY()+lift)/scale,0),summon.title()+"召唤 · "+name(summon.event().code()),
                        GOLD,(float)(.023/scale));
            }
        }
        void arrow(Arena a,Attack attack) {
            Vec3 start=a.place(attack.src()).add(0,.86,0);
            Vec3 end=attack.dst()<0?a.point(0,1.12,attack.src()<15?3.1:-3.1):a.place(attack.dst()).add(0,.86,0);
            Vec3 delta=end.subtract(start), dir=delta.normalize();
            Vec3 side=eye.subtract(start).cross(dir).normalize();
            if (side.lengthSqr()<.1) side=new Vec3(camera.getLeftVector());
            Vec3 tip=start.lerp(end,attack.tip()),neck=tip.subtract(dir.scale(Math.min(.29,delta.length()*.17)));
            stripe(start,end,side,.024,.024,0x99ff6543);
            stripe(start,neck,side,.068,.068,0xffff842b);
            stripe(neck,tip,side,.21,0,0xffffdf7d);
            stripe(start,neck,side,.026,.026,0xfffff3c4);
            if (attack.dst()>=0) cardPad(a,a.place(attack.dst()).add(0,.032,0),false,1.06,0xc0ff573c);
        }
        void stripe(Vec3 start,Vec3 end,Vec3 side,double w,double h,int color) {
            var v=buffers.getBuffer(RenderType.debugQuads());
            for (int i=0;i<4;i++) {
                Vec3 p=(i==0 || i==3?start:end).add(side.scale(switch(i){case 0 -> -w; case 1 -> -h; case 2 -> h; default -> w;}));
                v.addVertex(pose.last().pose(),(float)p.x,(float)p.y,(float)p.z).setColor(color);
            }
        }
        String zoneName(int zone) {
            return switch(zone) {
                case 1 -> "卡组"; case 2 -> "手牌"; case 16 -> "墓地";
                case 32 -> "除外"; case 64 -> "额外卡组"; default -> "";
            };
        }
        void offField(Arena a,Board.Link[] links,Board.Link link,boolean active,int accent) {
            int owner=link.owner(), zone=link.zone(), count=0, index=0;
            for (var l:links) if (l.src()<0 && l.zone()!=0) {
                count++;
                if (l.number()<link.number()) index++;
            }
            if (zone==0 || count==0) return;
            // Keep a compact, inspectable row between spotlights. Its axis depends
            // on where the viewer stands, not where they turn their crosshair.
            Vec3 base=a.point(0,2.06,0);
            Vec3 toward=base.subtract(eye);
            Vec3 left=new Vec3(toward.z,0,-toward.x).normalize();
            if (left.lengthSqr()<.1) left=new Vec3(1,0,0);
            double pitch=Math.min(1.12,4.3/Math.min(6,count));
            float height=(float)(pitch*1.18);
            int columns=Math.min(6,count-6*(index/6));
            Vec3 at=base.add(0,(index/6)*(height+.45),0).add(left.scale(pitch*((columns-1)*.5-index%6)));
            boolean done=switch(link.status()) { case "done","disabled","negated" -> true; default -> false; };
            int color=active?accent:done?0xffa1b4c7:owner==0?CYAN:CORAL;
            var texture=link.code()>0?art(link.code()):null;
            image(at,texture!=null?texture:link.code()==0?BACK:UNKNOWN,height*RATIO,height);
            String label=(active?"▶ ":"")+"C"+link.number()+" · "+zoneName(zone);
            inspectImage(a,at,height*RATIO,height,link.code(),a.board.name(owner)+" · "+label);
            float scale=(float)Math.min(.018,pitch/Math.max(1,Minecraft.getInstance().font.width(label)));
            text(at.add(0,height*.5+.13,0),label,color,scale);
            if (texture==null && link.code()>0) text(at.add(0,-height*.5-.09,0),name(link.code()),color,.01f);
        }
        void drawChain(Arena a,Board.Link[] links) {
            Board.Link current=links[0];
            for (var link:links) if (link.active()) { current=link; break; }
            int accent=switch(current.status()) {
                case "negated", "disabled" -> CORAL;
                case "done" -> 0xff82ffbc;
                case "solving" -> GOLD;
                default -> CYAN;
            };
            String stage=switch(current.status()) {
                case "negated" -> "发动无效";
                case "disabled" -> "效果无效";
                case "done" -> "已结算";
                case "solving" -> "正在结算";
                default -> "连锁中";
            };
            StringBuilder order=new StringBuilder();
            for (int i=0;i<links.length;i++) {
                var link=links[i];
                boolean active=link==current;
                if (link.src()<0) offField(a,links,link,active,accent);
                if (i>=a.board.state().chain()) continue;
                if (i<8) {
                    if (i>0) order.append("  →  ");
                    order.append(active?"[C":"C").append(link.number()).append(active?"]":"");
                } else if (i==8) order.append("  …  C1");
                if (link.src()<0 || !a.field.matches(link.src(),link.code())) continue;
                int stack=0;
                for (int j=0;j<i;j++) if (links[j].src()==link.src()) stack++;
                Vec3 base=a.place(link.src());
                var card=a.field.at(link.src(),clock);
                if (active) cardPad(a,base.add(0,.030,0),link.src()%15<7 && card!=null && card.defense(),1.04,(accent&0xffffff)|0xb0000000);
                var y=(link.src()%15<7?1.93:1.54)+stack*.26;
                text(base.add(0,y,0),(active?"▶ ":"")+"C"+link.number(),active?accent:0xffe7f3ff,active?.031f:.024f);
            }
            text(a.point(0,4.47,0),order.toString(),0xffc2ddff,.018f);
            boolean known=current.code()>0 && CardStore.hasCard(current.code());
            String origin=current.zone()==0?"":zoneName(current.zone())+" · ";
            String title=stage+"  C"+current.number()+"  ·  "+origin+(current.code()>0?name(current.code()):"未公开卡片");
            text(a.point(0,4.10,0),title,accent,.023f);
            if (known && !current.detail().isBlank()) {
                float scale=Math.min(.016f,7.4f/Math.max(1,Minecraft.getInstance().font.width(current.detail())));
                text(a.point(0,3.76,0),current.detail(),0xfff4f7ff,scale);
            }
        }
        Vec3 pile(Arena a,int owner,int column,int row,int count,String name,int tint,ResourceLocation top) {
            return pile(a,owner,a.cell(owner,column,row),count,name,tint,top);
        }
        Vec3 pile(Arena a,int owner,Vec3 base,int count,String name,int tint,ResourceLocation top) {
            frame(a,base,false,tint);
            // Group the paper lines so a large deck never costs dozens of textured cards.
            double height=Math.min(150,Math.max(0,count))*.008;
            Vec3 bottom=base.add(0,.023,0), surface=bottom.add(0,height,0);
            if (count>0) {
                int bands=Math.min(12,(count+2)/3);
                pose.pushPose();
                pose.translate(bottom.x,bottom.y,bottom.z);
                pose.mulPose(Axis.YP.rotation((float)Math.atan2(a.board.dx(),a.board.dz())));
                var v=buffers.getBuffer(RenderType.debugQuads());
                for (int i=0;i<bands;i++) {
                    float low=(float)(height*i/bands), high=(float)(height*(i+1)/bands);
                    float split=low+(high-low)*.72f;
                    rim(v,low,split,0xffd6b58a,0xffab8869);
                    rim(v,split,high,0xff633f30,0xff452d29);
                }
                pose.popPose();
                flat(a.board,surface,owner*15,false,top,0xffffffff);
            }
            Vec3 edge=a.point(0,height+.095,(owner==0?-1:1)*.47);
            text(base.add(edge),name+"  "+count,tint,.012f);
            return surface;
        }
        void rim(VertexConsumer v,float bottom,float top,int front,int side) {
            var matrix=pose.last().pose();
            float w=CARD_W*.5f,h=CARD_H*.5f;
            for (int i=0;i<4;i++) {
                float x=i<2?-w:w, z=i==0 || i==3?-h:h;
                float nextX=i%2==0?x:-x,nextZ=i%2==0?-z:z;
                int color=i%2==0?side:front;
                v.addVertex(matrix,x,bottom,z).setColor(color);
                v.addVertex(matrix,nextX,bottom,nextZ).setColor(color);
                v.addVertex(matrix,nextX,top,nextZ).setColor(color);
                v.addVertex(matrix,x,top,z).setColor(color);
            }
        }
        void frame(Arena a,Vec3 at,boolean sideways,int tint) {
            cardPad(a,at,sideways,1,(tint & 0xffffff)|0xd0000000);
            cardPad(a,at.add(0,.009,0),sideways,.95,0xef142039);
        }
        void cardPad(Arena a,Vec3 at,boolean sideways,double height,int color) {
            pad(a,at,sideways?height:height*RATIO,sideways?height*RATIO:height,color);
        }
        void pad(Arena a,Vec3 p,double width,double length,int color) {
            var v=buffers.getBuffer(RenderType.debugQuads());
            var b=a.board;
            for (int i=0;i<4;i++) {
                double u=(i<2?-1:1)*width*.5, w=(i==0 || i==3?-1:1)*length*.5;
                v.addVertex(pose.last().pose(),(float)(p.x+u*b.dz()+w*b.dx()),(float)p.y,(float)(p.z-u*b.dx()+w*b.dz())).setColor(color);
            }
        }
        void face(Vec3 at) {
            pose.pushPose(); pose.translate(at.x,at.y,at.z); pose.mulPose(camera.rotation());
        }
        void text(Vec3 at,String label,int color,float size) {
            ArenaLabels.add(pose,at,label,color,size,size>=.018f?2:1);
        }
        ResourceLocation art(int key) {
            CollectionArt.ensure(key);
            return CollectionArt.texture(key);
        }
        void flat(Board board,Vec3 at,int slot,boolean sideways,ResourceLocation texture,int tint) {
            // The top edge points away from the owner, independent of the spectator's camera.
            int sign=slot<15?-1:1;
            pose.pushPose();
            pose.translate(at.x,at.y,at.z);
            pose.mulPose(Axis.YP.rotation((float)Math.atan2(sign*board.dx(),sign*board.dz())));
            pose.mulPose(Axis.XP.rotationDegrees(-90));
            if (sideways) pose.mulPose(Axis.ZP.rotationDegrees(90));
            quad(texture,CARD_W,CARD_H,tint);
            pose.popPose();
        }
        double surfaceHit(Board board,Vec3 at,boolean sideways,Vec3 eye,Vec3 ray) {
            if (ray.y>=-1e-6) return Double.POSITIVE_INFINITY;
            double t=(at.y-eye.y)/ray.y;
            if (t<=0 || t>=18) return Double.POSITIVE_INFINITY;
            double x=eye.x+t*ray.x-at.x, z=eye.z+t*ray.z-at.z;
            double across=Math.abs(x*board.dz()-z*board.dx());
            double along=Math.abs(x*board.dx()+z*board.dz());
            return across<=(sideways?CARD_H:CARD_W)*.5 && along<=(sideways?CARD_W:CARD_H)*.5
                    ?t:Double.POSITIVE_INFINITY;
        }
        void upright(Vec3 at,ResourceLocation texture,float width,float height,int color) {
            // Follow the viewer horizontally only, so the card stays rooted on its slot.
            var toEye=eye.subtract(at);
            pose.pushPose();
            pose.translate(at.x,at.y,at.z);
            pose.mulPose(Axis.YP.rotation((float)Math.atan2(toEye.x,toEye.z)));
            quad(texture,width,height,color);
            pose.popPose();
        }
        void image(Vec3 at,ResourceLocation texture,float w,float h) {
            face(at);
            quad(texture,w,h,0xffffffff);
            pose.popPose();
        }
        void quad(ResourceLocation texture,float w,float h,int tint) {
            var v=buffers.getBuffer(RenderType.entityCutoutNoCull(texture));
            vertex(v,-w/2,h/2,0,0,tint); vertex(v,-w/2,-h/2,0,1,tint);
            vertex(v,w/2,-h/2,1,1,tint); vertex(v,w/2,h/2,1,0,tint);
        }
        void vertex(VertexConsumer v,float x,float y,float u,float z,int color) {
            v.addVertex(pose.last().pose(),x,y,0).setColor(color).setUv(u,z).setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(LightTexture.FULL_BRIGHT).setNormal(pose.last(),0,0,1);
        }
    }
}
