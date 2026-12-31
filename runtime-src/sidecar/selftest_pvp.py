#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Offline PvP privacy / prompt checks (no core, no sockets).

Pins down the structural hidden-information guarantees used by host_pvp.py:
  * viewer_snapshot keeps only the viewer's hand codes;
  * public zones / GY / chain survive;
  * opponent hand / face-down field / deck / extra candidates are masked;
  * hidden focus cards yield no detail-panel card code.

Run: python selftest_pvp.py
"""

from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from host_pvp import viewer_snapshot  # noqa: E402
from game import (  # noqa: E402
    CardDB, GameState, build_human_prompt, candidate_label, focus_visible,
    is_hidden_candidate,
)
import ocg_protocol as proto  # noqa: E402

MZONE = 4
SZONE = 8
HAND = 2
DECK = 1
EXTRA = 0x40
GRAVE = 0x10
REMOVED = 0x20


def player(hand_codes, mzone, szone, grave=0, removed=0):
    return {
        "lp": 8000,
        "mzone": mzone,
        "szone": szone,
        "counts": [35, len(hand_codes), grave, removed, 15, 0],
        "mzone_codes": [None] * 7,
        "szone_codes": [None] * 8,
        "hand_codes": list(hand_codes),
        "grave_top": None,
        "removed_top": None,
    }


def make_base():
    # player0: one face-up monster (code 100) in seq0, one face-down (code 101) in seq1;
    # player1: one face-up (200) seq0, one face-down (201) seq1; all zones filled for tests.
    p0m = [(1, 1, 0)] + [(1, 8, 0)] + [(0, 0, 0)] * 5
    p1m = [(1, 1, 0)] + [(1, 8, 0)] + [(0, 0, 0)] * 5
    p0 = player([111, 112], p0m, [(0, 0)] * 8)
    p1 = player([221, 222, 223], p1m, [(0, 0)] * 8)
    p0["mzone_codes"][0] = 100
    p0["mzone_codes"][1] = 101
    p1["mzone_codes"][0] = 200
    p1["mzone_codes"][1] = 201
    p0["grave_top"] = 300
    p1["removed_top"] = 301
    return {"rule": 5, "players": [p0, p1],
            "chain": [(400, 0x00000101, 0, 4, 0, 0)]}


def main():
    base = make_base()

    # 1) per-viewer snapshot strips only the opponent hand codes
    v0 = viewer_snapshot(base, 0)
    assert v0["players"][0]["hand_codes"] == [111, 112]
    assert v0["players"][1]["hand_codes"] == []
    assert v0["players"][1]["mzone_codes"][0] == 200  # public face-up field code stays
    assert v0["players"][0]["grave_top"] == 300
    assert v0["players"][1]["removed_top"] == 301
    assert v0["chain"] == base["chain"]
    v1 = viewer_snapshot(base, 1)
    assert v1["players"][0]["hand_codes"] == []
    assert v1["players"][1]["hand_codes"] == [221, 222, 223]
    assert v1["players"][0]["mzone_codes"][0] == 100
    assert base["players"][1]["hand_codes"] == [221, 222, 223]  # base untouched

    # 2) visibility predicates (viewer = seat1)
    assert is_hidden_candidate(0, HAND, 0, base, 1) is True
    assert is_hidden_candidate(0, MZONE, 1, base, 1) is True   # opponent face-down
    assert is_hidden_candidate(0, MZONE, 0, base, 1) is False  # opponent face-up
    assert is_hidden_candidate(0, GRAVE, 0, base, 1) is False  # public
    assert is_hidden_candidate(1, HAND, 0, base, 1) is False   # own hand
    assert is_hidden_candidate(1, MZONE, 1, base, 1) is False  # own face-down: owner knows
    assert is_hidden_candidate(0, DECK, 0, base, 1) is True
    assert is_hidden_candidate(0, EXTRA, 0, base, 1) is True

    # 3) candidate labels + detail focus
    db = CardDB()
    # use arbitrary but existing card codes only for names; hidden path must not reveal them
    own_name = db.name(89631139)
    assert candidate_label(89631139, 1, HAND, 0, base, db, 1, with_loc=False) == own_name
    # opponent hand card 89631139: mask regardless of its real code
    assert candidate_label(89631139, 0, HAND, 0, base, db, 1, with_loc=False) == "对手手牌"
    # opponent face-down field card: mask
    assert candidate_label(100, 0, MZONE, 1, base, db, 1, with_loc=False) == "对手盖卡"
    # opponent face-up field card: show name
    assert candidate_label(200, 0, MZONE, 0, base, db, 1, with_loc=False) == db.name(200)
    # opponent GY: public
    assert candidate_label(300, 0, GRAVE, 0, base, db, 1, with_loc=True) == db.name(300) + " · 墓地"
    assert focus_visible(89631139, 0, HAND, 0, base, 1) is None
    assert focus_visible(200, 0, MZONE, 0, base, 1) == 200

    # 4) a synthetic SELECT_CARD as seat1 sees it: opponent hand + own hand + face-down
    #    player0 hand seq0 code 89631139 (hidden), player1 hand seq0 code 300 (own)
    snap = v1
    st = GameState(human=1, bot=0, pvp=True)
    st.snapshot = snap
    # packed select-info location = ctrl | loc<<8 | seq<<16 | pos<<24
    def packed(ctrl, loc, seq, pos=0):
        return ctrl | (loc << 8) | (seq << 16) | (pos << 24)
    msg = {
        "type": proto.SELECT_CARD, "name": "SELECT_CARD", "player": 1,
        "cancelable": 1, "min": 1, "max": 1,
        "cards": [(89631139, packed(0, HAND, 0, 0x0A)),
                  (300, packed(1, HAND, 0, 0x01)),
                  (201, packed(1, MZONE, 1, 0x08)),   # own face-down (seat1) — visible to owner
                  (100, packed(0, MZONE, 1, 0x08))],  # opponent face-down — hidden
        "length": 0,
    }
    pr = build_human_prompt(msg, st, db, human=1)
    assert pr is not None and pr.kind == "card"
    labels = [o["label"] for o in pr.options]
    # first option (opponent hand) masked; own hand name visible
    assert labels[0] == "对手手牌"
    assert labels[1] == db.name(300)
    # seat1's own face-down card: name is known to owner; opponent face-down masked
    assert labels[2] == db.name(201) + " · 怪兽区"
    assert labels[3] == "对手盖卡"
    # focus is the first candidate = opponent hand -> must not leak code
    assert pr.focus_code is None
    # the raw option metadata still has real codes (host needs the index/code for
    # its own selection logic); the *labels* and detail focus are what reach the UI.
    assert pr.options[0]["code"] == 89631139
    # direct key for opponent hand exists but renderer only maps own hand/field;
    # even if it did, label is masked and inspect is not generated for opponent hand.

    # 5) opponent face-down as first candidate -> focus must be hidden as well
    msg2 = dict(msg)
    msg2["cards"] = [(100, packed(0, MZONE, 1, 0x08))]
    pr2 = build_human_prompt(msg2, st, db, human=1)
    assert pr2.options[0]["label"] == "对手盖卡"
    assert pr2.focus_code is None

    # 6) single-player viewer=0 still sees own hand and hides opponent hand
    v0b = viewer_snapshot(base, 0)
    assert v0b["players"][0]["hand_codes"] == [111, 112]
    assert v0b["players"][1]["hand_codes"] == []

    # 7) event log must not reveal an opponent's set card (SET message is
    #    broadcast to both seats; the name is public only to its owner).
    code = 89631139
    secret = db.name(code)
    st0 = GameState(human=0, bot=1, pvp=True)
    packed_loc = 1 | (SZONE << 8) | (2 << 16) | (0x0A << 24)   # opp S/T, face-down
    st0.apply_message({"type": proto.SET, "code": code, "location": packed_loc}, db)
    assert secret not in st0.logs[-1], st0.logs[-1]
    assert "盖放" in st0.logs[-1]
    st1 = GameState(human=1, bot=0, pvp=True)
    st1.apply_message({"type": proto.SET, "code": code, "location": packed_loc}, db)
    assert secret in st1.logs[-1], st1.logs[-1]   # owner may see own set card
    # face-down SPSUMMONING is masked for the non-owner too
    st0b = GameState(human=0, bot=1, pvp=True)
    st0b.apply_message({"type": proto.SPSUMMONING, "code": code,
                        "location": packed_loc}, db)
    assert secret not in st0b.logs[-1], st0b.logs[-1]

    print("selftest_pvp: OK (viewer snapshots, masked candidates, hidden focus, public zones, set-card log mask)")


if __name__ == "__main__":
    main()
