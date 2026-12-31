package com.mcduel.world;

import com.mcduel.card.CardStore;
import com.mcduel.card.Deck;
import com.mcduel.collection.DeckData;
import com.mcduel.item.DuelDiskItem;
import com.mcduel.network.DuelWire;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.mcduel.network.DuelWire.*;

/** All world, seat and audience mutations run on the logical server thread. */
public final class WorldDuels {
    private record Invite(ServerPlayer from,ServerPlayer to,int expires) {
        boolean involves(ServerPlayer p) { return p==from || p==to; }
    }
    private static final List<Invite> invitations=new ArrayList<>();
    private static final List<Match> matches=new ArrayList<>();
    private static final byte[] EMPTY=new byte[0];
    public static void init() {
        var home=net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("mcduel").toAbsolutePath();
        Thread.ofPlatform().daemon().name("mcduel-arena-cleanup").start(()->ArenaWork.cleanup(home));
        var bus=NeoForge.EVENT_BUS;
        bus.addListener(RegisterCommandsEvent.class,WorldDuels::commands);
        bus.addListener(ServerTickEvent.Post.class,e->{
            int tick=e.getServer().getTickCount();
            e.getServer().getPlayerList().getPlayers().forEach(WornDisks::tick);
            invitations.removeIf(i->{
                if (tick>=i.expires || !eligible(i.from,i.to)) return true;
                if (WornDisks.ready(i.from) && DuelDiskItem.worn(i.to)) return false;
                tell(i.from,"决斗盘已放下或卸下，邀请已取消。");
                tell(i.to,"决斗盘已放下或卸下，邀请已取消。");
                return true;
            });
            matches.removeIf(m->m.tick(tick));
        });
        bus.addListener(PlayerEvent.PlayerLoggedOutEvent.class,e->{
            if (e.getEntity() instanceof ServerPlayer p) {
                WornDisks.forget(p);
                leave(p,"玩家离线，对局结束。");
            }
        });
        bus.addListener(ServerStoppingEvent.class,e->{
            for (Match m:matches) m.engine.close();
            matches.clear(); invitations.clear(); WornDisks.reset();
        });
    }
    private static void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("mcduel")
            .then(Commands.literal("disk").executes(c->toggleDisk(c.getSource().getPlayerOrException())))
            .then(Commands.literal("invite").then(Commands.argument("player",EntityArgument.player())
                .executes(c->invite(c.getSource().getPlayerOrException(),EntityArgument.getPlayer(c,"player")))))
            .then(Commands.literal("accept").executes(c->accept(c.getSource().getPlayerOrException())))
            .then(Commands.literal("leave").executes(c->leave(c.getSource().getPlayerOrException(),"玩家退出了决斗。"))));
    }
    private static int tell(ServerPlayer p,String message) {
        if (!p.isRemoved()) p.sendSystemMessage(Component.literal("§b[决斗] §r"+message));
        return 0;
    }
    private static boolean eligible(ServerPlayer a,ServerPlayer b) {
        return a!=b && a.level()==b.level() && a.isAlive() && b.isAlive() && !a.isSpectator() && !b.isSpectator()
                && a.distanceToSqr(b)<=24*24 && !a.isRemoved() && !b.isRemoved();
    }
    private static boolean busy(ServerPlayer p) { return matches.stream().anyMatch(m->m.seat(p)>=0); }
    private static int toggleDisk(ServerPlayer p) {
        if (!p.isAlive() || p.isSpectator() || !DuelDiskItem.worn(p)) return tell(p,"请先佩戴决斗盘。");
        if (busy(p)) return tell(p,"决斗期间不能放下决斗盘。");
        var motion=WornDisks.motion(p);
        if (p.level().getGameTime()<motion.end()) return tell(p,"请等待决斗盘动作完成。");
        WornDisks.aim(p,!motion.opening());
        String action = DuelDiskItem.liftOnly(DuelDiskItem.equipped(p))
                ? (motion.opening()?"正在放下手臂…":"正在抬手…")
                : (motion.opening()?"正在收起决斗盘…":"正在展开决斗盘…");
        p.displayClientMessage(Component.literal(action),true);
        return 1;
    }
    private static int invite(ServerPlayer a, ServerPlayer b) {
        if (!DuelDiskItem.worn(a)) return tell(a,"请先佩戴决斗盘。");
        if (!WornDisks.ready(a)) return tell(a,"请先举起决斗盘，等动作完成后再发起邀请。");
        if (!eligible(a,b) || !a.hasLineOfSight(b)) return tell(a,"请邀请同维度、视线内 24 格以内的另一位玩家。");
        if (busy(a)||busy(b)) return tell(a,"其中一人已在决斗中。");
        if (!DuelDiskItem.worn(b)) return tell(a,"对方还没佩戴决斗盘。戴好即可接受邀请，无需提前举起。");
        if (CardStore.poolSize()==0) return tell(a,"主机没有安装卡包，无法开局。其他玩法不受影响。");
        if (invitations.stream().anyMatch(i->i.involves(a)||i.involves(b))) return tell(a,"已有待处理的邀请。用 /mcduel accept 接受或 /mcduel leave 取消。");
        invitations.add(new Invite(a,b,a.getServer().getTickCount()+600));
        tell(a,"已邀请 "+b.getScoreboardName()+"，等待对方接受。建议在平地相隔 8 至 12 格站好。");
        b.sendSystemMessage(Component.literal("§b[决斗] §f"+a.getScoreboardName()+" 邀请你决斗，30 秒内有效。接受后将自动举起决斗盘。 ")
            .append(Component.literal("§a[接受]").withStyle(s->s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,"/mcduel accept"))))
            .append(Component.literal(" §c[拒绝]").withStyle(s->s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,"/mcduel leave")))));
        return 1;
    }
    private static int accept(ServerPlayer p) {
        Invite invite=invitations.stream().filter(i->i.to==p).findFirst().orElse(null);
        if (invite==null || !eligible(invite.from,p) || !invite.from.hasLineOfSight(p)) return tell(p,"没有有效邀请，请靠近对方并保持彼此可见。");
        var a=invite.from;
        if (!DuelDiskItem.worn(p)) return tell(p,"请先佩戴决斗盘，接受后会自动举起。");
        if (!WornDisks.ready(a)) return tell(p,"对方的决斗盘已放下或卸下，请重新邀请。");
        if (a.position().subtract(p.position()).horizontalDistance()<6 || Math.abs(a.getY()-p.getY())>3)
            return tell(p,"请在平地相隔 6 到 24 格站好，再接受邀请。");
        if (matches.size()>=4) return tell(p,"已有四场对局，请稍后再试。");
        // Keep the tabletop above the higher footing on a one-block step.
        Vec3 center=a.position().lerp(p.position(),0.5).add(0,Math.abs(a.getY()-p.getY())*.5,0);
        Vec3 delta=p.position().subtract(a.position()).multiply(1,0,1);
        Vec3 axis=delta.normalize();
        ArenaFit fit=new ArenaFit(delta.length(),axis.x,axis.z);
        for (Match other:matches) if (other.level==p.level()) {
            double separation=other.center.subtract(center).horizontalDistance();
            fit.neighbour(separation,other.scale);
            if (separation<10 || fit.scale()<ArenaFit.MIN_SCALE)
                return tell(p,"离另一处决斗场太近，请换一处空地。");
        }
        fitGround(p.serverLevel(),center,fit);
        if (fit.scale()<ArenaFit.MIN_SCALE)
            return tell(p,"两人中间的平地不够，请避开墙壁和坑洞，站好后再次接受邀请。");
        invitations.remove(invite);
        var previous=CardStore.snapshot();
        var pool=CardStore.reload();
        boolean cardsChanged=!previous.names.keySet().equals(pool.names.keySet());
        if (cardsChanged) com.mcduel.network.BoosterWire.libraryChanged();
        if (cardsChanged || !previous.settings.equals(pool.settings) || !previous.deckError.equals(pool.deckError))
            com.mcduel.network.RuleWire.broadcast(p.getServer());
        Deck[] decks=new Deck[2];
        for (int i=0; i<2; i++) {
            var owner=i==0?a:p;
            var book=DeckData.get(owner).book(owner.getUUID());
            var selected=book.find(book.active());
            String error=pool.deckError;
            if (selected==null) error="还没有选择出战卡组";
            else {
                decks[i]=selected.deck();
                if (error.isEmpty()) error=decks[i].check(pool.rules,false);
                if (error.isEmpty()) error=DeckData.shortage(owner,selected.id(),decks[i]);
            }
            if (!error.isEmpty()) {
                tell(owner,error+"。右键决斗者信息终端进入组卡，构筑后选择保存出战。");
                return tell(i==0?p:a,"对方的卡组未通过主机检查，请调整后重新邀请。");
            }
        }
        if (!WornDisks.motion(p).opening()) WornDisks.aim(p,true);
        matches.add(new Match(a,p,center,axis,fit.scale(),pool,decks));
        return 1;
    }
    // Once per acceptance, not per frame. Ignore grass and flowers, but keep
    // the scaled table and its portraits away from walls, ledges and ceilings.
    private static void fitGround(ServerLevel level,Vec3 center,ArenaFit fit) {
        var pos=new BlockPos.MutableBlockPos();
        int radius=fit.radius(), cx=(int)Math.floor(center.x), cz=(int)Math.floor(center.z);
        int bottom=(int)Math.floor(center.y-.01)-1;
        for (int x=cx-radius;x<=cx+radius;x++) for (int z=cz-radius;z<=cz+radius;z++) {
            if (fit.scale()<ArenaFit.MIN_SCALE) return;
            double contact=fit.contact(x+.5-center.x,z+.5-center.z);
            if (contact>fit.scale()+.02) continue;
            if (!level.hasChunkAt(pos.set(x,bottom,z))) { fit.obstacle(contact,0); continue; }
            boolean supported=false;
            for (int y=bottom;y<=center.y+fit.height()+.03;y++) {
                pos.set(x,y,z);
                var state=level.getBlockState(pos);
                if (state.isAir()) continue;
                var shape=state.getCollisionShape(level,pos);
                if (shape.isEmpty()) continue;
                double top=y+shape.max(Direction.Axis.Y)-center.y;
                if (top<=.03) { supported|=top>=-1.01; continue; }
                fit.obstacle(contact,y+shape.min(Direction.Axis.Y)-center.y);
                break;
            }
            if (!supported) fit.obstacle(contact,0);
        }
    }
    private static int leave(ServerPlayer p,String reason) {
        invitations.removeIf(i->{
            if (!i.involves(p)) return false;
            tell(i.from,"邀请已取消。"); tell(i.to,"邀请已取消。"); return true;
        });
        matches.removeIf(m->{
            if (m.seat(p)<0) { m.viewers.remove(p); return false; }
            return m.finish(reason);
        });
        return 1;
    }
    public static void input(ServerPlayer p,DuelWire.Input in) {
        for (Match m:matches) if (m.id.equals(in.match()) && m.seat(p)>=0) { m.action(p,in); break; }
    }

    private static final class Match {
        final UUID id=UUID.randomUUID();
        final ServerPlayer[] players;
        final ServerLevel level;
        final Vec3 center;
        Vec3 axis;
        DuelOpening opening;
        final double scale;
        final Set<ServerPlayer> viewers=new HashSet<>();
        WorldEngine engine;
        final MatchSeries series;
        final java.nio.file.Path root;
        boolean menu, needEngine;
        final Board.Piles[] initial=new Board.Piles[2];
        final boolean[] confirmed=new boolean[2];
        final int[] actions=new int[2];
        int deadline, duelNumber, resultMenuAt;
        boolean checking,started;
        byte[] resting;
        String failure;
        Match(ServerPlayer a,ServerPlayer b,Vec3 center,Vec3 axis,double scale,CardStore.Snapshot pool,Deck[] decks) {
            players=new ServerPlayer[]{a,b}; level=a.serverLevel(); this.center=center;
            this.axis=axis; this.scale=scale;
            deadline=a.getServer().getTickCount()+1800;
            for (int i=0;i<2;i++) initial[i]=new Board.Piles(decks[i].main().size(),decks[i].extra().size(),0,0);
            root=pool.root;
            series=new MatchSeries(decks[0],decks[1],pool.rules);
            engine=new WorldEngine(id,root,decks[0],decks[1]);
            for (var p:players) tell(p,"正在核对主机与参战者的卡包，请留在场边。输入 /mcduel leave 可退出。");
        }
        int seat(ServerPlayer p) { return p==players[0]?0 : p==players[1]?1 : -1; }
        void action(ServerPlayer player,DuelWire.Input in) {
            int n=seat(player);
            if (failure!=null || player.level()!=level || n<0) return;
            if (in.action()==READY && checking && !confirmed[n]) {
                if (in.x()!=0) {
                    tell(player,"本地缺少本局所需的卡片，请把完整基础卡包放入 config/mcduel/cards 后再邀请。");
                    failure="参战者卡包不完整，未开局。可以继续游玩或在场边旁观。";
                    return;
                }
                confirmed[n]=true;
                return;
            }
            if (menu) {
                if (in.action()!=SERIES_PICK || actions[n]++>=4) return;
                if (in.x()==MatchSeries.EXIT) {
                    failure=player.getScoreboardName()+" 已离开决斗，对局结束。";
                    return;
                }
                var before=series.stage();
                if (!series.choose(n,in.y(),in.x())) return;
                int tick=player.getServer().getTickCount();
                if (series.stage()!=before) deadline=tick+20*180;
                if (series.stage()==MatchSeries.Stage.START) {
                    if (needEngine) {
                        // A fresh, already shuffled core for every duel. Never mutate a saved deck.
                        needEngine=false;
                        Arrays.fill(confirmed,false);
                        checking=false;
                        engine=new WorldEngine(UUID.randomUUID(),root,series.deck(0),series.deck(1));
                        sendMenu();
                    } else beginOpening(tick);
                } else if (before==MatchSeries.Stage.SIDE && series.stage()==before && in.x()!=MatchSeries.CONFIRM) {
                    sendMenu(n); // draft swaps never update the opponent's screen
                } else sendMenu();
                return;
            }
            if (opening!=null) {
                if (opening.input(player.getServer().getTickCount(),n,in.action(),in.x())) publishOpening();
                return;
            }
            if (started && in.action()==SURRENDER && in.x()==duelNumber && series.stage()==MatchSeries.Stage.PLAY) {
                int winner=1-n;
                Board.State s=Board.JSON.fromJson(new String(resting,StandardCharsets.UTF_8),Board.class).state();
                endGame(s,winner,player.getServer().getTickCount(),true);
                for (var p:viewers) tell(p,player.getScoreboardName()+" 投降，"+players[winner].getScoreboardName()+" 赢得本局。");
                return;
            }
            if (started && in.action()==MENU_PICK) {
                // Negative x is reserved for a seat-local menu revision. Normal clicks
                // can never reach this path, and no engine response comes from the client.
                if (in.x()>0 && in.y()>=0 && in.y()<4096 && actions[n]++<5)
                    engine.submit(n+" CLICK "+(-in.x())+" "+in.y()+" 0");
                return;
            }
            if (started && in.action()==TIMING) {
                if ((in.x()==0 || in.x()==1) && actions[n]++<4) engine.submit(n+" TIMING "+in.x()+" 0 0");
                return;
            }
            if (!started || in.action()<MOVE || in.action()>1 || in.x()<0 || in.x()>=1280 || in.y()<0 || in.y()>=720 || actions[n]++>=3) return;
            engine.submit(n+(in.action()==MOVE?" MOVE ":" CLICK ")+in.x()+" "+in.y()+" "+in.action());
        }
        void endGame(Board.State s,int winner,int tick,boolean surrender) {
            // Lock the result now, not after the animation. No further click or
            // surrender may reach the stopped engine or change the score twice.
            series.result(winner);
            started=false; needEngine=true;
            engine.close();
            int delay=DuelEnding.delayTicks(surrender,s.lp());
            resultMenuAt=tick+delay+DuelEnding.SHOW_TICKS;
            deadline=resultMenuAt+20*180;
            var events=Arrays.copyOf(s.events(),s.events().length+1);
            events[events.length-1]=new Board.Event(DuelEnding.CUE,-1,-1,0,delay);
            var result=new Board.State(s.lp(),s.turn(),s.active(),s.phase(),winner,0,s.cards(),
                    events,null,s.piles(),null,s.zones());
            syncViewers();
            byte[] update=board(result);
            // Late arrivals see the final board without replaying the last blow.
            resting=board(result.resting());
            for (var p:viewers) send(p,id,BOARD,update);
        }
        void sendMenu(int n) {
            send(players[n],id,SERIES,Board.JSON.toJson(series.view(n)).getBytes(StandardCharsets.UTF_8));
        }
        void sendMenu() { menu=true; sendMenu(0); sendMenu(1); }
        void beginOpening(int tick) {
            started=false; menu=false;
            deadline=tick+20*180;
            opening=series.first()<0?new DuelOpening(()->level.random.nextInt(6)+1):DuelOpening.decided(tick,series.first());
            // Match IDs are reused across side decking and rematches; old confirms must expire.
            byte[] gameInfo=java.nio.ByteBuffer.allocate(5).putInt(++duelNumber).put((byte)series.view(0).bestOf()).array();
            for (var p:players) {
                send(p,id,OPEN,gameInfo);
                tell(p,(series.first()<0?"请掷骰决定先后攻。":"先后攻已确定。")+"Esc 回到场边，F9 返回当前决斗，/mcduel leave 退出。");
            }
            publishOpening();
        }
        void publishOpening() {
            syncViewers();
            resting=board(Board.State.before(opening==null?null:opening.view(),initial));
            for (var p:viewers) send(p,id,BOARD,resting);
        }
        void startEngine(int tick) {
            // Core seat 0 goes first. Reverse seats, decks and table direction together,
            // retaining both players' physical ends of the field and private connections.
            boolean reverse=opening.view().first()==1;
            if (reverse) {
                var t=players[0]; players[0]=players[1]; players[1]=t;
                axis=axis.scale(-1);
            }
            series.start(reverse);
            if (reverse) { var t=initial[0]; initial[0]=initial[1]; initial[1]=t; }
            opening=null; started=true; deadline=tick+1800;
            engine.submit(reverse?"START 1":"START 0");
        }
        boolean tick(int tick) {
            if (failure!=null) return finish(failure);
            for (var p:players) if (p.isRemoved() || p.level()!=level || !p.isAlive() || p.isSpectator() || p.position().distanceToSqr(center)>32*32)
                return finish("参战者离开场地、死亡或切换维度，决斗已结束。");
            // Keep the world visible through the invitee's deployment, even with an instant card check.
            if (!started && opening==null) {
                for (var p:players) if (!WornDisks.motion(p).opening()) return finish("开局前卸下了决斗盘，决斗已取消。");
                if (checking && confirmed[0] && confirmed[1] && WornDisks.ready(players[0]) && WornDisks.ready(players[1])) {
                    checking=false;
                    if (series.stage()==MatchSeries.Stage.FORMAT) {
                        deadline=tick+20*180;
                        publishOpening(); // Show the empty table, not dice, throughout format selection.
                        sendMenu();
                    } else beginOpening(tick);
                }
            }
            if (tick>=deadline) return finish(resting==null?"准备决斗超时。":"长时间没有推进对局，已收起场地。");
            if (opening!=null) {
                if (opening.tick(tick)) publishOpening();
                if (opening.ready(tick)) startEngine(tick);
            }
            Arrays.fill(actions,0);
            if (resting!=null && tick%10==0) syncViewers();
            if (resultMenuAt!=0 && tick>=resultMenuAt) {
                resultMenuAt=0;
                sendMenu();
            }
            if (needEngine) return false;
            for (int i=0;i<8;i++) {
                var out=engine.output.poll();
                if (out==null) break;
                byte[] data=out.data();
                switch(out.channel()) {
                    case 0,1 -> { if (started) send(players[out.channel()],id,FRAME,data); }
                    case 2 -> {
                        if (!started) return finish("未完成赛前检查。");
                        Board.State state=Board.JSON.fromJson(new String(data,StandardCharsets.UTF_8),Board.State.class);
                        if (state.winner()>=0) {
                            endGame(state,state.winner(),tick,false);
                            return false;
                        }
                        deadline=tick+20*60*15;
                        syncViewers();
                        byte[] update=board(state);
                        resting=state.events().length==0?update:board(state.resting());
                        for (var p:viewers) send(p,id,BOARD,update);
                    }
                    case 3 -> { return finish(new String(data,StandardCharsets.UTF_8)); }
                    case 5 -> { return finish("收到过期的再战请求，请重新邀请。"); }
                    case 4 -> {
                        if (checking || started) return finish("重复的赛前检查。");
                        int[] required=Board.JSON.fromJson(new String(data,StandardCharsets.UTF_8),int[].class);
                        if (required.length==0 || Arrays.stream(required).anyMatch(c->!CardStore.hasCard(c))) return finish("出战卡组不符合主机卡表。");
                        checking=true;
                        // Only the server needs the union. Otherwise comparing two preflight
                        // packets would let an opponent identify a player's private swaps.
                        for (int seat=0;seat<2;seat++) {
                            Deck local=series.deck(seat);
                            var own=new TreeSet<Integer>(local.main());
                            own.addAll(local.extra()); own.addAll(local.side());
                            send(players[seat],id,CHECK,Board.JSON.toJson(own).getBytes(StandardCharsets.UTF_8));
                        }
                    }
                }
            }
            return false;
        }
        byte[] board(Board.State s) {
            return new Board(level.dimension().location().toString(),center.x,center.y,center.z,axis.x,axis.z,scale,
                    players[0].getScoreboardName(),players[1].getScoreboardName(),s).bytes();
        }
        void syncViewers() {
            viewers.removeIf(p->{
                if (!p.isRemoved() && p.level()==level && p.position().distanceToSqr(center)<=48*48) return false;
                if (!p.isRemoved()) send(p,id,REMOVE,EMPTY);
                return true;
            });
            for (var p:level.players()) if (p.position().distanceToSqr(center)<=48*48 && viewers.add(p) && resting!=null)
                send(p,id,BOARD,resting);
        }
        boolean finish(String reason) {
            engine.close();
            viewers.addAll(List.of(players));
            for (var p:viewers) if (!p.isRemoved()) send(p,id,REMOVE,EMPTY);
            for (var p:players) tell(p,reason);
            return true;
        }
    }
}
