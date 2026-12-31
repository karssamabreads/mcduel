#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Card database, view state and human-prompt construction.

All card names / texts come from the local YGOPro2 `cards.cdb` (`texts` +
`datas`); system strings come from `config/strings.conf`.  The prompt model is
the contract between host interaction code and the renderer:

  Prompt.kind       "idle" | "battle" | "chain" | "card" | "tribute" |
                    "place" | "yesno" | "effectyn" | "option" | "position"
  Prompt.options    list of clickable choices; each has:
                      label, response (for single-choice), code, direct,
                      index (candidate index), selected (multi toggle)
  Prompt.actions    extra buttons: cancel / confirm / finish
  Prompt.multi      True for multi-select candidate lists
  Prompt.place      {"count": n, "flag": mask, "player": seat}
"""

from __future__ import annotations

import os
import sqlite3
import struct
from collections import deque

import ocg_protocol as proto
from engine import (
    DEFAULT_ROOT, LOCATION_GRAVE, LOCATION_HAND, LOCATION_MZONE,
    LOCATION_REMOVED, LOCATION_SZONE,
)

# location ids
LOCATION_DECK = 0x01
LOCATION_EXTRA = 0x40
LOCATION_OVERLAY = 0x80

LOCATION_NAMES = {
    LOCATION_DECK: "卡组", LOCATION_HAND: "手牌", LOCATION_MZONE: "怪兽区",
    LOCATION_SZONE: "魔陷区", LOCATION_GRAVE: "墓地", LOCATION_REMOVED: "除外",
    LOCATION_EXTRA: "额外卡组", LOCATION_OVERLAY: "素材",
}

PHASE_NAMES = {
    0x001: "抽卡阶段", 0x002: "准备阶段", 0x004: "主要阶段1",
    0x008: "战斗阶段开始", 0x010: "战斗步骤", 0x020: "伤害步骤",
    0x040: "伤害计算", 0x080: "战斗阶段", 0x100: "主要阶段2",
    0x200: "结束阶段",
}
PHASE_ORDER = [0x001, 0x002, 0x004, 0x008, 0x010, 0x020, 0x040, 0x080, 0x100, 0x200]

ATTR_NAMES = {0x01: "地", 0x02: "水", 0x04: "火", 0x08: "风", 0x10: "光", 0x20: "暗", 0x40: "神"}
RACE_NAMES = {
    0x1: "战士", 0x2: "魔法师", 0x4: "天使", 0x8: "恶魔", 0x10: "不死",
    0x20: "机械", 0x40: "水", 0x80: "炎", 0x100: "岩石", 0x200: "鸟兽",
    0x400: "植物", 0x800: "昆虫", 0x1000: "雷", 0x2000: "龙", 0x4000: "兽",
    0x8000: "兽战士", 0x10000: "恐龙", 0x20000: "鱼", 0x40000: "海龙",
    0x80000: "爬虫", 0x100000: "念动力", 0x200000: "幻神兽", 0x400000: "创造神",
    0x800000: "电子界",
}


def loc_decode(v):
    """Decode a packed get_info_location() / select-info u32."""
    v = int(v) & 0xFFFFFFFF
    return v & 0xFF, (v >> 8) & 0xFF, (v >> 16) & 0xFF, (v >> 24) & 0xFF


def phase_name(phase):
    return PHASE_NAMES.get(phase, "阶段 %#x" % phase)


def format_description(text, *args):
    """Substitute ocgcore's %ls placeholders in SELECT_EFFECTYN/YESNO descriptions.

    The core's description string is a printf-like template (see config/strings.conf, e.g.
    system 221 ``是否在[%ls]发动[%ls]的诱发类效果？``).  Without formatting the UI would
    literally show ``%ls`` (task-20 visual bug).  Placeholders are filled in order with the
    caller-supplied names (location name, card name, ...); missing args fall back to 这张卡.
    """
    out = "" if text is None else str(text)
    idx = 0
    while "%ls" in out:
        val = args[idx] if idx < len(args) and args[idx] else "这张卡"
        out = out.replace("%ls", str(val), 1)
        idx += 1
    return out


class CardDB:
    def __init__(self, root=DEFAULT_ROOT):
        self.root = root
        self.cards = {}
        self.system = {}
        self.victory = {}
        self._load_cdb()
        self._load_strings()

    def _load_cdb(self):
        candidates = ["cdb/cards.cdb", "expansions/test-update.cdb", "expansions/test-release.cdb"]
        for rel in candidates:
            p = os.path.join(self.root, rel.replace("/", os.sep))
            if not os.path.isfile(p):
                continue
            con = sqlite3.connect("file:%s?mode=ro" % p.replace("\\", "/"), uri=True)
            try:
                rows = con.execute(
                    "select t.id,t.name,t.desc,t.str1,t.str2,t.str3,t.str4,t.str5,t.str6,"
                    "t.str7,t.str8,t.str9,t.str10,t.str11,t.str12,t.str13,t.str14,t.str15,"
                    "t.str16,d.type,d.atk,d.def,d.level,d.race,d.attribute,d.alias "
                    "from texts t join datas d on t.id=d.id").fetchall()
            except Exception:
                rows = []
            con.close()
            for r in rows:
                cid = r[0]
                if cid in self.cards:
                    continue
                self.cards[cid] = {
                    "id": cid, "name": r[1] or ("卡 #%d" % cid), "desc": r[2] or "",
                    "str": list(r[3:19]),
                    "type": r[19], "atk": r[20], "def": r[21], "level": r[22],
                    "race": r[23], "attribute": r[24], "alias": r[25],
                }

    def _load_strings(self):
        p = os.path.join(self.root, "config", "strings.conf")
        if not os.path.isfile(p):
            return
        for line in open(p, "r", encoding="utf-8", errors="replace"):
            line = line.strip()
            if not line.startswith("!"):
                continue
            parts = line[1:].split(None, 2)
            if len(parts) < 3:
                continue
            region, sid, text = parts[0], parts[1], parts[2]
            try:
                num = int(sid, 16) if sid.lower().startswith("0x") else int(sid)
            except ValueError:
                continue
            if region == "system":
                self.system[num] = text
            elif region == "victory":
                self.victory[num] = text

    def get(self, code):
        c = self.cards.get(code)
        if c:
            return c
        # client falls back to nearby ids (CardsManager.Get)
        for d in range(1, 10):
            c = self.cards.get(code - d)
            if c:
                return c
        return {"id": code, "name": "卡 #%d" % code if code else "未知卡", "desc": "",
                "str": [""] * 16, "type": 0, "atk": 0, "def": 0, "level": 0,
                "race": 0, "attribute": 0, "alias": 0}

    def name(self, code):
        return self.get(code)["name"]

    def text(self, description):
        """Resolve an effect/string id the way GameStringManager.get does."""
        desc = int(description) & 0xFFFFFFFF
        if desc == 0:
            return ""
        if desc < 10000:
            return self.system.get(desc, "")
        cid = desc >> 4
        idx = desc & 0xF
        c = self.cards.get(cid)
        if c:
            s = c["str"][idx] if idx < len(c["str"]) else ""
            if s:
                return s
        # be forgiving: some ids are raw card codes in hints/options
        return self.text_hint_fallback(cid)

    def text_hint_fallback(self, cid):
        c = self.cards.get(cid)
        return c["name"] if c else ""

    def victory_text(self, reason):
        return self.victory.get(reason, "原因 %d" % reason)

    def card_summary(self, code):
        c = self.get(code)
        t = c["type"]
        if t & 0x1:
            parts = ["怪兽"]
            if t & 0x40:
                parts.append("融合")
            if t & 0x2000:
                parts.append("同调")
            if t & 0x800000:
                parts.append("超量")
            if t & 0x4000000:
                parts.append("连接")
            if t & 0x10:
                parts.append("通常")
            if t & 0x20:
                parts.append("效果")
            parts.append("等级 %d" % c["level"])
            attr = ATTR_NAMES.get(c["attribute"], "")
            race = RACE_NAMES.get(c["race"], "")
            if attr or race:
                parts.append("·".join(x for x in (attr, race) if x))
            atk = c["atk"]
            df = c["def"]
            parts.append("ATK %s / DEF %s" % ("?" if atk < 0 else atk, "?" if df < 0 else df))
            return " · ".join(parts)
        if t & 0x2:
            return "魔法卡" + (" · 场地" if t & 0x80000 else "")
        if t & 0x4:
            return "陷阱卡"
        return "卡片"


class GameState:
    """Turn/phase/log/winner; field state is read from the core when rendering."""

    def __init__(self, human=0, bot=1, pvp=False):
        self.human = human
        self.bot = bot
        self.pvp = pvp
        # human < 0 (e.g. -1) is a read-only public/spectator view: both seats
        # are labelled "PLAYER n", both hands are hidden and SET / face-down
        # events are masked for both players.  Seat/single-player views
        # (human 0/1) keep the exact previous "你/对手" behaviour.
        self.spectator = human is None or int(human) < 0
        self.turn_id = 0
        self.turn_player = human
        self.phase = 0
        self.winner = None
        self.reason = None
        self.finished = False
        self.error = None
        self.logs = deque(maxlen=80)
        self.hint = ""
        self.snapshot = None

    def add_log(self, text):
        if text:
            self.logs.append(text)

    def _who(self, player):
        """Label for a player id from this view's perspective."""
        if self.spectator:
            return "PLAYER %d" % player if player in (0, 1) else "未知玩家"
        return "你" if player == self.human else "对手"

    def _turn_label(self, player):
        if self.spectator:
            return "%s 的回合" % self._who(player)
        return "你的回合" if player == self.human else "对手的回合"

    def apply_message(self, m, db):
        t = m["type"]
        p = m.get("player")
        who = self._who(p)
        # For a spectator human == -1, so every "own card" test below is
        # False: SET / face-down summon / face-down chain names are masked for
        # *both* players (private hand/set identities never reach the log),
        # while face-up summons, GY/banished/chain and LP changes stay public.
        spectator = self.spectator

        def name(code):
            return db.name(code)

        if t == proto.NEW_TURN:
            self.turn_id += 1
            self.turn_player = m["turn_player"]
            self.phase = 0
            self.add_log("── 回合 %d：%s ──" % (self.turn_id, self._turn_label(self.turn_player)))
        elif t == proto.NEW_PHASE:
            self.phase = m["phase"]
        elif t == proto.WIN:
            self.winner = m["winner"]
            self.reason = m["reason"]
            self.finished = True
            if spectator:
                self.add_log("对局结束：%s 获胜（%s）" % (
                    self._who(self.winner), db.victory_text(self.reason)))
            else:
                self.add_log("对局结束：%s 获胜（%s）" % (
                    "你" if self.winner == self.human else "对手", db.victory_text(self.reason)))
        elif t == proto.DRAW:
            codes = m["codes"]
            # only the count is public; drawn card codes never enter the log
            self.add_log("%s 抽了 %d 张卡" % (who, len(codes)))
        elif t in (proto.SUMMONING, proto.SPSUMMONING, proto.FLIPSUMMONING):
            ctrl = m["location"] & 0xFF
            w = self._who(ctrl)
            verb = {proto.SUMMONING: "通常召唤", proto.SPSUMMONING: "特殊召唤",
                    proto.FLIPSUMMONING: "反转召唤"}[t]
            face_down = bool(((m["location"] >> 24) & 0xFF) & 0xA)
            if ctrl != self.human and face_down:
                # non-owner (and every spectator): never reveal the card name
                self.add_log("%s %s了一张里侧卡" % (w, verb))
            else:
                self.add_log("%s %s %s" % (w, verb, name(m["code"])))
        elif t == proto.SET:
            ctrl = m["location"] & 0xFF
            w = self._who(ctrl)
            if ctrl == self.human and not spectator:
                self.add_log("%s 盖放了 %s" % (w, name(m["code"])))
            else:
                # seat view: "对手 盖放了一张卡"; spectator: "PLAYER n 盖放了一张卡"
                self.add_log("%s 盖放了一张卡" % w)
        elif t == proto.CHAINING:
            ctrl = m["trig_controller"]
            w = self._who(ctrl)
            txt = db.text(m.get("description", 0))
            face_down = bool(((m["location"] >> 24) & 0xFF) & 0xA)
            if (ctrl != self.human or spectator) and face_down:
                self.add_log("%s 发动了效果（连锁 %d）" % (w, m["chain_count"]))
            else:
                self.add_log("%s 发动效果：%s（连锁 %d）" % (w, name(m["code"]), m["chain_count"]))
                if txt:
                    self.hint = txt[:80]
        elif t == proto.ATTACK:
            self.add_log("攻击宣言")
        elif t == proto.DAMAGE:
            w = self._who(p)
            self.add_log("%s 受到 %d 点伤害" % (w, m["amount"]))
        elif t == proto.RECOVER:
            w = self._who(p)
            self.add_log("%s 回复 %d 点基本分" % (w, m["amount"]))
        elif t == proto.LPUPDATE:
            w = self._who(p)
            self.add_log("%s 基本分变为 %d" % (w, m["amount"]))
        elif t == proto.PAY_LPCOST:
            w = self._who(p)
            self.add_log("%s 支付 %d 点基本分" % (w, m["amount"]))
        elif t == proto.SHOW_HINT:
            if m.get("text"):
                self.add_log("提示：" + m["text"][:80])

    def status_line(self, db):
        if self.finished:
            if self.error:
                return "对局中断：" + self.error
            return "对局结束：%s 获胜（%s）" % (
                self._who(self.winner),
                db.victory_text(self.reason) if self.reason is not None else "?")
        if self.turn_id == 0:
            return "准备中 · 等待开局"
        return "回合 %d · %s · %s" % (
            self.turn_id, self._turn_label(self.turn_player), phase_name(self.phase))


class Prompt:
    def __init__(self, kind, title, text, msg=None):
        self.kind = kind
        self.title = title
        self.text = text
        self.msg = msg
        self.options = []       # single: response or multi: index
        self.actions = []       # {"label","action","enabled"}
        self.multi = False
        self.min = 0
        self.max = 1
        self.cancelable = False
        self.finishable = False   # SELECT_UNSELECT_CARD: may finish without -1
        self.selected = set()   # selected candidate indices (multi)
        self.place = None
        self.selected_places = []
        self.page = 0
        self.page_size = 7
        self.focus_code = None
        self.focus_label = ""

    def page_count(self):
        return max(1, (len(self.options) + self.page_size - 1) // self.page_size)

    def visible_options(self):
        start = self.page * self.page_size
        return self.options[start:start + self.page_size]

    def clamp_page(self):
        n = self.page_count()
        if self.page >= n:
            self.page = n - 1
        if self.page < 0:
            self.page = 0


# ---------------------------------------------------------------------------
# candidate helpers
# ---------------------------------------------------------------------------
def usable_places(flag, player):
    """All MZONE/SZONE placements allowed by a SELECT_PLACE flag.

    The core's flag uses 0 = allowed; bit = seq + (owner != player)*16 +
    (SZONE ? 8 : 0) for the ordinary zones.  Field/pendulum-only placements
    are outside this 5x2 + extra-zone layout and are auto-answered instead.
    """
    out = []
    for owner in (0, 1):
        for loc, rng in ((LOCATION_MZONE, 7), (LOCATION_SZONE, 8)):
            for seq in range(rng):
                bit = seq + (0 if owner == player else 16) + (0 if loc == LOCATION_MZONE else 8)
                if not (flag & (1 << bit)):
                    out.append((owner, loc, seq))
    return out


def _zone_position(snap, ctrl, loc, seq):
    if not snap or ctrl not in (0, 1):
        return 0
    p = snap["players"][ctrl]
    try:
        if loc == LOCATION_MZONE:
            return p["mzone"][seq][1]
        if loc == LOCATION_SZONE:
            return p["szone"][seq][1]
    except Exception:
        pass
    return 0


def is_hidden_candidate(ctrl, loc, seq, snap, human):
    """Hide opponent hand / face-down field / deck / extra identities."""
    if ctrl == human:
        return False
    if loc == LOCATION_HAND:
        return True
    if loc in (LOCATION_MZONE, LOCATION_SZONE):
        return bool(_zone_position(snap, ctrl, loc, seq) & 0xA)  # face-down
    if loc in (LOCATION_DECK, LOCATION_EXTRA, LOCATION_OVERLAY):
        return True
    return False


def focus_visible(code, ctrl, loc, seq, snap, human):
    """Return code only if this viewer may see the card; else None.

    Used for the card-detail panel: a prompt may include a hidden opponent
    card (hand/face-down field/deck/extra); its candidate label is masked and
    the detail panel must not reveal the actual card either.
    """
    if is_hidden_candidate(ctrl, loc, seq, snap, human):
        return None
    return code


def candidate_label(code, ctrl, loc, seq, snap, db, human, with_loc=True):
    hidden = is_hidden_candidate(ctrl, loc, seq, snap, human)
    if hidden:
        base = "对手盖卡" if loc in (LOCATION_MZONE, LOCATION_SZONE) else (
            "对手手牌" if loc == LOCATION_HAND else "对手卡组" if loc == LOCATION_DECK else "对手额外")
        return base
    name = db.name(code)
    if with_loc and loc not in (LOCATION_HAND,):
        return "%s · %s" % (name, LOCATION_NAMES.get(loc, "区域"))
    return name


def build_human_prompt(m, state, db, human=0):
    """Return a Prompt, or None when this query should be auto-answered.

    None means "not implemented as a human choice"; the host then uses the
    first-choice responder and logs it.  Queries with no meaningful choice
    (e.g. an empty SELECT_CHAIN) also return None to avoid click spam.
    """
    snap = state.snapshot
    t = m["type"]

    if t == proto.SELECT_IDLECMD:
        pr = Prompt("idle", "你的行动", "选择要进行的行动。", m)
        for i, (code, ctrl, loc, seq) in enumerate(m["summon"]):
            pr.options.append({"label": "通常召唤｜" + candidate_label(code, ctrl, loc, seq, snap, db, human, False),
                               "response": ("int", (i << 16) | 0), "code": code, "direct": (ctrl, loc, seq),
                               "op": "summon"})
        for i, (code, ctrl, loc, seq) in enumerate(m["sp_summon"]):
            pr.options.append({"label": "特殊召唤｜" + candidate_label(code, ctrl, loc, seq, snap, db, human, False),
                               "response": ("int", (i << 16) | 1), "code": code, "direct": (ctrl, loc, seq),
                               "op": "sp_summon"})
        for i, (code, ctrl, loc, seq) in enumerate(m["reposition"]):
            pr.options.append({"label": "变更表示｜" + candidate_label(code, ctrl, loc, seq, snap, db, human, False),
                               "response": ("int", (i << 16) | 2), "code": code, "direct": (ctrl, loc, seq),
                               "op": "reposition"})
        for i, (code, ctrl, loc, seq) in enumerate(m["monster_set"]):
            pr.options.append({"label": "盖放怪兽｜" + candidate_label(code, ctrl, loc, seq, snap, db, human, False),
                               "response": ("int", (i << 16) | 3), "code": code, "direct": (ctrl, loc, seq),
                               "op": "monster_set"})
        for i, (code, ctrl, loc, seq) in enumerate(m["spell_set"]):
            pr.options.append({"label": "盖放魔陷｜" + candidate_label(code, ctrl, loc, seq, snap, db, human, False),
                               "response": ("int", (i << 16) | 4), "code": code, "direct": (ctrl, loc, seq),
                               "op": "spell_set"})
        for i, (code, ctrl, loc, seq, desc) in enumerate(m["chains"]):
            # Never leak effect text of a hidden (opponent hand/set/extra) candidate:
            # only candidates visible to this viewer get their effect text in the prompt.
            txt = db.text(desc) if focus_visible(code, ctrl, loc, seq, snap, human) is not None else ""
            lab = "发动效果｜" + candidate_label(code, ctrl, loc, seq, snap, db, human, False)
            if txt:
                lab += "（%s）" % txt[:18]
            pr.options.append({"label": lab, "response": ("int", (i << 16) | 5),
                               "code": code, "direct": (ctrl, loc, seq), "op": "chain",
                               "effect_text": txt})
        if m["to_bp"]:
            pr.actions.append({"label": "进入战斗阶段", "action": "submit", "enabled": True,
                               "response": ("int", 6)})
        if m["to_ep"]:
            pr.actions.append({"label": "结束回合", "action": "submit", "enabled": True,
                               "response": ("int", 7)})
        if m["can_shuffle"]:
            pr.actions.append({"label": "洗牌", "action": "submit", "enabled": True,
                               "response": ("int", 8)})
        if not pr.options and not pr.actions:
            return None
        if pr.options:
            d = pr.options[0].get("direct")
            pr.focus_code = focus_visible(pr.options[0].get("code"), d[0], d[1], d[2], snap, human) if d else None
        return pr

    if t == proto.SELECT_BATTLECMD:
        pr = Prompt("battle", "战斗阶段", "选择要攻击的怪兽，或结束战斗阶段。", m)
        for i, (code, ctrl, loc, seq, direct) in enumerate(m["attackable"]):
            lab = "攻击｜" + candidate_label(code, ctrl, loc, seq, snap, db, human, False)
            if direct:
                lab += "（直接攻击）"
            pr.options.append({"label": lab, "response": ("int", (i << 16) | 1),
                               "code": code, "direct": (ctrl, loc, seq),
                               "op": "attack", "direct_attack": bool(direct)})
        if m["to_m2"]:
            pr.actions.append({"label": "进入主要阶段2", "action": "submit", "enabled": True,
                               "response": ("int", 2)})
        if m["to_ep"]:
            pr.actions.append({"label": "结束战斗阶段", "action": "submit", "enabled": True,
                               "response": ("int", 3)})
        if not pr.options and not pr.actions:
            return None
        if pr.options:
            d = pr.options[0].get("direct")
            pr.focus_code = focus_visible(pr.options[0].get("code"), d[0], d[1], d[2], snap, human) if d else None
        return pr

    if t == proto.SELECT_CHAIN:
        chains = m["chains"]
        if not chains:
            return None  # nothing to activate: auto-pass without a click
        forced = [i for i, e in enumerate(chains) if e[1]]
        pr = Prompt("chain", "是否发动效果？", "选择要发动的效果。", m)
        cand = forced if forced else list(range(len(chains)))
        for i in cand:
            edesc, is_forced, code, loc, desc = chains[i]
            ctrl, l, seq, pos = loc_decode(loc)
            # Hidden chain candidates (e.g. opponent set cards) must not leak effect text.
            txt = db.text(desc) if focus_visible(code, ctrl, l, seq, snap, human) is not None else ""
            lab = "发动｜" + candidate_label(code, ctrl, l, seq, snap, db, human, False)
            if txt:
                lab += "（%s）" % txt[:18]
            if is_forced:
                lab += "［必须］"
            pr.options.append({"label": lab, "response": ("int", i), "code": code,
                               "direct": (ctrl, l, seq), "op": "chain",
                               "forced": bool(is_forced), "effect_text": txt})
            if pr.focus_code is None:
                pr.focus_code = focus_visible(code, ctrl, l, seq, snap, human)
        if not forced:
            pr.actions.append({"label": "不发动", "action": "cancel", "enabled": True,
                               "response": ("int", -1)})
        if not pr.options:
            return None
        return pr

    if t == proto.SELECT_EFFECTYN:
        fc, fl, fs, _fp = loc_decode(m["location"])
        loc_name = {LOCATION_HAND: "手牌", LOCATION_MZONE: "场上", LOCATION_SZONE: "场上",
                    LOCATION_GRAVE: "墓地", LOCATION_REMOVED: "除外", LOCATION_DECK: "卡组",
                    LOCATION_EXTRA: "额外卡组"}.get(fl, "场上")
        # system 221: 是否在[%ls]发动[%ls]的诱发类效果？ -> [location] [card]
        desc_txt = format_description(db.text(m["description"]), loc_name, db.name(m["code"]))
        pr = Prompt("effectyn", "是否发动效果？", desc_txt or "是否发动这个效果？", m)
        pr.focus_code = focus_visible(m["code"], fc, fl, fs, snap, human)
        pr.options = [
            {"label": "发动", "response": ("int", 1)},
            {"label": "不发动", "response": ("int", 0)},
        ]
        return pr

    if t == proto.SELECT_YESNO:
        desc_txt = format_description(db.text(m["description"]), db.name(m["code"]) if m.get("code") else "")
        pr = Prompt("yesno", "请选择", desc_txt or "是 / 否？", m)
        pr.options = [
            {"label": "是", "response": ("int", 1)},
            {"label": "否", "response": ("int", 0)},
        ]
        return pr

    if t == proto.SELECT_OPTION:
        pr = Prompt("option", "请选择", "选择一项效果/选项。", m)
        for i, opt in enumerate(m["options"]):
            txt = db.text(opt) or ("选项 %d" % (i + 1))
            pr.options.append({"label": txt[:60], "response": ("int", i)})
        if not pr.options:
            return None
        return pr

    if t == proto.SELECT_POSITION:
        pr = Prompt("position", "选择表示形式", "选择 %s 的表示形式。" % db.name(m["code"]), m)
        pr.focus_code = m["code"]
        for pos, lab in ((1, "表侧攻击表示"), (2, "里侧攻击表示"), (4, "表侧守备表示"), (8, "里侧守备表示")):
            if m["positions"] & pos:
                pr.options.append({"label": lab, "response": ("int", pos)})
        if not pr.options:
            return None
        return pr

    if t == proto.SELECT_CARD:
        cards = m["cards"]
        if not cards:
            return None
        pr = Prompt("card", "选择卡片", "", m)
        pr.min, pr.max, pr.cancelable = m["min"], m["max"], bool(m["cancelable"])
        pr.multi = not (m["max"] <= 1 and m["min"] <= 1)
        for i, (code, loc) in enumerate(cards):
            ctrl, l, seq, pos = loc_decode(loc)
            lab = candidate_label(code, ctrl, l, seq, snap, db, human)
            opt = {"label": lab, "code": code, "direct": (ctrl, l, seq), "index": i}
            if not pr.multi:
                opt["response"] = ("bytes", bytes([1, i]))
            pr.options.append(opt)
        if pr.multi:
            pr.text = "选择卡片（最少 %d、最多 %d 张，已选 0 张）。" % (pr.min, pr.max)
            pr.actions.append({"label": "确认选择", "action": "confirm", "enabled": False})
        else:
            pr.text = "选择 1 张卡片。" if pr.min == 1 else "选择卡片（至少 %d 张、最多 %d 张）。" % (pr.min, pr.max)
        if pr.cancelable:
            pr.actions.append({"label": "取消", "action": "cancel", "enabled": True,
                               "response": ("int", -1)})
        c0, l0, s0, _p0 = loc_decode(cards[0][1])
        pr.focus_code = focus_visible(cards[0][0], c0, l0, s0, snap, human)
        return pr

    if t == proto.SELECT_TRIBUTE:
        cards = m["cards"]
        if not cards:
            return None
        pr = Prompt("tribute", "选择解放的怪兽", "", m)
        pr.min, pr.max, pr.cancelable = m["min"], m["max"], bool(m["cancelable"])
        pr.multi = not (m["max"] <= 1 and m["min"] <= 1)
        for i, (code, ctrl, loc, seq, _x) in enumerate(cards):
            lab = candidate_label(code, ctrl, loc, seq, snap, db, human)
            opt = {"label": lab, "code": code, "direct": (ctrl, loc, seq), "index": i}
            if not pr.multi:
                opt["response"] = ("bytes", bytes([1, i]))
            pr.options.append(opt)
        if pr.multi:
            pr.text = "选择解放的怪兽（最少 %d、最多 %d 只，已选 0 只）。" % (pr.min, pr.max)
            pr.actions.append({"label": "确认选择", "action": "confirm", "enabled": False})
        else:
            pr.text = "选择 1 只怪兽解放。" if pr.min == 1 else "选择要解放的怪兽。"
        if pr.cancelable:
            pr.actions.append({"label": "取消", "action": "cancel", "enabled": True,
                               "response": ("int", -1)})
        c0, l0, s0, _p0 = cards[0][0], cards[0][1], cards[0][2], cards[0][3]
        pr.focus_code = focus_visible(cards[0][0], c0, l0, s0, snap, human)
        return pr

    if t == proto.SELECT_UNSELECT_CARD:
        # SELECT_UNSELECT_CARD: "select" = cards that can be selected (selectPtr 0..n-1),
        # "unselect" = cards currently selected (selectPtr n..n+m-1).  Semantics (core
        # playerop.cpp L284-330, YGOPro2 Ocgcore SelectUnselect): EVERY CLICK sends exactly
        # ONE index: select -> bytes([1, i]), unselect -> bytes([1, n+j]); the core then
        # re-issues SELECT_UNSELECT_CARD for multi-material selections.  finishable =>
        # 完成选择 sends ("int",-1); cancelable-only => 取消选择 sends ("int",-1).
        # Never auto-answer (Linkuriboh single material must be clicked by the player too).
        select_cards = list(m.get("select") or [])
        unselect_cards = list(m.get("unselect") or [])
        cards = select_cards + unselect_cards
        if not cards:
            return None
        pr = Prompt("unselect", "选择卡片", "", m)
        pr.min = max(0, int(m.get("min", 0)))
        pr.max = max(pr.min, int(m.get("max", 0)))
        pr.multi = False
        pr.cancelable = bool(m.get("cancelable"))
        pr.finishable = bool(m.get("finishable"))
        n_sel = len(select_cards)
        for i, (code, loc) in enumerate(cards):
            ctrl, l, seq, pos = loc_decode(loc)
            lab = candidate_label(code, ctrl, l, seq, snap, db, human)
            opt = {"label": lab, "code": code, "direct": (ctrl, l, seq), "index": i,
                   "response": ("bytes", bytes([1, i]))}
            if i >= n_sel:
                pr.selected.add(i)      # initial unselect cards: visual "already selected" only
            pr.options.append(opt)
        pr.text = "选择卡片（可选 %d-%d 张，已选 %d 张）。" % (pr.min, pr.max, len(pr.selected))
        if pr.finishable:
            pr.actions.append({"label": "完成选择", "action": "submit", "enabled": True,
                               "response": ("int", -1)})
        elif pr.cancelable:
            pr.actions.append({"label": "取消选择", "action": "cancel", "enabled": True,
                               "response": ("int", -1)})
        fcode, floc = cards[0]
        c0, l0, s0, _p0 = loc_decode(floc)
        pr.focus_code = focus_visible(fcode, c0, l0, s0, snap, human)
        return pr

    if t == proto.SELECT_PLACE:
        if not usable_places(m["flag"], m["player"]):
            return None  # e.g. field/pendulum-zone-only placement: fall back to auto
        pr = Prompt("place", "选择放置位置", "点击场上的高亮格子放置卡片。", m)
        # ocgcore sends SELECT_PLACE count=0 for a single placement (e.g. setting a
        # spell/trap or a normal summon).  It used to be treated as "auto" and the host
        # placed the card without asking (live bug: 盖放后卡直接上去).  Treat count<=0
        # as exactly 1 so the player always clicks a highlighted zone; only an empty
        # usable_places list is auto-answered above.
        need = max(1, int(m["count"]))
        pr.place = {"count": need, "flag": m["flag"], "player": m["player"]}
        return pr

    # SELECT_DISFIELD(21), SELECT_COUNTER(22), SELECT_SUM(23), SORT_CARD(24),
    # SELECT_UNSELECT_CARD(25), ANNOUNCE_*(26-29), RPS(132) -> first-choice auto
    return None
