#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Offline spectator / public-view checks (no core, no sockets).

Pins the observer side of host_pvp.py:
  * public_snapshot keeps public zones / GY / chain / counts but empties BOTH
    players' hand_codes (and leaves the base snapshot untouched);
  * GameState(human=-1, bot=2, pvp=True) is a neutral spectator view:
    PLAYER 0/1 naming (never 你/对手), SET / face-down summon / face-down chain
    names masked for both players, DRAW only logs a count, WIN names PLAYER n;
  * seat GameState views keep their old behaviour (own set card named,
    opponent set card masked, "你/对手" logs/status);
  * Renderer for human=-1 draws BOTH hands as card backs (pixel-verified),
    exposes no options/buttons/hotspots and no "再来一局" (even at WIN/final),
    and never draws hand codes even if a caller leaked them into the snapshot;
  * seat rendering still draws own hand face-up, opponent hand backs, prompt
    options/buttons, inspect hotspots and the rematch button.

Run: python selftest_spectator.py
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

from host_pvp import public_snapshot, viewer_snapshot  # noqa: E402
from game import CardDB, GameState, Prompt  # noqa: E402
from render import Renderer  # noqa: E402
import ocg_protocol as proto  # noqa: E402

MZONE = 0x04
SZONE = 0x08
HAND = 0x02
GRAVE = 0x10
REMOVED = 0x20

C_BE = 89631139      # Blue-Eyes White Dragon (Blue Eyes deck)
C_DM = 46986414      # Dark Magician
C_VEILER = 97268402  # Effect Veiler
C_ASH = 14558127     # Ash Blossom & Joyous Spring
C_BEAST = 37162007   # Shaddoll Beast (Shaddoll deck)
C_REBORN = 83764718  # Monster Reborn


def packed(ctrl, loc, seq, pos=0):
    return ctrl | (loc << 8) | (seq << 16) | (pos << 24)


def player(hand_codes, hand_seqs=None):
    return {
        "lp": 8000, "mzone": [(1, 1, 0), (1, 8, 0)] + [(0, 0, 0)] * 5,
        "szone": [(1, 1), (0, 0)] + [(0, 0)] * 6,
        "counts": [30, len(hand_codes), 2, 1, 15, 0],
        "mzone_codes": [C_BE, None] + [None] * 5,
        "szone_codes": [C_REBORN, None] + [None] * 6,
        "hand_codes": list(hand_codes),
        "grave_top": C_BEAST, "removed_top": C_VEILER,
    }


def make_base():
    p0 = player([C_DM, C_ASH, C_VEILER, C_BEAST])
    p1 = player([C_BE, C_BEAST, C_VEILER, C_ASH, C_DM, C_REBORN])
    p0["szone_codes"][1] = C_ASH   # face-down set card (code known to host)
    p1["szone_codes"][1] = C_VEILER
    return {"rule": 5, "players": [p0, p1],
            "chain": [(C_ASH, packed(1, MZONE, 1, 0x08), 1, MZONE, 1, 0)]}


def check_public_snapshot(base, db):
    pub = public_snapshot(base)
    assert [p["hand_codes"] for p in pub["players"]] == [[], []]
    # base snapshot is not mutated
    assert base["players"][0]["hand_codes"] == [C_DM, C_ASH, C_VEILER, C_BEAST]
    assert base["players"][1]["hand_codes"] == [C_BE, C_BEAST, C_VEILER, C_ASH, C_DM, C_REBORN]
    # public info survives
    for i in (0, 1):
        assert pub["players"][i]["lp"] == 8000
        assert pub["players"][i]["counts"] == base["players"][i]["counts"]
        assert pub["players"][i]["mzone"] == base["players"][i]["mzone"]
        assert pub["players"][i]["szone"] == base["players"][i]["szone"]
        assert pub["players"][i]["mzone_codes"] == base["players"][i]["mzone_codes"]
        assert pub["players"][i]["szone_codes"] == base["players"][i]["szone_codes"]
        assert pub["players"][i]["grave_top"] == C_BEAST
        assert pub["players"][i]["removed_top"] == C_VEILER
    assert pub["chain"] == base["chain"]
    # viewer_snapshot (seats) still keeps exactly the viewer's own hand codes
    v0 = viewer_snapshot(base, 0)
    assert v0["players"][0]["hand_codes"] == [C_DM, C_ASH, C_VEILER, C_BEAST]
    assert v0["players"][1]["hand_codes"] == []
    v1 = viewer_snapshot(base, 1)
    assert v1["players"][0]["hand_codes"] == []
    assert v1["players"][1]["hand_codes"] == [C_BE, C_BEAST, C_VEILER, C_ASH, C_DM, C_REBORN]


def check_spectator_log(db):
    st = GameState(human=-1, bot=2, pvp=True)
    assert st.spectator is True
    assert st._who(0) == "PLAYER 0" and st._who(1) == "PLAYER 1"
    st.apply_message({"type": proto.NEW_TURN, "turn_player": 0}, db)
    assert "PLAYER 0 的回合" in st.logs[-1], st.logs[-1]
    # SET by either player: name must never be logged for a spectator
    st.apply_message({"type": proto.SET, "code": C_VEILER,
                      "location": packed(0, SZONE, 2, 0x0A)}, db)
    assert "PLAYER 0" in st.logs[-1] and "盖放" in st.logs[-1], st.logs[-1]
    st.apply_message({"type": proto.SET, "code": C_ASH,
                      "location": packed(1, SZONE, 1, 0x0A)}, db)
    assert "PLAYER 1" in st.logs[-1] and "盖放" in st.logs[-1], st.logs[-1]
    # face-down special summon by a player: masked for the spectator
    st.apply_message({"type": proto.SPSUMMONING, "code": C_DM,
                      "location": packed(1, MZONE, 0, 0x0A)}, db)
    assert "PLAYER 1" in st.logs[-1] and "里侧" in st.logs[-1], st.logs[-1]
    # face-down chain from hand (private hand identity): masked
    st.apply_message({"type": proto.CHAINING, "code": C_VEILER,
                      "location": packed(0, HAND, 0, 0x0A), "trig_controller": 0,
                      "description": 0, "chain_count": 1}, db)
    assert "PLAYER 0" in st.logs[-1] and "发动了效果" in st.logs[-1], st.logs[-1]
    # DRAW: only the count is public
    st.apply_message({"type": proto.DRAW, "player": 0, "codes": [C_BE, C_DM]}, db)
    assert "PLAYER 0 抽了 2 张卡" in st.logs[-1], st.logs[-1]
    st.apply_message({"type": proto.LPUPDATE, "player": 1, "amount": 7000}, db)
    assert "PLAYER 1 基本分变为 7000" in st.logs[-1], st.logs[-1]
    # public face-up summon is still named (public information)
    st.apply_message({"type": proto.SUMMONING, "code": C_BE,
                      "location": packed(1, MZONE, 2, 0x01)}, db)
    assert db.name(C_BE) in st.logs[-1], st.logs[-1]
    # no seat-perspective words anywhere in the spectator log
    joined = "\n".join(st.logs)
    for w in ("你", "对手"):
        assert w not in joined, (w, joined)
    for secret in (db.name(C_VEILER), db.name(C_ASH), db.name(C_DM)):
        for line in st.logs:
            if "盖放" in line or "里侧" in line or "抽了" in line or "发动了效果" in line:
                assert secret not in line, (secret, line)
    # WIN is neutral: PLAYER n 获胜; no "你赢了"/"对手获胜"
    st.apply_message({"type": proto.WIN, "winner": 1, "reason": 2}, db)
    assert "PLAYER 1 获胜" in st.logs[-1], st.logs[-1]
    assert "你" not in st.logs[-1] and "对手" not in st.logs[-1], st.logs[-1]
    assert "PLAYER 1 获胜" in st.status_line(db), st.status_line(db)
    assert "你" not in st.status_line(db) and "对手" not in st.status_line(db)

    # in-progress status line: turn + phase, PLAYER n
    st2 = GameState(human=-1, bot=2, pvp=True)
    st2.apply_message({"type": proto.NEW_TURN, "turn_player": 1}, db)
    st2.apply_message({"type": proto.NEW_PHASE, "phase": 0x004}, db)
    assert st2.status_line(db) == "回合 1 · PLAYER 1 的回合 · 主要阶段1", st2.status_line(db)

    # seat views keep their old perspective/masking
    s0 = GameState(human=0, bot=1, pvp=True)
    s0.apply_message({"type": proto.SET, "code": C_VEILER,
                      "location": packed(0, SZONE, 2, 0x0A)}, db)
    assert db.name(C_VEILER) in s0.logs[-1], s0.logs[-1]     # owner sees own set card
    s0.apply_message({"type": proto.SET, "code": C_ASH,
                      "location": packed(1, SZONE, 1, 0x0A)}, db)
    assert s0.logs[-1] == "对手 盖放了一张卡", s0.logs[-1]    # unchanged seat wording
    s1 = GameState(human=1, bot=0, pvp=True)
    s1.apply_message({"type": proto.SET, "code": C_ASH,
                      "location": packed(1, SZONE, 1, 0x0A)}, db)
    assert db.name(C_ASH) in s1.logs[-1], s1.logs[-1]
    s0.apply_message({"type": proto.NEW_TURN, "turn_player": 0}, db)
    assert "你的回合" in s0.logs[-1], s0.logs[-1]
    # seat perspective still uses 你/对手 (not PLAYER n)
    assert "你的回合" in s0.status_line(db), s0.status_line(db)


def hand_layout(count, top):
    """Expected back strip (x0, y, w, h, n, pitch) for one hand row (mirrors render.py)."""
    if count <= 0:
        return None
    if top:
        n = min(count, 12)
        total = (n - 1) * 17 + 26
        return (640 - total // 2, 40, 26, 38, n, 17)
    pitch = 66 if count <= 1 else min(66, max(24, (640 - 62) // (count - 1)))
    total = 62 + pitch * (count - 1)
    return (310 + (640 - total) // 2, 578, 62, 88, count, pitch)


def back_layout(snap):
    """Spectator layout: top row = PLAYER 1's hand, bottom row = PLAYER 0's hand."""
    return (hand_layout(snap["players"][1]["counts"][1], True),
            hand_layout(snap["players"][0]["counts"][1], False))


def back_composite(renderer, layout):
    """Build the exact overlapping strip of card backs render.py would paste."""
    x0, y, w, h, n, pitch = layout
    strip = Image.new("RGB", (w + (n - 1) * pitch, h))
    back = renderer.card_back(w, h).convert("RGB")
    for i in range(n):
        strip.paste(back, (i * pitch, 0))
    return (x0, y, x0 + w + (n - 1) * pitch, y + h), strip


def assert_back_strip(img, renderer, layout, label):
    """Every card slot in the hand row must be exactly the card back image."""
    x0, y, w, h, n, pitch = layout
    back = renderer.card_back(w, h).convert("RGB")
    if pitch >= w:
        # no overlap: compare each card rect (gaps show the panel background)
        for i in range(n):
            crop = img.crop((x0 + i * pitch, y, x0 + i * pitch + w, y + h)).convert("RGB")
            assert crop.tobytes() == back.tobytes(), "%s hand card %d is not a card back" % (label, i)
    else:
        # overlapping hand: compare the exact composited strip
        box, strip = back_composite(renderer, layout)
        crop = img.crop(box).convert("RGB")
        assert crop.tobytes() == strip.tobytes(), "%s overlapping hand strip is not all card backs" % label


def check_backs(img, renderer, snap):
    top, bottom = back_layout(snap)
    assert top and bottom, "test snapshot should have cards in both hands"
    assert_back_strip(img, renderer, top, "PLAYER 1 (top)")
    assert_back_strip(img, renderer, bottom, "PLAYER 0 (bottom)")


def check_spectator_render(base, db):
    r = Renderer()
    pub = public_snapshot(base)
    st = GameState(human=-1, bot=2, pvp=True)
    st.turn_id = 3
    st.turn_player = 0
    st.phase = 0x004
    st.add_log("── 回合 3：PLAYER 0 的回合 ──")
    st.add_log("PLAYER 1 盖放了一张卡")
    st.snapshot = pub

    # 1) normal public frame
    img, hs, meta = r.render(st, db, prompt=None, inspect_code=None)
    assert meta["kind"] == "spectator" and meta["label"] == "观战中", meta
    assert hs == [], "spectator frame must not expose any clickable hotspot: %r" % (hs,)
    assert meta["options"] == [] and meta.get("buttons", []) == [] and meta["actions"] == [], meta
    check_backs(img, r, pub)
    # no seat-perspective/leaked strings in the public frame's log area meta
    for w in ("你", "对手"):
        assert all(w not in line for line in meta["log"]), (w, meta["log"])

    # 2) defensive: even if a caller leaves hand codes in the snapshot, the
    #    spectator renderer still draws backs only and exposes no inspect
    leaked = public_snapshot(base)
    leaked["players"][0]["hand_codes"] = [C_DM, C_ASH, C_VEILER, C_BEAST]
    leaked["players"][1]["hand_codes"] = [C_BE, C_BEAST, C_VEILER, C_ASH, C_DM, C_REBORN]
    st.snapshot = leaked
    img2, hs2, meta2 = r.render(st, db, prompt=None, inspect_code=None)
    assert hs2 == [], hs2
    check_backs(img2, r, leaked)
    assert img2.tobytes() == img.tobytes(), "spectator frame must not depend on hand codes"

    # 3) defensive: a prompt passed to a spectator state must not add options/buttons
    pr = Prompt("idle", "你的行动", "选择要进行的行动。")
    pr.options = [{"label": "通常召唤｜" + db.name(C_BE), "response": ("int", 0), "code": C_BE,
                   "direct": (0, 2, 0)}]
    pr.actions = [{"label": "结束回合", "action": "submit", "enabled": True, "response": ("int", 7)}]
    pr.focus_code = C_BE
    img3, hs3, meta3 = r.render(st, db, prompt=pr, inspect_code=None)
    assert hs3 == [], hs3
    assert meta3["options"] == [] and meta3.get("buttons", []) == [] and meta3["actions"] == [], meta3
    assert meta3["kind"] == "spectator", meta3

    # 4) final frame: neutral result, no rematch button/hotspot
    st.snapshot = pub
    st.finished = True
    st.winner = 1
    st.reason = 2
    img_f, hs_f, meta_f = r.render(st, db, prompt=None, inspect_code=None, final=True)
    assert meta_f["kind"] == "final" and meta_f["label"] == "对局结束", meta_f
    assert hs_f == [], "spectator final frame must not contain the rematch hotspot: %r" % (hs_f,)
    assert meta_f.get("buttons", []) == [] and meta_f["options"] == [] and meta_f["actions"] == [], meta_f
    # error final (e.g. seat disconnect): still no button/hotspot
    st.error = "有玩家已断开；本局结束"
    img_e, hs_e, meta_e = r.render(st, db, prompt=None, inspect_code=None, final=True)
    assert meta_e["kind"] == "final" and hs_e == [], (meta_e, hs_e)

    # 5) spectator loading frame
    img_l, hs_l, meta_l = r.loading("观战中 · 等待两位玩家连接…", spectator=True)
    assert meta_l["kind"] == "loading" and hs_l == [], (meta_l, hs_l)


def check_seat_render_regression(base, db):
    """The spectator branches must not change the seat view."""
    r = Renderer()
    st0 = GameState(human=0, bot=1, pvp=True)
    st0.turn_id = 2
    st0.turn_player = 0
    st0.phase = 0x004
    st0.add_log("── 回合 2：你的回合 ──")
    st0.snapshot = viewer_snapshot(base, 0)
    pr = Prompt("idle", "你的行动", "选择要进行的行动。")
    pr.options = [{"label": "通常召唤｜" + db.name(C_BE), "response": ("int", 0), "code": C_BE,
                   "direct": (0, 2, 0)}]
    pr.actions = [{"label": "结束回合", "action": "submit", "enabled": True, "response": ("int", 7)}]
    pr.focus_code = C_BE
    img, hs, meta = r.render(st0, db, prompt=pr, inspect_code=None)
    assert meta["kind"] == "idle", meta
    assert any(h.get("kind") == "option" for h in hs), hs
    assert any(h.get("kind") == "action" for h in hs), hs
    assert any(h.get("kind") == "inspect" for h in hs), "seat inspect hotspots missing"
    # own hand cards are drawn face-up (not backs); opponent hand stays backs
    top, bottom = back_layout(st0.snapshot)
    assert top and bottom
    assert_back_strip(img, r, top, "seat0 opponent")
    own_faceup = 0
    x0, y, w, h, n, pitch = bottom
    back = r.card_back(w, h).convert("RGB")
    for i in range(n):
        crop = img.crop((x0 + i * pitch, y, x0 + i * pitch + w, y + h)).convert("RGB")
        if crop.tobytes() != back.tobytes():
            own_faceup += 1
    assert own_faceup >= 1, "seat0 own hand should show face-up card art"
    # final: seat still gets the rematch button/hotspot
    st0.finished = True
    st0.winner = 1
    st0.reason = 2
    img_f, hs_f, meta_f = r.render(st0, db, prompt=None, inspect_code=None, final=True)
    assert meta_f["kind"] == "final", meta_f
    assert any(h.get("kind") == "rematch" for h in hs_f), hs_f
    assert any(b.get("kind") == "rematch" for b in meta_f.get("buttons", [])), meta_f
    # seat1 view (the other perspective) still renders with its own hand + prompt-less hint
    st1 = GameState(human=1, bot=0, pvp=True)
    st1.turn_id = 2
    st1.turn_player = 0
    st1.phase = 0x004
    st1.snapshot = viewer_snapshot(base, 1)
    img1, hs1, meta1 = r.render(st1, db, prompt=None, inspect_code=None)
    assert meta1["kind"] is None, meta1
    kinds1 = [h.get("kind") for h in hs1]
    assert "option" not in kinds1 and "action" not in kinds1 and "rematch" not in kinds1, kinds1
    assert "inspect" in kinds1, "seat1 should still get public/own inspect hotspots"
    # seat1 is the other perspective: top row is PLAYER 0 (opponent), bottom is PLAYER 1 (own)
    top1 = hand_layout(st1.snapshot["players"][0]["counts"][1], True)
    bottom1 = hand_layout(st1.snapshot["players"][1]["counts"][1], False)
    assert_back_strip(img1, r, top1, "seat1 opponent")
    x0, y, w, h, n, pitch = bottom1
    back = r.card_back(w, h).convert("RGB")
    assert any(img1.crop((x0 + i * pitch, y, x0 + i * pitch + w, y + h)).convert("RGB").tobytes() !=
               back.tobytes() for i in range(n)), "seat1 own hand should show face-up card art"


def main():
    db = CardDB()
    base = make_base()
    check_public_snapshot(base, db)
    check_spectator_log(db)
    check_spectator_render(base, db)
    check_seat_render_regression(base, db)
    print("selftest_spectator: OK (public snapshot, neutral/masked spectator logs, "
          "both hands = backs, no prompt/buttons/hotspots/rematch, seat render unchanged)")


if __name__ == "__main__":
    main()
