#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Message-stream decoder for the ocgcore game message protocol.

This is a clean-room Python implementation written for the headless test bot.
Message layouts were cross-checked against:
  * ygomc (GPL-3.0) `MsgCodec.java` at
    https://github.com/xm1221/Yu-Gi-Oh-in-Minecraft (common/src/main/java/cn/xm1221/ygomc/common/ocg/msg/MsgCodec.java)
    - used as a protocol reference only, not copied as a runtime dependency;
  * the local YGOPro2 client's `smallYgopro.Analyse` (decompiled copy under analysis/);
  * the upstream ygopro-core source (MIT/other) for the same message IDs.

The core's message stream is a flat concatenation of messages with no length
prefix: [u8 type][payload...].  The only way to advance is to decode each
message completely; any field-size mistake permanently desynchronises the
stream.  Unknown message types raise ProtocolError with offset + nearby bytes
so a mismatch can be diagnosed quickly.

All integers are little-endian.  `location` fields are u32 in the wire format
(they are often a small bitmask such as 0x04 = MZONE).
"""

from __future__ import annotations

# ---------------------------------------------------------------------------
# Message type IDs (ocgcore/common.h MSG_*)
# ---------------------------------------------------------------------------
RETRY = 1
HINT = 2
WIN = 5
SELECT_BATTLECMD = 10
SELECT_IDLECMD = 11
SELECT_EFFECTYN = 12
SELECT_YESNO = 13
SELECT_OPTION = 14
SELECT_CARD = 15
SELECT_CHAIN = 16
SELECT_PLACE = 18
SELECT_POSITION = 19
SELECT_TRIBUTE = 20
SELECT_COUNTER = 22
SELECT_SUM = 23
SELECT_DISFIELD = 24
SORT_CARD = 25
SELECT_UNSELECT_CARD = 26
CONFIRM_DECKTOP = 30
CONFIRM_CARDS = 31
SHUFFLE_DECK = 32
SHUFFLE_HAND = 33
SWAP_GRAVE_DECK = 35
SHUFFLE_SET_CARD = 36
REVERSE_DECK = 37
DECK_TOP = 38
SHUFFLE_EXTRA = 39
NEW_TURN = 40
NEW_PHASE = 41
CONFIRM_EXTRATOP = 42
MOVE = 50
POS_CHANGE = 53
SET = 54
SWAP = 55
FIELD_DISABLED = 56
SUMMONING = 60
SUMMONED = 61
SPSUMMONING = 62
SPSUMMONED = 63
FLIPSUMMONING = 64
FLIPSUMMONED = 65
CHAINING = 70
CHAINED = 71
CHAIN_SOLVING = 72
CHAIN_SOLVED = 73
CHAIN_END = 74
CHAIN_NEGATED = 75
CHAIN_DISABLED = 76
RANDOM_SELECTED = 81
BECOME_TARGET = 83
DRAW = 90
DAMAGE = 91
RECOVER = 92
EQUIP = 93
LPUPDATE = 94
CARD_TARGET = 96
CANCEL_TARGET = 97
PAY_LPCOST = 100
ADD_COUNTER = 101
REMOVE_COUNTER = 102
ATTACK = 110
BATTLE = 111
ATTACK_DISABLED = 112
DAMAGE_STEP_START = 113
DAMAGE_STEP_END = 114
MISSED_EFFECT = 120
TOSS_COIN = 130
TOSS_DICE = 131
ROCK_PAPER_SCISSORS = 132
HAND_RES = 133
ANNOUNCE_RACE = 140
ANNOUNCE_ATTRIB = 141
ANNOUNCE_CARD = 142
ANNOUNCE_NUMBER = 143
CARD_HINT = 160
TAG_SWAP = 161
RELOAD_FIELD = 162
AI_NAME = 163
SHOW_HINT = 164
PLAYER_HINT = 165
MATCH_KILL = 170
CUSTOM_MSG = 180

NAMES = {
    RETRY: "RETRY", HINT: "HINT", WIN: "WIN",
    SELECT_BATTLECMD: "SELECT_BATTLECMD", SELECT_IDLECMD: "SELECT_IDLECMD",
    SELECT_EFFECTYN: "SELECT_EFFECTYN", SELECT_YESNO: "SELECT_YESNO",
    SELECT_OPTION: "SELECT_OPTION", SELECT_CARD: "SELECT_CARD",
    SELECT_CHAIN: "SELECT_CHAIN", SELECT_PLACE: "SELECT_PLACE",
    SELECT_POSITION: "SELECT_POSITION", SELECT_TRIBUTE: "SELECT_TRIBUTE",
    SELECT_COUNTER: "SELECT_COUNTER", SELECT_SUM: "SELECT_SUM",
    SELECT_DISFIELD: "SELECT_DISFIELD", SORT_CARD: "SORT_CARD",
    SELECT_UNSELECT_CARD: "SELECT_UNSELECT_CARD",
    CONFIRM_DECKTOP: "CONFIRM_DECKTOP", CONFIRM_CARDS: "CONFIRM_CARDS",
    SHUFFLE_DECK: "SHUFFLE_DECK", SHUFFLE_HAND: "SHUFFLE_HAND",
    SWAP_GRAVE_DECK: "SWAP_GRAVE_DECK", SHUFFLE_SET_CARD: "SHUFFLE_SET_CARD",
    REVERSE_DECK: "REVERSE_DECK", DECK_TOP: "DECK_TOP",
    SHUFFLE_EXTRA: "SHUFFLE_EXTRA", NEW_TURN: "NEW_TURN", NEW_PHASE: "NEW_PHASE",
    CONFIRM_EXTRATOP: "CONFIRM_EXTRATOP", MOVE: "MOVE", POS_CHANGE: "POS_CHANGE",
    SET: "SET", SWAP: "SWAP", FIELD_DISABLED: "FIELD_DISABLED",
    SUMMONING: "SUMMONING", SUMMONED: "SUMMONED", SPSUMMONING: "SPSUMMONING",
    SPSUMMONED: "SPSUMMONED", FLIPSUMMONING: "FLIPSUMMONING",
    FLIPSUMMONED: "FLIPSUMMONED", CHAINING: "CHAINING", CHAINED: "CHAINED",
    CHAIN_SOLVING: "CHAIN_SOLVING", CHAIN_SOLVED: "CHAIN_SOLVED",
    CHAIN_END: "CHAIN_END", CHAIN_NEGATED: "CHAIN_NEGATED",
    CHAIN_DISABLED: "CHAIN_DISABLED", RANDOM_SELECTED: "RANDOM_SELECTED",
    BECOME_TARGET: "BECOME_TARGET", DRAW: "DRAW", DAMAGE: "DAMAGE",
    RECOVER: "RECOVER", EQUIP: "EQUIP", LPUPDATE: "LPUPDATE",
    CARD_TARGET: "CARD_TARGET", CANCEL_TARGET: "CANCEL_TARGET",
    PAY_LPCOST: "PAY_LPCOST", ADD_COUNTER: "ADD_COUNTER",
    REMOVE_COUNTER: "REMOVE_COUNTER", ATTACK: "ATTACK", BATTLE: "BATTLE",
    ATTACK_DISABLED: "ATTACK_DISABLED", DAMAGE_STEP_START: "DAMAGE_STEP_START",
    DAMAGE_STEP_END: "DAMAGE_STEP_END", MISSED_EFFECT: "MISSED_EFFECT",
    TOSS_COIN: "TOSS_COIN", TOSS_DICE: "TOSS_DICE",
    ROCK_PAPER_SCISSORS: "ROCK_PAPER_SCISSORS", HAND_RES: "HAND_RES",
    ANNOUNCE_RACE: "ANNOUNCE_RACE", ANNOUNCE_ATTRIB: "ANNOUNCE_ATTRIB",
    ANNOUNCE_CARD: "ANNOUNCE_CARD", ANNOUNCE_NUMBER: "ANNOUNCE_NUMBER",
    CARD_HINT: "CARD_HINT", TAG_SWAP: "TAG_SWAP", RELOAD_FIELD: "RELOAD_FIELD",
    AI_NAME: "AI_NAME", SHOW_HINT: "SHOW_HINT", PLAYER_HINT: "PLAYER_HINT",
    MATCH_KILL: "MATCH_KILL", CUSTOM_MSG: "CUSTOM_MSG",
}

#: Messages that ask the host for a response (set_responsei / set_responseb).
QUERY_TYPES = frozenset({
    SELECT_BATTLECMD, SELECT_IDLECMD, SELECT_EFFECTYN, SELECT_YESNO,
    SELECT_OPTION, SELECT_CARD, SELECT_CHAIN, SELECT_PLACE, SELECT_POSITION,
    SELECT_TRIBUTE, SELECT_COUNTER, SELECT_SUM, SELECT_DISFIELD, SORT_CARD,
    SELECT_UNSELECT_CARD, ANNOUNCE_RACE, ANNOUNCE_ATTRIB, ANNOUNCE_CARD,
    ANNOUNCE_NUMBER, ROCK_PAPER_SCISSORS,
})


class ProtocolError(Exception):
    """Unknown message type or a field that runs past the end of the buffer."""

    def __init__(self, message, offset=None, msg_type=None, buf=None):
        super().__init__(message)
        self.offset = offset
        self.msg_type = msg_type
        self.buf = buf


class Cursor:
    """Little-endian reader with explicit bounds checks."""

    __slots__ = ("buf", "start", "pos", "type")

    def __init__(self, buf, start):
        self.buf = buf
        self.start = start
        self.pos = start
        self.type = None

    def _need(self, n, field=""):
        if self.pos + n > len(self.buf):
            raise ProtocolError(
                "truncated field %r at abs offset %d (need %d, have %d); type=%s"
                % (field, self.pos, n, len(self.buf) - self.pos, self.type),
                offset=self.start, msg_type=self.type, buf=self.buf)

    def u8(self, field=""):
        self._need(1, field)
        v = self.buf[self.pos]
        self.pos += 1
        return v

    def u16(self, field=""):
        self._need(2, field)
        v = self.buf[self.pos] | (self.buf[self.pos + 1] << 8)
        self.pos += 2
        return v

    def u32(self, field=""):
        self._need(4, field)
        p = self.pos
        v = (self.buf[p] | (self.buf[p + 1] << 8)
             | (self.buf[p + 2] << 16) | (self.buf[p + 3] << 24))
        self.pos += 4
        return v

    def raw(self, n, field=""):
        self._need(n, field)
        v = bytes(self.buf[self.pos:self.pos + n])
        self.pos += n
        return v

    def u32_array(self, count, field=""):
        return [self.u32(field) for _ in range(count)]

    def location(self, field=""):
        # wire format is a u32 bitmask (small values such as 0x04 = MZONE)
        return self.u32(field)

    def card_entries(self, field=""):
        # u8 count, count * (u32 code, u8 controller, u8 location, u8 sequence)
        n = self.u8(field + ".count")
        out = []
        for _ in range(n):
            out.append((self.u32(field + ".code"), self.u8(field + ".controller"),
                        self.u8(field + ".location"), self.u8(field + ".sequence")))
        return out

    def sum_entries(self, field=""):
        # u8 count, count * (u32 code, u8 controller, u8 location, u8 sequence, u32 sumParam)
        n = self.u8(field + ".count")
        out = []
        for _ in range(n):
            out.append((self.u32(field + ".code"), self.u8(field + ".controller"),
                        self.u8(field + ".location"), self.u8(field + ".sequence"),
                        self.u32(field + ".sumParam")))
        return out


def _text(c, length):
    raw = c.raw(length, "text")
    try:
        return raw.decode("utf-8", "replace")
    except Exception:
        return repr(raw)


def decode(buf, off):
    """Decode one message at `off`; return a dict with type/name/length/fields."""
    c = Cursor(buf, off)
    try:
        t = c.u8("type")
    except ProtocolError:
        raise
    c.type = t
    m = {"type": t, "name": NAMES.get(t, "UNKNOWN(%d)" % t), "offset": off}
    try:
        if t == RETRY:
            pass
        elif t == HINT:
            m["hint_type"] = c.u8(); m["player"] = c.u8(); m["description"] = c.u32()
        elif t == WIN:
            m["winner"] = c.u8(); m["reason"] = c.u8()
        elif t == SELECT_BATTLECMD:
            m["player"] = c.u8()
            n = c.u8(); m["chains"] = [(c.u32(), c.u8(), c.u8(), c.u8(), c.u32()) for _ in range(n)]
            n = c.u8(); m["attackable"] = [(c.u32(), c.u8(), c.u8(), c.u8(), c.u8()) for _ in range(n)]
            m["to_m2"] = c.u8(); m["to_ep"] = c.u8()
        elif t == SELECT_IDLECMD:
            m["player"] = c.u8()
            for key in ("summon", "sp_summon", "reposition", "monster_set", "spell_set"):
                m[key] = c.card_entries(key)
            n = c.u8(); m["chains"] = [(c.u32(), c.u8(), c.u8(), c.u8(), c.u32()) for _ in range(n)]
            m["to_bp"] = c.u8(); m["to_ep"] = c.u8(); m["can_shuffle"] = c.u8()
        elif t == SELECT_EFFECTYN:
            m["player"] = c.u8(); m["code"] = c.u32(); m["location"] = c.location(); m["description"] = c.u32()
        elif t == SELECT_YESNO:
            m["player"] = c.u8(); m["description"] = c.u32()
        elif t == SELECT_OPTION:
            m["player"] = c.u8(); n = c.u8(); m["options"] = c.u32_array(n, "option")
        elif t == SELECT_CARD:
            m["player"] = c.u8(); m["cancelable"] = c.u8(); m["min"] = c.u8(); m["max"] = c.u8()
            n = c.u8(); m["cards"] = [(c.u32(), c.location()) for _ in range(n)]
        elif t == SELECT_CHAIN:
            m["player"] = c.u8(); n = c.u8(); m["spe_count"] = c.u8()
            m["hint_self"] = c.u32(); m["hint_other"] = c.u32()
            m["chains"] = [(c.u8(), c.u8(), c.u32(), c.location(), c.u32()) for _ in range(n)]
        elif t in (SELECT_PLACE, SELECT_DISFIELD):
            m["player"] = c.u8(); m["count"] = c.u8(); m["flag"] = c.u32()
        elif t == SELECT_POSITION:
            m["player"] = c.u8(); m["code"] = c.u32(); m["positions"] = c.u8()
        elif t == SELECT_TRIBUTE:
            m["player"] = c.u8(); m["cancelable"] = c.u8(); m["min"] = c.u8(); m["max"] = c.u8()
            n = c.u8()
            m["cards"] = [(c.u32(), c.u8(), c.u8(), c.u8(), c.u8()) for _ in range(n)]
        elif t == SELECT_COUNTER:
            m["player"] = c.u8(); m["counter_type"] = c.u16(); m["count"] = c.u16()
            n = c.u8()
            m["cards"] = [(c.u32(), c.u8(), c.u8(), c.u8(), c.u16()) for _ in range(n)]
        elif t == SELECT_SUM:
            m["flag"] = c.u8(); m["player"] = c.u8(); m["acc"] = c.u32()
            m["min"] = c.u8(); m["max"] = c.u8()
            m["must"] = c.sum_entries("must"); m["selectable"] = c.sum_entries("selectable")
        elif t == SORT_CARD:
            m["player"] = c.u8(); m["cards"] = c.card_entries("cards")
        elif t == SELECT_UNSELECT_CARD:
            m["player"] = c.u8(); m["finishable"] = c.u8(); m["cancelable"] = c.u8()
            m["min"] = c.u8(); m["max"] = c.u8()
            n = c.u8(); m["select"] = [(c.u32(), c.location()) for _ in range(n)]
            n = c.u8(); m["unselect"] = [(c.u32(), c.location()) for _ in range(n)]
        elif t in (CONFIRM_DECKTOP, CONFIRM_EXTRATOP, CONFIRM_CARDS):
            m["player"] = c.u8()
            if t == CONFIRM_CARDS:
                m["skip_panel"] = c.u8()
            m["cards"] = c.card_entries("cards")
        elif t in (SHUFFLE_DECK, SWAP_GRAVE_DECK, ROCK_PAPER_SCISSORS):
            m["player"] = c.u8()
        elif t in (SHUFFLE_HAND, SHUFFLE_EXTRA):
            m["player"] = c.u8(); n = c.u8(); m["codes"] = c.u32_array(n, "code")
        elif t == SHUFFLE_SET_CARD:
            m["location"] = c.u8(); n = c.u8(); m["zones"] = [c.location() for _ in range(n)]
        elif t == REVERSE_DECK:
            pass
        elif t == DECK_TOP:
            m["player"] = c.u8(); m["sequence"] = c.u8(); m["code"] = c.u32()
        elif t == NEW_TURN:
            m["turn_player"] = c.u8()
        elif t == NEW_PHASE:
            m["phase"] = c.u16()
        elif t == MOVE:
            m["code"] = c.u32(); m["from"] = c.location(); m["to"] = c.location(); m["reason"] = c.u32()
            if c.pos - off != 17:
                raise ProtocolError("MSG_MOVE length self-check failed: %d" % (c.pos - off),
                                    offset=off, msg_type=t, buf=buf)
        elif t == POS_CHANGE:
            m["code"] = c.u32(); m["controller"] = c.u8(); m["location"] = c.u8()
            m["sequence"] = c.u8(); m["prev_pos"] = c.u8(); m["cur_pos"] = c.u8()
        elif t in (SET, SUMMONING, SPSUMMONING, FLIPSUMMONING):
            m["code"] = c.u32(); m["location"] = c.location()
        elif t in (SUMMONED, SPSUMMONED, FLIPSUMMONED, CHAIN_END, ATTACK_DISABLED,
                   DAMAGE_STEP_START, DAMAGE_STEP_END):
            pass
        elif t == SWAP:
            m["code1"] = c.u32(); m["info1"] = c.location()
            m["code2"] = c.u32(); m["info2"] = c.location()
        elif t == FIELD_DISABLED:
            m["flag"] = c.u32()
        elif t == CHAINING:
            m["code"] = c.u32(); m["location"] = c.location()
            m["trig_controller"] = c.u8(); m["trig_location"] = c.u8()
            m["trig_sequence"] = c.u8(); m["description"] = c.u32(); m["chain_count"] = c.u8()
        elif t in (CHAINED, CHAIN_SOLVING, CHAIN_SOLVED, CHAIN_NEGATED, CHAIN_DISABLED):
            m["chain_count"] = c.u8()
        elif t == RANDOM_SELECTED:
            m["player"] = c.u8(); n = c.u8(); m["locations"] = [c.location() for _ in range(n)]
        elif t == BECOME_TARGET:
            n = c.u8(); m["locations"] = [c.location() for _ in range(n)]
        elif t == DRAW:
            m["player"] = c.u8(); n = c.u8(); m["codes"] = c.u32_array(n, "code")
        elif t in (DAMAGE, RECOVER, LPUPDATE, PAY_LPCOST):
            m["player"] = c.u8(); m["amount"] = c.u32()
        elif t in (EQUIP, CARD_TARGET, CANCEL_TARGET):
            m["first"] = c.location(); m["second"] = c.location()
        elif t in (ADD_COUNTER, REMOVE_COUNTER):
            m["counter_type"] = c.u16(); m["controller"] = c.u8(); m["location"] = c.u8()
            m["sequence"] = c.u8(); m["count"] = c.u16()
        elif t == ATTACK:
            m["attacker"] = c.location(); m["target"] = c.location()
        elif t == BATTLE:
            m["attacker"] = c.location(); m["attacker_atk"] = c.u32(); m["attacker_def"] = c.u32()
            m["attacker_destroyed"] = c.u8(); m["target"] = c.location()
            m["target_atk"] = c.u32(); m["target_def"] = c.u32(); m["target_destroyed"] = c.u8()
        elif t == MISSED_EFFECT:
            m["location"] = c.location(); m["code"] = c.u32()
        elif t in (TOSS_COIN, TOSS_DICE):
            m["player"] = c.u8(); n = c.u8(); m["results"] = [c.u8() for _ in range(n)]
        elif t == HAND_RES:
            m["result"] = c.u8()
        elif t in (ANNOUNCE_RACE, ANNOUNCE_ATTRIB):
            m["player"] = c.u8(); m["count"] = c.u8(); m["available"] = c.u32()
        elif t in (ANNOUNCE_CARD, ANNOUNCE_NUMBER):
            m["player"] = c.u8(); n = c.u8(); m["options"] = c.u32_array(n, "option")
        elif t == CARD_HINT:
            m["location"] = c.location(); m["hint_type"] = c.u8(); m["value"] = c.u32()
        elif t == PLAYER_HINT:
            m["player"] = c.u8(); m["hint_type"] = c.u8(); m["description"] = c.u32()
        elif t == MATCH_KILL:
            m["code"] = c.u32()
        elif t == TAG_SWAP:
            m["player"] = c.u8(); m["main_count"] = c.u8(); m["extra_count"] = c.u8()
            m["extra_p_count"] = c.u8(); m["hand_count"] = c.u8()
            m["deck_top_code"] = c.u32()
            m["hand_codes"] = c.u32_array(m["hand_count"], "hand")
            m["extra_codes"] = c.u32_array(m["extra_count"], "extra")
        elif t == RELOAD_FIELD:
            m["duel_rule"] = c.u8()
            m["players"] = [_reload_player(c) for _ in range(2)]
            n = c.u8()
            m["chain"] = [(c.u32(), c.location(), c.u8(), c.u8(), c.u8(), c.u32()) for _ in range(n)]
        elif t in (AI_NAME, SHOW_HINT):
            n = c.u16(); m["text"] = _text(c, n); c.u8()  # trailing NUL
        elif t in (CUSTOM_MSG,):
            raise ProtocolError(
                "MSG_CUSTOM_MSG (180) has host-defined payload; not in a bot stream",
                offset=off, msg_type=t, buf=buf)
        else:
            raise ProtocolError(
                "unknown message type %d at offset %d; next bytes=%s"
                % (t, off, buf[off:off + 24].hex()),
                offset=off, msg_type=t, buf=buf)
    except ProtocolError as e:
        if e.offset is None:
            e.offset = off
            e.msg_type = t
            e.buf = buf
        raise
    m["length"] = c.pos - off
    return m


def _reload_player(c):
    lp = c.u32()
    mz = []
    for _ in range(7):
        present = c.u8()
        if present:
            mz.append((present, c.u8(), c.u8()))
        else:
            mz.append((0, 0, 0))
    sz = []
    for _ in range(8):
        present = c.u8()
        if present:
            sz.append((present, c.u8()))
        else:
            sz.append((0, 0))
    counts = [c.u8() for _ in range(6)]
    return {"lp": lp, "mzone": mz, "szone": sz, "counts": counts}


def is_query(msg):
    return msg["type"] in QUERY_TYPES


if __name__ == "__main__":
    # tiny self-test: decode a hex dump passed as argv[1]
    import sys
    data = bytes.fromhex(sys.argv[1])
    off = 0
    while off < len(data):
        m = decode(data, off)
        print("%3d %-22s len=%2d %s" % (m["offset"], m["name"], m["length"],
                                        {k: v for k, v in m.items()
                                         if k not in ("type", "name", "offset", "length")}))
        off += m["length"]
