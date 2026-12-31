#!/usr/bin/env python
"""Offline contract tests for the YGOPro2-style direct UI prompt mapping.

This does NOT render or open a duel.  It builds fake core messages / snapshots
and checks the stable contract that render_direct/host rely on:

    * direct=(ctrl, loc, seq) and option index vs extra/deck seq
    * op / direct_attack / forced / effect_text metadata
    * response values (idle/ battle / chain / card / tribute / place / yn / pos)
    * hidden opponent candidate labels and focus_code masking

Run:
    python selftest_direct_prompt.py
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import game
import ocg_protocol as proto


class FakeDB:
    def name(self, code):
        if code is None:
            return "?"
        return "Card%04d" % code

    def text(self, cid):
        if cid is None:
            return ""
        return "Text%04d" % cid

    def victory_text(self, reason):
        return "win%d" % reason


def loc(ctrl, location, seq, pos=0):
    return (ctrl & 0xFF) | ((location & 0xFF) << 8) | ((seq & 0xFF) << 16) | ((pos & 0xFF) << 24)


def base_snap():
    players = []
    for _ in range(2):
        players.append({
            "lp": 8000,
            "mzone": [[0, 0] for _ in range(7)],
            "szone": [[0, 0] for _ in range(8)],
            "counts": [35, 0, 0, 0, 15, 0],
            "mzone_codes": [None] * 7,
            "szone_codes": [None] * 8,
            "hand_codes": [],
            "grave_top": None,
            "removed_top": None,
        })
    return {"rule": 5, "players": players, "chain": []}


def state(snap):
    st = game.GameState(human=0, bot=1)
    st.snapshot = snap
    return st


class Check:
    def __init__(self):
        self.n = 0
        self.fail = []

    def eq(self, got, want, what):
        self.n += 1
        if got != want:
            self.fail.append("%s: got %r want %r" % (what, got, want))

    def true(self, cond, what):
        self.n += 1
        if not cond:
            self.fail.append("%s: expected true" % what)


def test_idle_extra_and_actions():
    snap = base_snap()
    snap["players"][0]["mzone"][0] = [1, 1]          # own monster
    snap["players"][0]["szone"][0] = [1, 1]          # own spell/trap
    snap["players"][0]["mzone_codes"][0] = 300
    snap["players"][0]["szone_codes"][0] = 301
    snap["players"][0]["hand_codes"] = [100]
    m = {
        "type": proto.SELECT_IDLECMD,
        "summon": [], "sp_summon": [(200, 0, game.LOCATION_EXTRA, 1)],
        "reposition": [(300, 0, 4, 0)],
        "monster_set": [(400, 0, 2, 1)],
        "spell_set": [(100, 0, 2, 0)],
        "chains": [(100, 0, 2, 0, 77), (100, 0, 2, 0, 78)],
        "to_bp": 1, "to_ep": 1, "can_shuffle": 1,
    }
    pr = game.build_human_prompt(m, state(snap), FakeDB(), human=0)
    Check_ = Check()
    Check_.eq(pr.kind, "idle", "idle kind")
    by_op = {}
    for o in pr.options:
        by_op.setdefault(o["op"], []).append(o)
    # extra sp_summon: response uses sp_summon list index (0), not extra seq (1)
    o = by_op["sp_summon"][0]
    Check_.eq(o["response"], ("int", 1), "extra sp_summon response index")
    Check_.eq(o["direct"], (0, game.LOCATION_EXTRA, 1), "extra sp_summon direct")
    Check_.eq(o["code"], 200, "extra sp_summon code")
    # field reposition
    Check_.eq(by_op["reposition"][0]["response"], ("int", 2), "reposition response")
    Check_.eq(by_op["reposition"][0]["op"], "reposition", "reposition op")
    # set/chain on same hand card keep their own op/order
    Check_.eq(by_op["spell_set"][0]["response"], ("int", 4), "spell_set response")
    Check_.eq(by_op["spell_set"][0]["direct"], (0, game.LOCATION_HAND, 0), "spell_set direct")
    Check_.eq(len(by_op["chain"]), 2, "two chain options on same card")
    Check_.eq(by_op["chain"][0]["response"], ("int", 5), "chain response uses chain list index")
    Check_.eq(by_op["chain"][0]["effect_text"], "Text0077", "chain effect text")
    Check_.eq(by_op["chain"][1]["response"], ("int", (1 << 16) | 5), "second chain idle response embeds chain index")
    # global actions
    Check_.eq([a["response"] for a in pr.actions], [("int", 6), ("int", 7), ("int", 8)], "idle globals")
    return Check_


def test_battle():
    snap = base_snap()
    snap["players"][0]["mzone"][0] = [1, 1]
    snap["players"][0]["mzone_codes"][0] = 500
    m = {
        "type": proto.SELECT_BATTLECMD,
        "attackable": [(500, 0, 4, 0, 1)],
        "to_m2": 1, "to_ep": 1,
    }
    pr = game.build_human_prompt(m, state(snap), FakeDB(), human=0)
    c = Check()
    c.eq(pr.kind, "battle", "battle kind")
    o = pr.options[0]
    c.eq(o["response"], ("int", 1), "direct attack response")
    c.eq(o["direct_attack"], True, "direct_attack flag")
    c.eq(o["op"], "attack", "attack op")
    c.eq(o["direct"], (0, 4, 0), "attack direct")
    c.eq([a["response"] for a in pr.actions], [("int", 2), ("int", 3)], "battle globals")
    # non-direct: target must be chosen by the follow-up SELECT_CARD, not embedded here
    m2 = dict(m, attackable=[(500, 0, 4, 0, 0)])
    pr2 = game.build_human_prompt(m2, state(snap), FakeDB(), human=0)
    c.eq(pr2.options[0]["direct_attack"], False, "non-direct flag")
    c.eq(pr2.options[0]["response"], ("int", 1), "non-direct still sends attacker index")
    return c


def test_chain():
    snap = base_snap()
    snap["players"][0]["mzone"][0] = [1, 1]
    snap["players"][0]["mzone_codes"][0] = 600
    chains = [(1, 0, 600, loc(0, 2, 0), 11), (2, 0, 601, loc(0, 4, 0), 12)]
    m = {"type": proto.SELECT_CHAIN, "chains": chains}
    pr = game.build_human_prompt(m, state(snap), FakeDB(), human=0)
    c = Check()
    c.eq(pr.kind, "chain", "chain kind")
    c.eq([o["response"] for o in pr.options], [("int", 0), ("int", 1)], "optional chain indices")
    c.eq([o["forced"] for o in pr.options], [False, False], "optional forced flags")
    c.eq([a["response"] for a in pr.actions], [("int", -1)], "optional cancel")
    # forced: only forced candidates, no cancel -1, response keeps original index
    chains2 = [(1, 0, 600, loc(0, 2, 0), 11), (2, 1, 601, loc(0, 4, 0), 12)]
    m2 = {"type": proto.SELECT_CHAIN, "chains": chains2}
    pr2 = game.build_human_prompt(m2, state(snap), FakeDB(), human=0)
    c.eq([o["response"] for o in pr2.options], [("int", 1)], "forced original index")
    c.eq([o["forced"] for o in pr2.options], [True], "forced flag")
    c.eq([a["response"] for a in pr2.actions], [], "forced has no cancel")
    # multiple forced: only forced, each original index
    chains3 = [(1, 1, 600, loc(0, 2, 0), 11), (2, 1, 601, loc(0, 4, 0), 12), (3, 0, 602, loc(0, 4, 1), 13)]
    pr3 = game.build_human_prompt({"type": proto.SELECT_CHAIN, "chains": chains3}, state(snap), FakeDB(), human=0)
    c.eq([o["response"] for o in pr3.options], [("int", 0), ("int", 1)], "two forced original indices")
    c.eq([a["response"] for a in pr3.actions], [], "two forced no cancel")
    return c


def test_card_tribute_place():
    snap = base_snap()
    snap["players"][0]["mzone"][0] = [1, 1]
    snap["players"][0]["mzone_codes"][0] = 701
    snap["players"][0]["hand_codes"] = [702]
    c = Check()
    # single SELECT_CARD: field+extra+deck candidates; options carry index/direct
    cards = [(701, loc(0, 4, 0)), (703, loc(0, 0x40, 2)), (704, loc(0, 1, 4)), (702, loc(0, 2, 0))]
    m = {"type": proto.SELECT_CARD, "cards": cards, "min": 1, "max": 1, "cancelable": 2}
    pr = game.build_human_prompt(m, state(snap), FakeDB(), human=0)
    c.eq(pr.kind, "card", "card kind")
    c.eq(pr.multi, False, "single card multi")
    c.eq([o["index"] for o in pr.options], [0, 1, 2, 3], "card option indices")
    c.eq(pr.options[1]["direct"], (0, 0x40, 2), "extra direct")
    c.eq(pr.options[1]["response"], ("bytes", bytes([1, 1])), "extra single response index")
    c.eq(pr.options[2]["direct"], (0, 1, 4), "deck direct")
    c.eq([a["response"] for a in pr.actions], [("int", -1)], "card cancel")
    # multi SELECT_CARD: no per-option response, confirm disabled initially
    mm = dict(m, min=1, max=2)
    prm = game.build_human_prompt(mm, state(snap), FakeDB(), human=0)
    c.eq(prm.multi, True, "multi card")
    c.true(all("response" not in o for o in prm.options), "multi options have no response")
    c.eq([a["action"] for a in prm.actions], ["confirm", "cancel"], "multi actions")
    c.eq(prm.actions[0]["enabled"], False, "multi confirm disabled initially")
    c.eq(prm.actions[1]["response"], ("int", -1), "multi cancel")
    # tribute: response indices, no extra response in multi
    tm = {"type": proto.SELECT_TRIBUTE, "cards": [(801, 0, 4, 0, 4), (802, 0, 4, 1, 4)], "min": 1, "max": 2, "cancelable": 0}
    tr = game.build_human_prompt(tm, state(snap), FakeDB(), human=0)
    c.eq(tr.kind, "tribute", "tribute kind")
    c.eq(tr.multi, True, "tribute multi")
    c.eq([o["direct"] for o in tr.options], [(0, 4, 0), (0, 4, 1)], "tribute direct")
    c.eq([a["action"] for a in tr.actions], ["confirm"], "tribute actions")
    # place: usable_places includes extra monster zones and SZONE; count=1
    pm = {"type": proto.SELECT_PLACE, "player": 0, "count": 1, "flag": 0}
    p = game.build_human_prompt(pm, state(snap), FakeDB(), human=0)
    c.eq(p.kind, "place", "place kind")
    c.eq(p.place, {"count": 1, "flag": 0, "player": 0}, "place payload")
    ups = game.usable_places(0, 0)
    c.true((0, 4, 5) in ups and (0, 4, 6) in ups, "extra monster zones usable")
    c.true((0, 8, 0) in ups, "own SZONE usable")
    c.true((1, 4, 0) in ups, "opponent MZONE usable when flag allows")
    return c


def test_modals():
    snap = base_snap()
    snap["players"][0]["mzone"][0] = [1, 1]
    snap["players"][0]["mzone_codes"][0] = 900
    c = Check()
    yn = game.build_human_prompt({"type": proto.SELECT_YESNO, "description": 5}, state(snap), FakeDB(), human=0)
    c.eq([o["response"] for o in yn.options], [("int", 1), ("int", 0)], "yesno options")
    c.eq([a["response"] for a in yn.actions], [], "yesno no cancel")
    ey = game.build_human_prompt({"type": proto.SELECT_EFFECTYN, "description": 6, "code": 900,
                                  "location": loc(0, 4, 0)}, state(snap), FakeDB(), human=0)
    c.eq(ey.kind, "effectyn", "effectyn kind")
    c.eq(ey.focus_code, 900, "effectyn visible focus")
    c.eq([o["response"] for o in ey.options], [("int", 1), ("int", 0)], "effectyn options")
    c.eq([a["response"] for a in ey.actions], [], "effectyn no cancel")
    op = game.build_human_prompt({"type": proto.SELECT_OPTION, "options": [7, 8]}, state(snap), FakeDB(), human=0)
    c.eq([o["response"] for o in op.options], [("int", 0), ("int", 1)], "option responses")
    c.eq([o["label"] for o in op.options], ["Text0007", "Text0008"], "option labels")
    c.eq([a["response"] for a in op.actions], [], "option no cancel")
    p13 = game.build_human_prompt({"type": proto.SELECT_POSITION, "code": 900, "positions": 13},
                                  state(snap), FakeDB(), human=0)
    c.eq([o["response"] for o in p13.options], [("int", 1), ("int", 4), ("int", 8)], "positions=13 three options")
    c.eq(p13.kind, "position", "position kind")
    p2 = game.build_human_prompt({"type": proto.SELECT_POSITION, "code": 900, "positions": 2},
                                 state(snap), FakeDB(), human=0)
    c.eq([o["response"] for o in p2.options], [("int", 2)], "positions=2 one option")
    c.eq([a["response"] for a in p2.actions], [], "position no cancel")
    return c


def test_hidden():
    snap = base_snap()
    snap["players"][1]["mzone"][0] = [1, 8]      # opponent face-down monster
    snap["players"][1]["mzone_codes"][0] = 999
    snap["players"][1]["hand_codes"] = [998]
    snap["players"][0]["hand_codes"] = [997]
    c = Check()
    # opponent hidden first -> masked label and focus_code None
    cards = [(998, loc(1, 2, 0)), (999, loc(1, 4, 0)), (996, loc(1, 0x40, 0)), (995, loc(1, 1, 0))]
    pr = game.build_human_prompt({"type": proto.SELECT_CARD, "cards": cards, "min": 1, "max": 1, "cancelable": 2},
                                 state(snap), FakeDB(), human=0)
    labels = [o["label"] for o in pr.options]
    c.eq(labels[0], "对手手牌", "opponent hand label")
    c.eq(labels[1], "对手盖卡", "opponent face-down field label")
    c.eq(labels[2], "对手额外", "opponent extra label")
    c.eq(labels[3], "对手卡组", "opponent deck label")
    c.eq(pr.focus_code, None, "hidden first focus masked")
    for lab in labels:
        c.true("Card0998" not in lab and "Card0999" not in lab and "Card0996" not in lab and "Card0995" not in lab,
               "hidden labels do not leak names")
    # own visible first -> focus visible
    cards2 = [(997, loc(0, 2, 0)), (998, loc(1, 2, 0))]
    pr2 = game.build_human_prompt({"type": proto.SELECT_CARD, "cards": cards2, "min": 1, "max": 1, "cancelable": 2},
                                  state(snap), FakeDB(), human=0)
    c.eq(pr2.focus_code, 997, "own hand focus visible")
    c.eq(pr2.options[1]["label"], "对手手牌", "second hidden label")
    # chain candidate hidden: label masked, focus masked
    chains = [(1, 0, 998, loc(1, 2, 0), 1)]
    cr = game.build_human_prompt({"type": proto.SELECT_CHAIN, "chains": chains}, state(snap), FakeDB(), human=0)
    # NOTE: current build_human_prompt appends effect_text even for a hidden
    # chain candidate; the renderer must suppress effect_text when focus is
    # hidden.  The card code/name must never appear in the label.
    c.true(cr.options[0]["label"].startswith("发动｜对手手牌"), "hidden chain label masked")
    c.true("Card0998" not in cr.options[0]["label"], "hidden chain code not in label")
    c.eq(cr.focus_code, None, "hidden chain focus")
    return c


def main():
    total = 0
    fails = []
    tests = [
        ("idle extra/actions", test_idle_extra_and_actions),
        ("battle direct/non-direct", test_battle),
        ("chain optional/forced", test_chain),
        ("card/tribute/place", test_card_tribute_place),
        ("modals", test_modals),
        ("hidden labels/focus", test_hidden),
    ]
    for name, fn in tests:
        c = fn()
        total += c.n
        if c.fail:
            fails.append((name, c.fail))
            print("FAIL", name)
            for f in c.fail:
                print("  -", f)
        else:
            print("ok  ", name, "(%d checks)" % c.n)
    if fails:
        print("selftest_direct_prompt: FAILED (%d checks, %d failing groups)" % (total, len(fails)))
        return 1
    print("selftest_direct_prompt: OK (%d checks)" % total)
    return 0


if __name__ == "__main__":
    sys.exit(main())
