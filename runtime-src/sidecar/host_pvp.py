#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""PvP sidecar (two human seats + read-only observers) on the local YGOPro2 core.

Protocol is unchanged from the mcduel mod:
    server -> client : [u32 BE length][PNG 1280x720]
    client -> server : "CLICK <x> <y> <button>\\n" (1280x720 source pixels)
    no handshake.  Role is fixed by connection order: the first two
    connections are seat0/seat1 and both must be connected before the duel
    starts; every further connection is a read-only *observer* (spectator),
    which may join before the first frame, mid-duel, at the final frame, or
    while the host waits for the next pair.  An observer is never promoted to
    a seat; observers may stay connected across games and rematches.

Each seat connection gets its own frame/perspective and its own prompt:
  * own hand visible, opponent hand always backs;
  * opponent face-down field / deck / extra / hand candidates are labelled
    generically and never inspected or shown in the detail panel;
  * opponent's hand codes are *not even queried into that viewer's snapshot*
    (`viewer_snapshot` strips them); public zones/GY/banished/chain are shared;
  * a click is applied only to the pending prompt of the connection it came
    from; other connections' clicks are ignored.

Observer connections only ever receive the shared public frame:
  * both hands are card backs / counts only (top and bottom);
  * `public_snapshot` clears *both* players' `hand_codes` before rendering;
    the observer view state never holds a hand code and an invariant asserts it;
  * public field / GY / banished / deck+extra counts / LP / phase / turn /
    chain are shown; face-down cards stay backs; no seat prompt, option list,
    button, inspect hotspot or "再来一局" appears on the public frame;
  * observer CLICKs are drained and logged, never mapped to any prompt;
  * observer GameState(human=-1) logs use PLAYER 0/1 and mask SET / face-down
    summon / face-down chain names for both players, so private hand card names
    do not leak through the event log either;
  * observer frames are rendered on the game-loop thread and handed to a
    sender thread, so a slow observer can never stall the seat loop, and an
    observer disconnect never affects the duel or rematch.

After a WIN both seat clients see their own final frame and can click "再来一局";
both must click for a new game on the same two connections.  Observers get a
neutral final frame (no rematch button) and follow the next game.  A seat
disconnect during a duel ends the game: the surviving seat gets an "对手已断开"
frame, both seat connections are closed, and observers get a neutral public
interruption frame; reconnect two clients to start again.

`--log-dir` (default: `prototype/mcduel-host/logs`) redirects *all* host
outputs (host log, per-seat/observer frames, hotspots side-channel, prompt
audit, observer audit, summary) so tests on other ports never overwrite the
live 45872 files.  The default preserves the old layout.

No Minecraft / JVM / ygomc code or data is used.  Single-player `host.py` is
unchanged and remains the default; run this file only for PvP.
"""

from __future__ import annotations

import argparse
import json
import os
import queue
import random
import socket
import struct
import sys
import threading
import time
import traceback

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)
DEPS = os.path.join(HERE, "_pydeps")
if DEPS not in sys.path:
    sys.path.insert(0, DEPS)

from engine import DuelEngine, DEFAULT_ROOT, EngineError  # noqa: E402
from game import CardDB, GameState, build_human_prompt  # noqa: E402
from host import HostLog, ClientConn, LOG_DIR  # noqa: E402
from render import Renderer  # noqa: E402
from cardpack import check_rule_pool, materialize_rules  # noqa: E402
import botcore  # noqa: E402
import ocg_protocol as proto  # noqa: E402

PVP_FRAME_DIR = os.path.join(LOG_DIR, "pvp_frames")
PVP_PROMPT_DIR = os.path.join(LOG_DIR, "pvp_prompts")


def viewer_snapshot(base, viewer):
    """Copy a base snapshot for one viewer; drop the opponent's hand codes.

    Zone/GY/banished/chain codes stay (public or masked by the renderer);
    the opponent's hand codes are removed so a perspective frame cannot
    accidentally draw/inspect them.  Prompt building for hidden candidates
    uses the same masking as single-player.
    """
    players = []
    for i, p in enumerate(base["players"]):
        q = dict(p)
        q["hand_codes"] = list(p.get("hand_codes", [])) if i == viewer else []
        players.append(q)
    return {"rule": base.get("rule", 5), "players": players, "chain": base.get("chain", [])}


def public_snapshot(base):
    """Copy a base snapshot for a read-only observer: *both* hands stripped.

    Only public information survives: LP, field occupancy/positions/codes
    (face-down cards are rendered as backs), GY/banished tops, deck/extra/hand
    counts and the chain.  Both `hand_codes` lists are empty, so a hand card's
    identity is never even present in the observer's state when it renders.
    """
    players = []
    for p in base["players"]:
        q = dict(p)
        q["hand_codes"] = []
        players.append(q)
    return {"rule": base.get("rule", 5), "players": players, "chain": base.get("chain", [])}


class Seat:
    def __init__(self, conn, viewer, log, save_frames=False, log_dir=None):
        self.conn = conn
        self.viewer = viewer
        self.log = log
        self.save_frames = save_frames
        self.state = GameState(human=viewer, bot=1 - viewer, pvp=True)
        self.pending = None
        self.inspect_code = None
        self.hotspots = []
        self.last_png = None
        self.frame_seq = 0
        self.last_sent = 0.0
        self.human_answers = 0
        self.auto_human = 0
        # task-22: per-seat direct UI adapter (None in classic mode).
        self.direct = None
        self.last_move_seq = 0
        self.hover_dirty = False
        self.last_hover_emit = 0.0
        self.meta_path = os.path.join(log_dir or LOG_DIR, "hotspots_%d.json" % viewer)
        self.last_frame_path = os.path.join(log_dir or LOG_DIR, "pvp_last_%d.png" % viewer)


class ObserverView:
    """Shared read-only public view of one game for all observers.

    Rendered on the game-loop thread (same thread as the seat frames) so the
    renderer's caches are never touched concurrently; only the finished PNG is
    handed to ObserverHub for sending.
    """

    def __init__(self, log, log_dir, frame_dir, audit_path, save_frames=False):
        self.log = log
        self.log_dir = log_dir
        self.frame_dir = frame_dir
        self.audit_path = audit_path
        self.save_frames = save_frames
        self.view_id = 0
        self.state = GameState(human=-1, bot=2, pvp=True)   # spectator public view
        self.hotspots = []
        self.last_png = None
        self.frame_seq = 0
        self.meta_path = os.path.join(log_dir, "hotspots_observer.json")
        self.last_frame_path = os.path.join(log_dir, "pvp_last_observer.png")
        # task-22 follow-up: optional public DirectUI (--observer-ui direct)
        self.direct = None
        self.hover_dirty = False
        self.last_hover_emit = 0.0


class ObserverConn:
    def __init__(self, conn):
        self.conn = conn
        self.sent_view = None
        self.sent_seq = -1
        self.ignored_logged = 0
        self.last_move_seq = 0


class ObserverHub:
    """Send the latest public frame to all observer connections.

    The game loop only calls `publish` with an already-rendered PNG; the hub
    thread performs the socket sends, so a slow observer cannot stall seats.
    New observers immediately receive the latest published frame (loading /
    mid-duel public frame / final / waiting), which is what makes mid-duel
    joining work.  Observer CLICKs are drained and never applied.
    """

    def __init__(self, log):
        self.log = log
        self.cv = threading.Condition()
        self.observers = []
        self.latest = None          # (view_id, seq, png)
        self.closed = False
        self.thread = threading.Thread(target=self._run, name="pvp-observer-sender", daemon=True)
        self.thread.start()

    def add(self, conn, addr=None):
        o = ObserverConn(conn)
        with self.cv:
            dead = [x for x in self.observers if not x.conn.alive]
            if dead:
                self.observers = [x for x in self.observers if x.conn.alive]
                self.log("PvP observer disconnected: %d left" % len(self.observers))
            self.observers.append(o)
            n = len(self.observers)
            self.cv.notify_all()
        self.log("PvP observer connected: %s (observers=%d; read-only public view)" % (addr, n))
        return o

    def count(self):
        with self.cv:
            return sum(1 for o in self.observers if o.conn.alive)

    def publish(self, view_id, seq, png):
        with self.cv:
            self.latest = (view_id, seq, png)
            self.cv.notify_all()

    def drain_clicks(self):
        """Observer CLICKs are never mapped to any prompt; drain + log a few."""
        with self.cv:
            obs = list(self.observers)
        for o in obs:
            try:
                while True:
                    line = o.conn.clicks.get_nowait()
                    if o.ignored_logged < 3:
                        o.ignored_logged += 1
                        self.log("observer CLICK ignored: %r" % line[:80])
            except queue.Empty:
                pass

    def poll_moves(self):
        """Latest MOVE from any observer since the last poll (None if unchanged).

        Observers only ever drive the shared public hover (read-only); their
        MOVE lines never reach a seat, never enter the click queue and never
        submit/advance the duel.  A MOVE is polled regardless of which observer
        sent it; the latest observed position wins (public view is shared).
        """
        with self.cv:
            obs = list(self.observers)
        last = None
        for o in obs:
            try:
                seq, mv = o.conn.latest_move()
            except Exception:
                continue
            if seq != o.last_move_seq:
                o.last_move_seq = seq
                if mv is not None:
                    last = mv
        return last

    def _pending_targets_locked(self):
        if self.latest is None:
            return []
        return [o for o in self.observers if o.conn.alive and (
            o.sent_view != self.latest[0] or o.sent_seq != self.latest[1])]

    def _run(self):
        while True:
            with self.cv:
                while not self.closed:
                    if self._pending_targets_locked():
                        break
                    self.cv.wait(timeout=0.5)
                if self.closed:
                    return
                latest = self.latest
                todo = self._pending_targets_locked()
            for o in todo:
                if o.conn.send_png(latest[2]):
                    o.sent_view, o.sent_seq = latest[0], latest[1]
            with self.cv:
                dead = [o for o in self.observers if not o.conn.alive]
                if dead:
                    self.observers = [o for o in self.observers if o.conn.alive]
                    self.log("PvP observer disconnected: %d left" % len(self.observers))

    def close(self):
        with self.cv:
            self.closed = True
            obs = list(self.observers)
            self.observers = []
            self.cv.notify_all()
        for o in obs:
            try:
                o.conn.close()
            except Exception:
                pass


class PvPHost:
    def __init__(self, args):
        self.args = args
        self.root = args.data_root
        # --log-dir redirects every output; default keeps the historical logs/
        self.log_dir = os.path.abspath(args.log_dir) if getattr(args, "log_dir", None) else LOG_DIR
        self.frame_dir = os.path.join(self.log_dir, "pvp_frames")
        self.prompt_dir = os.path.join(self.log_dir, "pvp_prompts")
        os.makedirs(self.log_dir, exist_ok=True)
        os.makedirs(self.frame_dir, exist_ok=True)
        os.makedirs(self.prompt_dir, exist_ok=True)
        stamp = time.strftime("%Y%m%d_%H%M%S")
        self.run_stamp = stamp
        self.audit_path = os.path.join(self.log_dir, "observer_audit_%s.jsonl" % stamp)
        self.log = HostLog(os.path.join(self.log_dir, "pvp_host_%s.log" % stamp))
        cards_dir = getattr(args, "cards_dir", None)
        self.rule_materialize = materialize_rules(cards_dir, self.root, log=self.log)
        if not self.rule_materialize.get("enabled"):
            self.log("card pool: materialize skipped (legacy: no --cards-dir)")
        elif not self.rule_materialize.get("ok"):
            self.log("card pool: MATERIALIZE BLOCKED missing_cdb_packs=%s missing_cdb_rows=%s missing_texts=%s errors=%s" % (
                self.rule_materialize.get("missing_cdb_packs", []),
                self.rule_materialize.get("missing_cdb_rows", [])[:40],
                self.rule_materialize.get("missing_cdb_texts", [])[:40],
                self.rule_materialize.get("errors", [])[:6]))
        self.db_error = None
        self.db = None
        try:
            self.db = CardDB(self.root)
        except Exception as exc:
            self.db_error = repr(exc)
            self.log("card pool: CardDB load failed after materialize: %r" % (exc,))
        self.renderer = Renderer(self.root, cards_dir=cards_dir)
        self.rule_gate = check_rule_pool(
            self.root, [getattr(args, "deck0", "Blue Eyes"), getattr(args, "deck1", "Shaddoll")],
            cards_dir)
        if self.rule_gate.get("enabled"):
            if not self.rule_materialize.get("ok"):
                self.rule_gate["ok"] = False
                self.rule_gate["message"] = self.rule_materialize.get("message") or (
                    "卡包缺少规则数据（cdb/script），请用新版编辑器重导")
                self.rule_gate["materialize_error"] = True
            if self.db_error:
                self.rule_gate["ok"] = False
                self.rule_gate["message"] = (
                    "规则数据加载失败（cdb）：%s\n请检查卡包 cdb/重启。" % self.db_error)
                self.rule_gate["db_error"] = self.db_error
            self.log("rule gate: cards_dir=%s allowed=%d decks=%s ok=%s%s" % (
                self.rule_gate.get("cards_dir"), self.rule_gate.get("allowed_count"),
                [d.get("spec") for d in self.rule_gate.get("decks", [])],
                self.rule_gate.get("ok"),
                (" missing=" + " ".join(str(x) for x in self.rule_gate.get("missing_ids", [])))
                if self.rule_gate.get("missing_ids") else ""))
            if not self.rule_gate.get("ok"):
                self.log("rule gate: BLOCKED PvP duel; missing=%s deck_errors=%s materialize_ok=%s" % (
                    " ".join(str(x) for x in self.rule_gate.get("missing_ids", [])),
                    self.rule_gate.get("deck_errors", []), self.rule_materialize.get("ok")))
            else:
                self.log("rule gate: OK PvP allowed=%d decks=%s" % (
                    self.rule_gate.get("allowed_count"),
                    [d.get("spec") for d in self.rule_gate.get("decks", [])]))
        else:
            self.log("rule gate: disabled (no --cards-dir; legacy behavior, no card-pool gate)")
        self.games_played = 0
        self.game_started = 0.0
        # connection roles: pending seats + the active pair; everyone else is
        # an observer (see _accept_loop).  All lists are guarded by conn_lock.
        self.conn_lock = threading.Lock()
        self.pending_seats = []
        self.active_pair = None
        self.observers = None       # ObserverHub, created in serve_forever
        self._stop = threading.Event()
        self._obs_gen = 0
        self._obs_frame_total = 0   # observer frame seq stays unique across games
        self.obs_view = None
        # task-22: --ui direct gives each SEAT its own DirectUI; observers use
        # the classic read-only public frame by default.  --observer-ui direct
        # opts into pvp-dev's public DirectUI (render_public) for observers only.
        self.ui_mode = getattr(args, "ui", "classic")
        self.use_direct = (self.ui_mode == "direct")
        self.observer_ui = getattr(args, "observer_ui", "classic")
        self.use_observer_direct = (self.observer_ui == "direct")
        self._pvp_direct = None
        self.direct_renderer = None
        if self.use_direct or self.use_observer_direct:
            import pvp_direct
            self._pvp_direct = pvp_direct
            # render_direct.DirectUI repoints its base Renderer's card back to its
            # own asset (assets/card_back.png).  Direct seats / a direct public
            # observer therefore use a dedicated Renderer, so any classic frames
            # (classic seats, classic observer, loading) keep the classic
            # Renderer/card back untouched.
            self.direct_renderer = Renderer(self.root, cards_dir=cards_dir)
        self.log("PvP sidecar starting: root=%s deck0=%r deck1=%r port=%d log_dir=%s ui=%s observer_ui=%s" % (
            self.root, args.deck0, args.deck1, args.port, self.log_dir, self.ui_mode, self.observer_ui))
        # both classic and direct renderers get the same card-pack index; log once
        for line in self.renderer.card_packs.log_lines():
            self.log(line)

    # -- frame helpers -----------------------------------------------------
    def _encode(self, img):
        import io
        buf = io.BytesIO()
        img.save(buf, format="PNG", optimize=False)
        return buf.getvalue()

    def _write_meta(self, seat, meta, hotspots, status="", finished=False):
        data = {
            "seq": seat.frame_seq, "seat": seat.viewer, "kind": meta.get("kind"),
            "label": meta.get("label", ""), "options": meta.get("options", []),
            "actions": meta.get("actions", []), "buttons": meta.get("buttons", []),
            "hotspots": [
                {"x1": h["x1"], "y1": h["y1"], "x2": h["x2"], "y2": h["y2"],
                 "kind": h.get("kind"), "button": h.get("button", 0),
                 "label": h.get("label", ""), "action": h.get("action"),
                 "enabled": h.get("enabled", True), "selected": h.get("selected", False)}
                for h in hotspots],
            "status": status, "finished": finished,
            "seed": getattr(self, "current_seed", None),
            "game": getattr(self, "current_game", 0), "ts": time.time(),
        }
        if seat.direct is not None:
            # direct-UI side channel (same additive fields as single-player
            # host.py).  Classic seats/observer metadata stays byte-identical.
            data.update({
                "ui": "direct",
                "regions": meta.get("regions", []),
                "hover": meta.get("hover"),
                "menu": meta.get("menu"),
                "overlay": meta.get("overlay"),
                "chain_confirm": meta.get("chain_confirm"),
                "place": meta.get("place"),
            })
        try:
            path = seat.meta_path
            tmp = path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False)
            os.replace(tmp, path)
        except Exception as e:
            self.log("write meta seat%d failed: %r" % (seat.viewer, e))
        return data

    def _save_frame(self, seat, png, tag=""):
        try:
            with open(seat.last_frame_path, "wb") as f:
                f.write(png)
            if seat.save_frames:
                name = "seat%d_%05d%s.png" % (seat.viewer, seat.frame_seq, ("_" + tag) if tag else "")
                with open(os.path.join(self.frame_dir, name), "wb") as f:
                    f.write(png)
        except Exception as e:
            self.log("save frame seat%d failed: %r" % (seat.viewer, e))

    def _emit_loading(self, seat):
        img, hotspots, meta = self.renderer.loading("正在等待/准备双人对局…")
        seat.frame_seq += 1
        seat.hotspots = hotspots
        png = self._encode(img)
        seat.last_png = png
        meta["frame"] = seat.frame_seq
        self._write_meta(seat, meta, hotspots, status="loading", finished=False)
        self._save_frame(seat, png, "loading")
        seat.last_sent = time.time()
        seat.conn.send_png(png)

    def _refresh(self, engine, seats, view=None):
        base = engine.snapshot(hand_players=(0, 1))
        if base is None:
            raise EngineError("snapshot failed")
        for s in seats:
            s.state.snapshot = viewer_snapshot(base, s.viewer)
            other = 1 - s.viewer
            if s.state.snapshot["players"][other].get("hand_codes"):
                raise EngineError("hidden-info invariant violated: opponent hand codes in seat %d view" % s.viewer)
        if view is not None:
            # public view: both hand code lists are emptied; assert that no
            # hand code can reach the observer renderer/state
            view.state.snapshot = public_snapshot(base)
            for i, p in enumerate(view.state.snapshot["players"]):
                if p.get("hand_codes"):
                    raise EngineError("hidden-info invariant violated: hand codes in spectator view (player %d)" % i)
        return base

    # -- observer (public) frame helpers -----------------------------------
    def _new_observer_view(self):
        self._obs_gen += 1
        v = ObserverView(self.log, self.log_dir, self.frame_dir, self.audit_path,
                         self.args.save_frames)
        v.view_id = self._obs_gen
        # observer frame numbers are monotonic for the whole host run (unlike
        # per-game seat frames), so audit records and saved frames never clash
        # when observers follow a rematch into the next game
        v.frame_seq = self._obs_frame_total
        # fresh public DirectUI per game (task-22 --observer-ui direct): no stale
        # hover can leak across rematches.  Classic observers keep view.direct=None.
        if self.use_observer_direct:
            v.direct = self._pvp_direct.PublicObserver(self.direct_renderer, self.db)
        return v

    def _write_observer_meta(self, view, meta, status="", finished=False):
        snap = view.state.snapshot or {}
        players = snap.get("players", [])
        data = {
            "seq": view.frame_seq, "seat": -1, "viewer": -1, "role": "observer",
            "spectator": True, "mode": "public", "kind": meta.get("kind"),
            "label": meta.get("label", ""), "options": meta.get("options", []),
            "actions": meta.get("actions", []), "buttons": meta.get("buttons", []),
            "hotspots": [
                {"x1": h["x1"], "y1": h["y1"], "x2": h["x2"], "y2": h["y2"],
                 "kind": h.get("kind"), "button": h.get("button", 0),
                 "label": h.get("label", ""), "action": h.get("action"),
                 "enabled": h.get("enabled", True), "selected": h.get("selected", False)}
                for h in view.hotspots],
            "status": status, "finished": finished,
            "log": meta.get("log", []),
            "hand_counts": [p["counts"][1] for p in players],
            "hand_codes": [list(p.get("hand_codes") or []) for p in players],
            "seed": getattr(self, "current_seed", None),
            "game": getattr(self, "current_game", 0), "ts": time.time(),
        }
        if view.direct is not None:
            # task-22 follow-up: public direct observer side channel.  Additive
            # fields only (classic observer metadata stays byte-identical):
            # regions expose public cards for MOVE hover (hidden entries carry
            # code=None); nothing here contains a hand code or card name of a
            # hidden card.
            data.update({
                "ui": "direct",
                "regions": meta.get("regions", []),
                "hover": meta.get("hover"),
            })
        try:
            path = view.meta_path
            tmp = path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False)
            os.replace(tmp, path)
        except Exception as e:
            self.log("write observer meta failed: %r" % (e,))
        return data

    def _save_observer_frame(self, view, png, tag=""):
        try:
            with open(view.last_frame_path, "wb") as f:
                f.write(png)
            if view.save_frames:
                name = "observer_%05d%s.png" % (view.frame_seq, ("_" + tag) if tag else "")
                with open(os.path.join(view.frame_dir, name), "wb") as f:
                    f.write(png)
        except Exception as e:
            self.log("save observer frame failed: %r" % (e,))

    def _audit_observer(self, view, meta, status, finished):
        """Append one public-frame audit record (local debug evidence only)."""
        try:
            snap = view.state.snapshot or {}
            players = snap.get("players", [])
            rec = {
                "frame": view.frame_seq, "game": getattr(self, "current_game", 0),
                "kind": meta.get("kind"),
                "label": meta.get("label", ""), "status": status, "finished": finished,
                "hand_counts": [p["counts"][1] for p in players],
                "hand_codes": [list(p.get("hand_codes") or []) for p in players],
                "options": len(meta.get("options", [])),
                "actions": len(meta.get("actions", [])),
                "buttons": len(meta.get("buttons", [])),
                "hotspots": [h.get("kind") for h in view.hotspots],
                "log": list(view.state.logs)[-4:],
                "ts": time.time(),
            }
            if view.direct is not None:
                # public direct observer: additive audit fields for privacy/
                # hover verification.  Hidden regions keep code=None; no hand
                # code is ever present (hand_codes is [[],[]] at the top).
                rec.update({
                    "ui": "direct",
                    "hover": meta.get("hover"),
                    "regions": [
                        {"key": r.get("key"), "code": r.get("code"),
                         "hidden": bool(r.get("hidden")), "title": r.get("title", "")}
                        for r in meta.get("regions", [])
                    ],
                })
            with open(view.audit_path, "a", encoding="utf-8") as f:
                f.write(json.dumps(rec, ensure_ascii=False) + "\n")
        except Exception:
            pass

    def _publish_observer(self, view_id, seq, png):
        if self.observers is not None:
            self.observers.publish(view_id, seq, png)

    def _emit_loading_observer(self, view, text="观战中 · 对局即将开始…"):
        img, hotspots, meta = self.renderer.loading(text, spectator=True)
        view.frame_seq += 1
        self._obs_frame_total = view.frame_seq
        view.hotspots = []
        png = self._encode(img)
        view.last_png = png
        meta["frame"] = view.frame_seq
        self._write_observer_meta(view, meta, status="观战中 · 等待开局", finished=False)
        self._save_observer_frame(view, png, "loading")
        self._publish_observer(view.view_id, view.frame_seq, png)

    def _emit_observer(self, view, final=False):
        """Render + publish the public frame (called on the game-loop thread)."""
        for i, p in enumerate(view.state.snapshot["players"] if view.state.snapshot else []):
            if p.get("hand_codes"):
                raise EngineError("hidden-info invariant violated: hand codes in spectator view (player %d)" % i)
        finished = bool(final or view.state.finished)
        if view.direct is not None:
            # task-22 follow-up: public direct observer frame (neutral PLAYER 0/1,
            # both hands card backs, no buttons/hotspots/rematch, public-only hover).
            img, hotspots, meta = view.direct.render(view.state, final=finished)
        else:
            img, hotspots, meta = self.renderer.render(
                view.state, self.db, prompt=None, inspect_code=None,
                final=(final or view.state.finished))
        view.frame_seq += 1
        self._obs_frame_total = view.frame_seq
        view.hotspots = hotspots
        png = self._encode(img)
        view.last_png = png
        meta["frame"] = view.frame_seq
        status = view.state.status_line(self.db)
        self._write_observer_meta(view, meta, status=status, finished=finished)
        self._save_observer_frame(view, png, meta.get("kind") or "public")
        self._audit_observer(view, meta, status, finished)
        self._publish_observer(view.view_id, view.frame_seq, png)

    def _publish_waiting(self, text):
        """Public 'waiting for players' frame while no pair is active."""
        if self.observers is None:
            return
        self._obs_gen += 1
        img, hotspots, meta = self.renderer.loading(text, spectator=True)
        png = self._encode(img)
        data = {
            "seq": 0, "seat": -1, "viewer": -1, "role": "observer",
            "spectator": True, "mode": "public", "kind": "loading", "label": text,
            "options": [], "actions": [], "buttons": [], "hotspots": [],
            "status": "观战中 · 等待对局", "finished": False, "log": [],
            "hand_counts": [0, 0], "hand_codes": [[], []],
            "seed": None, "game": None, "ts": time.time(),
        }
        try:
            path = os.path.join(self.log_dir, "hotspots_observer.json")
            tmp = path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False)
            os.replace(tmp, path)
            with open(os.path.join(self.log_dir, "pvp_last_observer.png"), "wb") as f:
                f.write(png)
        except Exception as e:
            self.log("write waiting observer frame failed: %r" % (e,))
        self.observers.publish(self._obs_gen, 0, png)

    def _drain_observer_clicks(self):
        if self.observers is not None:
            self.observers.drain_clicks()

    def _mark_error(self, seats, error, view=None, observer_error="对局中断"):
        for s in seats:
            s.state.finished = True
            s.state.error = error
        if view is not None:
            view.state.finished = True
            view.state.error = observer_error

    def _emit_one(self, seat, final=False):
        if seat.direct is not None:
            # task-22: this seat's own DirectUI (human = seat.viewer, its own
            # viewer snapshot and its own pending prompt; state never shared)
            img, hotspots, meta = seat.direct.render(
                seat.state, self.db, prompt=seat.pending, inspect_code=seat.inspect_code,
                final=(final or seat.state.finished))
        else:
            img, hotspots, meta = self.renderer.render(
                seat.state, self.db, prompt=seat.pending, inspect_code=seat.inspect_code,
                final=(final or seat.state.finished))
        seat.frame_seq += 1
        seat.hotspots = hotspots
        png = self._encode(img)
        seat.last_png = png
        meta["frame"] = seat.frame_seq
        finished = bool(final or seat.state.finished)
        self._write_meta(seat, meta, hotspots, status=seat.state.status_line(self.db),
                         finished=finished)
        self._save_frame(seat, png, meta.get("kind") or "state")
        # prompt side-channel snapshot for hidden-info review (debug only)
        try:
            if seat.pending is not None and not finished:
                d = {"seat": seat.viewer, "frame": seat.frame_seq, "kind": meta.get("kind"),
                     "text": seat.pending.text,
                     "options": [{"label": o.get("label"), "selected": o.get("index") in seat.pending.selected}
                                 for o in seat.pending.options],
                     "actions": seat.pending.actions,
                     "hotspots": [{"kind": h.get("kind"), "label": h.get("label"),
                                   "action": h.get("action")} for h in hotspots]}
                with open(os.path.join(self.prompt_dir, "seat%d_%05d.json" % (
                        seat.viewer, seat.frame_seq)), "w", encoding="utf-8") as f:
                    json.dump(d, f, ensure_ascii=False, indent=2)
        except Exception:
            pass
        seat.last_sent = time.time()
        # any emitted frame already reflects the latest hover position
        seat.hover_dirty = False
        seat.last_hover_emit = seat.last_sent
        seat.conn.send_png(png)

    def _emit_all(self, seats, final=False, view=None):
        for s in seats:
            self._emit_one(s, final=final)
        if view is not None:
            self._emit_observer(view, final=final)

    # -- click handling ----------------------------------------------------
    def _hit(self, seat, x, y, button):
        for h in reversed(seat.hotspots):
            if h.get("button", 0) != button:
                continue
            if h["x1"] <= x < h["x2"] and h["y1"] <= y < h["y2"]:
                return h
        return None

    def _submit(self, seat, engine, prompt, response, label):
        engine.respond(response, label)
        self.last_query = prompt.msg if prompt else None
        self.last_response = response
        self.retry_streak = 0
        seat.pending = None
        seat.inspect_code = None
        seat.human_answers += 1
        self.log("SEAT%d HUMAN %-18s -> %s" % (
            seat.viewer, prompt.msg.get("name") if prompt and prompt.msg else "?", label))

    def _refresh_multi_state(self, pr):
        cnt = len(pr.selected)
        for act in pr.actions:
            if act.get("action") == "confirm":
                if pr.kind == "unselect":
                    # SELECT_UNSELECT_CARD: 0 selected may finish/cancel with ("int",-1)
                    act["enabled"] = ((cnt == 0 and (getattr(pr, "finishable", False) or pr.cancelable))
                                      or (pr.min <= cnt <= pr.max))
                else:
                    act["enabled"] = pr.min <= cnt <= pr.max
        if pr.kind == "card":
            pr.text = "选择卡片（最少 %d、最多 %d 张，已选 %d 张）。" % (pr.min, pr.max, cnt)
        elif pr.kind == "unselect":
            pr.text = "选择卡片（可选 %d-%d 张，已选 %d 张）。" % (pr.min, pr.max, cnt)
        else:
            pr.text = "选择解放的怪兽（最少 %d、最多 %d 只，已选 %d 只）。" % (pr.min, pr.max, cnt)

    def _handle_click(self, seat, engine, click, final=False):
        parts = click.split()
        if len(parts) < 4 or parts[0] != "CLICK":
            return "ignore"
        try:
            x, y, button = int(parts[1]), int(parts[2]), int(parts[3])
        except ValueError:
            return "ignore"
        h = self._hit(seat, x, y, button=1 if button == 1 else 0)
        if h is None:
            self.log("seat%d click (%d,%d,b=%d) missed (frame %d)" % (
                seat.viewer, x, y, button, seat.frame_seq))
            return "ignore"
        action = h.get("action") or {}
        atype = action.get("type")
        if atype == "rematch":
            return "rematch"
        if atype == "inspect":
            seat.inspect_code = action.get("code")
            return "changed"
        if button != 0 or seat.pending is None:
            return "ignore"
        pr = seat.pending
        # task-22: direct-UI actions from THIS seat's own connection only (the
        # observer connections never reach _handle_click; they only drain).
        if seat.direct is not None:
            if atype == "view_list":
                codes = self._pvp_direct.zone_codes(engine, seat.state, action.get("zone"))
                if codes is None:
                    self.log("seat%d view_list rejected for zone=%r" % (
                        seat.viewer, action.get("zone")))
                    return "ignore"
                seat.direct.open_view(action.get("zone"), codes,
                                      action.get("title") or "查看列表")
                self.log("seat%d view_list %s -> %d cards" % (
                    seat.viewer, action.get("zone"), len(codes)))
                return "changed"
            if atype in self._pvp_direct.DIRECT_ACTIONS:
                ok = seat.direct.apply(action, pr)
                self.log("seat%d direct %-13s %s -> %s" % (
                    seat.viewer, atype, action.get("key") or action.get("label") or "",
                    "changed" if ok else "ignore"))
                return "changed" if ok else "ignore"
        if atype == "page":
            pr.page += int(action.get("delta", 0))
            pr.clamp_page()
            return "changed"
        if atype == "option":
            oi = int(action.get("index", -1))
            if not (0 <= oi < len(pr.options)):
                return "ignore"
            if pr.multi:
                if oi in pr.selected:
                    pr.selected.remove(oi)
                else:
                    if len(pr.selected) >= pr.max:
                        return "ignore"
                    pr.selected.add(oi)
                self._refresh_multi_state(pr)
                return "changed"
            resp = pr.options[oi].get("response")
            if resp is None:
                return "ignore"
            self._submit(seat, engine, pr, resp, "opt#%d" % oi)
            return "submit"
        if atype == "confirm":
            if not pr.multi:
                return "ignore"
            cnt = len(pr.selected)
            if not (pr.min <= cnt <= pr.max):
                if not (cnt == 0 and pr.kind == "unselect"
                        and (getattr(pr, "finishable", False) or pr.cancelable)):
                    return "ignore"
            # SELECT_UNSELECT_CARD with nothing selected terminates via -1 (core accepts
            # -1 when finishable/cancelable); card/tribute keep the empty-selection \x00.
            if cnt == 0:
                resp = ("int", -1) if pr.kind == "unselect" else ("bytes", bytes([0]))
            else:
                resp = ("bytes", bytes([cnt] + sorted(pr.selected)))
            self._submit(seat, engine, pr, resp, "multi[%d]" % cnt)
            return "submit"
        if atype == "cancel":
            resp = action.get("response") or ("int", -1)
            self._submit(seat, engine, pr, resp, "cancel")
            return "submit"
        if atype == "submit":
            resp = action.get("response")
            if resp is None:
                return "ignore"
            self._submit(seat, engine, pr, resp, "action")
            return "submit"
        if atype == "place":
            if pr.kind != "place" or not pr.place:
                return "ignore"
            entry = (int(action["owner"]), int(action["loc"]), int(action["seq"]))
            if entry in pr.selected_places:
                pr.selected_places.remove(entry)
            else:
                pr.selected_places.append(entry)
            need = int(pr.place["count"])
            if need <= 1:
                if entry in pr.selected_places:
                    self._submit(seat, engine, pr,
                                 ("bytes", bytes([entry[0], entry[1], entry[2]])),
                                 "place(%d,%d,%d)" % entry)
                    return "submit"
                return "changed"
            if len(pr.selected_places) >= need:
                flat = bytearray()
                for e in pr.selected_places[:need]:
                    flat += bytes([e[0], e[1], e[2]])
                self._submit(seat, engine, pr, ("bytes", bytes(flat)), "place%d" % need)
                return "submit"
            return "changed"
        return "ignore"

    def _drain(self, seat):
        n = 0
        try:
            while True:
                line = seat.conn.clicks.get_nowait()
                n += 1
                if n <= 1:
                    self.log("seat%d ignore click while not waiting: %r" % (seat.viewer, line[:80]))
        except queue.Empty:
            pass

    # -- task-22 direct-UI hover routing -----------------------------------
    def _pump_moves(self, seats):
        """Consume each seat's own latest MOVE; never crosses seats.

        MOVE is latest-wins in ClientConn and never enters the click queue, so
        it can only change hover/menu rendering for THIS seat's DirectUI; it
        cannot submit a response.  Observer connections are not polled here
        (observers keep the classic public view in this first version and
        their MOVE lines are simply ignored).
        """
        if not self.use_direct:
            return
        for s in seats:
            if s.direct is None:
                continue
            seq, mv = s.conn.latest_move()
            if seq == s.last_move_seq:
                continue
            s.last_move_seq = seq
            if mv is None:
                continue
            if s.direct.on_move(mv[0], mv[1]):
                s.hover_dirty = True
                self.log("SEAT%d MOVE (%d,%d) hover=%s" % (
                    s.viewer, mv[0], mv[1], s.direct.hover_label()))

    def _flush_hover(self, seats, min_interval=0.045):
        """Re-render only the seat(s) whose hovered target actually changed.

        Throttled (~22 fps max per seat) and coalesced: a burst of MOVE lines
        only sets the latest hover state; the next flush renders it.  Hover
        rendering never refreshes/sends the other seat or the observer frame.
        """
        if not self.use_direct:
            return
        now = time.time()
        for s in seats:
            if not s.hover_dirty or s.direct is None or not s.conn.alive:
                continue
            if now - s.last_hover_emit < min_interval:
                continue
            s.hover_dirty = False
            s.last_hover_emit = now
            try:
                self._emit_one(s)
            except Exception as e:
                self.log("seat%d hover emit failed: %r" % (s.viewer, e))

    # -- task-22 follow-up: public-direct observer hover (MOVE) --------------
    def _pump_observer_moves(self, view):
        """Consume observer MOVE lines into the shared public DirectUI hover.

        Only runs with --observer-ui direct.  Observer MOVE never touches a
        seat, never enters the click queue and never advances the core; it
        only changes which *public* card (or masked pile) the observer hover
        describes.  Hidden regions exist only as code=None regions; hand backs
        are not regions at all, so hovering them yields no card info.
        """
        if view is None or view.direct is None or self.observers is None:
            return
        mv = self.observers.poll_moves()
        if mv is None:
            return
        if view.direct.on_move(mv[0], mv[1]):
            view.hover_dirty = True
            self.log("OBSERVER MOVE (%d,%d) hover=%s" % (
                mv[0], mv[1], view.direct.hover_label()))

    def _flush_observer_hover(self, view, min_interval=0.045):
        """Re-publish the public frame only when the observer hover changed.

        Throttled and coalesced like seat hover; it re-renders the shared public
        view (audit/save/publish) without refreshing game state or seats.
        """
        if view is None or view.direct is None or self.observers is None:
            return
        if not view.hover_dirty or self.observers.count() <= 0:
            return
        now = time.time()
        if now - view.last_hover_emit < min_interval:
            return
        view.hover_dirty = False
        view.last_hover_emit = now
        try:
            self._emit_observer(view)
        except Exception as e:
            self.log("observer hover emit failed: %r" % (e,))

    # -- one game on two existing connections -----------------------------
    def _play(self, conns, seed, game_index):
        self.current_seed = seed
        self.current_game = game_index
        self.retries = 0
        self.retry_streak = 0
        self.last_query = None
        self.last_response = None
        self.auto_calls = 0
        seats = [Seat(conns[0], 0, self.log, self.args.save_frames, self.log_dir),
                 Seat(conns[1], 1, self.log, self.args.save_frames, self.log_dir)]
        if self.use_direct:
            # one private DirectUI per seat per game (fresh instance => no
            # stale menu/overlay/hover can leak into a new game/rematch).
            # direct_renderer is separate from self.renderer so the observer's
            # classic public frames keep the classic card back.
            for s in seats:
                s.direct = self._pvp_direct.SeatDirect(self.direct_renderer, self.db, s.viewer)
        # one shared public view per game; observers keep their connection and
        # follow this game (rematch => a fresh public view on the same hub)
        view = self._new_observer_view()
        self.obs_view = view
        engine = None
        msg_counts = {}
        query_counts = {}
        steps = 0
        try:
            for s in seats:
                self._emit_loading(s)
            self._emit_loading_observer(view)
            if not all(s.conn.alive for s in seats):
                return "disconnect"
            engine = DuelEngine(self.root, self.args.deck0, self.args.deck1, seed,
                                self.log, human=0, bot=1)
            self._refresh(engine, seats, view=view)
            self._emit_all(seats, view=view)
            last_emit = time.time()
            idle = 0
            while True:
                # observer CLICKs are read and discarded; they never map to a prompt
                self._drain_observer_clicks()
                # task-22: MOVE only updates the owning seat's hover/menu view;
                # it never submits, never advances the core and never touches
                # the other seat / observer.  Classic mode is a no-op.
                self._pump_moves(seats)
                self._flush_hover(seats)
                # observer MOVE (only with --observer-ui direct) drives the
                # shared public hover; never seats/CLICKs/core.
                self._pump_observer_moves(view)
                self._flush_observer_hover(view)
                if not seats[0].conn.alive or not seats[1].conn.alive:
                    survivor = seats[0] if seats[0].conn.alive else (seats[1] if seats[1].conn.alive else None)
                    self.log("PvP: a client disconnected mid-duel")
                    self._mark_error(seats, "对手已断开；请两个客户端重新连接",
                                     view, "有玩家已断开；本局结束")
                    if survivor is not None:
                        try:
                            self._refresh(engine, seats, view=view)
                        except Exception:
                            pass
                        try:
                            self._emit_one(survivor, final=True)
                        except Exception:
                            pass
                    # observers get a neutral public interruption frame
                    try:
                        self._emit_observer(view, final=True)
                    except Exception:
                        pass
                    time.sleep(0.2)
                    return "disconnect"
                pending = [s for s in seats if s.pending is not None]
                if pending:
                    for s in seats:
                        if s.pending is None:
                            self._drain(s)
                    for s in pending:
                        try:
                            line = s.conn.clicks.get_nowait()
                        except queue.Empty:
                            continue
                        r = self._handle_click(s, engine, line)
                        if r == "changed":
                            self._refresh(engine, seats, view=view)
                            self._emit_all(seats, view=view)
                            last_emit = time.time()
                        elif r == "submit":
                            pass
                    if time.time() - last_emit > 0.9:
                        for s in seats:
                            if s.last_png is not None:
                                s.conn.send_png(s.last_png)
                        last_emit = time.time()
                    time.sleep(0.02)
                    continue

                did_work = False
                hit_prompt = False
                while True:
                    status, msgs = engine.process()
                    steps += 1
                    if not msgs:
                        idle += 1
                        if status & botcore.PROCESSOR_END:
                            self._mark_error(seats, "核心结束但没有 MSG_WIN", view)
                            break
                        if idle > 3000:
                            self._mark_error(seats, "process() 长时间没有消息（idle>3000）", view)
                            break
                        time.sleep(0.002)
                        break
                    idle = 0
                    did_work = True
                    for m in msgs:
                        msg_counts[m["name"]] = msg_counts.get(m["name"], 0) + 1
                        if m["type"] == proto.RETRY:
                            self.retries += 1
                            self.retry_streak += 1
                            self.log("RETRY #%d for %s" % (
                                self.retries, self.last_query.get("name") if self.last_query else "?"))
                            if self.retry_streak > 30 or self.last_query is None:
                                self._mark_error(seats, "RETRY storm / no last query", view)
                                break
                            try:
                                resp = engine.first_choice(self.last_query)
                            except botcore.UnsupportedQuery as e:
                                self._mark_error(seats, "RETRY 后无法重算: %s" % (e,), view)
                                break
                            engine.respond(resp, "RETRY")
                            self.last_response = resp
                            for s in seats:
                                s.state.add_log("应答被拒绝，已重算")
                            view.state.add_log("应答被拒绝，已重算")
                            continue
                        if proto.is_query(m):
                            query_counts[m["name"]] = query_counts.get(m["name"], 0) + 1
                            self.last_query = m
                            self._refresh(engine, seats, view=view)
                            p = m.get("player", 0)
                            pr = None
                            if p in (0, 1):
                                try:
                                    pr = build_human_prompt(m, seats[p].state, self.db, human=p)
                                except Exception as e:
                                    self.log("build prompt seat%d failed for %s: %r" % (p, m["name"], e))
                                    pr = None
                            if pr is not None:
                                seats[p].pending = pr
                                seats[p].inspect_code = None
                                if seats[p].direct is not None:
                                    # fresh prompt => clear that seat's old
                                    # menu/overlay/chain-confirm/hover-key
                                    seats[p].direct.on_new_prompt(pr)
                                self.log("prompt seat%d %-18s opts=%d multi=%s" % (
                                    p, m["name"], len(pr.options), pr.multi))
                                hit_prompt = True
                                break
                            try:
                                resp = engine.first_choice(m)
                            except botcore.UnsupportedQuery as e:
                                self._mark_error(seats, "未支持的询问 %s: %s" % (m["name"], e), view)
                                break
                            engine.respond(resp, "auto")
                            self.last_response = resp
                            self.auto_calls += 1
                            if p in (0, 1):
                                seats[p].auto_human += 1
                                if seats[p].auto_human <= 8:
                                    self.log("AUTO-HUMAN seat%d %s (first legal; %s)" % (
                                        p, m["name"], resp if isinstance(resp, tuple) else repr(resp)))
                        else:
                            for s in seats:
                                s.state.apply_message(m, self.db)
                            # spectator log: PLAYER n naming + masked SET/face-down
                            view.state.apply_message(m, self.db)
                    if hit_prompt or any(s.state.finished for s in seats):
                        break
                    if time.time() - last_emit > 0.18:
                        break
                if any(s.state.finished for s in seats):
                    break
                if any(s.pending is not None for s in seats):
                    self._refresh(engine, seats, view=view)
                    self._emit_all(seats, view=view)
                    last_emit = time.time()
                    continue
                if did_work or time.time() - last_emit > 0.35:
                    self._refresh(engine, seats, view=view)
                    self._emit_all(seats, view=view)
                    last_emit = time.time()
                else:
                    time.sleep(0.01)

            # finished (WIN or error)
            if any(s.state.error for s in seats) and not view.state.finished:
                # safety net: any seat error path also ends the public view
                view.state.finished = True
                view.state.error = "对局中断"
            try:
                self._refresh(engine, seats, view=view)
            except Exception:
                pass
            self._emit_all(seats, final=True, view=view)
            self.log("PvP RESULT: finished=%s error=%r winner=%s reason=%s steps=%d retries=%d "
                     "human=%s auto_human=%s" % (
                         all(s.state.finished for s in seats),
                         next((s.state.error for s in seats if s.state.error), None),
                         seats[0].state.winner, seats[0].state.reason, steps, self.retries,
                         [s.human_answers for s in seats], [s.auto_human for s in seats]))
            self.log("message counts: %s" % (dict(sorted(msg_counts.items())),))
            self.log("query counts: %s" % (dict(sorted(query_counts.items())),))
            self._write_summary(seats, seed, game_index, steps, msg_counts, query_counts)
            any_error = any(s.state.error for s in seats)
            if any_error:
                time.sleep(0.25)
                return "disconnect"
            # both-click rematch; either disconnect ends the pair.  Observers
            # only watch: they get the neutral final frame and then the next
            # game's public frames; their CLICKs are drained/ignored.
            ready = [False, False]
            last = time.time()
            while True:
                self._drain_observer_clicks()
                if not seats[0].conn.alive or not seats[1].conn.alive:
                    self.log("PvP: disconnect while waiting for rematch")
                    return "disconnect"
                for i, s in enumerate(seats):
                    if ready[i]:
                        continue
                    try:
                        line = s.conn.clicks.get_nowait()
                    except queue.Empty:
                        continue
                    r = self._handle_click(s, engine, line, final=True)
                    if r == "rematch":
                        ready[i] = True
                        self.log("seat%d ready for rematch" % i)
                    elif r == "changed":
                        self._emit_one(s, final=True)
                if all(ready):
                    return "rematch"
                if time.time() - last > 1.0:
                    for s in seats:
                        if s.last_png is not None:
                            s.conn.send_png(s.last_png)
                    last = time.time()
                time.sleep(0.02)
        except Exception as e:
            self.log("PvP EXCEPTION: %r\n%s" % (e, traceback.format_exc()))
            for s in seats:
                s.state.error = "%s: %s" % (type(e).__name__, e)
                s.state.finished = True
            view.state.error = "对局异常结束"
            view.state.finished = True
            try:
                self._refresh(engine, seats, view=view)
            except Exception:
                pass
            try:
                self._emit_all(seats, final=True, view=view)
            except Exception:
                pass
            time.sleep(0.2)
            return "disconnect"
        finally:
            if engine is not None:
                engine.end()

    def _write_summary(self, seats, seed, game_index, steps, msg_counts, query_counts):
        data = {
            "mode": "pvp", "seed": seed, "game": game_index,
            "finished": all(s.state.finished for s in seats),
            "error": next((s.state.error for s in seats if s.state.error), None),
            "winner": seats[0].state.winner, "reason": seats[0].state.reason,
            "steps": steps, "retries": self.retries,
            "human_answers": [s.human_answers for s in seats],
            "auto_human": [s.auto_human for s in seats],
            "message_counts": dict(msg_counts), "query_counts": dict(query_counts),
            "elapsed": round(time.time() - self.game_started, 2), "ts": time.time(),
        }
        try:
            with open(os.path.join(self.log_dir, "pvp_last_game.json"), "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False, indent=2)
        except Exception:
            pass

    # -- pair handling -----------------------------------------------------
    def _serve_pair(self, conn0, conn1):
        game_index = 0
        while conn0.alive and conn1.alive:
            if self.args.seed is not None:
                seed = (int(self.args.seed) + game_index) & 0xFFFFFFFF
            else:
                seed = random.SystemRandom().randrange(0, 0xFFFFFFFF)
            self.log("PvP game #%d seed=%d (seat0=%s, seat1=%s)" % (
                game_index, seed, self.args.deck0, self.args.deck1))
            result = self._play([conn0, conn1], seed, game_index)
            self.games_played += 1
            if result != "rematch":
                break
            game_index += 1
            self.game_started = time.time()
        self.log("PvP pair closed; games_played=%d" % self.games_played)

    # -- connection handling ----------------------------------------------
    def _prune_pending_locked(self):
        alive = [c for c in self.pending_seats if c.alive]
        if len(alive) != len(self.pending_seats):
            self.log("PvP waiting seat disconnected; pending=%d" % len(alive))
        self.pending_seats = alive

    def _accept_loop(self, srv):
        """Accept forever: first two seat slots, every other connection observer.

        Role is fixed at accept time.  While a pair is active or two seat
        connections are already waiting, new connections become read-only
        observers; an observer is never promoted to a seat.  Observers may
        connect before the first frame, mid-duel, at the final frame, or while
        the host waits for the next pair, and they never affect pairing,
        rematch or disconnect handling.
        """
        while not self._stop.is_set():
            try:
                sock, addr = srv.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            c = ClientConn(sock, self.log)
            with self.conn_lock:
                self._prune_pending_locked()
                if self.active_pair is None and len(self.pending_seats) < 2:
                    self.pending_seats.append(c)
                    slot = len(self.pending_seats) - 1
                    self.log("PvP client %d connected: %s (seat slot; waiting for pair)" % (slot, addr))
                else:
                    self.observers.add(c, addr)

    def _wait_pair(self):
        """Wait until two seat connections are ready; publish waiting frames."""
        last_wait = 0.0
        while not self._stop.is_set():
            with self.conn_lock:
                self._prune_pending_locked()
                if len(self.pending_seats) >= 2:
                    conn0, conn1 = self.pending_seats[0], self.pending_seats[1]
                    self.pending_seats = self.pending_seats[2:]
                    self.active_pair = (conn0, conn1)
                    self.log("PvP pair ready: [%s, %s]" % (conn0, conn1))
                    return conn0, conn1
            now = time.time()
            if self.observers is not None and self.observers.count() > 0 and now - last_wait > 1.0:
                self._publish_waiting("观战中 · 等待两位玩家连接…")
                last_wait = now
            self._drain_observer_clicks()
            time.sleep(0.05)
        return None, None

    def _serve_gate_only(self, srv):
        """Task-32(B): rule/card-pool failure.  Do not start ocgcore/duel or
        pair seats; send the explicit error frame to every connection (seats
        and observers alike), keep it open, and ignore clicks."""
        self._stop.clear()
        text = self.rule_gate.get("message") or "卡池未导入/规则数据缺失；请导入卡包后重启。"
        self.log("PvP rule gate: BLOCKED; listening only to show error frame; no core/duel/pair")
        try:
            img, _hotspots, _meta = self.renderer.error(text, None, show_rematch=False)
            err_png = self._encode(img)
        except Exception as exc:
            self.log("PvP rule gate: error frame render failed: %r" % (exc,))
            err_png = None
        srv.settimeout(0.3)
        holds = []

        def hold(c, addr):
            c.send_png(err_png) if err_png else None
            self.log("PvP rule gate: error frame sent to %s" % (addr,))
            while c.alive and not self._stop.is_set():
                try:
                    c.clicks.get(timeout=0.5)
                except queue.Empty:
                    if err_png:
                        c.send_png(err_png)
            c.close()

        try:
            while not self._stop.is_set():
                try:
                    sock, addr = srv.accept()
                except socket.timeout:
                    continue
                except OSError:
                    break
                c = ClientConn(sock, self.log)
                t = threading.Thread(target=hold, args=(c, addr), name="pvp-gate-hold", daemon=True)
                t.start()
                holds.append(t)
        finally:
            self._stop.set()
            try:
                srv.close()
            except OSError:
                pass
            for t in holds:
                t.join(timeout=0.5)
            self.log("PvP server stopped (rule gate); games=0")
        return 0

    def serve_forever(self):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            srv.bind((self.args.host, self.args.port))
            srv.listen(16)          # 2 seats + observers (backlog)
            srv.settimeout(0.3)
        except OSError as e:
            self.log("BIND FAILED on %s:%d: %s" % (self.args.host, self.args.port, e))
            return 2
        if self.rule_gate.get("enabled") and not self.rule_gate.get("ok"):
            self.log("PvP LISTENING on %s:%d (RULE GATE BLOCKED; no duel/pair)" % (
                self.args.host, self.args.port))
            return self._serve_gate_only(srv)
        self.observers = ObserverHub(self.log)
        self._stop.clear()
        self.log("PvP LISTENING on %s:%d (2 seats = first two connections; 3rd+ = read-only "
                 "observers; seat0 first; deck0=%r, deck1=%r; log_dir=%s)" % (
                     self.args.host, self.args.port, self.args.deck0, self.args.deck1, self.log_dir))
        acceptor = threading.Thread(target=self._accept_loop, args=(srv,), name="pvp-acceptor", daemon=True)
        acceptor.start()
        try:
            while not self._stop.is_set():
                conn0, conn1 = self._wait_pair()
                if conn0 is None:
                    break
                self.game_started = time.time()
                try:
                    self._serve_pair(conn0, conn1)
                except Exception as e:
                    self.log("PvP pair handler exception: %r\n%s" % (e, traceback.format_exc()))
                finally:
                    # retire the pair: seat slots are free again for the next pair;
                    # observers stay connected and follow the next game
                    with self.conn_lock:
                        self.active_pair = None
                        self._prune_pending_locked()
                    conn0.close()
                    conn1.close()
                if self.args.max_games and self.games_played >= self.args.max_games:
                    self.log("max-games reached: %d" % self.games_played)
                    break
        finally:
            self._stop.set()
            try:
                srv.close()
            except OSError:
                pass
            if self.observers is not None:
                self.observers.close()
            with self.conn_lock:
                leftover = self.pending_seats
                self.pending_seats = []
            for c in leftover:
                c.close()
            self.log("PvP server stopped; games=%d" % self.games_played)
        return 0


def main(argv=None):
    ap = argparse.ArgumentParser(
        description="MCDUEL PvP sidecar (two human seats + read-only observers, local YGOPro2 core)")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=45872)
    ap.add_argument("--data-root", default=os.environ.get("YGOPRO2_ROOT", DEFAULT_ROOT))
    ap.add_argument("--cards-dir", default=os.environ.get("MCDUEL_CARDS_DIR", ""),
                    help="config card-pack root (recursive cards.json + images/<id>.jpg|png|jpeg); "
                         "default MCDUEL_CARDS_DIR or empty = do not read packs. Applies to seat and observer renderers; "
                         "rules/cdb/scripts still come from --data-root.")
    ap.add_argument("--deck0", default="Blue Eyes", help="seat0 deck (.ydk name or path)")
    ap.add_argument("--deck1", default="Shaddoll", help="seat1 deck (.ydk name or path)")
    ap.add_argument("--seed", type=int, default=None)
    ap.add_argument("--save-frames", action="store_true")
    ap.add_argument("--max-games", type=int, default=0)
    ap.add_argument("--ui", choices=("classic", "direct"), default="classic",
                    help="seat frame renderer: classic (old right-panel UI, default/fallback) or "
                         "direct (task-22 YGOPro2-style per-seat DirectUI)")
    ap.add_argument("--observer-ui", choices=("classic", "direct"), default="classic",
                    help="observer public frame renderer: classic (default/fallback) or direct "
                         "(pvp-dev DirectUI(public=True)/render_public: neutral PLAYER 0/1, both "
                         "hands card backs, no buttons/hotspots/rematch; public cards hoverable)")
    ap.add_argument("--log-dir", default=None,
                    help="directory for host logs, frames, hotspots, audits (default: mcduel-host/logs); "
                         "use a separate dir so test hosts never overwrite the live game's files")
    args = ap.parse_args(argv)
    host = PvPHost(args)
    try:
        rc = host.serve_forever()
    finally:
        host.log.close()
    return rc


if __name__ == "__main__":
    sys.exit(main())
