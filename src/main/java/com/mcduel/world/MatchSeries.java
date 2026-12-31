package com.mcduel.world;

import com.mcduel.card.Deck;
import java.util.ArrayList;
import java.util.Map;

/** One authoritative match. Seat order follows the engine; the complete player record moves with it. */
public final class MatchSeries {
    public enum Stage { FORMAT, ORDER, START, PLAY, RESULT, SIDE }
    public static final int EXIT=0, CONFIRM=1, RESET=2, SWAP=100;
    public record View(Stage stage,int revision,int seat,int bestOf,int game,int wins,int losses,
                       int winner,int champion,int choice,int otherChoice,int chooser,String notice,
                       Deck deck,int theirExtra,int theirSide) {}
    private static final class Player {
        final Deck original;
        Deck playing, draft;
        int wins, choice, revision;
        String notice="";
        Player(Deck deck) { original=playing=draft=deck; }
    }
    private final Player[] players;
    private final Map<Integer,Deck.Rule> rules;
    private int bestOf,game=1,winner=-1,champion=-1,chooser=-1,first=-1;
    private Stage stage=Stage.FORMAT;
    private String message="";
    public MatchSeries(Deck a,Deck b,Map<Integer,Deck.Rule> rules) {
        players=new Player[]{new Player(a),new Player(b)}; this.rules=rules;
    }
    public Stage stage() { return stage; }
    public Deck deck(int seat) { return players[seat].playing; }
    public int first() { return first; }
    public View view(int n) {
        var p=players[n]; var other=players[1-n];
        // No opponent's draft or unrevealed hand choice ever crosses the network.
        return new View(stage,p.revision,n,bestOf,game,p.wins,other.wins,winner,champion,p.choice,
                stage==Stage.FORMAT?other.choice:other.choice==0?0:1,chooser,p.notice.isEmpty()?message:p.notice,
                stage==Stage.SIDE?p.draft:null,other.playing.extra().size(),other.playing.side().size());
    }
    private void advance(Stage next,String text) {
        stage=next; message=text;
        for (var p:players) { p.choice=0; p.notice=""; p.revision++; }
    }
    public void start(boolean reverse) {
        if (reverse) { var p=players[0]; players[0]=players[1]; players[1]=p; }
        winner=chooser=first=-1;
        advance(Stage.PLAY,"");
    }
    public void result(int side) {
        if (stage!=Stage.PLAY || side<0) return;
        winner=Math.min(2,side);
        if (winner<2) players[winner].wins++;
        if (bestOf==1 || game>=3 || players[0].wins==2 || players[1].wins==2) {
            int d=players[0].wins-players[1].wins;
            champion=d==0?2:d>0?0:1;
        }
        advance(Stage.RESULT,"");
    }
    private void newMatch() {
        for (var p:players) { p.wins=0; p.playing=p.draft=p.original; }
        game=1; winner=champion=chooser=first=-1;
        advance(Stage.START,"");
    }
    /** Return true only for a valid action on this player's current private screen. */
    public boolean choose(int n,int revision,int value) {
        if (n<0 || n>1 || value<=0) return false;
        Player p=players[n], other=players[1-n];
        if (revision!=p.revision || p.choice!=0 && stage!=Stage.FORMAT) return false;
        switch (stage) {
            case FORMAT -> {
                if (value!=1 && value!=3) return false;
                p.choice=value; p.revision++;
                if (other.choice==value) { bestOf=value; newMatch(); }
            }
            case ORDER -> {
                if (n!=chooser || value>2) return false;
                first=value==1?n:1-n;
                advance(Stage.START,"");
            }
            case RESULT -> {
                if (value!=CONFIRM) return false;
                p.choice=1; p.revision++;
                if (other.choice==1) {
                    if (champion>=0) newMatch();
                    else {
                        for (var q:players) q.draft=q.playing;
                        advance(Stage.SIDE,"");
                    }
                }
            }
            case SIDE -> {
                if (value==RESET) { p.draft=p.playing; p.notice="已还原本次换备"; }
                else if (value>=SWAP) {
                    int index=(value-SWAP)/16, reserve=(value-SWAP)%16;
                    int zone=index>=60?1:0;
                    if (zone==1) index-=60;
                    if (index>=p.draft.zone(zone).size() || reserve>=p.draft.side().size()) return false;
                    var out=new ArrayList<>(p.draft.zone(zone)); var side=new ArrayList<>(p.draft.side());
                    side.set(reserve,out.set(index,side.get(reserve)));
                    var candidate=new Deck(zone==0?out:p.draft.main(),zone==1?out:p.draft.extra(),side);
                    String error=candidate.check(rules,false);
                    if (error.isEmpty()) { p.draft=candidate; p.notice="交换成功"; }
                    else p.notice=error;
                } else if (value==CONFIRM && p.draft.check(rules,false).isEmpty()) {
                    p.choice=1; p.notice="已确认换备";
                    if (other.choice==1) {
                        for (var q:players) q.playing=q.draft;
                        game++; chooser=winner==2?-1:1-winner;
                        advance(chooser<0?Stage.START:Stage.ORDER,chooser<0?"上一局平局，重新掷骰":"上一局败者选择先后攻");
                    }
                } else return false;
                p.revision++;
            }
            default -> { return false; }
        }
        return true;
    }
}
