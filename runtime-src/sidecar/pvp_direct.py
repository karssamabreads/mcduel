#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""PvP direct-UI adapter for host_pvp (task-22).

The renderer/state machine lives in pvp-dev's `render_direct.py`; this module
only adapts it to the PvP sidecar without copying any of its private layout
code.  Each seat gets its own `DirectUI` instance (state is per connection:
hover, attached menu, overlay, chain confirm, selector page), and the seat's
own `GameState(human=0/1)` + viewer snapshot + pending prompt are passed to
`DirectUI.render`, exactly like the single-player host.

Scope: the two SEATS use the direct UI; observers default to the existing
classic public view (`renderer.render` with the spectator GameState +
`public_snapshot`).  `host_pvp.py --observer-ui direct` opts into the public
DirectUI (`DirectUI(renderer, db, public=True)` + `render_public`), which
draws neutral PLAYER 0/1 labels, both hands as card backs only, no buttons /
hotspots / rematch, and exposes public regions for MOVE hover (hidden entries
carry code=None).

Only public API used from render_direct:
  DirectUI(renderer, db[, public=True]), render(state, db, prompt, inspect_code, final),
  render_public(state, db, final), on_new_prompt(prompt), on_move(x, y),
  apply(action, prompt), open_view(zone, codes, title), reset(), hover_label().
"""
from __future__ import annotations

import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)
DEPS = os.path.join(HERE, "_pydeps")
if DEPS not in sys.path:
    sys.path.insert(0, DEPS)

from render_direct import DirectUI  # noqa: E402  (pvp-dev public class; lazy-imported by host_pvp only for --ui direct)

# direct-only action types that are routed to DirectUI.apply(action, prompt).
# (option / confirm / cancel / submit / place / inspect / rematch reuse the
# classic host handlers; see host_pvp._handle_click.)
DIRECT_ACTIONS = (
    "card_click",
    "close_menu",
    "close_overlay",
    "selector_page",
    "open_selector",
    "chain_confirm",
    "close_chain_confirm",
)

# location ids (duplicated here to keep the adapter independent of engine imports)
LOCATION_EXTRA = 0x40
LOCATION_GRAVE = 0x10
LOCATION_REMOVED = 0x20


def zone_codes(engine, state, zone):
    """Card codes for a '查看列表' zone; None if the zone is not listable.

    Mirrors single-player host._zone_codes privacy rules: extra deck only the
    viewer's own; grave/removed public for both players; deck is never listed
    (order hidden) and the opponent's extra deck is never listed.  Counts come
    from this seat's own viewer snapshot, so a seat can never ask for a hidden
    pile through this path.  Only called for a seat click (observers are
    read-only and their CLICKs never reach here).
    """
    if engine is None or state is None:
        return None
    human = int(getattr(state, "human", 0))
    mapping = {
        "extra": (human, LOCATION_EXTRA, 4),
        "grave": (human, LOCATION_GRAVE, 2),
        "removed": (human, LOCATION_REMOVED, 3),
        "opp_grave": (1 - human, LOCATION_GRAVE, 2),
        "opp_removed": (1 - human, LOCATION_REMOVED, 3),
    }
    if zone not in mapping:
        return None
    pi, loc, idx = mapping[zone]
    snap = state.snapshot
    try:
        n = int(snap["players"][pi]["counts"][idx])
    except Exception:
        try:
            snap = engine.snapshot() or {}
            n = int(snap["players"][pi]["counts"][idx])
        except Exception:
            return None
    out = []
    for seq in range(n):
        try:
            code = engine.query_code(pi, loc, seq)
        except Exception:
            code = None
        if code:
            out.append(code)
    return out


class SeatDirect:
    """One seat's private DirectUI (hover/menu/overlay/selector state).

    Wraps the public DirectUI API only.  `render()` passes the seat's own
    state (human = 0 or 1), its viewer snapshot and its *own* pending prompt,
    so hidden information and prompt/menu state are isolated per seat.
    """

    def __init__(self, renderer, db, viewer):
        self.ui = DirectUI(renderer, db)
        self.viewer = int(viewer)

    # -- lifecycle ---------------------------------------------------------
    def reset(self):
        self.ui.reset()

    def on_new_prompt(self, prompt):
        self.ui.on_new_prompt(prompt)

    # -- hover (MOVE) ------------------------------------------------------
    def on_move(self, x, y):
        return self.ui.on_move(int(x), int(y))

    def hover_label(self):
        return self.ui.hover_label()

    # -- direct actions ----------------------------------------------------
    def apply(self, action, prompt):
        return self.ui.apply(action, prompt)

    def open_view(self, zone, codes, title=None):
        self.ui.open_view(zone, codes, title)

    def render(self, state, db, prompt=None, inspect_code=None, final=False):
        return self.ui.render(state, db, prompt=prompt, inspect_code=inspect_code, final=final)


class PublicObserver:
    """Read-only observer wrapper around DirectUI(public=True).

    One instance per game (fresh state => no stale hover across rematches).
    `render()` calls `render_public`: neutral PLAYER 0/1 labels, both hands as
    card backs, no buttons/options/actions/hotspots/rematch; public cards are
    hoverable via `on_move` and hidden regions keep code=None.  Observer CLICKs
    are never routed here: host_pvp only feeds parsed MOVE lines and drains
    CLICKs.
    """

    def __init__(self, renderer, db):
        self.ui = DirectUI(renderer, db, public=True)
        self.db = db

    def on_move(self, x, y):
        return self.ui.on_move(int(x), int(y))

    def hover_label(self):
        return self.ui.hover_label()

    def render(self, state, final=False):
        return self.ui.render_public(state, self.db, final=final)
