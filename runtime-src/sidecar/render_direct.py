#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""YGOPro2-style direct-interaction renderer for the single-player MCDUEL host (task-20).

The old right-panel UI (`render.py`) stays intact as the default/fallback.  This module
implements the V2 "direct" UI:

  * NO exhaustive action list on the right.  The right side only has a few small
    phase / confirm buttons; the board is the interaction surface.
  * Hovering any card/stack shows its big picture + name / id / type / stats / text in
    the left panel.  Hover comes from the mod's `MOVE x y` lines (task-21); clicks come
    from `CLICK x y button` like before.
  * Clicking an actionable card opens a menu attached to that card (normal summon,
    special summon, change position, set, activate effect, attack, direct attack,
    special-summon list, view list ...).  Clicking outside closes the menu.
  * Card / tribute selections: candidates on the field are highlighted and clicked
    directly; candidates in the hand / deck / extra deck / grave / banished open a
    card-image overlay selector with paging, multi-select ticks, confirm / cancel.
  * Place: usable zones glow blue; click a zone.  Position / YesNo / EffectYN / Option
    are modal dialogs with YGOPro-style titles.  Chain shows the chain state; clicking a
    candidate opens an "activate effect / no chain" menu.
  * Battle: clicking your monster opens "attack / direct attack"; target selection then
    highlights the opponent's monsters (or asks Yes/No for a direct attack).

`DirectUI` owns the hover/menu/overlay/selector state and emits hotspots using the same
action schema the host already handles (`option` / `confirm` / `cancel` / `place` /
`submit` / `inspect` / `rematch`), plus a few direct-only actions (`card_click`,
`close_menu`, `open_selector`, `selector_page`, `view_list`, `close_overlay`) routed to
`DirectUI.apply` by host.py.  Prompt/seat isolation and hidden-information rules stay
in game.py / host.py: this renderer only draws what the prompt + snapshot expose.
"""

from __future__ import annotations

import math
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
DEPS = os.path.join(HERE, "_pydeps")
if DEPS not in sys.path:
    sys.path.insert(0, DEPS)

from PIL import Image, ImageDraw  # noqa: E402

from game import (  # noqa: E402
    LOCATION_DECK, LOCATION_EXTRA, LOCATION_GRAVE, LOCATION_HAND,
    LOCATION_MZONE, LOCATION_REMOVED, LOCATION_SZONE,
    focus_visible, is_hidden_candidate,
)
from render import (  # noqa: E402
    W, H, C_ACCENT, C_BORDER, C_DIM, C_GOLD, C_GREEN, C_MONSTER_BORDER,
    C_PANEL, C_PANEL2, C_RED, C_SPELL_BORDER, C_TEXT, C_TRAP_BORDER,
    C_ZONE, C_ZONE_BORDER, DEFAULT_ROOT,
)

# ---- task-23 layout (1280x720) ---------------------------------------------
# left card info 10..302 | field 312..1016 | right player-info bar 1024..1272
# YGOPro-style board: 5 columns of enlarged cards, extra zones centered, piles at
# the classic positions (opp deck top-left, opp extra top-right, own extra
# bottom-left, own deck bottom-right, GY/removed on each player's right side).
# task-24 final geometry (lead-provided skeleton, unified 400:580 card frame):
# left info 8..300 | board 310..1084 | right player/log bar 1092..1272 (180 wide).
# ONE card box (72x104, ~400:580) is used for every field/EX/pile/hand slot and every
# zone frame = card rect + 2px border.  Rows top->bottom: opp S/T -> opp monsters ->
# EX x2 -> own monsters -> own S/T.  Piles are the same 72x104 card box aligned to the
# same rows: left column opp deck/grave, your removed blue box, your field/extra;
# right column opp extra/field, opp removed blue box, your grave/deck.
CARD_W, CARD_H = 72, 104
BOARD_CX = 694
COL_X0, COL_PITCH = 410, 124                # 5 columns: 410..978 (span 568)
EXTRA_ZONE_X = (534, 782)                   # EX slots at monster columns 2 and 4
ROW_OPP_SPELL = 62
ROW_OPP_MON = 166
ROW_EXTRA = 270
ROW_MY_MON = 374
ROW_MY_SPELL = 478
HAND_Y = 602
HAND_W, HAND_H = 72, 104
OPP_HAND_Y = 34
LEFT_X, LEFT_Y, LEFT_W, LEFT_H = 8, 40, 292, 670
HEADER_H = 34
# task-26: chain/place banner lives in the 34px header so it never covers the opponent
# hand row (y=34..62) or the top field row (y=62..166); the right bar still shows turn/phase.
BANNER_X0, BANNER_X1, BANNER_Y0, BANNER_Y1 = 440, 1022, 4, 34
BOTTOM_Y = 696
PILE_W, PILE_H = 72, 104
GRID_PAGE = 10          # 5 x 2 cards in the overlay selector
GRID_COLS = 5
RIGHT_X, RIGHT_Y, RIGHT_W, RIGHT_H = 1092, 40, 180, 672
# task-26: the bottom row y=602 belongs to the hand ONLY.  The hand tray/background spans
# the whole board width (310..1084) and the hand cards are laid out across 316..1076.
HAND_AREA_X0, HAND_AREA_X1 = 316, 1076
HAND_TRAY_X0, HAND_TRAY_X1, HAND_TRAY_Y0, HAND_TRAY_Y1 = 310, 1084, 594, 712
BOARD_X0, BOARD_Y0 = 310, 34
PILE_POS = {
    # opp: deck(62)/grave(166) left, extra(62)/field(166) right; mid-left blue box =
    # OPPONENT banished (opp_removed), mid-right blue box = YOUR banished (removed).
    # task-26: your piles move UP one row (x unchanged): field/grave = monster row (374),
    # extra/deck = S/T row (478); bottom row y=602 is now hand-only.
    "opp_deck": (316, 62), "opp_grave": (316, 166), "opp_removed": (316, 270),
    "field": (316, 374), "extra": (316, 478),
    "opp_extra": (1000, 62), "opp_field": (1000, 166), "removed": (1000, 270),
    "grave": (1000, 374), "deck": (1000, 478),
}

VIEW_ZONES = {
    "extra": ("额外卡组", True),
    "grave": ("墓地", True),
    "removed": ("除外", True),
    "opp_grave": ("对手墓地", True),
    "opp_removed": ("对手除外", True),
}

VIEW_SHORT = {"extra": "额外", "grave": "墓地", "removed": "除外",
              "opp_grave": "对手墓地", "opp_removed": "对手除外"}

MODE_LABEL = {
    "summon": "通常召唤", "sp_summon": "特殊召唤", "reposition": "变更表示",
    "monster_set": "盖放怪兽", "spell_set": "盖放魔陷", "chain": "发动效果",
    "attack": "攻击",
}


def _clip_rect(x, y, w, h):
    return {"x1": int(x), "y1": int(y), "x2": int(x + w), "y2": int(y + h)}


class DirectUI:
    def __init__(self, base, db, public=False):
        self.base = base
        self.db = db
        self.public = bool(public)   # observer/spectator read-only instance (task-22)
        self._pub = False
        self._avatars = {}
        # task-23: use the proper YGO-style card back (assets/card_back.png) instead of
        # the old unknown.jpg "MISSING CARD PIC" placeholder for every hidden/back card.
        self.card_back_path = os.path.join(HERE, "assets", "card_back.png")
        if os.path.isfile(self.card_back_path):
            self.base.back_path = self.card_back_path
            self.base._load_back = None
            try:
                for k in [k for k in list(self.base._img_cache) if k and k[0] == "back"]:
                    self.base._img_cache.pop(k, None)
            except Exception:
                pass
        self.human = 0
        self.hover_xy = None
        self.hover_key = None
        self.hover_regions = []
        self.menu = None          # {"key","code","title"}
        self.overlay = None       # {"mode":"options"/"view","indices"/"codes","title"}
        self.chain_confirm = None  # {"index","name","text"} -> "是否要进行连锁？ 是/否"
        self.sel_page = 0
        self._last_overlay_count = 0
        self._overlay_prev = False
        self._bg_hover = None
        self._overlay_default_left = None
        self._regions = []        # card/stack hover regions for the current frame
        self._menu_data = {}      # key -> menu items for the current frame
        self._hotspots = []
        self._meta = {}
        self._snap = None
        self._state = None
        self._prompt = None
        self._final = False

    # -- state transitions (called from host) ------------------------------
    def reset(self):
        self.hover_xy = None
        self.hover_key = None
        self.hover_regions = []
        self.menu = None
        self.overlay = None
        self.chain_confirm = None
        self.sel_page = 0
        self.human = 0
        self._overlay_prev = False
        self._bg_hover = None
        self._overlay_default_left = None

    def on_new_prompt(self, prompt):
        self.menu = None
        self.overlay = None
        self.chain_confirm = None
        self.sel_page = 0
        self.hover_key = None

    def hover_label(self):
        return str(self.hover_key) if self.hover_key else "-"

    def open_view(self, zone, codes, title=None):
        label = VIEW_ZONES.get(zone, (zone, True))[0]
        self.overlay = {"mode": "view", "zone": zone, "codes": list(codes or []),
                        "title": title or (label + " (%d 张)" % len(codes or []))}
        self.menu = None
        self.sel_page = 0

    def _region_at(self, x, y):
        for r in reversed(self.hover_regions):
            if r["x1"] <= x < r["x2"] and r["y1"] <= y < r["y2"]:
                return r
        return None

    def on_move(self, x, y):
        """Update hover position; return True only when the hovered target changed."""
        if self.hover_xy == (x, y):
            return False
        self.hover_xy = (x, y)
        r = self._region_at(x, y)
        key = r["key"] if r else None
        if key != self.hover_key:
            self.hover_key = key
            return True
        return False

    def apply(self, action, prompt):
        """Apply a direct-only action; return True if the frame should be re-rendered."""
        atype = action.get("type")
        if atype == "card_click":
            self.menu = {"key": action.get("key"), "code": action.get("code"),
                         "title": action.get("title") or ""}
            self.overlay = None
            self.sel_page = 0
            return True
        if atype == "close_menu":
            self.menu = None
            return True
        if atype == "close_overlay":
            self.overlay = None
            self.sel_page = 0
            return True
        if atype == "chain_confirm":
            self.chain_confirm = {"index": int(action.get("index", -1)),
                                  "name": action.get("title") or "",
                                  "text": action.get("text") or ""}
            self.menu = None
            return True
        if atype == "close_chain_confirm":
            self.chain_confirm = None
            return True
        if atype == "open_selector":
            key = action.get("key")
            scope = action.get("scope")
            indices = []
            if prompt is not None:
                for i, opt in enumerate(prompt.options):
                    if self._key_for_direct(opt.get("direct")) != key:
                        continue
                    if scope == "sp_summon" and opt.get("op") != "sp_summon":
                        continue
                    indices.append(i)
            if not indices:
                return False
            self.overlay = {"mode": "options", "indices": indices,
                            "title": action.get("title") or "请选择", "own_selector": True}
            self.menu = None
            self.sel_page = 0
            return True
        if atype == "selector_page":
            delta = int(action.get("delta", 0))
            pages = max(1, (self._last_overlay_count + GRID_PAGE - 1) // GRID_PAGE)
            self.sel_page = max(0, min(pages - 1, self.sel_page + delta))
            return True
        return False

    # -- prompt/option helpers --------------------------------------------
    def _key_for_direct(self, d):
        if not d or len(d) < 3:
            return None
        try:
            ctrl, loc, seq = int(d[0]), int(d[1]), int(d[2])
        except (TypeError, ValueError):
            return None
        if loc == LOCATION_HAND:
            return ("hand:%d" % seq) if ctrl == self.human else None
        if loc in (LOCATION_MZONE, LOCATION_SZONE):
            return "field:%d:%d:%d" % (ctrl, loc, seq)
        if loc == LOCATION_EXTRA:
            return "extra" if ctrl == self.human else None
        if loc == LOCATION_GRAVE:
            return "grave" if ctrl == self.human else "opp_grave"
        if loc == LOCATION_REMOVED:
            return "removed" if ctrl == self.human else "opp_removed"
        if loc == LOCATION_DECK:
            return "deck" if ctrl == self.human else None
        return None

    def _group_options(self, prompt):
        groups, unmapped = {}, []
        if prompt is None:
            return groups, unmapped
        for oi, opt in enumerate(prompt.options):
            key = self._key_for_direct(opt.get("direct"))
            if key is None:
                unmapped.append(oi)
            else:
                groups.setdefault(key, []).append(oi)
        return groups, unmapped

    @staticmethod
    def _cancel_action(prompt):
        for act in prompt.actions:
            if act.get("action") == "cancel":
                a = {"type": "cancel"}
                if act.get("response") is not None:
                    a["response"] = act["response"]
                return a
        return None

    @staticmethod
    def _confirm_enabled(prompt):
        for act in prompt.actions:
            if act.get("action") == "confirm":
                return bool(act.get("enabled", True))
        return False

    def _menu_items(self, key, prompt, state, db, snap):
        """Attached-menu items for a card/stack key (empty list = not actionable)."""
        if prompt is None:
            return []
        groups, _unmapped = self._group_options(prompt)
        opts = [prompt.options[i] for i in groups.get(key, [])]
        items = []
        if prompt.kind == "chain":
            cancel = self._cancel_action(prompt)
            for opt in opts:
                oi = prompt.options.index(opt)
                lab = "发动效果"
                if opt.get("forced"):
                    lab += "（必须）"
                txt = opt.get("effect_text") or ""
                if txt:
                    lab += " · " + txt[:26]
                if opt.get("forced"):
                    action = {"type": "option", "index": oi}
                else:
                    # Use the prompt's already-masked label, never the raw card code/name:
                    # hidden opponent candidates must show "对手盖牌/手牌", no effect text.
                    full = self._safe_opt_name(opt)
                    action = {"type": "chain_confirm", "index": oi, "title": full,
                              "text": "[%s]的效果发动\n是否要进行连锁？" % full}
                items.append({"label": lab, "action": action, "kind": "effect"})
            if cancel is not None:
                items.append({"label": "不连锁", "action": cancel, "kind": "cancel"})
            return items
        if prompt.kind == "battle":
            for opt in opts:
                if not opt.get("direct_attack"):
                    lab = "攻击"
                else:
                    lab = "直接攻击"
                items.append({"label": lab, "action": {"type": "option", "index": prompt.options.index(opt)},
                              "kind": "attack"})
            return items
        # idle
        if key == "extra":
            # YGOPro2 reference 09: exactly 特殊召唤 + 查看列表.  Every sp_summon option is
            # selected through the overlay selector (never submitted directly from the menu).
            if any(o.get("op") == "sp_summon" for o in opts):
                items.append({"label": "特殊召唤",
                              "action": {"type": "open_selector", "key": "extra",
                                         "scope": "sp_summon", "title": "请选择要特殊召唤的卡"},
                              "kind": "selector"})
            items.append({"label": "查看列表",
                          "action": {"type": "view_list", "zone": "extra", "title": "额外卡组"},
                          "kind": "view"})
            return items
        for opt in opts:
            op = opt.get("op")
            lab = MODE_LABEL.get(op, opt.get("label", "选择"))
            if op == "chain":
                txt = opt.get("effect_text") or ""
                if txt:
                    lab += " · " + txt[:26]
            items.append({"label": lab, "action": {"type": "option", "index": prompt.options.index(opt)},
                          "kind": op or "action"})
        # Reference 04: effect actions first, then 盖放.  ("发动效果" above "盖放魔陷")
        prio = {"chain": 0, "summon": 0, "sp_summon": 0, "reposition": 1,
                "monster_set": 2, "spell_set": 2}
        items.sort(key=lambda it: prio.get(it.get("kind"), 1))
        if key in ("grave", "removed", "opp_grave", "opp_removed"):
            zone = key
            items.append({"label": "查看列表",
                          "action": {"type": "view_list", "zone": zone,
                                     "title": VIEW_ZONES.get(zone, (zone, True))[0]},
                          "kind": "view"})
        return items

    # -- small drawing helpers --------------------------------------------
    def _button(self, img, draw, x, y, w, h, label, action=None, enabled=True, selected=False,
                kind="button", hotspots=None, meta=None, hover=False, fsize=12):
        if selected:
            fill, outline, fg = (84, 62, 18), C_GOLD, (255, 240, 190)
        elif enabled:
            fill, outline, fg = (22, 52, 82), (78, 142, 196), (238, 246, 255)
            if hover:
                fill, outline = (36, 78, 118), (132, 196, 250)
        else:
            fill, outline, fg = (18, 28, 40), (48, 62, 78), (104, 118, 134)
        draw.rounded_rectangle((x, y, x + w, y + h), radius=6, fill=fill, outline=outline, width=1)
        f = self.base.font(fsize, False)
        txt = self.base._truncate(draw, label, f, w - 12)
        draw.text((x + (w - draw.textlength(txt, font=f)) / 2, y + (h - fsize - 2) // 2),
                  txt, font=f, fill=fg)
        if enabled and action is not None and hotspots is not None:
            hotspots.append({"x1": x, "y1": y, "x2": x + w, "y2": y + h, "kind": kind, "button": 0,
                             "action": action, "label": label, "enabled": True,
                             "selected": bool(selected)})
            if meta is not None:
                meta.setdefault("buttons", []).append({"label": label, "kind": kind,
                                                        "action": action, **(_clip_rect(x, y, w, h))})

    def _pointer_in(self, rect):
        if not self.hover_xy:
            return False
        px, py = self.hover_xy
        return rect["x1"] <= px < rect["x2"] and rect["y1"] <= py < rect["y2"]

    # -- main render -------------------------------------------------------
    def render_public(self, state, db, final=False):
        """Read-only observer frame (task-22): neutral PLAYER 0/1 labels, both hands as
        backs, no prompt/menu/overlay/hotspots/inspect/rematch, hidden cards masked.
        `state.human` may be -1 (GameState(human=-1, spectator=True)); it is only used for
        the public snapshot's counts/codes.
        """
        return self.render(state, db, prompt=None, inspect_code=None, final=final, public=True)

    def render(self, state, db, prompt=None, inspect_code=None, final=False, public=None):
        self._pub = self.public if public is None else bool(public)
        self.human = int(getattr(state, "human", 0) or 0)
        if self._pub:
            # layout only: bottom = PLAYER 0, top = PLAYER 1; all own-card reveals are
            # disabled below, so no seat-private information is drawn.
            self.human = 0
        if prompt is None:
            # Between prompts / after a submit the host may render with prompt=None.
            # Never keep a stale menu/overlay/chain-confirm around: _draw_overlay would
            # otherwise dereference prompt.options (crash seen in the extra-deck scenario).
            self.menu = None
            self.overlay = None
            self.chain_confirm = None
            self._overlay_prev = False
            self._bg_hover = None
        snap = state.snapshot or self.base._empty_snapshot()
        final = bool(final or state.finished)
        self._state, self._prompt, self._final, self._snap = state, prompt, final, snap
        self._menu_data = {}
        self._hotspots = []
        self._regions = []
        hotspots = self._hotspots
        meta = {"kind": None, "label": "", "options": [], "actions": [], "buttons": [],
                "frame": 0, "log": list(state.logs)[-3:], "ui": "direct",
                "regions": [], "hover": None, "menu": None, "overlay": None}
        self._meta = meta

        codes = set(self.base._collect_codes(state))
        if prompt is not None:
            for opt in prompt.options:
                if opt.get("code"):
                    codes.add(opt["code"])
        if inspect_code:
            codes.add(inspect_code)
        self.base._prepare_card_meta(db, codes)

        img = self.base._background()
        draw = ImageDraw.Draw(img, "RGBA")

        self._draw_header(img, draw, state, db, snap)
        self._draw_player_bars(img, draw, state, snap)
        self._draw_board_slots(img, draw, state)
        self._draw_opp_hand(img, draw, state, snap)
        visuals = self._draw_cards(img, draw, state, db, snap, prompt, final)
        self._draw_left_panel(img, draw, state, db, snap, prompt, inspect_code, final, visuals)
        # task-23: the old bottom log strip is gone; the frame is clean (YGOPro-style).
        # Host logs/meta still carry the full log for debugging.

        if final:
            hotspots[:] = []
            self.hover_regions = []
            self.base._draw_final_overlay(img, draw, state, db, hotspots, meta)
            meta["kind"] = "final"
            meta["label"] = "对局结束"
            meta["regions"] = []
            meta["hover"] = None
            self.hover_key = None
            self.last_meta = meta
            return img, hotspots, meta

        modal = bool(prompt is not None and prompt.kind in ("position", "yesno", "effectyn", "option"))
        groups, unmapped = self._group_options(prompt)
        cardlike = bool(prompt is not None and prompt.kind in ("card", "tribute", "unselect"))
        field_keys = {k for k in groups if k.startswith("field:")}
        nonfield = [i for i in range(len(prompt.options)) if
                    self._key_for_direct(prompt.options[i].get("direct")) is None
                    or not str(self._key_for_direct(prompt.options[i].get("direct"))).startswith("field:")] \
            if prompt is not None else []
        # effective overlay (selector)
        overlay = None
        if self.overlay is not None:
            overlay = self.overlay
        elif cardlike and nonfield:
            title = "请选择解放的怪兽" if prompt.kind == "tribute" else "请选择卡片"
            overlay = {"mode": "options", "indices": nonfield,
                       "title": "%s(%d-%d)" % (title, prompt.min, prompt.max), "derived": True}
        elif prompt is not None and prompt.kind == "chain" and unmapped:
            overlay = {"mode": "options", "indices": unmapped, "title": "请选择要发动的效果",
                       "derived": True}
        chain_confirming = self.chain_confirm is not None
        if chain_confirming:
            overlay = None
        # Remember the background hover so closing a selector restores the previous card info
        # (lead review: overlay hover must drive the left panel; closing restores the card behind).
        if overlay is not None:
            if not self._overlay_prev:
                self._bg_hover = self.hover_xy
            self._overlay_prev = True
        elif self._overlay_prev:
            self.hover_xy = self._bg_hover
            self._overlay_prev = False
        # menu items for clickable cards
        menu_open = self.menu if (self.menu is not None and not modal and overlay is None
                                  and not chain_confirming) else None
        if prompt is not None and not modal and overlay is None and not final:
            if prompt.kind in ("idle", "battle", "chain"):
                view_keys = {"extra", "grave", "removed", "opp_grave", "opp_removed"} if prompt.kind == "idle" else set()
                for key in set(groups) | view_keys:
                    items = self._menu_items(key, prompt, state, db, snap)
                    if items:
                        self._menu_data[key] = items
        visual_by_key = {v["key"]: v for v in visuals}
        if menu_open is not None and menu_open.get("key") not in visual_by_key:
            menu_open = None
            self.menu = None

        # interactive card hotspots + candidate highlights
        candidate_keys = set()
        field_option_for_key = {}
        if prompt is not None and not modal:
            if overlay is None and prompt.kind in ("idle", "battle", "chain"):
                candidate_keys = set(groups)
            if cardlike:
                # Mixed field+hand/deck/GY selections: field candidates stay clickable and
                # highlighted even while the non-field candidates are shown in the overlay.
                candidate_keys = {k for k in field_keys}
                for oi, opt in enumerate(prompt.options):
                    key = self._key_for_direct(opt.get("direct"))
                    if key and key.startswith("field:"):
                        field_option_for_key.setdefault(key, oi)
        for v in visuals:
            key = v["key"]
            if menu_open is not None:
                # clicking another card while a menu is open opens its menu (or is ignored);
                # a pile with no prompt action opens its view list in one click.
                if key in self._menu_data:
                    items = self._menu_data.get(key) or []
                    if len(items) == 1 and (items[0].get("action") or {}).get("type") == "view_list":
                        hotspots.append({"x1": v["x"], "y1": v["y"], "x2": v["x"] + v["w"], "y2": v["y"] + v["h"],
                                         "kind": "action", "button": 0,
                                         "action": items[0]["action"],
                                         "label": "查看列表", "enabled": True})
                    else:
                        hotspots.append({"x1": v["x"], "y1": v["y"], "x2": v["x"] + v["w"], "y2": v["y"] + v["h"],
                                         "kind": "card", "button": 0,
                                         "action": {"type": "card_click", "key": key,
                                                    "code": (v.get("code") if v.get("reveal") else None),
                                                    "title": v.get("title", "")},
                                         "label": v.get("title", key), "enabled": True})
                continue
            if prompt is None or modal:
                continue
            if overlay is not None and not (cardlike and key in field_option_for_key):
                continue
            if prompt.kind == "place":
                continue
            if cardlike:
                if key in field_option_for_key:
                    hotspots.append({"x1": v["x"], "y1": v["y"], "x2": v["x"] + v["w"], "y2": v["y"] + v["h"],
                                     "kind": "card", "button": 0,
                                     "action": {"type": "option", "index": field_option_for_key[key]},
                                     "label": "场上选择", "enabled": True})
                continue
            if key in self._menu_data:
                items = self._menu_data.get(key) or []
                if len(items) == 1 and (items[0].get("action") or {}).get("type") == "view_list":
                    # no prompt action on this pile => one click opens the overlay card list
                    # (own/opponent GY, removed, extra).  With actions it still opens the menu
                    # (and the menu offers 查看列表).
                    hotspots.append({"x1": v["x"], "y1": v["y"], "x2": v["x"] + v["w"], "y2": v["y"] + v["h"],
                                     "kind": "action", "button": 0,
                                     "action": items[0]["action"],
                                     "label": "查看列表", "enabled": True})
                else:
                    hotspots.append({"x1": v["x"], "y1": v["y"], "x2": v["x"] + v["w"], "y2": v["y"] + v["h"],
                                     "kind": "card", "button": 0,
                                     "action": {"type": "card_click", "key": key,
                                                "code": (v.get("code") if v.get("reveal") else None),
                                                "title": v.get("title", "")},
                                     "label": v.get("title", key), "enabled": True})
        # card right-click inspect (visible cards; own face-down known to owner)
        if prompt is None or (prompt is not None and prompt.kind not in ("place",)):
            for v in visuals:
                c = v.get("code")
                if c and v.get("reveal") and v.get("kind") != "stack":
                    hotspots.append({"x1": v["x"], "y1": v["y"], "x2": v["x"] + v["w"], "y2": v["y"] + v["h"],
                                     "kind": "inspect", "button": 1,
                                     "action": {"type": "inspect", "code": c},
                                     "label": v.get("title", ""), "enabled": True})

        # place highlights
        if prompt is not None and prompt.kind == "place" and prompt.place and not final:
            self._draw_place(img, draw, state, snap, prompt, hotspots, meta)

        # field/global buttons (phase, shuffle, confirm/cancel, chain cancel)
        if prompt is not None and not modal:
            self._draw_actions(img, draw, prompt, hotspots, meta, overlay_active=overlay is not None)

        # default hover regions = card/stack regions unless a modal/menu/overlay is active
        self.hover_regions = [] if (modal or menu_open is not None or chain_confirming) else list(self._regions)
        if overlay is not None:
            self.hover_regions = []  # overlay fills its own grid regions below

        if overlay is not None:
            self._draw_overlay(img, draw, state, db, prompt, overlay, hotspots, meta)
        elif modal:
            self._draw_modal(img, draw, state, db, prompt, hotspots, meta)
        elif chain_confirming:
            self._draw_chain_confirm(img, draw, state, db, prompt, self.chain_confirm, hotspots, meta)
        elif menu_open is not None:
            self._add_backdrop_close(hotspots)
            self._draw_menu(img, draw, state, db, menu_open, visual_by_key, prompt, hotspots, meta)

        # Task-20 visual: no "你的行动/等待你的行动" banner on Idle/Battle, and no banner
        # stacked under/over an overlay, modal or chain-confirm dialog.  Only a single-line
        # hint for prompts that need it (place / chain / card / tribute).
        if overlay is None and not modal and not chain_confirming:
            self._draw_banner(img, draw, prompt, state, db, snap)

        # candidate / hover highlights (drawn on top of cards, below modal/menu)
        hovered = self._region_at(*self.hover_xy) if self.hover_xy else None
        if hovered is not None and self.hover_regions:
            hovered_key = hovered["key"]
            self.hover_key = hovered_key
        else:
            hovered_key = None
            if not self.hover_regions:
                self.hover_key = None
        if not modal and not chain_confirming and (overlay is None or (cardlike and field_option_for_key)):
            self._draw_highlights(img, draw, visuals, candidate_keys, field_option_for_key,
                                  prompt, hovered_key, menu_open)
        # left detail contents were drawn before hovered was known; redraw content on top
        if not final:
            self._draw_left_panel(img, draw, state, db, snap, prompt, inspect_code, False, visuals,
                                  force=True)
            if overlay is None and not modal and not chain_confirming:
                self._draw_left_buttons(img, draw, prompt, hotspots, meta)
        meta["kind"] = prompt.kind if prompt is not None else None
        meta["label"] = prompt.title if prompt is not None else ""
        meta["options"] = [{"index": i, "label": o.get("label", ""),
                            "selected": bool((prompt.multi or prompt.kind == "unselect")
                                             and i in prompt.selected)}
                           for i, o in enumerate(prompt.options)] if prompt is not None else []
        meta["actions"] = [{"label": a.get("label", ""), "enabled": bool(a.get("enabled", True)),
                            "action": a.get("action")} for a in (prompt.actions if prompt else [])]
        meta["regions"] = [{"x1": r["x1"], "y1": r["y1"], "x2": r["x2"], "y2": r["y2"],
                            "key": r.get("key"), "code": r.get("code"), "hidden": bool(r.get("hidden")),
                            "title": r.get("title", ""), "ctrl": r.get("ctrl"), "loc": r.get("loc"),
                            "seq": r.get("seq"), "stack": bool(r.get("stack"))}
                           for r in self.hover_regions]
        meta["hover"] = ({"key": hovered.get("key"), "code": hovered.get("code"),
                          "title": hovered.get("title", "")} if hovered is not None else None)
        meta["menu"] = ({"key": menu_open.get("key"), "items": [i["label"] for i in self._menu_data.get(menu_open.get("key"), [])]}
                        if menu_open is not None else None)
        if overlay is not None:
            meta["overlay"] = {"mode": overlay.get("mode"), "title": overlay.get("title"),
                               "count": (len(overlay.get("codes", [])) if overlay.get("mode") == "view"
                                         else len(overlay.get("indices", []))),
                               "page": self.sel_page + 1}
        meta["chain"] = self._chain_lines(snap, db)
        meta["chain_confirm"] = self.chain_confirm
        if self._pub:
            # Observer frame is strictly read-only: no hotspots / buttons / options /
            # actions and no prompt-like metadata.  regions (public cards/piles) stay so
            # the caller can still feed MOVE hover; hidden entries carry code=None.
            hotspots[:] = []
            self._hotspots = []
            meta["buttons"] = []
            meta["options"] = []
            meta["actions"] = []
            meta["menu"] = None
            meta["overlay"] = None
            meta["chain"] = []
            meta["chain_confirm"] = None
        self.last_meta = meta
        return img, hotspots, meta

    # -- header / banner / bottom -----------------------------------------
    def _chain_lines(self, snap, db):
        """Chain link display names; opponent face-down chain cards stay masked."""
        out = []
        for ch in (snap.get("chain") or [])[-4:]:
            try:
                code = ch[0]
                loc = int(ch[1]) if len(ch) > 1 else 0
                ctrl = loc & 0xFF
                face_down = bool(((loc >> 24) & 0xFF) & 0xA)
                if face_down and ctrl != self.human:
                    out.append("对手盖牌")
                else:
                    out.append(db.name(code))
            except Exception:
                out.append("盖放卡")
        return out

    @staticmethod
    def _safe_opt_name(opt):
        """Masked display name derived from the prompt label (safe for hidden chain candidates)."""
        lab = opt.get("label") or ""
        for pref in ("发动效果｜", "发动｜", "通常召唤｜", "特殊召唤｜", "变更表示｜",
                     "盖放怪兽｜", "盖放魔陷｜", "攻击｜"):
            if lab.startswith(pref):
                lab = lab[len(pref):]
                break
        if "（" in lab:
            lab = lab.split("（", 1)[0]
        if " · " in lab:
            lab = lab.split(" · ", 1)[0]
        return lab or "卡片"

    def _draw_header(self, img, draw, state, db, snap):
        draw.rectangle((0, 0, W, HEADER_H), fill=(6, 12, 22, 240))
        draw.line((0, HEADER_H, W, HEADER_H), fill=(44, 78, 112), width=1)
        draw.text((14, 7), "MCDUEL", font=self.base.font(17, True), fill=(244, 248, 255))
        draw.text((106, 11), "观战 · 只读" if self._pub else "YGOPro2 式直接操作 · V2",
                  font=self.base.font(10, False), fill=C_DIM)
        status = state.status_line(db)
        if self._pub:
            status = (status.replace("你的回合", "PLAYER 0 的回合")
                      .replace("对手的回合", "PLAYER 1 的回合")
                      .replace("你的", "PLAYER 0 的").replace("对手的", "PLAYER 1 的"))
        draw.text((BOARD_CX, 9), self.base._truncate(draw, status, self.base.font(13, True), 430),
                  font=self.base.font(13, True), fill=C_ACCENT, anchor="ma")
        # LP / hand counts now live in the right player bar (task-23).

    def _avatar(self, name, size=56):
        key = (name, size)
        if key in self._avatars:
            return self._avatars[key]
        im = None
        # Use the Renderer's data root (runtime root has texture/face but no
        # picture); default runs still resolve to DEFAULT_ROOT.  Missing face
        # images fall back to the initial-letter tile drawn by _draw_player_info.
        root = getattr(self.base, "root", DEFAULT_ROOT)
        p = os.path.join(root, "texture", "face", name)
        if os.path.isfile(p):
            try:
                im = Image.open(p).convert("RGB").resize((size, size), Image.Resampling.LANCZOS)
            except Exception:
                im = None
        self._avatars[key] = im
        return im

    def _draw_player_info(self, img, draw, snap, pi, py, title, avatar, color):
        """Compact right-bar player card (task-24: 180px bar, 40px avatar, 138px LP bar)."""
        X, W_ = RIGHT_X, RIGHT_W
        draw.rounded_rectangle((X + 6, py, X + W_ - 6, py + 110), radius=8,
                               fill=(11, 22, 38), outline=(42, 74, 108), width=1)
        ax, ay = X + 12, py + 9
        draw.rounded_rectangle((ax - 2, ay - 2, ax + 42, ay + 42), radius=7,
                               fill=(4, 10, 18), outline=(84, 128, 170), width=1)
        im = self._avatar(avatar, 40)
        if im is not None:
            img.paste(im, (ax, ay))
        else:
            draw.text((ax + 20, ay + 20), title[:1], font=self.base.font(17, True),
                      fill=(200, 220, 240), anchor="mm")
        try:
            p = snap["players"][pi]
            hand = int(p["counts"][1])
            lp = int(p["lp"])
            # final snapshots can carry a wrapped negative LP (e.g. 4294966896); show 0
            if lp < 0 or lp > 9999999:
                lp = 0
        except Exception:
            hand, lp = 0, 0
        tx = ax + 48
        draw.text((tx, py + 7), title, font=self.base.font(13, True), fill=(244, 248, 255))
        draw.text((tx, py + 27), "手牌 %d" % hand, font=self.base.font(9, False), fill=(176, 200, 226))
        draw.text((tx, py + 42), "LP %d" % lp, font=self.base.font(12, True), fill=color)
        # LP bar shrinks with LP (relative to 8000); ~138px wide, tick marks at 2000 steps
        bx, by, bw, bh = X + 21, py + 78, W_ - 42, 12
        draw.rounded_rectangle((bx, by, bx + bw, by + bh), radius=6, fill=(18, 26, 38),
                               outline=(64, 86, 114), width=1)
        frac = max(0.0, min(1.0, float(lp) / 8000.0))
        if frac > 0:
            fw = max(3, int((bw - 2) * frac))
            draw.rounded_rectangle((bx + 1, by + 1, bx + 1 + fw, by + bh - 1), radius=5, fill=color)
        for t in (1, 2, 3):
            tx2 = bx + int(bw * t / 4)
            draw.line((tx2, by + 2, tx2, by + bh - 2), fill=(6, 12, 22, 190), width=1)

    def _draw_player_bars(self, img, draw, state, snap):
        """Compact 180px right column: opponent top, self bottom, phase/actions/log centre."""
        X, Y, W_, H_ = RIGHT_X, RIGHT_Y, RIGHT_W, RIGHT_H
        draw.rounded_rectangle((X, Y, X + W_, Y + H_), radius=10, fill=(7, 14, 25),
                               outline=(38, 66, 96), width=1)
        # viewer-relative: top = opponent, bottom = self (seat1 sees player0 at the top)
        top_pi = 1 if self._pub else (1 - self.human)
        bot_pi = 0 if self._pub else self.human
        self._draw_player_info(img, draw, snap, top_pi, Y + 8,
                               "PLAYER 1" if self._pub else "对手", "YGOPro2_Android.png",
                               (236, 104, 104))
        self._draw_player_info(img, draw, snap, bot_pi, Y + H_ - 118,
                               "PLAYER 0" if self._pub else "你", "YGOPro2 User.png",
                               (86, 170, 236))
        try:
            status = state.status_line(self.db)
        except Exception:
            status = "对局中"
        if self._pub:
            status = (status.replace("你的回合", "PLAYER 0 的回合")
                      .replace("对手的回合", "PLAYER 1 的回合")
                      .replace("你的", "PLAYER 0 的").replace("对手的", "PLAYER 1 的"))
        # turn/phase box
        draw.rounded_rectangle((X + 8, Y + 126, X + W_ - 8, Y + 162), radius=7,
                               fill=(11, 23, 40), outline=(42, 74, 108), width=1)
        draw.text((X + W_ // 2, Y + 129), "回合 / 阶段", font=self.base.font(8, False),
                  fill=(120, 148, 176), anchor="ma")
        draw.text((X + W_ // 2, Y + 143),
                  self.base._truncate(draw, status, self.base.font(9, True), W_ - 24),
                  font=self.base.font(9, True), fill=C_ACCENT, anchor="ma")
        draw.text((X + W_ // 2, Y + 170), "操作", font=self.base.font(10, True),
                  fill=(170, 194, 220), anchor="ma")
        # compact duel log: 6 lines
        ly0, ly1 = Y + 300, Y + H_ - 128
        draw.rounded_rectangle((X + 8, ly0, X + W_ - 8, ly1), radius=7,
                               fill=(10, 20, 35), outline=(38, 66, 96), width=1)
        draw.text((X + 16, ly0 + 6), "对局记录", font=self.base.font(9, True),
                  fill=(170, 196, 222))
        draw.line((X + 14, ly0 + 22, X + W_ - 14, ly0 + 22), fill=(36, 62, 90), width=1)
        try:
            lines = list(state.logs)[-6:]
        except Exception:
            lines = []
        if not lines:
            lines = ["等待对局记录…"]
        ty = ly0 + 30
        lf = self.base.font(8, False)
        for line in lines:
            draw.text((X + 16, ty), self.base._truncate(draw, str(line), lf, W_ - 32),
                      font=lf, fill=(188, 206, 226))
            ty += 15

    def _draw_banner(self, img, draw, prompt, state, db, snap):
        """Single-line hint only; Idle/Battle have no banner (YGOPro2 reference 01/02)."""
        if prompt is None or prompt.kind in ("idle", "battle"):
            return
        x0, x1, y0, y1 = BANNER_X0, BANNER_X1, BANNER_Y0, BANNER_Y1
        title = prompt.title or ""
        if prompt.kind == "place":
            title = "请选择放置位置"
        if prompt.kind == "chain":
            title = "请选择要发动的效果"
            if snap.get("chain"):
                title += "  ·  连锁 %d" % len(snap.get("chain"))
        elif prompt.kind == "card" and title in ("选择卡片", "选择卡"):
            title = "请选择卡片"
        # opaque so the header status text underneath never ghosts through (banner sits in
        # the 34px header now; the right bar still shows turn/phase while a prompt is open)
        draw.rounded_rectangle((x0, y0, x1, y1), radius=5, fill=(228, 234, 242, 255),
                               outline=(150, 170, 196), width=1)
        draw.text((x0 + 12, y0 + 8), self.base._truncate(draw, title, self.base.font(12, True), 800),
                  font=self.base.font(12, True), fill=(18, 30, 48))

    def _draw_bottom(self, img, draw, state, db):
        draw.rectangle((316, BOTTOM_Y, W, H), fill=(5, 10, 18, 235))
        draw.line((316, BOTTOM_Y, W, BOTTOM_Y), fill=(40, 68, 98), width=1)
        logs = list(state.logs)[-2:]
        for i, line in enumerate(logs):
            draw.text((326, BOTTOM_Y + 4 + i * 11),
                      self.base._truncate(draw, line, self.base.font(9, False), 900),
                      font=self.base.font(9, False), fill=(176, 198, 220) if i == 0 else (124, 146, 170))
        if not logs and state.hint:
            draw.text((326, BOTTOM_Y + 6), self.base._truncate(draw, "提示：" + state.hint, self.base.font(9), 900),
                      font=self.base.font(9, False), fill=(176, 198, 220))

    # -- board slots / piles ----------------------------------------------
    def _ensure_board_bg(self):
        """Cached reference-style blue hex field background for board 310..1084 x 34..712."""
        if getattr(self, "_board_bg", None) is not None:
            return self._board_bg
        bw, bh = 1084 - BOARD_X0, 712 - BOARD_Y0
        bg = None
        try:
            bg = Image.new("RGBA", (bw, bh), (0, 0, 0, 0))
            hd = ImageDraw.Draw(bg)
            for yy in range(bh):
                t = yy / max(1, bh - 1)
                k = 1.0 - abs(t - 0.5) * 2.0
                hd.line((0, yy, bw, yy), fill=(int(12 + 10 * k), int(40 + 46 * k), int(86 + 62 * k), 255))
            hex_r = 22
            hdx = hex_r * 1.732
            hdy = hex_r * 1.5
            row = 0
            yy = -hex_r
            while yy < bh + hex_r:
                xx = -(hdx if row % 2 else 0.0)
                while xx < bw + hdx:
                    pts = [(xx + hex_r * math.cos(math.radians(a)), yy + hex_r * math.sin(math.radians(a)))
                           for a in range(0, 360, 60)]
                    shade = (14 + (row * 7 + int(xx)) % 8, 56 + (row * 11 + int(xx)) % 20,
                             104 + (row * 13 + int(xx)) % 28, 255)
                    hd.polygon(pts, fill=shade, outline=(30, 72, 124, 255))
                    xx += hdx
                yy += hdy
                row += 1
        except Exception:
            bg = None
        self._board_bg = bg
        return bg

    def _slot(self, draw, x, y, fill, outline, label=None, lab_col=(176, 196, 218), icon=None,
              icon_col=(200, 210, 225)):
        """One unified card-shaped slot = card rect + 2px border (task-24 geometry)."""
        draw.rounded_rectangle((x - 1, y - 1, x + CARD_W + 1, y + CARD_H + 1), radius=6,
                               fill=fill, outline=outline, width=2)
        if icon:
            draw.text((x + CARD_W // 2, y + CARD_H // 2 - 8), icon, font=self.base.font(15, True),
                      fill=icon_col, anchor="mm")
        if label:
            draw.text((x + CARD_W // 2, y + CARD_H - 12), label, font=self.base.font(8, False),
                      fill=lab_col, anchor="mm")

    def _draw_board_slots(self, img, draw, state, db=None):
        """Blue hex board + unified card-shaped slots (task-24: no newfield square cells)."""
        bg = self._ensure_board_bg()
        if bg is not None:
            img.paste(bg, (BOARD_X0, BOARD_Y0), bg)
        red = (190, 84, 96)
        blue = (86, 146, 212)
        gold = (196, 160, 88)
        # --- five field rows: slot rect == card rect (+2px border) ---
        for row_y, loc, n, label, col, icon in (
                (ROW_OPP_SPELL, LOCATION_SZONE, 5, "魔法陷阱区", red, None),
                (ROW_OPP_MON, LOCATION_MZONE, 5, "怪兽区", red, None),
                (ROW_EXTRA, LOCATION_MZONE, 2, "EX 召唤区", gold, "◆"),
                (ROW_MY_MON, LOCATION_MZONE, 5, "怪兽区", blue, None),
                (ROW_MY_SPELL, LOCATION_SZONE, 5, "魔法陷阱区", blue, None)):
            for seq in range(n):
                x = EXTRA_ZONE_X[seq] if n == 2 else COL_X0 + seq * COL_PITCH
                # red/blue pendulum markers on the outer S/T columns (newfield/ref style)
                ic = icon
                icc = (150, 190, 240)
                if icon is None and label == "魔法陷阱区" and seq in (0, 4):
                    ic, icc = "◆", ((236, 120, 130) if loc == LOCATION_SZONE and row_y < ROW_EXTRA else (130, 186, 240))
                self._slot(draw, x, row_y, (8, 20, 36, 170), col, label=label,
                           lab_col=(196, 168, 174) if col == red else (168, 190, 216),
                           icon=ic, icon_col=icc)
        # --- side pile slots: same 72x104 card box, aligned to the same five rows ---
        # green field zones, blue banished boxes, dark card frames for deck/extra/grave
        for key in ("field", "opp_field"):
            bx, by = PILE_POS[key]
            self._slot(draw, bx, by, (10, 34, 28, 180), (92, 164, 104), icon="★",
                       icon_col=(190, 220, 170))
        for key in ("removed", "opp_removed"):
            bx, by = PILE_POS[key]
            self._slot(draw, bx, by, (12, 44, 76, 210), (70, 140, 200), icon="✕",
                       icon_col=(150, 200, 240))
        for key in ("opp_deck", "opp_extra", "opp_grave", "extra", "deck", "grave"):
            bx, by = PILE_POS[key]
            is_opp = key.startswith("opp_")
            self._slot(draw, bx, by, (10, 22, 38, 175), red if is_opp else blue)
        # task-26: full-width hand tray/background (310..1084) — bottom row is hand-only
        # now that own extra/deck moved up to y=478.
        draw.rounded_rectangle((HAND_TRAY_X0, HAND_TRAY_Y0, HAND_TRAY_X1, HAND_TRAY_Y1),
                               radius=10, fill=(6, 14, 24, 150), outline=(28, 46, 68), width=1)

    def _draw_opp_hand(self, img, draw, state, snap):
        count = snap["players"][1 - self.human]["counts"][1]
        if count <= 0:
            return
        n = min(count, 10)
        bw, bh, pitch = 20, 28, 13
        total = (n - 1) * pitch + bw
        x0 = BOARD_CX - total // 2
        for i in range(n):
            img.paste(self.base.card_back(bw, bh), (x0 + i * pitch, OPP_HAND_Y))
        draw.text((x0 - 6, OPP_HAND_Y + 8), "PLAYER 1 手牌" if self._pub else "对手手牌",
                  font=self.base.font(8, False), fill=C_DIM, anchor="ra")

    # -- cards -------------------------------------------------------------
    def _draw_cards(self, img, draw, state, db, snap, prompt, final):
        """Draw field / hand / piles; return visual descriptors (also fills self._regions)."""
        visuals = []
        self._regions = []
        human = self.human
        snap_p = snap["players"]

        def add_region(v, code=None, hidden=False, title="", reveal=False):
            v["code"] = code
            v["hidden"] = hidden
            v["reveal"] = reveal
            v["title"] = title
            self._regions.append({"x1": v["x"], "y1": v["y"], "x2": v["x"] + v["w"], "y2": v["y"] + v["h"],
                                  "key": v["key"], "code": code if reveal else None, "hidden": hidden,
                                  "title": title, "ctrl": v.get("ctrl"), "loc": v.get("loc"),
                                  "seq": v.get("seq"), "stack": bool(v.get("stack")),
                                  "count": v.get("count")})
            visuals.append(v)

        # field rows — viewer-relative: own side at the bottom, opponent at the top;
        # the opponent's five columns are mirrored (their seq 0 is our rightmost column).
        for pi in (1, 0):
            p = snap_p[pi]
            own_row = (pi == human)
            mrow = ROW_MY_MON if own_row else ROW_OPP_MON
            srow = ROW_MY_SPELL if own_row else ROW_OPP_SPELL
            for seq in range(5):
                for loc, row in ((LOCATION_MZONE, mrow), (LOCATION_SZONE, srow)):
                    present = p["mzone"][seq][0] if loc == LOCATION_MZONE else p["szone"][seq][0]
                    if not present:
                        continue
                    pos = p["mzone"][seq][1] if loc == LOCATION_MZONE else p["szone"][seq][1]
                    raw_code = (p.get("mzone_codes") if loc == LOCATION_MZONE else p.get("szone_codes"))[seq]
                    face_up = bool(pos & 0x5)
                    hidden = not face_up
                    own = (pi == human) and not self._pub
                    visible_code = raw_code if (face_up or (pi == human and not self._pub)) else None
                    draw_code = raw_code if face_up else None
                    x = COL_X0 + (seq if own_row else (4 - seq)) * COL_PITCH
                    y = row
                    v = {"key": "field:%d:%d:%d" % (pi, loc, seq), "x": x, "y": y, "w": CARD_W, "h": CARD_H,
                         "ctrl": pi, "loc": loc, "seq": seq, "stack": False, "face_up": face_up,
                         "position": pos, "draw_code": draw_code, "target": None}
                    border = None
                    if face_up and raw_code:
                        t = db.get(raw_code).get("type", 0)
                        border = C_MONSTER_BORDER if loc == LOCATION_MZONE else (
                            C_SPELL_BORDER if t & 0x2 else C_TRAP_BORDER)
                    else:
                        border = (60, 86, 112) if hidden else C_MONSTER_BORDER
                    if pi == human and hidden and not self._pub:
                        border = (110, 96, 60)
                    self.base.paste_card(img, draw, x, y, CARD_W, CARD_H, draw_code, face_up=face_up,
                                         position=pos, name_strip=True,
                                         atk_strip=(loc == LOCATION_MZONE), border=border)
                    title = db.name(raw_code) if (visible_code and raw_code) else (
                        "盖卡" if self._pub else ("你的盖卡" if own else "对手盖卡"))
                    add_region(v, code=visible_code, hidden=hidden, title=title,
                               reveal=bool(visible_code))
                    # xyz material badge
                    ov = p["mzone"][seq][2] if loc == LOCATION_MZONE else 0
                    if ov:
                        d2 = ImageDraw.Draw(img, "RGBA")
                        d2.rounded_rectangle((x + CARD_W - 26, y + CARD_H - 16, x + CARD_W - 3, y + CARD_H - 3),
                                             radius=4, fill=(4, 10, 18, 210), outline=(180, 150, 80), width=1)
                        d2.text((x + CARD_W - 14, y + CARD_H - 9), "×%d" % ov,
                                font=self.base.font(8, True), fill=(255, 226, 150), anchor="mm")
            # extra monster zones: two shared physical cells.  Controller rule (core
            # is_location_useable 11-seq): p0 seq5 == p1 seq6 (left) and p0 seq6 ==
            # p1 seq5 (right).  Viewer mapping: own ctrl => seq-5; opponent => 1-(seq-5).
            seen_ex = set()
            for show_pi in (human, 1 - human):
                p = snap_p[show_pi]
                for seq in (5, 6):
                    if not p["mzone"][seq][0]:
                        continue
                    ex_i = (seq - 5) if show_pi == human else (1 - (seq - 5))
                    if ex_i in seen_ex:
                        continue
                    seen_ex.add(ex_i)
                    pos = p["mzone"][seq][1]
                    raw_code = p["mzone_codes"][seq]
                    face_up = bool(pos & 0x5)
                    hidden = not face_up
                    own = (show_pi == human) and not self._pub
                    visible_code = raw_code if (face_up or (show_pi == human and not self._pub)) else None
                    draw_code = raw_code if face_up else None
                    x = EXTRA_ZONE_X[ex_i]
                    v = {"key": "field:%d:%d:%d" % (show_pi, LOCATION_MZONE, seq), "x": x, "y": ROW_EXTRA,
                         "w": CARD_W, "h": CARD_H, "ctrl": show_pi, "loc": LOCATION_MZONE, "seq": seq,
                         "stack": False, "face_up": face_up, "position": pos, "draw_code": draw_code,
                         "target": None}
                    border = C_MONSTER_BORDER if face_up else ((60, 86, 112))
                    self.base.paste_card(img, draw, x, ROW_EXTRA, CARD_W, CARD_H, draw_code, face_up=face_up,
                                         position=pos, name_strip=True, atk_strip=True, border=border)
                    title = db.name(raw_code) if (visible_code and raw_code) else (
                        "盖卡" if self._pub else ("你的盖卡" if own else "对手盖卡"))
                    add_region(v, code=visible_code, hidden=hidden, title=title, reveal=bool(visible_code))

        # Field Spell zone (shared; snapshot szone[5] of either player; left column middle)
        fz = None
        for cand in (0, 1):
            if len(snap_p[cand].get("szone") or []) > 5 and snap_p[cand]["szone"][5][0]:
                fz = cand
                break
        if fz is not None:
            pf = snap_p[fz]
            pos = pf["szone"][5][1]
            raw = pf["szone_codes"][5]
            face_up = bool(pos & 0x5)
            hidden = not face_up
            own_f = (fz == human) and not self._pub
            visible_code = raw if (face_up or (fz == human and not self._pub)) else None
            draw_code = raw if face_up else None
            fx, fy = PILE_POS["field"] if fz == human else PILE_POS["opp_field"]
            self.base.paste_card(img, draw, fx, fy, PILE_W, PILE_H, draw_code, face_up=face_up,
                                 position=pos, name_strip=True, atk_strip=False,
                                 border=C_SPELL_BORDER if face_up else (60, 86, 112))
            title = db.name(raw) if (visible_code and raw) else (
                "盖卡" if self._pub else ("你的场地" if own_f else "对手场地"))
            fv = {"key": "field:%d:%d:5" % (fz, LOCATION_SZONE), "x": fx, "y": fy,
                  "w": PILE_W, "h": PILE_H, "ctrl": fz, "loc": LOCATION_SZONE, "seq": 5,
                  "stack": False, "face_up": face_up, "position": pos,
                  "draw_code": draw_code, "target": None}
            add_region(fv, code=visible_code, hidden=hidden, title=title, reveal=bool(visible_code))

        # hand (human)
        hp = snap_p[human]
        count = hp["counts"][1]
        codes = list(hp.get("hand_codes") or [])
        while len(codes) < count:
            codes.append(None)
        codes = codes[:count]
        area_x0, area_x1 = HAND_AREA_X0, HAND_AREA_X1
        pitch = 70
        if count > 1:
            pitch = min(70, max(24, (area_x1 - area_x0 - HAND_W) // (count - 1)))
        total = HAND_W + pitch * (count - 1) if count else 0
        x0 = area_x0 + (area_x1 - area_x0 - total) // 2
        for i, code in enumerate(codes):
            x = x0 + i * pitch
            y = HAND_Y
            if self._pub:
                # Observer: both hands are card backs only; never expose hand_codes/names.
                img.paste(self.base.card_back(HAND_W, HAND_H), (x, y))
                continue
            v = {"key": "hand:%d" % i, "x": x, "y": y, "w": HAND_W, "h": HAND_H,
                 "ctrl": human, "loc": LOCATION_HAND, "seq": i, "stack": False,
                 "face_up": True, "position": 0x1, "draw_code": code, "target": None}
            self.base.paste_card(img, draw, x, y, HAND_W, HAND_H, code, face_up=(code is not None),
                                 position=0x1, name_strip=True, atk_strip=False,
                                 border=(64, 96, 130))
            title = db.name(code) if code else "手牌"
            add_region(v, code=code, hidden=False, title=title, reveal=bool(code))
        if self._pub and count:
            draw.text((area_x0 + 4, HAND_Y - 16), "PLAYER 0 手牌",
                      font=self.base.font(9, False), fill=C_DIM, anchor="la")

        # piles
        def pile(key, x, y, title, count, draw_code, face_up, code, hidden, reveal):
            v = {"key": key, "x": x, "y": y, "w": PILE_W, "h": PILE_H, "ctrl": None, "loc": None,
                 "seq": None, "stack": True, "face_up": face_up, "position": 0,
                 "draw_code": draw_code, "count": count, "target": None}
            # Empty piles stay empty newfield/blue-box slots — no fake card backs (task-23).
            if count > 0:
                self.base.paste_card(img, draw, x, y, PILE_W, PILE_H, draw_code, face_up=face_up,
                                     position=0, name_strip=False, atk_strip=False, border=(70, 96, 124))
            if count > 0:
                d2 = ImageDraw.Draw(img, "RGBA")
                d2.rectangle((x, y + PILE_H - 14, x + PILE_W, y + PILE_H), fill=(4, 10, 18, 210))
                d2.text((x + PILE_W // 2, y + PILE_H - 7), "×%d" % count, font=self.base.font(9, True),
                        fill=(255, 240, 200), anchor="mm")
            # Piles are never shown as a single normal card in the left panel: they are
            # stacks ("额外卡组 15 张 · 点击查看/列表"). Specific cards appear only when
            # hovering a card inside the overlay selector / view list.
            add_region(v, code=None, hidden=True, title=title, reveal=False)

        # newfield.png side slots (task-23 redo): all piles live in the board texture's own
        # left/right slots (no right-hand vertical pile column any more).
        #   opponent: left extra/grave/removed, right deck/field
        #   self:     left field/extra, right grave/deck/removed
        op = snap_p[human]
        pp = snap_p[1 - human]
        if self._pub:
            t_extra, t_removed, t_grave, t_deck = ("PLAYER 0 额外", "PLAYER 0 除外", "PLAYER 0 墓地", "PLAYER 0 卡组")
            t_og, t_od, t_or, t_oe = "PLAYER 1 墓地", "PLAYER 1 卡组", "PLAYER 1 除外", "PLAYER 1 额外"
            l_extra, l_removed, l_grave, l_deck = ("P0 额外 %d", "P0 除外 %d", "P0 墓地 %d", "P0 卡组 %d")
            l_og, l_od, l_or, l_oe = ("P1 墓地 %d", "P1 卡组 %d", "P1 除外 %d", "P1 额外 %d")
            l_f, l_of = "P0 场地", "P1 场地"
        else:
            t_extra, t_removed, t_grave, t_deck = ("额外卡组", "除外", "墓地", "卡组")
            t_og, t_od, t_or, t_oe = "对手墓地", "对手卡组", "对手除外", "对手额外"
            l_extra, l_removed, l_grave, l_deck = ("你 额外 %d", "你 除外 %d", "你 墓地 %d", "你 卡组 %d")
            l_og, l_od, l_or, l_oe = ("对手 墓地 %d", "对手 卡组 %d", "对手 除外 %d", "对手 额外 %d")
            l_f, l_of = "你 场地", "对手 场地"

        def plabel(key, text):
            """Pile name + count inside the top strip of the card back (reference style);
            this keeps the crowded newfield side columns free of outside text."""
            x, y = PILE_POS[key]
            draw.rounded_rectangle((x + 1, y + 1, x + PILE_W - 1, y + 13), radius=3,
                                   fill=(4, 10, 18, 218))
            f = self.base.font(7, True)
            draw.text((x + PILE_W // 2, y + 7),
                      self.base._truncate(draw, text, f, PILE_W - 8), font=f,
                      fill=(232, 240, 250), anchor="mm")

        # opponent: extra (left-top), grave, removed, deck (right-top), field (right)
        x, y = PILE_POS["opp_extra"]
        pile("opp_extra", x, y, t_oe, pp["counts"][4], None, False, None, True, False)
        plabel("opp_extra", l_oe % pp["counts"][4])
        x, y = PILE_POS["opp_grave"]
        pile("opp_grave", x, y, t_og, pp["counts"][2], pp.get("grave_top"),
             bool(pp.get("grave_top")), pp.get("grave_top"), False, bool(pp.get("grave_top")))
        plabel("opp_grave", l_og % pp["counts"][2])
        x, y = PILE_POS["opp_removed"]
        pile("opp_removed", x, y, t_or, pp["counts"][3], pp.get("removed_top"),
             bool(pp.get("removed_top")), pp.get("removed_top"), False, bool(pp.get("removed_top")))
        plabel("opp_removed", l_or % pp["counts"][3])
        x, y = PILE_POS["opp_deck"]
        pile("opp_deck", x, y, t_od, pp["counts"][0], None, False, None, True, False)
        plabel("opp_deck", l_od % pp["counts"][0])
        plabel("opp_field", l_of)

        # self: field (left), extra (left-bottom), grave, deck, removed (right)
        plabel("field", l_f)
        x, y = PILE_POS["extra"]
        pile("extra", x, y, t_extra, op["counts"][4], None, False, None, True, False)
        plabel("extra", l_extra % op["counts"][4])
        x, y = PILE_POS["grave"]
        pile("grave", x, y, t_grave, op["counts"][2], op.get("grave_top"), bool(op.get("grave_top")),
             op.get("grave_top"), False, bool(op.get("grave_top")))
        plabel("grave", l_grave % op["counts"][2])
        x, y = PILE_POS["deck"]
        pile("deck", x, y, t_deck, op["counts"][0], None, False, None, True, False)
        plabel("deck", l_deck % op["counts"][0])
        x, y = PILE_POS["removed"]
        pile("removed", x, y, t_removed, op["counts"][3], op.get("removed_top"), bool(op.get("removed_top")),
             op.get("removed_top"), False, bool(op.get("removed_top")))
        plabel("removed", l_removed % op["counts"][3])
        return visuals

    # -- left card info panel ---------------------------------------------
    def _draw_left_panel(self, img, draw, state, db, snap, prompt, inspect_code, final, visuals,
                         force=False):
        x, y, w, h = LEFT_X, LEFT_Y, LEFT_W, LEFT_H
        target = None
        if not final:
            if self._final:
                target = None
            elif self.menu is not None and self.menu.get("key"):
                mv = next((v for v in visuals if v["key"] == self.menu["key"]), None)
                if mv:
                    target = {"code": mv.get("code") if mv.get("reveal") else None,
                              "hidden": mv.get("hidden", False), "reveal_code": bool(mv.get("reveal")),
                              "title": mv.get("title", ""), "stack": mv.get("stack", False),
                              "count": mv.get("count")}
            if target is None and self.overlay is not None:
                # Overlay is open: the left panel follows the hovered overlay card; with no
                # hover it shows the first visible candidate (never the card behind the overlay).
                r = None
                if self.hover_xy and self.hover_regions:
                    r = self._region_at(*self.hover_xy)
                if r is None:
                    r = self._overlay_default_left
                if r is not None:
                    target = {"code": r.get("code"), "hidden": r.get("hidden", r.get("code") is None),
                              "reveal_code": bool(r.get("code")), "title": r.get("title", ""),
                              "stack": False, "region": r}
            if target is None:
                r = None
                if self.hover_xy and self.hover_regions:
                    r = self._region_at(*self.hover_xy)
                if r is not None:
                    target = {"code": r.get("code"), "hidden": r.get("hidden", False),
                              "reveal_code": bool(r.get("code")), "title": r.get("title", ""),
                              "stack": r.get("stack", False), "count": r.get("count"),
                              "region": r}
            if target is None:
                code = inspect_code or (prompt.focus_code if prompt is not None else None)
                if code:
                    target = {"code": code, "hidden": False, "title": db.name(code), "stack": False}
                elif prompt is not None:
                    target = {"prompt_only": True}
                else:
                    target = {"help": True}
        # panel background
        draw.rounded_rectangle((x, y, x + w, y + h), radius=10, fill=C_PANEL, outline=C_BORDER, width=1)
        draw.text((x + 10, y + 7), "卡片信息", font=self.base.font(11, True), fill=(190, 214, 240))
        draw.line((x + 10, y + 24, x + w - 10, y + 24), fill=(38, 62, 88), width=1)
        art_x, art_y, art_w, art_h = x + 14, y + 32, 264, 382
        if target and target.get("code"):
            code = target["code"]
            if target.get("hidden") and not target.get("reveal_code", False):
                img.paste(self.base.card_back(art_w, art_h), (art_x, art_y))
            else:
                img.paste(self.base.card_image(code, art_w, art_h), (art_x, art_y))
            draw.rounded_rectangle((art_x - 1, art_y - 1, art_x + art_w, art_y + art_h), radius=4,
                                   outline=C_GOLD if not target.get("hidden") else (110, 96, 60), width=2)
            c = db.get(code)
            ny = art_y + art_h + 8
            name = c.get("name", str(code))
            draw.text((x + 12, ny), self.base._truncate(draw, name, self.base.font(15, True), w - 70),
                      font=self.base.font(15, True), fill=(255, 232, 170))
            draw.text((x + w - 12, ny + 3), "[%s]" % code, font=self.base.font(10, False),
                      fill=C_DIM, anchor="ra")
            draw.text((x + 12, ny + 24),
                      self.base._truncate(draw, db.card_summary(code), self.base.font(10, True), w - 24),
                      font=self.base.font(10, True), fill=C_ACCENT)
            desc = c.get("desc", "") or ""
            desc = desc.replace("\r", " ").replace("\n", " ")
            if self._final or final:
                pass
            lines = self.base.wrap(draw, desc, self.base.font(11, False), w - 26, 12)
            ty = ny + 44
            for line in lines:
                draw.text((x + 12, ty), line, font=self.base.font(11, False), fill=(208, 220, 234))
                ty += 15
            if not desc:
                draw.text((x + 12, ty), "（此卡没有描述文本）", font=self.base.font(11, False), fill=C_DIM)
            if target.get("hidden") and not target.get("reveal_code"):
                # Only unknown face-down cards get this label; an own set card is known to
                # its owner and already shows art/name/text (core review P1-1).
                draw.text((x + 12, y + h - 22), "里侧 / 隐藏信息", font=self.base.font(10, False), fill=(210, 190, 130))
            return
        if target and target.get("stack"):
            # Piles are stacks, never a single card picture: no "MISSING CARD PIC" placeholder.
            title = target.get("title") or "卡组"
            count = target.get("count")
            draw.rounded_rectangle((art_x, art_y, art_x + art_w, art_y + art_h), radius=12,
                                   fill=(9, 20, 36), outline=(78, 110, 144), width=2)
            draw.rounded_rectangle((art_x + 22, art_y + 22, art_x + art_w - 22, art_y + art_h - 22),
                                   radius=10, fill=(14, 28, 46), outline=(110, 88, 52), width=2)
            draw.rounded_rectangle((art_x + 44, art_y + 44, art_x + art_w - 44, art_y + art_h - 44),
                                   radius=8, outline=(70, 92, 118), width=1)
            draw.text((art_x + art_w // 2, art_y + art_h // 2 - 18), title,
                      font=self.base.font(19, True), fill=(255, 232, 170), anchor="mm")
            if count is not None:
                draw.text((art_x + art_w // 2, art_y + art_h // 2 + 14), "%s 张" % count,
                          font=self.base.font(15, True), fill=(206, 224, 244), anchor="mm")
            draw.text((art_x + art_w // 2, art_y + art_h // 2 + 44),
                      "观战只读" if self._pub else "点击查看 / 菜单",
                      font=self.base.font(10, False), fill=C_DIM, anchor="mm")
            ny = art_y + art_h + 8
            draw.text((x + 12, ny), title, font=self.base.font(15, True), fill=(255, 232, 170))
            draw.text((x + 12, ny + 26),
                      "牌堆/未知卡 · 观战只读" if self._pub else "牌堆/未知卡 · 不显示单卡大图；查看列表内悬停具体卡才显示",
                      font=self.base.font(10, False), fill=C_DIM)
            return
        if target and target.get("hidden") and not target.get("code"):
            # Opponent face-down / hidden card: masked panel, never the real card.
            title = target.get("title") or "隐藏卡"
            draw.rounded_rectangle((art_x, art_y, art_x + art_w, art_y + art_h), radius=12,
                                   fill=(12, 22, 38), outline=(92, 78, 48), width=2)
            draw.rounded_rectangle((art_x + 24, art_y + 24, art_x + art_w - 24, art_y + art_h - 24),
                                   radius=10, outline=(110, 88, 52), width=2)
            draw.text((art_x + art_w // 2, art_y + art_h // 2 - 14), title,
                      font=self.base.font(19, True), fill=(230, 214, 170), anchor="mm")
            draw.text((art_x + art_w // 2, art_y + art_h // 2 + 18), "隐藏信息 · 不可查看",
                      font=self.base.font(11, False), fill=C_DIM, anchor="mm")
            ny = art_y + art_h + 8
            draw.text((x + 12, ny), title, font=self.base.font(15, True), fill=(230, 214, 170))
            return
        # prompt-only / help
        py = y + 36
        if target and target.get("prompt_only") and prompt is not None:
            draw.text((x + 12, py), prompt.title or "请选择", font=self.base.font(15, True), fill=(255, 232, 170))
            ty = py + 28
            for line in self.base.wrap(draw, prompt.text or "", self.base.font(11, False), w - 26, 8):
                draw.text((x + 12, ty), line, font=self.base.font(11, False), fill=(208, 220, 234))
                ty += 15
            ty += 8
            tips = ["将鼠标移到卡片上查看大卡信息", "点击可行动的卡 → 贴着卡片弹出菜单",
                    "点击卡组/墓地/额外/除外可查看或选择", "ESC 关闭画面不断开连接；F9 重开"]
            for t in tips:
                draw.text((x + 12, ty), "· " + t, font=self.base.font(10, False), fill=C_DIM)
                ty += 16
        elif self._pub:
            draw.text((x + 12, py), "观战（只读）", font=self.base.font(14, True), fill=(190, 210, 232))
            tips = ["悬停场上公开卡：左侧显示大卡图/名称/卡文",
                    "里侧/手牌/卡组/额外：只显示卡背或数量，不显示真实卡名",
                    "双方手牌以卡背+数量显示（PLAYER 0 / PLAYER 1）",
                    "观战无操作；对局结束显示 PLAYER n 获胜"]
            ty = py + 28
            for t in tips:
                draw.text((x + 12, ty), "· " + t, font=self.base.font(10, False), fill=C_DIM)
                ty += 18
        else:
            draw.text((x + 12, py), "操作提示", font=self.base.font(14, True), fill=(190, 210, 232))
            tips = ["悬停卡片：左侧显示大卡图/名称/卡文", "点击手牌/场上/额外/GY 的卡：弹出卡上菜单",
                    "检索/额外/GY 候选：覆盖式卡图选择器", "放置：点击蓝框格子；连锁/战斗：点卡或场地",
                    "F8 收藏 · F9 重开 · F10 VFX · ESC 关闭"]
            ty = py + 28
            for t in tips:
                draw.text((x + 12, ty), "· " + t, font=self.base.font(10, False), fill=C_DIM)
                ty += 18

    # -- highlights / menu / overlay / modal ------------------------------
    def _draw_highlights(self, img, draw, visuals, candidate_keys, field_option_for_key,
                         prompt, hovered_key, menu_open):
        by_key = {v["key"]: v for v in visuals}
        selected_multi = set()
        if prompt is not None and (prompt.multi or prompt.kind == "unselect"):
            selected_multi = set(prompt.selected)
        for key in candidate_keys:
            v = by_key.get(key)
            if not v:
                continue
            selected = False
            if (prompt is not None and prompt.kind in ("card", "tribute", "unselect")
                    and (prompt.multi or prompt.kind == "unselect")):
                oi = field_option_for_key.get(key)
                selected = oi is not None and oi in active_selected(prompt)
            col = C_GOLD if selected else C_ACCENT
            self._frame_rect(img, draw, v["x"], v["y"], v["w"], v["h"], col, 2)
            if selected:
                d2 = ImageDraw.Draw(img, "RGBA")
                d2.rounded_rectangle((v["x"] + v["w"] - 24, v["y"] + 3, v["x"] + v["w"] - 3, v["y"] + 22),
                                     radius=5, fill=(84, 62, 18), outline=C_GOLD, width=1)
                d2.text((v["x"] + v["w"] - 13, v["y"] + 12), "✓", font=self.base.font(11, True),
                        fill=(255, 240, 190), anchor="mm")
        if hovered_key and hovered_key in by_key and (menu_open is None):
            v = by_key[hovered_key]
            self._frame_rect(img, draw, v["x"] - 2, v["y"] - 2, v["w"] + 4, v["h"] + 4,
                             (255, 255, 255), 2)
        if menu_open is not None and menu_open.get("key") in by_key:
            v = by_key[menu_open["key"]]
            self._frame_rect(img, draw, v["x"] - 2, v["y"] - 2, v["w"] + 4, v["h"] + 4, C_ACCENT, 2)

    def _frame_rect(self, img, draw, x, y, w, h, col, width=2):
        draw.rounded_rectangle((x, y, x + w - 1, y + h - 1), radius=5, outline=col, width=width)

    def _add_backdrop_close(self, hotspots):
        hotspots.insert(0, {"x1": 0, "y1": 0, "x2": W, "y2": H, "kind": "backdrop", "button": 0,
                            "action": {"type": "close_menu"}, "label": "关闭菜单", "enabled": True})

    def _draw_menu(self, img, draw, state, db, menu, visual_by_key, prompt, hotspots, meta):
        key = menu.get("key")
        items = self._menu_data.get(key) or []
        if not items:
            return
        v = visual_by_key.get(key)
        if v is None:
            return
        # menu geometry: try right of the card, else left, clamp to board
        f = self.base.font(12, False)
        row_h, pad = 28, 8
        max_label = 0
        for it in items:
            max_label = max(max_label, draw.textlength(it["label"], font=f))
        mw = int(max(150, min(330, max_label + 32)))
        mh = pad * 2 + row_h * len(items)
        x = v["x"] + v["w"] + 8
        if x + mw > 1072:
            x = v["x"] - mw - 8
        x = max(418, min(1072 - mw, x))
        y = v["y"] + max(0, (v["h"] - mh) // 2)
        y = max(72, min(690 - mh, y))
        draw.rounded_rectangle((x - 2, y - 2, x + mw + 2, y + mh + 2), radius=8,
                               fill=(4, 10, 18, 230), outline=(120, 170, 220), width=1)
        for i, it in enumerate(items):
            ry = y + pad + i * row_h
            rect = {"x1": x, "y1": ry, "x2": x + mw, "y2": ry + row_h - 2}
            hover = self._pointer_in(rect)
            fill = (44, 86, 126) if hover else (16, 36, 58)
            draw.rounded_rectangle((x, ry, x + mw, ry + row_h - 3), radius=5, fill=fill,
                                   outline=(72, 120, 168), width=1)
            col = (255, 240, 190) if it.get("kind") in ("cancel", "view") else (238, 246, 255)
            draw.text((x + 12, ry + 6), self.base._truncate(draw, it["label"], f, mw - 24), font=f, fill=col)
            hotspots.append({**rect, "kind": "menu_item", "button": 0, "action": it["action"],
                             "label": it["label"], "enabled": True})
            meta.setdefault("buttons", []).append({"label": it["label"], "kind": "menu",
                                                   "action": it["action"], **rect})

    def _overlay_effective(self, prompt, state, db, snap):
        """Return the overlay currently in effect (state menu/overlay or prompt-derived)."""
        if self.overlay is not None:
            return self.overlay
        if prompt is None:
            return None
        if prompt.kind in ("card", "tribute", "unselect"):
            nonfield = []
            for i, opt in enumerate(prompt.options):
                k = self._key_for_direct(opt.get("direct"))
                if k is None or not k.startswith("field:"):
                    nonfield.append(i)
            if nonfield:
                title = "请选择解放的怪兽" if prompt.kind == "tribute" else "请选择卡片"
                return {"mode": "options", "indices": nonfield,
                        "title": "%s(%d-%d)" % (title, prompt.min, prompt.max), "derived": True}
        return None

    def _draw_overlay(self, img, draw, state, db, prompt, overlay, hotspots, meta):
        snap = self._snap
        human = self.human
        mode = overlay.get("mode")
        indices = overlay.get("indices") or []
        view_codes = overlay.get("codes") or []
        entries = []
        if mode == "view":
            zone = overlay.get("zone")
            short = VIEW_SHORT.get(zone, VIEW_ZONES.get(zone, ("", True))[0])
            for idx, code in enumerate(view_codes):
                entries.append({"code": code, "hidden": False, "label": db.name(code),
                                "loc_label": "%s[%d]" % (short, idx + 1),
                                "opt_index": None, "ctrl": human, "loc": None, "seq": None})
        else:
            for oi in indices:
                if oi < 0 or oi >= len(prompt.options):
                    continue
                opt = prompt.options[oi]
                d = opt.get("direct")
                ctrl, loc, seq = (int(d[0]), int(d[1]), int(d[2])) if d and len(d) >= 3 else (None, None, None)
                raw = opt.get("code")
                vis = focus_visible(raw, ctrl, loc, seq, snap, human) if raw is not None and ctrl is not None else raw
                hidden = raw is not None and vis is None
                entries.append({"code": vis, "hidden": hidden, "label": opt.get("label", ""),
                                "loc_label": self._loc_label(d), "opt_index": oi,
                                "ctrl": ctrl, "loc": loc, "seq": seq, "raw": raw})
        total = len(entries)
        self._last_overlay_count = total
        pages = max(1, (total + GRID_PAGE - 1) // GRID_PAGE)
        self.sel_page = max(0, min(pages - 1, self.sel_page))
        # dim the board (not the left info panel)
        dim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        dd = ImageDraw.Draw(dim)
        dd.rectangle((306, 34, 1084, H), fill=(2, 6, 12, 150))
        img.paste(Image.alpha_composite(img.convert("RGBA"), dim).convert("RGB"))
        draw = ImageDraw.Draw(img, "RGBA")
        # overlay sits over the board, between left info and the 180px right bar.
        gw, gh = 118, 171
        gx0, gy0 = 350, 126
        gpx, gpy = 136, 208
        page = entries[self.sel_page * GRID_PAGE:(self.sel_page + 1) * GRID_PAGE]
        rows = max(1, (len(page) + GRID_COLS - 1) // GRID_COLS)
        px0, py0, px1 = 330, 76, 1040
        py1 = min(648, gy0 + (rows - 1) * gpy + gh + 64)
        draw.rounded_rectangle((px0, py0, px1, py1), radius=8, fill=(214, 220, 228, 250),
                               outline=(140, 156, 178), width=2)
        draw.rectangle((px0 + 1, py0 + 1, px1 - 1, py0 + 30), fill=(30, 44, 74))
        title = overlay.get("title") or "请选择"
        draw.text((px0 + 14, py0 + 8), self.base._truncate(draw, title, self.base.font(14, True), 500),
                  font=self.base.font(14, True), fill=(240, 246, 255))
        draw.text((px1 - 14, py0 + 9), "第 %d / %d 页 · 共 %d 张" % (self.sel_page + 1, pages, total),
                  font=self.base.font(10, False), fill=(186, 204, 226), anchor="ra")
        grid_regions = []
        for j, ent in enumerate(page):
            col = j % GRID_COLS
            row = j // GRID_COLS
            gx = gx0 + col * gpx
            gy = gy0 + row * gpy
            code = ent["code"]
            # location label strip (YGOPro shows e.g. 卡组[11])
            draw.rectangle((gx, gy - 20, gx + gw, gy - 2), fill=(242, 245, 248))
            draw.rectangle((gx, gy - 20, gx + gw, gy - 2), outline=(168, 178, 192))
            draw.text((gx + gw // 2, gy - 11), self.base._truncate(draw, ent["loc_label"] or "", self.base.font(9, False), gw - 6),
                      font=self.base.font(9, False), fill=(36, 48, 68), anchor="mm")
            selected = False
            if (prompt is not None and ent["opt_index"] is not None
                    and (prompt.multi or prompt.kind == "unselect")):
                selected = ent["opt_index"] in prompt.selected
            self.base.paste_card(img, draw, gx, gy, gw, gh, code if code else None,
                                 face_up=(code is not None and not ent["hidden"]), position=0x1,
                                 name_strip=True, atk_strip=False,
                                 border=(40, 70, 100))
            if selected:
                self._frame_rect(img, draw, gx - 2, gy - 2, gw + 4, gh + 4, C_GOLD, 3)
                d2 = ImageDraw.Draw(img, "RGBA")
                d2.rounded_rectangle((gx + gw - 28, gy + 4, gx + gw - 4, gy + 28), radius=6,
                                     fill=(84, 62, 18), outline=C_GOLD, width=2)
                d2.text((gx + gw - 16, gy + 16), "✓", font=self.base.font(13, True),
                        fill=(255, 240, 190), anchor="mm")
            if not code:
                draw.rectangle((gx + 6, gy + gh - 24, gx + gw - 6, gy + gh - 6), fill=(4, 10, 18, 220))
                draw.text((gx + gw // 2, gy + gh - 15),
                          self.base._truncate(draw, ent["label"], self.base.font(8, False), gw - 14),
                          font=self.base.font(8, False), fill=(210, 222, 238), anchor="mm")
            rect = {"x1": gx, "y1": gy, "x2": gx + gw, "y2": gy + gh}
            # unique hover key per overlay cell (view-mode entries have no option index)
            gkey = ("ov:%s" % ent["opt_index"]) if ent["opt_index"] is not None else (
                "ov:v%d" % (self.sel_page * GRID_PAGE + j))
            grid_regions.append({"x1": gx, "y1": gy, "x2": gx + gw, "y2": gy + gh, "key": gkey,
                                 "code": code, "hidden": bool(ent["hidden"]), "title": ent["label"],
                                 "ctrl": ent.get("ctrl"), "loc": ent.get("loc"), "seq": ent.get("seq"),
                                 "stack": False})
            if ent["opt_index"] is not None:
                hotspots.append({**rect, "kind": "option", "button": 0,
                                 "action": {"type": "option", "index": ent["opt_index"]},
                                 "label": ent["label"], "enabled": True, "selected": selected})
                meta.setdefault("options", []).append({"index": ent["opt_index"], "label": ent["label"],
                                                       "selected": selected, "button": "option"})
        self.hover_regions = grid_regions
        self._overlay_default_left = grid_regions[0] if grid_regions else None
        # paging
        by = py1 - 44
        if pages > 1:
            self._button(img, draw, px0 + 150, by, 92, 28, "上一页",
                         {"type": "selector_page", "delta": -1}, enabled=self.sel_page > 0,
                         hotspots=hotspots, meta=meta)
            self._button(img, draw, px0 + 252, by, 92, 28, "下一页",
                         {"type": "selector_page", "delta": 1}, enabled=self.sel_page + 1 < pages,
                         hotspots=hotspots, meta=meta)
        # actions: confirm/cancel from prompt.actions, or close for view / own pickers
        acts = []
        if mode == "view":
            acts.append({"label": "关闭", "action": {"type": "close_overlay"}, "enabled": True})
        elif overlay.get("derived") and prompt is not None:
            for act in prompt.actions:
                a = {"type": {"confirm": "confirm", "cancel": "cancel"}.get(act.get("action"), act.get("action"))}
                if act.get("response") is not None:
                    a["response"] = act["response"]
                acts.append({"label": act.get("label", ""), "action": a,
                             "enabled": bool(act.get("enabled", True))})
            if getattr(prompt, "cancelable", False) and not any(
                    a["action"].get("type") == "cancel" for a in acts):
                acts.append({"label": "取消", "action": {"type": "cancel", "response": ("int", -1)},
                             "enabled": True})
        else:
            acts.append({"label": "返回", "action": {"type": "close_overlay"}, "enabled": True})
        ax = px1 - 18
        for act in acts:
            aw = 110
            ax -= aw + 8
            self._button(img, draw, ax, by, aw, 30, act["label"], act["action"],
                         enabled=act["enabled"], hotspots=hotspots, meta=meta,
                         kind="action", hover=self._pointer_in({"x1": ax, "y1": by, "x2": ax + aw, "y2": by + 30}))
        # clicking the dim backdrop closes the view overlay only
        if mode == "view":
            hotspots.insert(0, {"x1": 0, "y1": 0, "x2": W, "y2": H, "kind": "backdrop", "button": 0,
                                "action": {"type": "close_overlay"}, "label": "关闭", "enabled": True})
        self._draw_banner(img, draw, prompt, state, db, snap) if False else None

    def _loc_label(self, d):
        if not d or len(d) < 3:
            return ""
        ctrl, loc, seq = int(d[0]), int(d[1]), int(d[2])
        if loc == LOCATION_HAND:
            return "手牌[%d]" % (seq + 1)
        if loc == LOCATION_DECK:
            return "卡组[%d]" % (seq + 1)
        if loc == LOCATION_EXTRA:
            return "额外卡组[%d]" % (seq + 1)
        if loc == LOCATION_GRAVE:
            return "墓地[%d]" % (seq + 1) if ctrl == self.human else "对手墓地"
        if loc == LOCATION_REMOVED:
            return "除外[%d]" % (seq + 1) if ctrl == self.human else "对手除外"
        if loc == LOCATION_MZONE:
            return "怪兽区"
        if loc == LOCATION_SZONE:
            return "魔陷区"
        return ""

    def _draw_modal(self, img, draw, state, db, prompt, hotspots, meta):
        dim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        dd = ImageDraw.Draw(dim)
        dd.rectangle((310, 34, W, H), fill=(2, 6, 12, 150))
        img.paste(Image.alpha_composite(img.convert("RGBA"), dim).convert("RGB"))
        draw = ImageDraw.Draw(img, "RGBA")
        opts = prompt.options or []
        buttons = []
        for i, opt in enumerate(opts):
            buttons.append({"label": opt.get("label", ""), "action": {"type": "option", "index": i},
                            "enabled": True})
        for act in prompt.actions:
            if act.get("action") == "cancel":
                a = {"type": "cancel"}
                if act.get("response") is not None:
                    a["response"] = act["response"]
                buttons.append({"label": act.get("label", "取消"), "action": a,
                                "enabled": bool(act.get("enabled", True))})
        # title / text
        title = prompt.title or "请选择"
        text = prompt.text or ""
        if prompt.kind == "position":
            title = "请选择表示形式"
        elif prompt.kind in ("yesno", "effectyn"):
            title = prompt.title or "请选择"
        # panel size
        n = len(buttons)
        btn_w, btn_h, gap, bh = 130, 32, 14, 14
        if prompt.kind in ("yesno", "effectyn", "position") and n <= 4:
            cols = min(n, 2) if n > 2 else n
            rows = (n + cols - 1) // cols
            bw = max(140, max((int(draw.textlength(b["label"], font=self.base.font(13, False))) + 36)
                              for b in buttons)) if buttons else 140
            bw = min(280, bw)
            grid_w = cols * bw + (cols - 1) * gap
            grid_h = rows * btn_h + (rows - 1) * 8
            pw = max(420, grid_w + 70)
            ph = 78 + 44 + grid_h + 26
            px = 640 - pw // 2
            py = max(150, 250 - ph // 2)
            draw.rounded_rectangle((px, py, px + pw, py + ph), radius=10, fill=(232, 236, 242, 250),
                                   outline=(120, 136, 160), width=2)
            draw.rectangle((px + 1, py + 1, px + pw - 1, py + 30), fill=(30, 44, 74))
            draw.text((px + 14, py + 8), title, font=self.base.font(14, True), fill=(240, 246, 255))
            ty = py + 42
            for line in self.base.wrap(draw, text, self.base.font(12, False), pw - 44, 4):
                draw.text((px + 22, ty), line, font=self.base.font(12, False), fill=(24, 36, 54))
                ty += 18
            gx0 = px + (pw - grid_w) // 2
            gy0 = py + 78 + 44
            for k, b in enumerate(buttons):
                r, c = divmod(k, cols)
                bx = gx0 + c * (bw + gap)
                by = gy0 + r * (btn_h + 8)
                rect = {"x1": bx, "y1": by, "x2": bx + bw, "y2": by + btn_h}
                hover = self._pointer_in(rect)
                draw.rounded_rectangle((bx, by, bx + bw, by + btn_h), radius=7,
                                       fill=(44, 88, 130) if hover else (24, 58, 92),
                                       outline=(120, 176, 232), width=1)
                f = self.base.font(13, False)
                txt = self.base._truncate(draw, b["label"], f, bw - 16)
                draw.text((bx + (bw - draw.textlength(txt, font=f)) / 2, by + 8), txt, font=f,
                          fill=(240, 246, 255))
                if b["enabled"]:
                    hotspots.append({**rect, "kind": "option", "button": 0, "action": b["action"],
                                     "label": b["label"], "enabled": True})
                    meta.setdefault("options", []).append({"label": b["label"], "button": "option"})
        else:
            # option list: vertical buttons, 2 columns if many
            maxw = max([int(draw.textlength(b["label"], font=self.base.font(12, False))) for b in buttons] or [200])
            bw = int(min(560, max(260, maxw + 44)))
            cols = 2 if n > 6 else 1
            rows = (n + cols - 1) // cols
            pw = cols * bw + (cols - 1) * 16 + 56
            ph = 80 + 30 + rows * 38 + 22
            px = max(320, 640 - pw // 2)
            py = max(110, 360 - ph // 2)
            draw.rounded_rectangle((px, py, px + pw, py + ph), radius=10, fill=(232, 236, 242, 250),
                                   outline=(120, 136, 160), width=2)
            draw.rectangle((px + 1, py + 1, px + pw - 1, py + 30), fill=(30, 44, 74))
            draw.text((px + 14, py + 8), title, font=self.base.font(14, True), fill=(240, 246, 255))
            ty = py + 40
            for line in self.base.wrap(draw, text, self.base.font(11, False), pw - 44, 2):
                draw.text((px + 22, ty), line, font=self.base.font(11, False), fill=(24, 36, 54))
                ty += 16
            gy0 = py + 78
            for k, b in enumerate(buttons):
                c, r = divmod(k, rows)
                bx = px + 28 + c * (bw + 16)
                by = gy0 + r * 38
                rect = {"x1": bx, "y1": by, "x2": bx + bw, "y2": by + 32}
                hover = self._pointer_in(rect)
                draw.rounded_rectangle((bx, by, bx + bw, by + 32), radius=7,
                                       fill=(44, 88, 130) if hover else (24, 58, 92),
                                       outline=(120, 176, 232), width=1)
                f = self.base.font(12, False)
                txt = self.base._truncate(draw, b["label"], f, bw - 20)
                draw.text((bx + 12, by + 8), txt, font=f, fill=(240, 246, 255))
                if b["enabled"]:
                    hotspots.append({**rect, "kind": "option", "button": 0, "action": b["action"],
                                     "label": b["label"], "enabled": True})
                    meta.setdefault("options", []).append({"label": b["label"], "button": "option"})

    def _draw_chain_confirm(self, img, draw, state, db, prompt, cc, hotspots, meta):
        """YGOPro2-style chain confirmation: '[card]的效果发动 / 是否要进行连锁？  是 / 否'."""
        dim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        dd = ImageDraw.Draw(dim)
        dd.rectangle((310, 34, W, H), fill=(2, 6, 12, 150))
        img.paste(Image.alpha_composite(img.convert("RGBA"), dim).convert("RGB"))
        draw = ImageDraw.Draw(img, "RGBA")
        name = cc.get("name") or "卡片"
        text = cc.get("text") or ("[%s]的效果发动\n是否要进行连锁？" % name)
        pw, ph = 440, 176
        px, py = 640 - pw // 2, 230
        draw.rounded_rectangle((px, py, px + pw, py + ph), radius=6, fill=(226, 230, 236, 252),
                               outline=(120, 136, 160), width=2)
        draw.rectangle((px + 1, py + 1, px + pw - 1, py + 28), fill=(30, 44, 74))
        draw.text((px + 12, py + 7), "请选择", font=self.base.font(13, True), fill=(240, 246, 255))
        ty = py + 42
        for line in text.split("\n"):
            draw.text((px + 22, ty), line, font=self.base.font(13, False), fill=(24, 36, 54))
            ty += 20
        bw, bh = 96, 30
        y = py + ph - bh - 22
        # 是 / 否
        bx = px + pw // 2 - bw - 14
        rect_yes = {"x1": bx, "y1": y, "x2": bx + bw, "y2": y + bh}
        draw.rounded_rectangle((bx, y, bx + bw, y + bh), radius=7,
                               fill=(52, 100, 150) if self._pointer_in(rect_yes) else (30, 68, 106),
                               outline=(120, 176, 232), width=1)
        draw.text((bx + bw // 2, y + 9), "是", font=self.base.font(13, True),
                  fill=(240, 246, 255), anchor="ma")
        hotspots.append({**rect_yes, "kind": "option", "button": 0,
                         "action": {"type": "option", "index": int(cc.get("index", 0))},
                         "label": "是", "enabled": True})
        meta.setdefault("options", []).append({"label": "是", "button": "option"})
        bx2 = px + pw // 2 + 14
        rect_no = {"x1": bx2, "y1": y, "x2": bx2 + bw, "y2": y + bh}
        draw.rounded_rectangle((bx2, y, bx2 + bw, y + bh), radius=7,
                               fill=(52, 100, 150) if self._pointer_in(rect_no) else (30, 68, 106),
                               outline=(120, 176, 232), width=1)
        draw.text((bx2 + bw // 2, y + 9), "否", font=self.base.font(13, True),
                  fill=(240, 246, 255), anchor="ma")
        # "否" must decline the chain (non-forced only: submit ("int", -1)), not merely close
        # the modal.  This modal is never shown for forced chains (they go straight to option).
        cancel = self._cancel_action(prompt)
        hotspots.append({**rect_no, "kind": "action", "button": 0,
                         "action": cancel if cancel is not None else {"type": "close_chain_confirm"},
                         "label": "否", "enabled": True})
        meta.setdefault("options", []).append({"label": "否", "button": "action"})

    def _draw_actions(self, img, draw, prompt, hotspots, meta, overlay_active=False):
        """Small field/global buttons: BP/EP/shuffle, battle phase end, confirm/cancel, chain cancel."""
        acts = []
        for act in prompt.actions:
            kind = act.get("action")
            if kind == "cancel":
                # "取消操作" lives on the left panel (task-20 decision 3)
                continue
            if kind == "submit" and act.get("label") == "洗牌":
                # "洗切手牌" lives on the left panel (task-20 decision 3)
                continue
            if kind == "confirm":
                a = {"type": "confirm"}
            else:
                a = {"type": "submit"}
                if act.get("response") is not None:
                    a["response"] = act["response"]
            acts.append({"label": act.get("label", ""), "action": a, "enabled": bool(act.get("enabled", True))})
        if overlay_active:
            # selector overlay carries its own confirm/cancel
            return
        if not acts:
            return
        # task-24: phase/global buttons in the 180px right bar, above the log panel
        x, y, w, h = RIGHT_X + 20, 224, RIGHT_W - 40, 28
        for act in acts:
            rect = {"x1": x, "y1": y, "x2": x + w, "y2": y + h}
            hover = self._pointer_in(rect)
            self._button(img, draw, x, y, w, h, act["label"], act["action"], enabled=act["enabled"],
                         hotspots=hotspots, meta=meta, kind="action", hover=hover, fsize=11)
            y += h + 4

    def _draw_left_buttons(self, img, draw, prompt, hotspots, meta):
        """Left-panel-only global buttons per task-20 decision 3: 洗切手牌 / 取消操作.

        No fake buttons (no surrender / timing checkboxes that the protocol cannot honour).
        """
        if prompt is None:
            return
        label = action = None
        for act in prompt.actions:
            if act.get("action") == "cancel":
                action = {"type": "cancel"}
                if act.get("response") is not None:
                    action["response"] = act["response"]
                label = "取消操作"
                break
        if label is None:
            for act in prompt.actions:
                if act.get("action") == "submit" and act.get("label") == "洗牌":
                    label = "洗切手牌"
                    action = {"type": "submit", "response": act.get("response")}
                    break
        if label is None:
            return
        x, y, w, h = LEFT_X + LEFT_W - 88, LEFT_Y + 5, 78, 18
        self._button(img, draw, x, y, w, h, label, action, enabled=True, hotspots=hotspots,
                     meta=meta, kind="action", fsize=11,
                     hover=self._pointer_in({"x1": x, "y1": y, "x2": x + w, "y2": y + h}))

    def _draw_place(self, img, draw, state, snap, prompt, hotspots, meta):
        pl = prompt.place or {}
        flag, player = pl.get("flag", 0), pl.get("player", self.human)
        selected = set(tuple(t) for t in prompt.selected_places)
        slots = {}
        for owner in (0, 1):
            for loc, rng in ((LOCATION_MZONE, 7), (LOCATION_SZONE, 8)):
                for seq in range(rng):
                    bit = seq + (0 if owner == player else 16) + (0 if loc == LOCATION_MZONE else 8)
                    if flag & (1 << bit):
                        continue
                    if loc == LOCATION_MZONE and seq >= 5:
                        # physical EX cell (0/1 in viewer space) so p0 seq5 / p1 seq6 dedupe;
                        # prefer the placing player's own entry if both map to the same cell.
                        ex_i = (seq - 5) if owner == self.human else (1 - (seq - 5))
                        vkey = ("extra", ex_i)
                        if vkey in slots and slots[vkey][0] != player and owner == player:
                            slots[vkey] = (owner, loc, seq, vkey)
                        elif vkey not in slots:
                            slots[vkey] = (owner, loc, seq, vkey)
                    else:
                        slots[("zone", owner, loc, seq)] = (owner, loc, seq, ("zone", owner, loc, seq))
        for (owner, loc, seq) in selected:
            if loc == LOCATION_MZONE and seq >= 5:
                ex_i = (seq - 5) if owner == self.human else (1 - (seq - 5))
                vkey = ("extra", ex_i)
            else:
                vkey = ("zone", owner, loc, seq)
            slots[vkey] = (owner, loc, seq, vkey)
        meta["place"] = {"count": pl.get("count"), "selected": len(selected)}
        for owner, loc, seq, vkey in slots.values():
            if vkey[0] == "extra":
                x = EXTRA_ZONE_X[vkey[1]]
                y = ROW_EXTRA
            else:
                own_place = (owner == self.human)
                x = COL_X0 + (seq if own_place else (4 - seq)) * COL_PITCH
                y = (ROW_MY_MON if own_place else ROW_OPP_MON) if loc == LOCATION_MZONE else (
                    ROW_MY_SPELL if own_place else ROW_OPP_SPELL)
            sel = (owner, loc, seq) in selected
            rect = {"x1": x, "y1": y, "x2": x + CARD_W, "y2": y + CARD_H}
            hover = self._pointer_in(rect)
            col = C_GOLD if sel else ((140, 220, 255) if hover else C_ACCENT)
            # glow fill + bright blue frame like YGOPro2's placement highlight
            d2 = ImageDraw.Draw(img, "RGBA")
            d2.rectangle((x + 1, y + 1, x + CARD_W - 1, y + CARD_H - 1), fill=(24, 96, 180, 110))
            draw.rounded_rectangle((x - 2, y - 2, x + CARD_W + 1, y + CARD_H + 1), radius=6,
                                   outline=col, width=3)
            draw.text((x + CARD_W // 2, y + CARD_H // 2 - 6), "★" if sel else "+",
                      font=self.base.font(22, True), fill=col, anchor="mm")
            draw.text((x + CARD_W // 2, y + CARD_H // 2 + 18), "已选" if sel else "放置",
                      font=self.base.font(10, True), fill=col, anchor="mm")
            hotspots.append({**rect, "kind": "place", "button": 0,
                             "action": {"type": "place", "owner": owner, "loc": loc, "seq": seq},
                             "label": "放置", "enabled": True, "selected": bool(sel)})
            meta.setdefault("buttons", []).append({"label": "放置", "kind": "place", "owner": owner,
                                                   "loc": loc, "seq": seq, **rect})

    # -- banner is drawn late so overlays don't hide the prompt ------------
    def render_banner(self, img, draw, state, db, prompt, snap):
        self._draw_banner(img, draw, prompt, state, db, snap)


def active_selected(prompt):
    try:
        return set(prompt.selected)
    except Exception:
        return set()
