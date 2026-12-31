package com.mcduel.world;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;

/** Exhaustive public schema: no generic engine messages, logs, hidden zones or prompt strings. */
public record Board(String dimension, double x, double y, double z, double dx, double dz, double scale,
                    String first, String second, State state) {
    public Board { if (!(scale>=ArenaFit.MIN_SCALE && scale<=3.8)) scale=1; }
    public static final Gson JSON=new Gson();
    // A null defense means Link, not zero. Negative stats mean unknown.
    public record Combat(int attack,Integer defense,int printedAttack,int printedDefense) {}
    public record Token(String name,int level,int attribute,int race,boolean tuner) {}
    public record Card(int slot,int code,boolean hidden,boolean defense,boolean disabled,Integer scale,Combat combat,
                       Token token,int[] counters) {
        public Card {
            if (hidden || slot<0 || slot>=30) counters=null;
            if (hidden || slot<0 || slot>=30 || slot%15>=7) { combat=null; token=null; }
        }
        public Card(int slot,int code,boolean hidden,boolean defense,boolean disabled,Integer scale,Combat combat) {
            this(slot,code,hidden,defense,disabled,scale,combat,null,null);
        }
        public Card(int slot,int code,boolean hidden,boolean defense,boolean disabled,Integer scale) { this(slot,code,hidden,defense,disabled,scale,null); }
        public Card(int slot,int code,boolean hidden,boolean defense,boolean disabled) { this(slot,code,hidden,defense,disabled,null); }
        public Card(int slot,int code,boolean hidden,boolean defense) { this(slot,code,hidden,defense,false); }
    }
    // Transient only: do not put card identities in the resting board or add hidden slot indices.
    public record Transfer(int owner,int recipient,int code,String route,String source,Integer printedAttack) {
        public Transfer(int owner,int recipient,int code,String route) { this(owner,recipient,code,route,null,null); }
        public boolean confirmed() { return "CONFIRM".equals(route); }
    }
    public record Reveal(int number,int total,int durationMs,Transfer[] cards,int battleRound,int chainNumber,Integer targetSlot,int drawn) {
        public Reveal(int number,int total,int durationMs,Transfer[] cards,int battleRound,int chainNumber,Integer targetSlot) {
            this(number,total,durationMs,cards,battleRound,chainNumber,targetSlot,0);
        }
        public Reveal(int number,int total,int durationMs,Transfer[] cards,int battleRound,int chainNumber) {
            this(number,total,durationMs,cards,battleRound,chainNumber,null);
        }
        public Reveal(int number,int total,int durationMs,Transfer[] cards) { this(number,total,durationMs,cards,0,0); }
        public boolean targeting() { return targetSlot!=null && chainNumber>0 && "TARGET".equals(cards[0].route()); }
    }
    public record LinkPattern(int markers,int[] weights) {}
    // Synchro only: one entry per material (0 = ordinary or hidden, -1 = tuner of unknown level).
    public record Pendulum(int[] slots,Card[] pillars,boolean defense) {
        public Pendulum(int[] slots,Card[] pillars) { this(slots,pillars,false); }
    }
    public record Event(String kind,int src,int dst,int code,int count,int[] materials,Reveal reveal,int[] tunerLevels,LinkPattern linkPattern,Pendulum pendulum) {
        public Event(String kind,int src,int dst,int code,int count,int[] materials,Reveal reveal,int[] tunerLevels,LinkPattern linkPattern) { this(kind,src,dst,code,count,materials,reveal,tunerLevels,linkPattern,null); }
        public Event(String kind,int src,int dst,int code,int count,int[] materials,Reveal reveal,int[] tunerLevels) { this(kind,src,dst,code,count,materials,reveal,tunerLevels,null); }
        public Event(String kind,int src,int dst,int code,int count,int[] materials,Reveal reveal) { this(kind,src,dst,code,count,materials,reveal,null); }
        public Event(String kind,int src,int dst,int code,int count,int[] materials) { this(kind,src,dst,code,count,materials,null); }
        public Event(String kind,int src,int dst,int code,int count) { this(kind,src,dst,code,count,null); }
    }
    // Public slots only. A graveyard or hidden zone never needs a card index on the wire.
    public record Target(int slot,int owner,int zone) {}
    public record Link(int number,int src,int code,int owner,int zone,String detail,String status,boolean active,Target[] targets) {
        public Link { if (targets==null) targets=new Target[0]; }
        public Link(int number,int src,int code,int owner,int zone,String detail,String status,boolean active) {
            this(number,src,code,owner,zone,detail,status,active,null);
        }
    }
    public record Piles(int deck,int extra,int grave,int graveTop) {
        public Piles { if (grave<=0) graveTop=0; }
    }
    public record PublicZones(int[] grave,int[] removed,int[] extra,int[][] materials,int[] hand) {
        public PublicZones(int[] grave,int[] removed,int[] extra,int[][] materials) {
            this(grave,removed,extra,materials,null);
        }
        public PublicZones { if (hand==null) hand=new int[0]; }
        public static final PublicZones EMPTY=new PublicZones(new int[0],new int[0],new int[0],new int[0][]);
        public int[] attached(int slot) { return slot>=0 && slot<materials.length ? materials[slot] : new int[0]; }
    }
    public record State(int[] lp,int turn,int active,String phase,int winner,int chain,Card[] cards,Event[] events,Link[] links,Piles[] piles,DuelOpening.View opening,PublicZones[] zones,Integer gate) {
        public State(int[] lp,int turn,int active,String phase,int winner,int chain,Card[] cards,Event[] events,Link[] links,Piles[] piles,DuelOpening.View opening,PublicZones[] zones) {
            this(lp,turn,active,phase,winner,chain,cards,events,links,piles,opening,zones,null);
        }
        public State(int[] lp,int turn,int active,String phase,int winner,int chain,Card[] cards,Event[] events,Link[] links,Piles[] piles,DuelOpening.View opening) {
            this(lp,turn,active,phase,winner,chain,cards,events,links,piles,opening,null);
        }
        public State {
            if (zones==null || zones.length!=2) zones=new PublicZones[]{PublicZones.EMPTY,PublicZones.EMPTY};
            if (links==null) links=new Link[0];
            if (piles==null || piles.length!=2) piles=new Piles[]{new Piles(0,0,0,0),new Piles(0,0,0,0)};
        }
        public static State before(DuelOpening.View opening,Piles... initial) {
            return new State(new int[]{8000,8000},0,-1,"",-1,0,new Card[0],new Event[0],null,initial,opening);
        }
        public State resting() { return new State(lp,turn,active,phase,winner,chain,cards,new Event[0],links,piles,opening,zones,gate); }
    }
    public byte[] bytes() { return JSON.toJson(this).getBytes(StandardCharsets.UTF_8); }
    public String name(int seat) { return seat==0 ? first : second; }
}
