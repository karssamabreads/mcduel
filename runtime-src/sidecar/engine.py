#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Thin wrapper around our own `prototype/bot` core driver.

Uses the local YGOPro2 `ocgcore.dll`, cdb and Lua scripts only.  No ygomc
source, jar or data is used.  The bot instance answers "pick first legal
option" queries; the host decides which queries are answered by the human.
"""

from __future__ import annotations

import ctypes
import os
import struct
import sys
from types import SimpleNamespace

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import botcore  # noqa: E402  (copy of prototype/bot/bot.py)
import ocg_protocol as proto  # noqa: E402

DEFAULT_ROOT = r"ygopro2"
LOCATION_MZONE = 0x04
LOCATION_SZONE = 0x08
LOCATION_HAND = 0x02
LOCATION_GRAVE = 0x10
LOCATION_REMOVED = 0x20
QUERY_CODE = 0x1


class EngineError(RuntimeError):
    pass


class DuelEngine:
    """One duel on the local core."""

    def __init__(self, root, deck0, deck1, seed, log, human=0, bot=1):
        self.root = os.path.abspath(root)
        self.deck0 = deck0
        self.deck1 = deck1
        self.seed = int(seed) & 0xFFFFFFFF
        self.log = log
        self.human = human
        self.bot = bot
        self.duel = None
        self.msg_buf = ctypes.create_string_buffer(botcore.DEFAULT_MESSAGE_BUFFER)
        args = SimpleNamespace(
            data_root=self.root, mode="deck", deck0=deck0, deck1=deck1,
            seed=self.seed, trace=False, inject_invalid_first=False,
            timeout=0, max_steps=0,
        )
        self.bot_obj = botcore.OcgBot(args, log)
        self.dll = self.bot_obj.dll
        # query APIs are exported but not declared by the bot prototype set
        self.dll.query_field_info.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
        self.dll.query_field_info.restype = ctypes.c_int32
        self.dll.query_card.argtypes = [ctypes.c_void_p, ctypes.c_uint8, ctypes.c_uint8,
                                        ctypes.c_uint8, ctypes.c_uint32, ctypes.c_void_p,
                                        ctypes.c_int32]
        self.dll.query_card.restype = ctypes.c_int32
        self.bot_obj.setup()
        self.duel = self.bot_obj.duel
        if not self.duel:
            raise EngineError("core did not return a duel handle")
        self.log("engine started: duel=%#x seed=%d decks=%r vs %r"
                 % (self.duel, self.seed, deck0, deck1))

    # -- message pump ------------------------------------------------------
    def process(self):
        """Call process(); return (status, messages).  Does not answer."""
        status = self.dll.process(self.duel)
        length = status & botcore.PROCESSOR_BUFFER_LEN
        msgs = []
        if length:
            n = self.dll.get_message(self.duel, ctypes.cast(self.msg_buf, ctypes.c_void_p))
            raw = self.msg_buf.raw[:max(0, n)]
            off = 0
            while off < len(raw):
                m = proto.decode(raw, off)
                off += m["length"]
                msgs.append(m)
            if n != length:
                self.log("  [note] process length=%d get_message=%d" % (length, n))
        return status, msgs

    def respond(self, response, label="response"):
        """Send one response (int or bytes) to the core."""
        self.bot_obj._set_response(response, label)

    def first_choice(self, m):
        """Our strategy-free first-legal-option responder."""
        return self.bot_obj.first_choice(m)

    # -- queries -----------------------------------------------------------
    def query_code(self, player, location, sequence):
        """Read one card's code via query_card (fallback for state)."""
        buf = ctypes.create_string_buffer(64)
        n = self.dll.query_card(self.duel, player, location, sequence, QUERY_CODE,
                                ctypes.cast(buf, ctypes.c_void_p), 0)
        if n >= 12:
            return struct.unpack_from("<I", buf.raw, 8)[0]
        return None

    def snapshot(self, hand_players=None):
        """Read an authoritative field snapshot via query_field_info().

        The snapshot has LP, zone occupancy/positions, pile counts and the
        current chain, but no card numbers; codes are filled with query_card
        for the zones/hand/grave top we actually render.  Hidden handling is
        done by the renderer, not here.  `hand_players` controls whose hand
        codes are queried: single-player defaults to the human seat only;
        PvP asks for (0, 1) and then builds a per-viewer snapshot that drops
        the opponent's hand codes.
        """
        if hand_players is None:
            hand_players = (self.human,)
        if not self.duel:
            return None
        buf = ctypes.create_string_buffer(65536)
        n = self.dll.query_field_info(self.duel, ctypes.cast(buf, ctypes.c_void_p))
        if n <= 0:
            return None
        raw = buf.raw[:n]
        try:
            if raw[0] != proto.RELOAD_FIELD:
                return None
            c = proto.Cursor(raw, 1)
            rule = c.u8()
            players = [proto._reload_player(c) for _ in range(2)]
            nc = c.u8()
            chain = [(c.u32(), c.location(), c.u8(), c.u8(), c.u8(), c.u32())
                     for _ in range(nc)]
        except Exception as e:
            self.log("snapshot parse failed: %r" % (e,))
            return None
        snap = {"rule": rule, "players": players, "chain": chain, "raw_len": n}
        for p in players:
            p["mzone_codes"] = [None] * 7
            p["szone_codes"] = [None] * 8
            p["hand_codes"] = []
            p["grave_top"] = None
            p["removed_top"] = None
        for pi, p in enumerate(players):
            for seq in range(7):
                if p["mzone"][seq][0]:
                    p["mzone_codes"][seq] = self.query_code(pi, LOCATION_MZONE, seq)
            for seq in range(8):
                if p["szone"][seq][0]:
                    p["szone_codes"][seq] = self.query_code(pi, LOCATION_SZONE, seq)
            if pi in hand_players:
                hand_n = p["counts"][1]
                for seq in range(hand_n):
                    p["hand_codes"].append(self.query_code(pi, LOCATION_HAND, seq))
            if p["counts"][2] > 0:
                p["grave_top"] = self.query_code(pi, LOCATION_GRAVE, p["counts"][2] - 1)
            if p["counts"][3] > 0:
                p["removed_top"] = self.query_code(pi, LOCATION_REMOVED, p["counts"][3] - 1)
        return snap

    def end(self):
        if self.duel:
            try:
                self.dll.end_duel(self.duel)
            except Exception:
                pass
            self.duel = None
