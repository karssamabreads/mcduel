import java.util.*;
import java.util.stream.*;
import com.mcduel.card.Deck;
import com.mcduel.world.MatchSeries;
import static com.mcduel.world.MatchSeries.*;
void require(boolean v) { if (!v) throw new AssertionError(); }
boolean play(MatchSeries s,int seat,int action) {return s.choose(seat,s.view(seat).revision(),action);}
void both(MatchSeries s,int value) {require(play(s,0,value)); require(play(s,1,value));}
void run() {
    var rules=new HashMap<Integer,Deck.Rule>();
    for (int i=1;i<=46;i++) rules.put(i,new Deck.Rule(i==41 || i==43?0x41:17,i,3));
    var deck=new Deck(IntStream.rangeClosed(1,40).boxed().toList(),List.of(41),List.of(42,43));
    var b=new Deck(deck.main(),List.of(),List.of(44));
    var s=new MatchSeries(deck,b,rules);
    require(play(s,0,1) && play(s,1,3) && s.stage()==Stage.FORMAT);
    require(play(s,0,3) && s.stage()==Stage.START && s.first()==-1);
    require(!play(s,1,2) && !play(s,0,1));
    s.start(false); s.result(0); s.result(1);
    require(s.view(0).wins()==1 && s.view(0).losses()==0 && s.view(0).champion()<0);
    both(s,1); require(s.stage()==Stage.SIDE && !play(s,0,SWAP+75*16));
    require(play(s,0,SWAP+1) && s.view(0).deck().equals(deck));
    require(!s.choose(0,s.view(0).revision()-1,SWAP));
    require(play(s,0,SWAP) && s.view(0).deck().main().getFirst()==42 && s.view(1).deck().equals(b));
    require(play(s,0,RESET) && s.view(0).deck().equals(deck));
    require(play(s,0,SWAP+60*16+1) && s.view(0).deck().extra().getFirst()==43);
    require(play(s,0,1) && !play(s,0,SWAP) && play(s,1,1));
    require(s.view(1).game()==2 && s.view(1).chooser()==1 && !play(s,0,1));
    require(play(s,1,1) && s.first()==1); s.start(true);
    require(s.deck(0).equals(b) && s.deck(1).extra().equals(List.of(43)));
    s.result(0); require(s.view(0).wins()==1 && s.view(0).losses()==1);
    both(s,1);both(s,1);require(s.view(1).chooser()==1 && play(s,1,2) && s.first()==0);
    s.start(false); s.result(1);require(s.view(1).wins()==2 && s.view(0).champion()==1);
    both(s,1);require(s.stage()==Stage.START && s.first()==-1 && s.view(0).wins()==0 && s.deck(1).equals(deck));
    s.start(false);s.result(2);both(s,1);both(s,1);require(s.stage()==Stage.START && s.first()==-1);
    s.start(false);s.result(0);both(s,1);both(s,1);s.start(false);s.result(1);require(s.view(0).champion()==2);
    var single=new MatchSeries(deck,b,rules);both(single,1);require(single.stage()==Stage.START);single.start(true);single.result(1);
    require(single.view(0).champion()==1 && single.view(1).deck()==null);
    both(single,1);require(single.stage()==Stage.START && single.view(0).game()==1);
    var shutout=new MatchSeries(deck,b,rules);both(shutout,3);shutout.start(false);shutout.result(1);both(shutout,1);both(shutout,1);shutout.start(true);shutout.result(0);
    require(shutout.view(0).champion()==0 && shutout.view(0).wins()==2 && shutout.view(0).game()==2);
    System.out.println("通过：双人确认、两种赛制掷骰开局、换备与非法换卡拦截、败者选择、先后攻交换、2:0、2:1、平局、再战还原、BO1");
}
boolean ok=false;
try {run();ok=true;}catch(Throwable t){t.printStackTrace();}
/exit ok?0:1
