#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Offline PvP direct-UI checks (no core, no sockets) for task-22.

Uses the real `DirectUI` (pvp-dev's renderer) through the PvP adapter
(`pvp_direct.SeatDirect`), with the same viewer snapshots / hidden candidates
as the classic PvP selftests:

  * seat0 and seat1 render with their own human index: own hand face-up +
    hand regions with own codes, opponent hand only backs (no hand regions);
  * right-click/inspect + prompt-less idle has no exhaustive right action list
    (meta.options/actions empty; only small field buttons/actions);
  * a SELECT_CARD with opponent hand/deck/extra candidates derives an overlay
    whose hidden slots are pixel-exact card backs, with `code=None` / masked
    titles / masked labels; own hand + public GY candidates stay visible;
  * MOVE on a seat's own hand updates that DirectUI's hover only;
  * seat final still has the "再来一局" rematch hotspot (the classic rematch
    routing), and the prompt/overlay state does not leak into the next prompt.

Run: python selftest_pvp_direct.py
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)
if os.path.join(HERE, "_pydeps") not in sys.path:
    sys.path.insert(0, os.path.join(HERE, "_pydeps"))

from PIL import Image  # noqa: E402

import render_direct as rd  # noqa: E402
from game import CardDB, GameState, build_human_prompt  # noqa: E402
from host_pvp import viewer_snapshot  # noqa: E402
from pvp_direct import SeatDirect  # noqa: E402
import ocg_protocol as proto  # noqa: E402
from selftest_spectator import (  # noqa: E402
    C_ASH, C_BE, C_BEAST, C_DM, C_REBORN, C_VEILER, make_base,
)

HAND = 0x02
DECK = 0x01
EXTRA = 0x40
GRAVE = 0x10
MZONE = 0x04
SZONE = 0x08


def packed(ctrl, loc, seq, pos=0):
    return ctrl | (loc << 8) | (seq << 16) | (pos << 24)


def center(r):
    return (int((r["x1"] + r["x2"]) / 2), int((r["y1"] + r["y2"]) / 2))


def opp_hand_layout(count):
    """Mirror DirectUI._draw_opp_hand (final task-23 layout: 20x28, pitch 13, @y34)."""
    n = min(count, 10)
    bw, bh, pitch = 20, 28, 13
    total = (n - 1) * pitch + bw
    x0 = rd.BOARD_CX - total // 2
    return [(x0 + i * pitch, rd.OPP_HAND_Y, bw, bh) for i in range(n)]


def crop_eq(img, rect, back):
    x, y, w, h = rect
    return img.crop((x, y, x + w, y + h)).convert("RGB").tobytes() == back.tobytes()


def test_seat_views(renderer, db, base):
    for viewer in (0, 1):
        own = base["players"][viewer]["hand_codes"]
        opp = base["players"][1 - viewer]["hand_codes"]
        st = GameState(human=viewer, bot=1 - viewer, pvp=True)
        st.turn_id = 1
        st.turn_player = viewer
        st.phase = 0x004
        st.snapshot = viewer_snapshot(base, viewer)
        sd = SeatDirect(renderer, db, viewer)
        img, hs, meta = sd.render(st, db, prompt=None, inspect_code=None)
        assert meta.get("ui") == "direct", meta
        assert meta.get("kind") is None and meta.get("options") == [] and meta.get("actions") == [], meta
        # only small field buttons can be hotspots with no prompt (no exhaustive right list)
        assert not any(h.get("kind") in ("option", "menu_item") for h in hs), [h.get("kind") for h in hs]
        regions = meta.get("regions", [])
        hand_regs = {r["key"]: r for r in regions if str(r.get("key", "")).startswith("hand:")}
        assert len(hand_regs) == len(own), (viewer, sorted(hand_regs), own)
        # own hand: face-up card art and region codes == own hand codes
        # (hand regions carry the current task-23 geometry; use them directly)
        for i in range(len(own)):
            reg = hand_regs.get("hand:%d" % i)
            assert reg is not None and reg.get("code") == own[i], (viewer, i, reg)
            x1, y1, x2, y2 = reg["x1"], reg["y1"], reg["x2"], reg["y2"]
            back = renderer.card_back(x2 - x1, y2 - y1).convert("RGB")
            crop = img.crop((x1, y1, x2, y2)).convert("RGB")
            assert crop.tobytes() != back.tobytes(), "seat %d own hand card %d is only a back" % (viewer, i)
        # opponent hand: backs only (overlapping row -> compare the composited strip),
        # and there must be NO hand regions for it
        opp_rects = opp_hand_layout(len(opp))
        if opp_rects:
            x0, y0, bw, bh = opp_rects[0]
            pitch = opp_rects[1][0] - opp_rects[0][0] if len(opp_rects) > 1 else bw
            back26 = renderer.card_back(bw, bh).convert("RGB")
            strip = Image.new("RGB", (bw + (len(opp_rects) - 1) * pitch, bh))
            for i in range(len(opp_rects)):
                strip.paste(back26, (i * pitch, 0))
            crop = img.crop((x0, y0, x0 + strip.size[0], y0 + bh)).convert("RGB")
            assert crop.tobytes() == strip.tobytes(), \
                "seat %d opponent hand row is not all card backs" % viewer
        for key in hand_regs:
            seq = int(key.split(":")[1])
            assert seq < len(own), (viewer, key)
        # opponent face-down field card: hidden region (no code)
        opp_fd = [r for r in regions if str(r.get("key", "")).startswith("field:%d:%d:1" % (1 - viewer, SZONE))]
        if opp_fd:
            assert opp_fd[0]["code"] is None, opp_fd[0]
            assert opp_fd[0]["hidden"] is True, opp_fd[0]
        # MOVE to own hand: only this DirectUI changes hover, own card code visible
        r0 = hand_regs.get("hand:0")
        assert r0 is not None
        assert sd.on_move(*center(r0)) is True
        assert sd.hover_label() == "hand:0"
        img2, hs2, meta2 = sd.render(st, db, prompt=None, inspect_code=None)
        assert meta2.get("hover") and meta2["hover"].get("key") == "hand:0", meta2.get("hover")
        assert meta2["hover"].get("code") == own[0], meta2["hover"]
        # no hover region for the opponent hand (back cards are not hoverable as hand cards)
        assert not any(str(r.get("key", "")).startswith("hand:") and
                       r.get("ctrl") == 1 - viewer for r in meta2.get("regions", []))
        # returning to (0,0) not required; next prompt clears menu/overlay state
        sd.on_new_prompt(None)


def test_hidden_overlay(renderer, db, base):
    viewer = 1
    st = GameState(human=viewer, bot=0, pvp=True)
    st.snapshot = viewer_snapshot(base, viewer)
    # candidates: opponent hand (hidden), own hand (visible), opponent deck (hidden),
    # opponent extra (hidden), opponent grave (public)
    cards = [
        (C_BE, packed(0, HAND, 0, 0x0A)),     # opponent hand: hidden
        (C_DM, packed(1, HAND, 0, 0x01)),     # own hand: visible
        (C_ASH, packed(0, DECK, 0, 0)),       # opponent deck: hidden
        (C_ASH, packed(0, EXTRA, 0, 0)),      # opponent extra: hidden
        (C_BE, packed(0, GRAVE, 0, 0)),       # opponent grave: public
    ]
    msg = {"type": proto.SELECT_CARD, "name": "SELECT_CARD", "player": viewer,
           "cancelable": 1, "min": 1, "max": 1, "cards": cards, "length": 0}
    pr = build_human_prompt(msg, st, db, human=viewer)
    assert pr is not None and pr.kind == "card" and not pr.multi
    sd = SeatDirect(renderer, db, viewer)
    sd.on_new_prompt(pr)
    img, hs, meta = sd.render(st, db, prompt=pr, inspect_code=None)
    assert meta.get("overlay") is not None, meta.get("overlay")
    assert meta["overlay"].get("mode") == "options", meta["overlay"]
    # overlay option hotspots: 5 candidates, only option index actions, no extra fields
    opts = [h for h in hs if h.get("kind") == "option"]
    assert len(opts) == 5, [(h.get("kind"), h.get("label"), h.get("action")) for h in hs]
    for h in opts:
        assert h["action"].get("type") == "option" and set(h["action"]).issubset({"type", "index"}), h["action"]
    # grid regions in overlay order (indices 0..4), all first row
    ov = {r["key"]: r for r in meta.get("regions", []) if str(r.get("key", "")).startswith("ov:")}
    assert len(ov) == 5, sorted(ov)
    hidden_codes = {0: C_BE, 2: C_ASH, 3: C_ASH}
    visible_codes = {1: C_DM, 4: C_BE}
    for j in range(5):
        reg = ov["ov:%d" % j]
        # use the region rect emitted by the renderer (layout-independent)
        x1, y1, x2, y2 = reg["x1"], reg["y1"], reg["x2"], reg["y2"]
        gw, gh = x2 - x1, y2 - y1
        back = renderer.card_back(gw, gh).convert("RGB")
        # ignore the 1px border and the bottom label strip (hidden slots draw a masked
        # "对手手牌/卡组/额外" label bar over the last 24px of the back)
        crop = img.crop((x1 + 3, y1 + 3, x2 - 3, y2 - 26)).convert("RGB")
        back_inner = back.crop((3, 3, gw - 3, gh - 26)).convert("RGB")
        if j in hidden_codes:
            assert reg.get("code") is None, (j, reg)
            assert reg.get("hidden") is True, (j, reg)
            assert crop.tobytes() == back_inner.tobytes(), \
                "hidden overlay slot %d is not a card back" % j
            lab = opts[j].get("label", "")
            assert db.name(hidden_codes[j]) not in lab, (j, lab, db.name(hidden_codes[j]))
            assert reg.get("title") == lab, (reg.get("title"), lab)
        else:
            assert reg.get("code") == visible_codes[j], (j, reg)
            assert reg.get("hidden") is False, (j, reg)
            assert crop.tobytes() != back_inner.tobytes(), \
                "visible overlay slot %d is unexpectedly a back" % j
    # hidden card names must not appear in the overlay labels/titles
    for j in (0, 2, 3):
        lab = opts[j].get("label", "")
        reg = ov["ov:%d" % j]
        # the masked label must be a generic "对手手牌/对手卡组/对手额外", never a card name
        assert any(x in lab for x in ("对手手牌", "对手卡组", "对手额外")), lab
        for nm in (db.name(C_BE), db.name(C_ASH), db.name(C_DM)):
            assert nm not in lab, (j, lab, nm)
        for nm in (db.name(C_BE), db.name(C_ASH), db.name(C_DM)):
            assert nm not in str(reg.get("title", "")), (j, reg.get("title"), nm)
    # own card + public grave labels are the real card names
    assert db.name(C_DM) in opts[1].get("label", ""), opts[1].get("label")
    assert db.name(C_BE) in opts[4].get("label", ""), opts[4].get("label")
    # next prompt clears the overlay/menu state (no stale selector)
    sd.on_new_prompt(None)
    img2, hs2, meta2 = sd.render(st, db, prompt=None, inspect_code=None)
    assert meta2.get("overlay") is None and meta2.get("menu") is None, (meta2.get("overlay"), meta2.get("menu"))
    assert not any(h.get("kind") in ("option", "menu_item") for h in hs2), [h.get("kind") for h in hs2]


def test_final_rematch(renderer, db, base):
    viewer = 1
    st = GameState(human=viewer, bot=0, pvp=True)
    st.snapshot = viewer_snapshot(base, viewer)
    st.finished = True
    st.winner = 0
    st.reason = 2
    sd = SeatDirect(renderer, db, viewer)
    img, hs, meta = sd.render(st, db, prompt=None, inspect_code=None, final=True)
    assert meta.get("kind") == "final", meta
    assert any((h.get("action") or {}).get("type") == "rematch" for h in hs), \
        "direct seat final must keep the rematch hotspot: %r" % (hs,)
    assert any(b.get("kind") == "rematch" for b in meta.get("buttons", [])), meta.get("buttons")


def main():
    db = CardDB()
    from render import Renderer
    renderer = Renderer()
    base = make_base()
    test_seat_views(renderer, db, base)
    test_hidden_overlay(renderer, db, base)
    test_final_rematch(renderer, db, base)
    print("selftest_pvp_direct: OK (per-seat human/snapshot, own hand face-up, "
          "opponent hand backs/no regions, hidden overlay backs/masked labels, "
          "MOVE hover isolation, rematch hotspot, no stale overlay)")


if __name__ == "__main__":
    main()
