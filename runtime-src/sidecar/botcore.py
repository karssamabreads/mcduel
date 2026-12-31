#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Headless, strategy-free test bot for the local YGOPro2 `ocgcore.dll`.

Purpose
-------
Prove that the YGOPro2 native rule core can be driven through a *complete*
duel (to MSG_WIN) outside Unity / Minecraft / CLR, using only:

  * the DLL in `<YGOPro2>/YGOPro2_Data/Plugins/x86_64`
  * `cdb/cards.cdb` for card data
  * `script/` (and `expansions/script/` as a fallback) for Lua scripts
  * a "pick the first legal option" responder (no AI, no strategy)

The bot answers every query the core asks.  If it encounters a message it
cannot answer, it stops with a precise error (type, raw bytes, fields) instead
of guessing: an illegal answer makes the core emit MSG_RETRY and re-ask, which
would otherwise look like a hang.

Usage (from anywhere; paths are absolute by default):
    python ocg_bot.py --mode puzzle --puzzle sample1 --log logs/puzzle_sample1.log
    python ocg_bot.py --mode deck --deck0 blueeyes --deck1 blueeyes --seed 1 \
        --log logs/deck_blueeyes.log
    python ocg_bot.py --mode deck --deck0 "A Starter Deck" --deck1 "Blue Eyes" \
        --seed 2 --log logs/deck_real.log

This file is an original implementation for the MCDUEL feasibility study.
Protocol layout knowledge was cross-checked against the open-source ygomc
project (GPL-3.0, github.com/xm1221/Yu-Gi-Oh-in-Minecraft) and the local
YGOPro2 client's decompiled message parser; no ygomc code is imported or
executed at runtime.
"""

from __future__ import annotations

import argparse
import ctypes
import hashlib
import json
import os
import random
import re
import sqlite3
import sys
import time
from collections import Counter, OrderedDict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ocg_protocol as proto  # noqa: E402

DEFAULT_ROOT = r"ygopro2"
DLL_REL = r"YGOPro2_Data\Plugins\x86_64\ocgcore.dll"
CDB_FILES = [r"cdb\cards.cdb", r"expansions\test-update.cdb", r"expansions\test-release.cdb"]
PAGE = 3600  # not used; kept for clarity of constant names below

# ---------------------------------------------------------------------------
# ABI constants (verified in analysis/core_abi_evidence.txt)
# ---------------------------------------------------------------------------
PROCESSOR_BUFFER_LEN = 0x0FFFFFFF
PROCESSOR_FLAG = 0xF0000000
PROCESSOR_WAITING = 0x10000000
PROCESSOR_END = 0x20000000
SIZE_RETURN_VALUE = 256          # local DLL copies 2*128 bytes in set_responseb
DEFAULT_MESSAGE_BUFFER = 1 << 20  # get_message has no length argument; be generous
LOCATION_DECK = 1
LOCATION_EXTRA = 0x40
POS_FACEDOWN_DEFENSE = 8
CURRENT_RULE = 5

# Zones used by SELECT_PLACE / SELECT_DISFIELD (values sent to the core)
MZONE = 4
SZONE = 8


class CardData(ctypes.Structure):
    # sizeof == 80, matches upstream card_data and Assembly-CSharp's CardData
    _fields_ = [
        ("code", ctypes.c_uint32), ("alias", ctypes.c_uint32),
        ("setcode", ctypes.c_uint16 * 16),
        ("type", ctypes.c_uint32), ("level", ctypes.c_uint32),
        ("attribute", ctypes.c_uint32), ("race", ctypes.c_uint32),
        ("attack", ctypes.c_int32), ("defense", ctypes.c_int32),
        ("lscale", ctypes.c_uint32), ("rscale", ctypes.c_uint32),
        ("link_marker", ctypes.c_uint32), ("rule_code", ctypes.c_uint32),
    ]


assert ctypes.sizeof(CardData) == 80, ctypes.sizeof(CardData)


class UnsupportedQuery(Exception):
    def __init__(self, msg):
        super().__init__("no first-choice response implemented for %s: %r"
                         % (msg.get("name"), {k: v for k, v in msg.items()
                                              if k not in ("type", "name", "offset", "length")}))
        self.msg = msg


class BotAbort(Exception):
    pass


def parse_ydk(path):
    """Parse a YDK file; returns dict(main=[], extra=[]). Side is ignored."""
    main, extra, section = [], [], None
    with open(path, "r", encoding="utf-8", errors="replace") as f:
        for line in f:
            s = line.strip()
            if s.startswith("#main"):
                section = "main"; continue
            if s.startswith("#extra"):
                section = "extra"; continue
            if s.startswith("!side"):
                section = "side"; continue
            if not s or s.startswith("#") or s.startswith("!"):
                continue
            code = s.split("#", 1)[0].strip()
            if not code.isdigit() or section not in ("main", "extra"):
                continue
            (main if section == "main" else extra).append(int(code))
    return {"main": main, "extra": extra}


class Log:
    def __init__(self, path=None):
        self.path = path
        self.fh = open(path, "w", encoding="utf-8", newline="\n") if path else None
        self.lines = []

    def __call__(self, *parts):
        s = " ".join(str(p) for p in parts)
        try:
            print(s, flush=True)
        except Exception:
            print(s.encode("ascii", "backslashreplace").decode("ascii"), flush=True)
        self.lines.append(s)
        if self.fh:
            self.fh.write(s + "\n")
            self.fh.flush()

    def close(self):
        if self.fh:
            self.fh.close()
            self.fh = None


class OcgBot:
    def __init__(self, args, log):
        self.args = args
        self.log = log
        self.root = os.path.abspath(args.data_root)
        self.dll_path = os.path.join(self.root, DLL_REL)
        self.seed = args.seed
        self.trace = args.trace

        # --- data ---------------------------------------------------------
        self.cards = {}
        self.cdb_conns = []
        for rel in CDB_FILES:
            p = os.path.join(self.root, rel)
            if os.path.isfile(p):
                con = sqlite3.connect("file:%s?mode=ro" % p.replace("\\", "/"), uri=True)
                self.cdb_conns.append((rel, con))
        self.card_cache = {}
        self.card_reader_calls = 0
        self.card_missing = set()

        # --- callbacks (must be installed before create_duel) -------------
        self.script_cache = {}
        self.script_calls = 0
        self.script_missing = set()
        self.script_unique = OrderedDict()
        self.log_messages = []
        self.log_calls = 0
        self.duel = None

        self.dll = ctypes.CDLL(self.dll_path)
        self._declare_prototypes()
        self._install_callbacks()

        # --- messages / stats ---------------------------------------------
        self.message_counts = Counter()
        self.query_counts = Counter()
        self.response_counts = Counter()
        self.first_seen = {}
        self.queries = 0
        self.retries = 0
        self.steps = 0
        self.idle_loops = 0
        self.retry_streak = 0
        self.last_query = None
        self.last_response = None
        self.last_query_raw = None
        self.retry_pending = False
        self.same_query_reasks = 0
        self.last_query_type = None
        self.repeat_query_streak = 0
        self.unsupported = None
        self.error = None
        self.winner = None
        self.reason = None
        self.finished = False
        self.idle_abort = None
        self.trace_count = 0

    # -- ctypes setup ------------------------------------------------------
    def _declare_prototypes(self):
        d = self.dll
        d.set_script_reader.argtypes = [ctypes.c_void_p]; d.set_script_reader.restype = None
        d.set_card_reader.argtypes = [ctypes.c_void_p]; d.set_card_reader.restype = None
        d.set_message_handler.argtypes = [ctypes.c_void_p]; d.set_message_handler.restype = None
        d.create_duel.argtypes = [ctypes.c_uint32]; d.create_duel.restype = ctypes.c_void_p
        d.create_duel_v2.argtypes = [ctypes.POINTER(ctypes.c_uint32)]; d.create_duel_v2.restype = ctypes.c_void_p
        d.start_duel.argtypes = [ctypes.c_void_p, ctypes.c_uint32]; d.start_duel.restype = None
        d.end_duel.argtypes = [ctypes.c_void_p]; d.end_duel.restype = None
        d.set_player_info.argtypes = [ctypes.c_void_p, ctypes.c_int32, ctypes.c_int32,
                                      ctypes.c_int32, ctypes.c_int32]; d.set_player_info.restype = None
        d.new_card.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_uint8, ctypes.c_uint8,
                               ctypes.c_uint8, ctypes.c_uint8, ctypes.c_uint8]; d.new_card.restype = None
        d.preload_script.argtypes = [ctypes.c_void_p, ctypes.c_char_p]; d.preload_script.restype = ctypes.c_int
        d.process.argtypes = [ctypes.c_void_p]; d.process.restype = ctypes.c_uint32
        d.get_message.argtypes = [ctypes.c_void_p, ctypes.c_void_p]; d.get_message.restype = ctypes.c_int32
        d.get_log_message.argtypes = [ctypes.c_void_p, ctypes.c_void_p]; d.get_log_message.restype = None
        d.set_responsei.argtypes = [ctypes.c_void_p, ctypes.c_int32]; d.set_responsei.restype = None
        d.set_responseb.argtypes = [ctypes.c_void_p, ctypes.c_void_p]; d.set_responseb.restype = None

    def _install_callbacks(self):
        self.cb_script = ctypes.CFUNCTYPE(ctypes.c_void_p, ctypes.c_char_p, ctypes.POINTER(ctypes.c_int))(self._script_reader)
        self.cb_card = ctypes.CFUNCTYPE(ctypes.c_uint32, ctypes.c_uint32, ctypes.POINTER(CardData))(self._card_reader)
        self.cb_msg = ctypes.CFUNCTYPE(ctypes.c_uint32, ctypes.c_void_p, ctypes.c_uint32)(self._message_handler)
        self.dll.set_script_reader(ctypes.cast(self.cb_script, ctypes.c_void_p))
        self.dll.set_card_reader(ctypes.cast(self.cb_card, ctypes.c_void_p))
        self.dll.set_message_handler(ctypes.cast(self.cb_msg, ctypes.c_void_p))

    # -- callbacks ---------------------------------------------------------
    def _script_reader(self, name, plen):
        self.script_calls += 1
        try:
            n = name.decode("utf-8", "replace") if name else ""
        except Exception:
            n = repr(name)
        self.script_unique[n] = self.script_unique.get(n, 0) + 1
        rel = n.lstrip("./").lstrip("/")
        candidates = [os.path.join(self.root, rel.replace("/", os.sep))]
        if rel.startswith("script/"):
            candidates.append(os.path.join(self.root, "expansions", rel.replace("/", os.sep)))
        elif not rel.startswith("puzzle/") and not rel.startswith("expansions/"):
            candidates.append(os.path.join(self.root, "script", rel.replace("/", os.sep)))
        for p in candidates:
            if os.path.isfile(p):
                try:
                    data = open(p, "rb").read()
                except OSError:
                    continue
                buf = self.script_cache.get(n)
                if buf is None:
                    buf = ctypes.create_string_buffer(data, len(data))
                    self.script_cache[n] = buf
                plen[0] = len(data)
                if self.trace:
                    self.log("  [script] %s (%d bytes)" % (n, len(data)))
                return ctypes.addressof(buf)
        self.script_missing.add(n)
        plen[0] = 0
        self.log("  [script] MISSING: %s" % n)
        return None

    def _card_reader(self, code, pdata):
        self.card_reader_calls += 1
        row = self.card_cache.get(code)
        if row is None:
            row = None
            for rel, con in self.cdb_conns:
                try:
                    row = con.execute(
                        "select id,ot,alias,setcode,type,atk,def,level,race,attribute,category "
                        "from datas where id=?", (code,)).fetchone()
                except Exception:
                    row = None
                if row is not None:
                    break
            self.card_cache[code] = row
        d = pdata.contents
        if row is None:
            self.card_missing.add(code)
            d.code = code
            return code
        cid, ot, alias, setcode, typ, atk, df, level, race, attr, category = row
        d.code = cid
        d.alias = alias or 0
        sc = setcode or 0
        for i in range(16):
            d.setcode[i] = (sc >> (16 * i)) & 0xFFFF
        d.type = typ
        d.level = level & 0xFF
        d.attribute = attr
        d.race = race
        d.attack = atk
        d.defense = df
        d.lscale = (level >> 24) & 0xFF
        d.rscale = (level >> 16) & 0xFF
        d.link_marker = df
        d.rule_code = 0
        return code

    def _message_handler(self, pduel, mtype):
        self.log_calls += 1
        text = ""
        try:
            if self.duel:
                buf = ctypes.create_string_buffer(1024)
                self.dll.get_log_message(self.duel, ctypes.cast(buf, ctypes.c_void_p))
                raw = buf.raw
                end = raw.find(b"\x00")
                if end < 0:
                    end = len(raw)
                text = raw[:end].decode("utf-8", "replace")
        except Exception as e:
            text = "<get_log_message failed: %r>" % (e,)
        self.log_messages.append((mtype, text))
        self.log("  [core log] type=%s text=%s" % (mtype, repr(text[:300])))
        return 0

    # -- action ------------------------------------------------------------
    def setup(self):
        # ---- create duel (script reader must already be installed) --------
        if self.args.mode == "puzzle":
            seeds = [(self.seed + i) & 0xFFFFFFFF for i in range(8)]
            arr = (ctypes.c_uint32 * 8)(*seeds)
            self.duel = self.dll.create_duel_v2(arr)
        else:
            seeds = [(self.seed + i) & 0xFFFFFFFF for i in range(8)]
            arr = (ctypes.c_uint32 * 8)(*seeds)
            self.duel = self.dll.create_duel_v2(arr)
        if not self.duel:
            raise BotAbort("create_duel_v2 returned NULL")
        self.log("duel handle=%#x  seeds=%s" % (self.duel, seeds))
        self.dll.set_player_info(self.duel, 0, 8000, 5, 1)
        self.dll.set_player_info(self.duel, 1, 8000, 5, 1)

        if self.args.mode == "puzzle":
            puz = self.args.puzzle.replace("\\", "/")
            if not puz.endswith(".lua"):
                if "/" not in puz:
                    puz = "puzzle/" + puz + ".lua"
                else:
                    puz = puz + ".lua"
            self.log("mode=puzzle script=%s" % puz)
            rc = self.dll.preload_script(self.duel, puz.encode("utf-8"))
            self.log("preload_script(%r) -> %d" % (puz, rc))
            if rc == 0:
                raise BotAbort("preload_script failed (rc=0): %s" % puz)
            self.dll.start_duel(self.duel, 0)
        else:
            d0 = self._load_deck(self.args.deck0)
            d1 = self._load_deck(self.args.deck1)
            self.log("deck0: main=%d extra=%d unique=%d" % (len(d0["main"]), len(d0["extra"]), len(set(d0["main"]))))
            self.log("deck1: main=%d extra=%d unique=%d" % (len(d1["main"]), len(d1["extra"]), len(set(d1["main"]))))
            self._add_deck(0, d0)
            self._add_deck(1, d1)
            self.dll.start_duel(self.duel, CURRENT_RULE << 16)

    def _load_deck(self, spec):
        if spec == "blueeyes":
            return {"main": [89631139] * 40, "extra": []}
        if spec in ("gene", "warwolf"):
            # 40 x "Gene-Warped Warwolf" (id 69247929): level 4, 2000 ATK normal monster
            return {"main": [69247929] * 40, "extra": []}
        if spec == "blueeyes2":
            # 20 Blue-Eyes + 20 "Gene-Warped Warwolf" (2000 ATK normal monster)
            return {"main": [89631139] * 20 + [69247929] * 20, "extra": []}
        p = spec
        if not os.path.isabs(p):
            p1 = os.path.join(self.root, spec)
            p2 = os.path.join(self.root, "deck", spec + ".ydk")
            p = p1 if os.path.isfile(p1) else p2
        if not os.path.isfile(p):
            raise BotAbort("deck not found: %s" % spec)
        d = parse_ydk(p)
        self.log("loaded deck %s -> %s (main=%d extra=%d)" % (spec, p, len(d["main"]), len(d["extra"])))
        return d

    def _add_deck(self, player, deck):
        rnd = random.Random((self.seed * 1000003 + player * 97 + 11) & 0xFFFFFFFF)
        main = list(deck["main"])
        rnd.shuffle(main)
        for code in main:
            self.dll.new_card(self.duel, code, player, player, LOCATION_DECK, 0, POS_FACEDOWN_DEFENSE)
        for code in deck["extra"]:
            self.dll.new_card(self.duel, code, player, player, LOCATION_EXTRA, 0, POS_FACEDOWN_DEFENSE)

    # -- responses ---------------------------------------------------------
    @staticmethod
    def _int32(v):
        v &= 0xFFFFFFFF
        return v - 0x100000000 if v >= 0x80000000 else v

    def _set_response(self, response, label):
        kind, value = response
        if kind == "int":
            self.dll.set_responsei(self.duel, self._int32(value))
            self.response_counts["set_responsei"] += 1
            return "int:%d" % self._int32(value)
        if kind == "bytes":
            data = bytes(value)
            if len(data) > SIZE_RETURN_VALUE:
                raise BotAbort("response longer than %d bytes: %d" % (SIZE_RETURN_VALUE, len(data)))
            buf = ctypes.create_string_buffer(SIZE_RETURN_VALUE)  # zero-filled, 256 B
            if data:
                ctypes.memmove(buf, data, len(data))
            self.dll.set_responseb(self.duel, ctypes.cast(buf, ctypes.c_void_p))
            self.response_counts["set_responseb"] += 1
            return "bytes[%d]:%s" % (len(data), data.hex())
        raise BotAbort("bad response kind %r" % (kind,))

    def _apply_response(self, response, label):
        try:
            s = self._set_response(response, label)
        except Exception as e:
            raise BotAbort("failed to apply %s: %r" % (label, e))
        return s

    # -- first-choice responder -------------------------------------------
    def first_choice(self, m):
        t = m["type"]
        if getattr(self.args, "inject_invalid_first", False) and self.queries == 0:
            # Debug-only: deliberately answer the first query with an out-of-range
            # value to exercise MSG_RETRY handling and the retry/re-ask limits.
            self.log("  [inject] answering first query %s with invalid value 9" % m["name"])
            return ("int", 9)
        if t == proto.SELECT_IDLECMD:
            if len(m["summon"]) > 0:
                return ("int", (0 << 16) | 0)       # normal summon, first card
            if len(m["chains"]) > 0:
                return ("int", (0 << 16) | 5)       # activate effect, chain index 0
            if m["to_bp"]:
                return ("int", (0 << 16) | 6)       # go to battle phase
            if m["to_ep"]:
                return ("int", (0 << 16) | 7)       # go to end phase
            raise UnsupportedQuery(m)
        if t == proto.SELECT_BATTLECMD:
            if len(m["attackable"]) > 0:
                return ("int", (0 << 16) | 1)       # attack with first attackable monster
            if m["to_m2"]:
                return ("int", (0 << 16) | 2)       # go to main phase 2
            if m["to_ep"]:
                return ("int", (0 << 16) | 3)       # go to end phase
            raise UnsupportedQuery(m)
        if t == proto.SELECT_CHAIN:
            forced = any(e[1] != 0 for e in m["chains"])
            return ("int", 0 if forced else -1)
        if t in (proto.SELECT_EFFECTYN, proto.SELECT_YESNO, proto.SELECT_OPTION):
            return ("int", 0)
        if t == proto.SELECT_POSITION:
            for pos in (1, 4, 8, 2):                # face-up attack, face-up def, face-down def, face-down attack
                if m["positions"] & pos:
                    return ("int", pos)
            raise UnsupportedQuery(m)
        if t == proto.SELECT_CARD:
            count = len(m["cards"])
            if count == 0:
                return ("int", -1)
            need = max(1, min(m["min"], count))
            return ("bytes", bytes([need] + list(range(need))))
        if t == proto.SELECT_TRIBUTE:
            count = len(m["cards"])
            if count == 0:
                return ("int", -1)
            need = max(1, min(m["min"], count))
            return ("bytes", bytes([need] + list(range(need))))
        if t == proto.SELECT_UNSELECT_CARD:
            total = len(m["select"]) + len(m["unselect"])
            if total == 0:
                return ("int", -1)
            return ("bytes", bytes([1, 0]))
        if t == proto.SELECT_PLACE:
            return ("bytes", self._select_places(m))
        if t == proto.SELECT_DISFIELD:
            return ("bytes", self._select_disfields(m))
        if t == proto.SELECT_COUNTER:
            return ("bytes", self._select_counters(m))
        if t == proto.SORT_CARD:
            n = len(m["cards"])
            return ("bytes", bytes(range(n)))
        if t in (proto.ANNOUNCE_RACE, proto.ANNOUNCE_ATTRIB):
            c = m["count"]
            avail = m["available"]
            if c <= 0:
                return ("int", 0)
            mask = 0
            taken = 0
            bit = 1
            while bit and bit < (1 << 32) and taken < c:
                if avail & bit:
                    mask |= bit
                    taken += 1
                bit <<= 1
            if taken < c:
                raise UnsupportedQuery(m)
            return ("int", mask)
        if t == proto.ANNOUNCE_CARD:
            opts = m["options"]
            return ("int", opts[0] if opts else 89631139)
        if t == proto.ANNOUNCE_NUMBER:
            return ("int", 0)
        if t == proto.ROCK_PAPER_SCISSORS:
            return ("int", 1)                       # rock; core accepts 1/2/3, 0 is illegal
        if t == proto.SELECT_SUM:
            return ("bytes", self._select_sum(m))
        raise UnsupportedQuery(m)

    # -- SELECT_SUM solver (port of the verified model in ygomc's SumSelect) --
    @staticmethod
    def _sum_params(sum_param):
        op1 = sum_param & 0xFFFF
        op2 = (sum_param >> 16) & 0xFFFF
        if op2 & 0x8000:
            op1 = sum_param & 0x7FFFFFFF
            op2 = 0
        return op1, op2

    @classmethod
    def _sum_check(cls, params, acc):
        # recursive existence check matching the core's select_sum_check1
        def rec(index, acc, opmin):
            if acc == 0 or index == len(params):
                return False
            op1, op2 = cls._sum_params(params[index])
            if index == len(params) - 1:
                return ((acc == op1 and acc + opmin > op1)
                        or (op2 != 0 and acc == op2 and acc + opmin > op2))
            return ((acc > op1 and rec(index + 1, acc - op1, min(op1, opmin)))
                    or (op2 > 0 and acc > op2 and rec(index + 1, acc - op2, min(op2, opmin))))
        return rec(0, acc, 0xFFFF)

    def _select_sum(self, m):
        # flag != 0 is the core's "unlimited" branch: max == 0 and the response
        # is checked against a range, not an exact sum.  Not verified -> fail.
        if m["flag"] != 0:
            raise UnsupportedQuery(m)
        forced = [e[4] for e in m["must"]]
        cand = [e[4] for e in m["selectable"]]
        mcount = len(forced)
        allp = forced + cand
        kmin = max(0, m["min"])
        kmax = min(len(cand), m["max"])
        nodes = [0]
        limit = 200000

        def comb(pick, depth, start):
            if depth == len(pick):
                nodes[0] += 1
                if nodes[0] > limit:
                    return None
                ps = forced + [cand[i] for i in pick]
                if not self._sum_check(ps, m["acc"]):
                    return None
                return list(pick)
            for i in range(start, len(cand)):
                pick[depth] = i
                r = comb(pick, depth + 1, i + 1)
                if r is not None:
                    return r
                if nodes[0] > limit:
                    return None
            return None

        for k in range(kmin, kmax + 1):
            hit = comb([0] * k, 0, 0)
            if hit is not None:
                # [mcount + k] + mcount placeholder bytes + candidate indices
                return bytes([mcount + k] + [0] * mcount + hit)
            if nodes[0] > limit:
                break
        raise UnsupportedQuery(m)

    def _usable(self, flag, player, owner, location, seq):
        bit = seq + (0 if owner == player else 16) + (0 if location == MZONE else 8)
        return (flag & (1 << bit)) == 0

    def _select_places(self, m):
        player = m["player"]
        count = m["count"]
        flag = m["flag"]
        need = max(1, count)
        used = set()
        out = bytearray()
        for _ in range(need):
            pick = None
            for k in range(7):                      # own monster zones 0..6
                if self._usable(flag, player, player, MZONE, k) and (player, MZONE, k) not in used:
                    pick = (player, MZONE, k); break
            if pick is None:
                for k in range(8):                  # own spell zones 0..7
                    if self._usable(flag, player, player, SZONE, k) and (player, SZONE, k) not in used:
                        pick = (player, SZONE, k); break
            if pick is None:
                for k in range(7):                  # opponent monster zones 0..6
                    if self._usable(flag, player, 1 - player, MZONE, k) and (1 - player, MZONE, k) not in used:
                        pick = (1 - player, MZONE, k); break
            if pick is None:
                for k in range(8):                  # opponent spell zones 0..7
                    if self._usable(flag, player, 1 - player, SZONE, k) and (1 - player, SZONE, k) not in used:
                        pick = (1 - player, SZONE, k); break
            if pick is None:
                if count <= 0:
                    return bytes([0, 0, 0])
                raise UnsupportedQuery(m)
            used.add(pick)
            out += bytes([pick[0], pick[1], pick[2]])
        if len(out) > SIZE_RETURN_VALUE:
            raise BotAbort("SELECT_PLACE response too large: %d" % len(out))
        return bytes(out)

    def _select_disfields(self, m):
        player = m["player"]
        count = m["count"]
        flag = m["flag"]
        if count <= 0:
            return bytes([0, 0, 0])
        used = set()
        out = bytearray()
        for _ in range(count):
            pick = None
            for k in range(5):                      # disfield only scans 0..4
                if self._usable(flag, player, player, MZONE, k) and (MZONE, k) not in used:
                    pick = (MZONE, k); break
            if pick is None:
                for k in range(5):
                    if self._usable(flag, player, player, SZONE, k) and (SZONE, k) not in used:
                        pick = (SZONE, k); break
            if pick is None:
                raise UnsupportedQuery(m)
            used.add(pick)
            out += bytes([player, pick[0], pick[1]])
        if len(out) > SIZE_RETURN_VALUE:
            raise BotAbort("SELECT_DISFIELD response too large: %d" % len(out))
        return bytes(out)

    def _select_counters(self, m):
        n = len(m["cards"])
        remaining = m["count"]
        out = bytearray()
        for i in range(n):
            have = m["cards"][i][4]
            take = max(0, min(remaining, have))
            remaining -= take
            out += bytes([take & 0xFF, (take >> 8) & 0xFF])
        if remaining != 0:
            raise UnsupportedQuery(m)
        return bytes(out)

    # -- main loop ---------------------------------------------------------
    def run(self):
        self.setup()
        buf = ctypes.create_string_buffer(DEFAULT_MESSAGE_BUFFER)
        started = time.time()
        deadline = started + self.args.timeout
        self.log("starting loop: max_steps=%d timeout=%.0fs" % (self.args.max_steps, self.args.timeout))
        try:
            while self.steps < self.args.max_steps:
                if time.time() > deadline:
                    self.idle_abort = "timeout after %.1fs" % (time.time() - started)
                    break
                self.steps += 1
                status = self.dll.process(self.duel)
                length = status & PROCESSOR_BUFFER_LEN
                waiting = bool(status & PROCESSOR_WAITING)
                ended = bool(status & PROCESSOR_END)
                if length == 0:
                    self.idle_loops += 1
                    if self.idle_loops > 2000:
                        self.idle_abort = ("process() returned no messages 2000 times "
                                           "(last status=%#x, waiting=%s, ended=%s)"
                                           % (status, waiting, ended))
                        break
                    if ended:
                        self.finished = True
                        break
                    continue
                self.idle_loops = 0
                n = self.dll.get_message(self.duel, ctypes.cast(buf, ctypes.c_void_p))
                if n != length:
                    self.log("  [note] process length=%d get_message=%d" % (length, n))
                raw = buf.raw[:max(0, n)]
                off = 0
                while off < len(raw):
                    try:
                        m = proto.decode(raw, off)
                    except proto.ProtocolError as e:
                        self.error = ("decode failure at offset %d/%d: %s; bytes=%s"
                                      % (off, len(raw), e, raw[off:off + 64].hex()))
                        raise BotAbort(self.error)
                    off += m["length"]
                    self.message_counts[m["name"]] += 1
                    self._on_message(m, raw[m["offset"]:m["offset"] + m["length"]])
                    if self.finished:
                        break
                if self.finished:
                    break
        finally:
            try:
                self.dll.end_duel(self.duel)
            except Exception:
                pass
            self.duel = None
        elapsed = time.time() - started
        return self._summary(elapsed)

    def _on_message(self, m, raw):
        t = m["type"]
        if self.trace:
            fields = {k: v for k, v in m.items() if k not in ("type", "name", "offset", "length")}
            self.log("  %-22s len=%-3d %s" % (m["name"], m["length"], fields))
        else:
            first = m["name"] not in self.first_seen
            self.first_seen.setdefault(m["name"], m["length"])
            if first and m["name"] not in ("SELECT_CARD", "SELECT_CHAIN", "SELECT_IDLECMD",
                                           "SELECT_BATTLECMD", "SELECT_PLACE", "SELECT_TRIBUTE",
                                           "SELECT_POSITION", "SELECT_EFFECTYN", "SELECT_YESNO",
                                           "SELECT_OPTION", "SELECT_DISFIELD", "SELECT_COUNTER",
                                           "SORT_CARD", "SELECT_UNSELECT_CARD", "SELECT_SUM",
                                           "ANNOUNCE_RACE", "ANNOUNCE_ATTRIB", "ANNOUNCE_CARD",
                                           "ANNOUNCE_NUMBER", "ROCK_PAPER_SCISSORS"):
                keep = {k: v for k, v in m.items() if k in (
                    "text", "hint_type", "player", "description", "winner", "reason",
                    "phase", "turn_player", "code", "amount", "chain_count", "duel_rule")}
                self.log("  first %-22s len=%-3d %s" % (m["name"], m["length"], keep))

        if t == proto.WIN:
            self.winner = m["winner"]
            self.reason = m["reason"]
            self.finished = True
            self.log("WIN: winner=%d reason=%d (raw=%s)" % (self.winner, self.reason, raw.hex()))
            return

        if t == proto.RETRY:
            self.retries += 1
            self.retry_streak += 1
            if self.retry_streak > 30:
                raise BotAbort("RETRY storm: %d consecutive RETRY; last query=%s"
                               % (self.retry_streak, self.last_query and self.last_query.get("name")))
            if self.last_query is None:
                raise BotAbort("MSG_RETRY but no previous query to answer")
            # Observed local-core behaviour: an illegal response leads to a stream
            # of MSG_RETRY while the processor stays at the same step and waits
            # for a *new* response; it does not re-send the query.  Therefore on
            # RETRY we must recompute a (hopefully legal) answer for the last
            # query instead of blindly resending the rejected one.  The normal
            # first-choice answers are always legal, so this path is only hit by
            # the --inject-invalid-first debug option or by an ABI mismatch.
            try:
                resp = self.first_choice(self.last_query)
            except UnsupportedQuery as e:
                raise BotAbort("RETRY on %s but no alternative response: %s"
                               % (self.last_query.get("name"), e))
            self.last_response = resp
            s = self._apply_response(resp, "RETRY")
            self.log("RETRY #%d: recompute response for %s -> %s"
                     % (self.retries, self.last_query.get("name"), s[:160]))
            self.retry_pending = True
            return

        if proto.is_query(m):
            rawq = raw
            if self.retry_pending and self.last_query_raw == rawq:
                self.same_query_reasks += 1
            else:
                self.same_query_reasks = 0
            self.retry_pending = False
            if self.same_query_reasks > 10:
                raise BotAbort("same query re-asked %d times; last response %s; query=%r"
                               % (self.same_query_reasks + 1,
                                  self.last_response, self.last_query))
            if self.last_query_type == t:
                self.repeat_query_streak += 1
            else:
                self.last_query_type = t
                self.repeat_query_streak = 1
            if self.repeat_query_streak > 500:
                raise BotAbort("no-progress: same query type %s repeated %d times with no state change"
                               % (m["name"], self.repeat_query_streak))
            try:
                resp = self.first_choice(m)
            except UnsupportedQuery as e:
                self.unsupported = e.msg
                raise BotAbort("UNSUPPORTED_QUERY: %s; raw=%s" % (e, raw.hex()))
            self.last_query = m
            self.last_query_raw = rawq
            self.last_response = resp
            self.retry_streak = 0
            self.queries += 1
            self.query_counts[m["name"]] += 1
            try:
                s = self._apply_response(resp, m["name"])
            except BotAbort:
                raise
            if self.trace or self.queries <= 80 or self.queries % 200 == 0:
                self.log("  QUERY #%d %-20s -> %s" % (self.queries, m["name"], s[:160]))
            return

        # non-query message: state changed
        self.retry_streak = 0
        self.retry_pending = False
        self.same_query_reasks = 0
        self.repeat_query_streak = 0
        self.last_query_type = None

    def _summary(self, elapsed):
        if self.unsupported is not None:
            err = "UNSUPPORTED_QUERY: %s" % self.unsupported.get("name")
        else:
            err = self.error or self.idle_abort
        return {
            "ok": self.finished and self.winner is not None,
            "finished": self.finished,
            "winner": self.winner,
            "reason": self.reason,
            "steps": self.steps,
            "queries": self.queries,
            "retries": self.retries,
            "elapsed_sec": round(elapsed, 3),
            "mode": self.args.mode,
            "seed": self.seed,
            "error": err,
            "idle_loops": self.idle_loops,
            "message_counts": dict(self.message_counts.most_common()),
            "query_counts": dict(self.query_counts.most_common()),
            "response_counts": dict(self.response_counts),
            "script_calls": self.script_calls,
            "script_unique": len(self.script_unique),
            "script_missing": sorted(self.script_missing),
            "card_reader_calls": self.card_reader_calls,
            "card_missing": sorted(self.card_missing),
            "core_log_messages": len(self.log_messages),
            "core_log_tail": [t for _, t in self.log_messages[-8:]],
            "first_seen": self.first_seen,
        }


def main(argv=None):
    ap = argparse.ArgumentParser(description="Headless first-choice bot for YGOPro2 ocgcore.dll")
    ap.add_argument("--mode", choices=["puzzle", "deck"], default="deck")
    ap.add_argument("--puzzle", default="sample1", help="puzzle name, e.g. sample1")
    ap.add_argument("--deck0", default="blueeyes", help="YDK path/name or 'blueeyes'/'blueeyes2'")
    ap.add_argument("--deck1", default="blueeyes")
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--max-steps", type=int, default=200000)
    ap.add_argument("--timeout", type=float, default=300.0)
    ap.add_argument("--data-root", default=os.environ.get("YGOPRO2_ROOT", DEFAULT_ROOT))
    ap.add_argument("--trace", action="store_true", help="log every message (large)")
    ap.add_argument("--inject-invalid-first", action="store_true",
                    help="debug: answer the first query with an invalid value to exercise MSG_RETRY")
    ap.add_argument("--log", default="", help="write log file (UTF-8)")
    ap.add_argument("--json", default="", help="write JSON summary to this path")
    args = ap.parse_args(argv)

    log = Log(args.log or None)
    bot = None
    summary = None
    try:
        log("=== YGOPro2 headless first-choice bot ===")
        log("time=%s  python=%s" % (time.strftime("%Y-%m-%d %H:%M:%S"), sys.version.split()[0]))
        log("data_root=%s" % os.path.abspath(args.data_root))
        dll_path = os.path.join(args.data_root, DLL_REL)
        if os.path.isfile(dll_path):
            h = hashlib.sha256(open(dll_path, "rb").read()).hexdigest()
            log("dll=%s sha256=%s" % (dll_path, h))
        bot = OcgBot(args, log)
        log("cdb sources: %s" % ", ".join(rel for rel, _ in bot.cdb_conns))
        summary = bot.run()
        summary["log_file"] = args.log or None
        log("=== SUMMARY ===")
        log("finished=%s winner=%s reason=%s steps=%d queries=%d retries=%d elapsed=%.3fs error=%s"
            % (summary["finished"], summary["winner"], summary["reason"], summary["steps"],
               summary["queries"], summary["retries"], summary["elapsed_sec"], summary["error"]))
        log("message types: " + ", ".join("%s=%d" % (k, v) for k, v in
                                          sorted(summary["message_counts"].items(), key=lambda kv: (-kv[1], kv[0]))))
        log("query types: " + ", ".join("%s=%d" % (k, v) for k, v in summary["query_counts"].items()))
        log("responses: " + ", ".join("%s=%d" % (k, v) for k, v in summary["response_counts"].items()))
        log("scripts: calls=%d unique=%d missing=%s" % (summary["script_calls"], summary["script_unique"],
                                                      summary["script_missing"][:10]))
        log("cards: calls=%d missing=%s" % (summary["card_reader_calls"], summary["card_missing"][:10]))
        log("core_log_messages=%d" % summary["core_log_messages"])
        if args.json:
            with open(args.json, "w", encoding="utf-8") as f:
                json.dump(summary, f, ensure_ascii=False, indent=2)
    except BotAbort as e:
        log("ABORT: %s" % e)
        if bot is not None:
            try:
                if bot.duel:
                    bot.dll.end_duel(bot.duel)
                    bot.duel = None
            except Exception:
                pass
            log("message histogram: " + ", ".join("%s=%d" % (k, v) for k, v in
                                                  sorted(bot.message_counts.items(), key=lambda kv: (-kv[1], kv[0]))))
            log("query histogram: " + ", ".join("%s=%d" % (k, v) for k, v in bot.query_counts.items()))
            log("last query: %r" % (bot.last_query,))
            log("last response: %r" % (bot.last_response,))
        summary = {"ok": False, "finished": False, "error": "ABORT: %s" % e,
                   "log_file": args.log or None}
        if args.json:
            with open(args.json, "w", encoding="utf-8") as f:
                json.dump(summary, f, ensure_ascii=False, indent=2)
    finally:
        log.close()
    return 0 if (summary and summary.get("ok")) else 2


if __name__ == "__main__":
    sys.exit(main())
