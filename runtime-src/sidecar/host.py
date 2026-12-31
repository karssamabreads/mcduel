#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""MCDUEL standalone duel sidecar: TCP frame server + human-vs-bot duel loop.

Protocol (agreed with the mcduel mod, notes/08-duel-host.md):
  server -> client : [u32 big-endian length][PNG 1280x720]
  client -> server : ASCII lines "CLICK <x> <y> <button>\\n" (source pixels)
  no handshake; a TCP connection starts a fresh single duel (human=seat0,
  bot=seat1, seat0 first).  Disconnect ends the duel; reconnect starts a new
  one.  After WIN the final frame contains a "再来一局" button.

Sidecar only: no Minecraft / JVM / ygomc code or data.  Uses the local
YGOPro2 ocgcore.dll, cdb, script, picture and deck files (read-only).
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
from game import CardDB, GameState, Prompt, build_human_prompt  # noqa: E402
from render import Renderer  # noqa: E402
from cardpack import check_rule_pool, materialize_rules  # noqa: E402
import botcore  # noqa: E402
import ocg_protocol as proto  # noqa: E402

LOG_DIR = os.path.join(HERE, "logs")
FRAME_DIR = os.path.join(LOG_DIR, "frames")


class HostLog:
    def __init__(self, path):
        self.path = path
        self.fh = open(path, "a", encoding="utf-8", newline="\n")
        self.lock = threading.Lock()
        self.fh.write("\n===== host start %s =====\n" % time.strftime("%Y-%m-%d %H:%M:%S"))
        self.fh.flush()

    def __call__(self, *parts):
        s = " ".join(str(p) for p in parts)
        line = "[%s] %s" % (time.strftime("%H:%M:%S"), s)
        with self.lock:
            # Reader/observer threads are daemons and may still log during
            # interpreter shutdown after main() has closed this file; make
            # post-close logging a no-op instead of an uncaught ValueError in a
            # daemon thread (which can turn a clean stop into exit code 1).
            if self.fh is None:
                return
            try:
                print(line, flush=True)
            except Exception:
                try:
                    print(line.encode("ascii", "backslashreplace").decode("ascii"), flush=True)
                except Exception:
                    pass
            try:
                self.fh.write(line + "\n")
                self.fh.flush()
            except Exception:
                pass

    def close(self):
        with self.lock:
            if self.fh is not None:
                try:
                    self.fh.close()
                except Exception:
                    pass
                self.fh = None


class ClientConn:
    def __init__(self, sock, log):
        self.sock = sock
        self.log = log
        self.clicks = queue.Queue()
        self.alive = True
        self.send_lock = threading.Lock()
        self.buf = b""
        self.move = None
        self.move_seq = 0
        self.move_lock = threading.Lock()
        self.thread = threading.Thread(target=self._reader, daemon=True)
        self.thread.start()

    def latest_move(self):
        """Latest hover position from the mod's `MOVE x y` lines (or None)."""
        with self.move_lock:
            return self.move_seq, self.move

    def _reader(self):
        try:
            self.sock.settimeout(None)
            while self.alive:
                data = self.sock.recv(4096)
                if not data:
                    break
                self.buf += data
                while b"\n" in self.buf:
                    line, self.buf = self.buf.split(b"\n", 1)
                    txt = line.decode("ascii", "replace").strip()
                    if not txt:
                        continue
                    if txt.startswith("MOVE "):
                        # task-21 hover protocol: keep only the latest position;
                        # never queue it as a click and never submit anything.
                        parts = txt.split()
                        if len(parts) >= 3:
                            try:
                                mx, my = int(parts[1]), int(parts[2])
                            except ValueError:
                                mx = my = None
                            if mx is not None:
                                mx = max(0, min(1279, mx))
                                my = max(0, min(719, my))
                                with self.move_lock:
                                    self.move = (mx, my)
                                    self.move_seq += 1
                        continue
                    self.clicks.put(txt)
        except OSError:
            pass
        finally:
            self.alive = False
            try:
                self.sock.close()
            except OSError:
                pass
            try:
                self.log("client reader ended")
            except Exception:
                pass

    def send_png(self, png):
        with self.send_lock:
            if not self.alive:
                return False
            try:
                self.sock.sendall(struct.pack(">I", len(png)) + png)
                return True
            except OSError:
                self.alive = False
                return False

    def close(self):
        self.alive = False
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        try:
            self.sock.close()
        except OSError:
            pass


class Host:
    def __init__(self, args):
        self.args = args
        self.root = args.data_root
        self.log_dir = getattr(args, "log_dir", None) or LOG_DIR
        self.frame_dir = os.path.join(self.log_dir, "frames")
        os.makedirs(self.log_dir, exist_ok=True)
        os.makedirs(self.frame_dir, exist_ok=True)
        stamp = time.strftime("%Y%m%d_%H%M%S")
        self.log = HostLog(os.path.join(self.log_dir, "host_%s.log" % stamp))
        cards_dir = getattr(args, "cards_dir", None)
        # task-32(B): materialize imported cdb/scripts BEFORE CardDB/engine.
        # Gate is active whenever --cards-dir is explicitly non-empty (empty/
        # missing dir -> empty pool -> reject); omitted/empty keeps legacy.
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
        for line in self.renderer.card_packs.log_lines():
            self.log(line)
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
                self.log("rule gate: BLOCKED single duel; missing=%s deck_errors=%s materialize_ok=%s" % (
                    " ".join(str(x) for x in self.rule_gate.get("missing_ids", [])),
                    self.rule_gate.get("deck_errors", []), self.rule_materialize.get("ok")))
            else:
                self.log("rule gate: OK single allowed=%d decks=%s" % (
                    self.rule_gate.get("allowed_count"),
                    [d.get("spec") for d in self.rule_gate.get("decks", [])]))
        else:
            self.log("rule gate: disabled (no --cards-dir; legacy behavior, no card-pool gate)")
        self.ui_mode = getattr(args, "ui", "classic")
        self.direct = None
        if self.ui_mode == "direct":
            from render_direct import DirectUI
            self.direct = DirectUI(self.renderer, self.db)
        self.hotspots_path = os.path.join(self.log_dir, "hotspots.json")
        self.last_frame_path = os.path.join(self.log_dir, "last_frame.png")
        self.frame_seq = 0
        self.hotspots = []
        self.last_png = None
        self.last_meta = {}
        self.meta_lock = threading.Lock()
        self.games_played = 0
        self.total_games = 0
        self.current_seed = None
        self.current_game = 0
        self.log("sidecar starting: root=%s deck0=%r deck1=%r port=%d ui=%s" % (
            self.root, args.deck0, args.deck1, args.port, self.ui_mode))

    # -- frame/meta --------------------------------------------------------
    def _write_meta(self, meta, hotspots, status="", finished=False):
        data = {
            "seq": self.frame_seq, "kind": meta.get("kind"), "label": meta.get("label", ""),
            "options": meta.get("options", []), "actions": meta.get("actions", []),
            "buttons": meta.get("buttons", []), "hotspots": [
                {"x1": h["x1"], "y1": h["y1"], "x2": h["x2"], "y2": h["y2"],
                 "kind": h.get("kind"), "button": h.get("button", 0),
                 "label": h.get("label", ""), "action": h.get("action"),
                 "enabled": h.get("enabled", True),
                 "selected": h.get("selected", False)} for h in hotspots],
            "status": status, "finished": finished,
            "seed": self.current_seed, "game": self.current_game,
            "ui": meta.get("ui", "classic"),
            "regions": meta.get("regions", []),
            "hover": meta.get("hover"), "menu": meta.get("menu"), "overlay": meta.get("overlay"),
            "chain_confirm": meta.get("chain_confirm"),
            "ts": time.time(),
        }
        tmp = self.hotspots_path + ".tmp"
        try:
            with self.meta_lock:
                with open(tmp, "w", encoding="utf-8") as f:
                    json.dump(data, f, ensure_ascii=False)
                # A test/driver process may be reading hotspots.json at the same instant; on
                # Windows os.replace can then fail transiently with PermissionError. Retry.
                last = None
                for _ in range(12):
                    try:
                        os.replace(tmp, self.hotspots_path)
                        last = None
                        break
                    except PermissionError as e:
                        last = e
                        time.sleep(0.02)
                if last is not None:
                    raise last
        except Exception as e:
            self.log("write hotspots failed: %r" % (e,))

    def _encode(self, img):
        import io
        buf = io.BytesIO()
        img.save(buf, format="PNG", optimize=False)
        return buf.getvalue()

    def _emit_loading(self, conn, text="正在准备对局…"):
        img, hotspots, meta = self.renderer.loading(text)
        self.frame_seq += 1
        self.hotspots = hotspots
        self.last_meta = meta
        png = self._encode(img)
        self.last_png = png
        self._write_meta(meta, hotspots, status=text, finished=False)
        self._save_frame(png, "loading")
        conn.send_png(png)

    def _emit_error(self, conn, text, state=None, show_rematch=True):
        # generic error frame; gate errors use show_rematch=False (no clickable
        # retry; the player must import packs and restart the host).
        img, hotspots, meta = self.renderer.error(text, self.db, show_rematch=show_rematch)
        self.frame_seq += 1
        self.hotspots = hotspots
        self.last_meta = meta
        png = self._encode(img)
        self.last_png = png
        self._write_meta(meta, hotspots, status=text, finished=True)
        self._save_frame(png, "error")
        conn.send_png(png)

    def _save_frame(self, png, tag=""):
        try:
            with open(self.last_frame_path, "wb") as f:
                f.write(png)
            if self.args.save_frames:
                os.makedirs(self.frame_dir, exist_ok=True)
                path = os.path.join(self.frame_dir, "frame_%05d%s.png" % (
                    self.frame_seq, ("_" + tag) if tag else ""))
                with open(path, "wb") as f:
                    f.write(png)
        except Exception as e:
            self.log("save frame failed: %r" % (e,))

    def _frame(self, conn, engine, state, prompt, inspect_code, final=False):
        """Render/send the current state; refresh the core snapshot first."""
        if engine is not None and not state.error and not final:
            try:
                snap = engine.snapshot()
                if snap is not None:
                    state.snapshot = snap
            except Exception as e:
                self.log("snapshot failed: %r" % (e,))
        if self.direct is not None:
            img, hotspots, meta = self.direct.render(
                state, self.db, prompt=prompt, inspect_code=inspect_code,
                final=(final or state.finished))
        else:
            img, hotspots, meta = self.renderer.render(
                state, self.db, prompt=prompt, inspect_code=inspect_code,
                final=(final or state.finished))
        self.frame_seq += 1
        self.hotspots = hotspots
        self.last_meta = meta
        png = self._encode(img)
        self.last_png = png
        meta["frame"] = self.frame_seq
        self._write_meta(meta, hotspots, status=state.status_line(self.db),
                         finished=bool(final or state.finished))
        self._save_frame(png, meta.get("kind") or "state")
        conn.send_png(png)
        self.last_frame_time = time.time()
        return meta

    # -- click handling ----------------------------------------------------
    def _hit(self, x, y, button):
        for h in reversed(self.hotspots):
            if h.get("button", 0) != button:
                continue
            if h["x1"] <= x < h["x2"] and h["y1"] <= y < h["y2"]:
                return h
        return None

    def _submit(self, engine, state, prompt, response, label):
        try:
            engine.respond(response, label)
        except Exception as e:
            raise EngineError("send response failed: %r" % (e,))
        self.last_query = prompt.msg if prompt else None
        self.last_response = response
        self.retry_streak = 0
        self.pending = None
        self.inspect_code = None
        self.human_answers += 1
        self.log("HUMAN %-18s -> %s" % (
            prompt.msg.get("name") if prompt and prompt.msg else "?", label))

    # -- task-20 direct UI helpers ----------------------------------------
    def _pump_move(self, conn):
        """Consume the latest MOVE hover position; True if the hovered target changed."""
        if self.direct is None:
            return False
        seq, mv = conn.latest_move()
        if seq == getattr(self, "last_move_seq", -1):
            return False
        self.last_move_seq = seq
        if mv is None:
            return False
        changed = self.direct.on_move(mv[0], mv[1])
        if changed:
            self.log("MOVE (%d,%d) hover=%s" % (mv[0], mv[1], self.direct.hover_label()))
        return changed

    def _zone_codes(self, engine, state, zone):
        """Return all card codes of an own/opponent public pile for '查看列表'.

        extra deck: only the human's own (opponent extra deck is hidden);
        grave/removed: public for both sides.  deck is never listed (order hidden).
        """
        if engine is None:
            return None
        mapping = {
            "extra": (state.human, 0x40, 4),
            "grave": (state.human, 0x10, 2),
            "removed": (state.human, 0x20, 3),
            "opp_grave": (1 - state.human, 0x10, 2),
            "opp_removed": (1 - state.human, 0x20, 3),
        }
        if zone not in mapping:
            return None
        pi, loc, idx = mapping[zone]
        try:
            snap = engine.snapshot() or state.snapshot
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

    def _handle_click(self, conn, engine, state, click, final=False):
        """Process one click line; return 'submit' | 'changed' | 'rematch' | 'ignore'."""
        parts = click.split()
        if len(parts) < 4 or parts[0] != "CLICK":
            self.log("ignore client line: %r" % (click[:120],))
            return "ignore"
        try:
            x, y, button = int(parts[1]), int(parts[2]), int(parts[3])
        except ValueError:
            self.log("bad CLICK line: %r" % (click[:120],))
            return "ignore"
        h = self._hit(x, y, button=1 if button == 1 else 0)
        if h is None:
            self.log("click (%d,%d,b=%d) missed (frame %d)" % (x, y, button, self.frame_seq))
            return "ignore"
        action = h.get("action") or {}
        atype = action.get("type")
        if atype == "rematch":
            self.log("click REMAKE")
            return "rematch"
        if atype == "inspect":
            self.inspect_code = action.get("code")
            self.log("inspect card %s" % (action.get("code"),))
            return "changed"
        if button != 0:
            return "ignore"
        if self.pending is None:
            return "ignore"
        pr = self.pending
        if self.direct is not None:
            if atype == "view_list":
                codes = self._zone_codes(engine, state, action.get("zone"))
                if codes is None:
                    self.log("view_list rejected for zone=%r" % (action.get("zone"),))
                    return "ignore"
                self.direct.open_view(action.get("zone"), codes,
                                      action.get("title") or "查看列表")
                self.log("view_list %s -> %d cards" % (action.get("zone"), len(codes)))
                return "changed"
            if atype in ("card_click", "close_menu", "close_overlay", "selector_page",
                         "open_selector", "chain_confirm", "close_chain_confirm"):
                ok = self.direct.apply(action, pr)
                self.log("direct %-13s %s -> %s" % (
                    atype, action.get("key") or action.get("label") or "", "changed" if ok else "ignore"))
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
                        self.log("multi-select limit %d reached" % pr.max)
                        return "ignore"
                    pr.selected.add(oi)
                self._refresh_multi_state(pr)
                return "changed"
            opt = pr.options[oi]
            resp = opt.get("response")
            if resp is None:
                return "ignore"
            self._submit(engine, state, pr, resp, "opt#%d" % oi)
            return "submit"
        if atype == "confirm":
            if not pr.multi:
                return "ignore"
            cnt = len(pr.selected)
            if not (pr.min <= cnt <= pr.max):
                # SELECT_UNSELECT_CARD may terminate with 0 selected via -1 when
                # finishable/cancelable; the confirm button is enabled for that case.
                if not (pr.kind == "unselect" and cnt == 0
                        and (getattr(pr, "finishable", False) or pr.cancelable)):
                    self.log("confirm rejected: selected=%d min=%d max=%d" % (cnt, pr.min, pr.max))
                    return "ignore"
            if cnt == 0:
                # SELECT_UNSELECT_CARD with nothing selected terminates via -1 (core accepts
                # -1 when finishable/cancelable); card/tribute keep the empty-selection \x00.
                resp = ("int", -1) if pr.kind == "unselect" else ("bytes", bytes([0]))
            else:
                resp = ("bytes", bytes([cnt] + sorted(pr.selected)))
            self._submit(engine, state, pr, resp, "multi[%d]" % cnt)
            return "submit"
        if atype == "cancel":
            resp = action.get("response") or ("int", -1)
            self._submit(engine, state, pr, resp, "cancel")
            return "submit"
        if atype == "submit":
            resp = action.get("response")
            if resp is None:
                return "ignore"
            self._submit(engine, state, pr, resp, "action")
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
                    resp = ("bytes", bytes([entry[0], entry[1], entry[2]]))
                    self._submit(engine, state, pr, resp, "place(%d,%d,%d)" % entry)
                    return "submit"
                return "changed"
            if len(pr.selected_places) >= need:
                flat = bytearray()
                for e in pr.selected_places[:need]:
                    flat += bytes([e[0], e[1], e[2]])
                self._submit(engine, state, pr, ("bytes", bytes(flat)),
                             "place%d" % need)
                return "submit"
            return "changed"
        return "ignore"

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

    # -- one duel on one connection ---------------------------------------
    def _play_duel(self, conn, seed, game_index):
        self.current_seed = seed
        self.current_game = game_index
        self.human_answers = 0
        self.auto_human = 0
        self.auto_calls = 0
        self.retries = 0
        self.retry_streak = 0
        self.pending = None
        self.inspect_code = None
        self.last_query = None
        self.last_response = None
        self.last_frame_time = 0.0
        self.hotspots = []
        self.last_move_seq = -1
        if self.direct is not None:
            self.direct.reset()
        state = GameState(human=0, bot=1)
        engine = None
        msg_counts = {}
        query_counts = {}
        try:
            engine = DuelEngine(self.root, self.args.deck0, self.args.deck1, seed,
                                self.log, human=0, bot=1)
            state.snapshot = engine.snapshot()
            self._frame(conn, engine, state, None, None)
            steps = 0
            idle = 0
            last_sent = time.time()
            while True:
                if not conn.alive:
                    self.log("client disconnected during duel")
                    return "disconnect"
                if self.pending is not None:
                    # waiting for the human
                    if self._pump_move(conn):
                        self._frame(conn, engine, state, self.pending, self.inspect_code)
                        last_sent = time.time()
                    try:
                        line = conn.clicks.get(timeout=0.05)
                    except queue.Empty:
                        if time.time() - last_sent > 0.9 and self.last_png is not None:
                            conn.send_png(self.last_png)
                            last_sent = time.time()
                        continue
                    r = self._handle_click(conn, engine, state, line)
                    if r == "rematch":
                        return "rematch"
                    if r == "changed":
                        self._frame(conn, engine, state, self.pending, self.inspect_code)
                        last_sent = time.time()
                    elif r == "submit":
                        # next loop processes the response
                        pass
                    continue

                # no pending: discard clicks made while the bot is acting, so a
                # stale click can never be applied to the next human prompt.
                try:
                    while True:
                        stale = conn.clicks.get_nowait()
                        self.log("ignore click while not waiting: %r" % (stale[:80],))
                except queue.Empty:
                    pass

                # no pending: pump the core
                self._pump_move(conn)
                did_work = False
                while True:
                    status, msgs = engine.process()
                    steps += 1
                    if not msgs:
                        idle += 1
                        if status & botcore.PROCESSOR_END:
                            if not state.finished:
                                state.finished = True
                                state.error = "核心结束但没有 MSG_WIN"
                                state.add_log("核心结束但没有 WIN")
                            break
                        if idle > 3000:
                            state.finished = True
                            state.error = "process() 长时间没有消息（idle>3000）"
                            break
                        time.sleep(0.002)
                        break
                    idle = 0
                    did_work = True
                    hit_prompt = False
                    for m in msgs:
                        msg_counts[m["name"]] = msg_counts.get(m["name"], 0) + 1
                        if m["type"] == proto.RETRY:
                            self.retries += 1
                            self.retry_streak += 1
                            self.log("RETRY #%d for %s" % (
                                self.retries, self.last_query.get("name") if self.last_query else "?"))
                            if self.retry_streak > 30 or self.last_query is None:
                                state.finished = True
                                state.error = "RETRY storm / no last query"
                                break
                            try:
                                resp = engine.first_choice(self.last_query)
                            except botcore.UnsupportedQuery as e:
                                state.finished = True
                                state.error = "RETRY 后无法重算: %s" % (e,)
                                break
                            engine.respond(resp, "RETRY")
                            self.last_response = resp
                            state.add_log("应答被拒绝，已重算")
                            continue
                        if proto.is_query(m):
                            query_counts[m["name"]] = query_counts.get(m["name"], 0) + 1
                            self.last_query = m
                            state.snapshot = engine.snapshot() or state.snapshot
                            pr = None
                            if m["player"] == 0 and not self.args.auto_human:
                                try:
                                    pr = build_human_prompt(m, state, self.db, human=0)
                                except Exception as e:
                                    self.log("build prompt failed for %s: %r" % (m["name"], e))
                                    pr = None
                            if pr is not None:
                                self.pending = pr
                                self.inspect_code = None
                                if self.direct is not None:
                                    self.direct.on_new_prompt(pr)
                                self.log("prompt %-18s opts=%d multi=%s" % (
                                    m["name"], len(pr.options), pr.multi))
                                hit_prompt = True
                                break
                            # automatic answer (bot seat, auto-human, or unimplemented human query)
                            try:
                                resp = engine.first_choice(m)
                            except botcore.UnsupportedQuery as e:
                                state.finished = True
                                state.error = "未支持的询问 %s: %s" % (m["name"], e)
                                break
                            engine.respond(resp, "auto")
                            self.last_response = resp
                            self.auto_calls += 1
                            if m["player"] == 0:
                                self.auto_human += 1
                                if self.auto_human <= 8:
                                    self.log("AUTO-HUMAN %s (first legal; %s)" % (
                                        m["name"], resp if isinstance(resp, tuple) else repr(resp)))
                        else:
                            if state.finished and m["type"] == proto.WIN:
                                pass
                            state.apply_message(m, self.db)
                    if state.finished or self.pending is not None:
                        break
                    if time.time() - last_sent > 0.18:
                        break
                if state.finished:
                    break
                if self.pending is not None:
                    self._pump_move(conn)
                    self._frame(conn, engine, state, self.pending, self.inspect_code)
                    last_sent = time.time()
                    continue
                if did_work or time.time() - last_sent > 0.35:
                    self._frame(conn, engine, state, None, None)
                    last_sent = time.time()
                else:
                    # nothing happened; sleep a bit to avoid busy loop
                    time.sleep(0.01)
            # finished / error: final overlay
            self._frame(conn, engine, state, None, None, final=True)
            last_sent = time.time()
            self.log("GAME RESULT: %s error=%r steps=%d retries=%d human_answers=%d auto_human=%d"
                     % ("finished" if state.finished and not state.error else "error",
                        state.error, steps, self.retries, self.human_answers, self.auto_human))
            self.log("message counts: %s" % (dict(sorted(msg_counts.items())),))
            self.log("query counts: %s" % (dict(sorted(query_counts.items())),))
            self._write_game_summary(seed, game_index, state, steps, msg_counts, query_counts)
            # wait for rematch or disconnect
            while conn.alive:
                try:
                    line = conn.clicks.get(timeout=0.5)
                except queue.Empty:
                    if time.time() - last_sent > 1.0 and self.last_png is not None:
                        conn.send_png(self.last_png)
                        last_sent = time.time()
                    continue
                r = self._handle_click(conn, engine, state, line, final=True)
                if r == "rematch":
                    self.log("rematch requested")
                    return "rematch"
                if r == "changed":
                    self._frame(conn, engine, state, None, None, final=True)
                    last_sent = time.time()
            return "disconnect"
        except Exception as e:
            self.log("EXCEPTION in duel: %r\n%s" % (e, traceback.format_exc()))
            state.error = "%s: %s" % (type(e).__name__, e)
            state.finished = True
            try:
                self._frame(conn, engine, state, None, None, final=True)
            except Exception:
                pass
            return self._wait_final(conn, engine, state)
        finally:
            if engine is not None:
                engine.end()

    # -- one connection (may play several duels via "再来一局") ------------
    def _serve_connection(self, sock, addr):
        log = self.log
        log("client connected: %s" % (addr,))
        conn = ClientConn(sock, log)
        game_index = 0
        try:
            if self.rule_gate.get("enabled") and not self.rule_gate.get("ok"):
                self.log("rule gate: rejecting single client %s; error frame shown (no engine)" % (addr,))
                self._serve_gate_error(conn, self.rule_gate.get("message") or
                                       "卡池未导入/规则数据缺失；请导入卡包后重启。")
                return
            while conn.alive:
                self._emit_loading(conn)
                # choose a seed for this game
                if self.args.seed is not None:
                    seed = (int(self.args.seed) + game_index) & 0xFFFFFFFF
                else:
                    seed = random.SystemRandom().randrange(0, 0xFFFFFFFF)
                log("starting game #%d seed=%d" % (game_index, seed))
                result = self._play_duel(conn, seed, game_index)
                self.games_played += 1
                if result != "rematch":
                    break
                game_index += 1
            log("connection closed (%s), games_played=%d" % (addr, self.games_played))
        finally:
            conn.close()
            if self.args.max_games and self.games_played >= self.args.max_games:
                self.stop_requested = True

    def _wait_final(self, conn, engine, state):
        last_sent = time.time()
        while conn.alive:
            try:
                line = conn.clicks.get(timeout=0.5)
            except queue.Empty:
                if time.time() - last_sent > 1.0 and self.last_png is not None:
                    conn.send_png(self.last_png)
                    last_sent = time.time()
                continue
            r = self._handle_click(conn, engine, state, line, final=True)
            if r == "rematch":
                return "rematch"
        return "disconnect"

    # -- setup error waiting ----------------------------------------------
    def _serve_gate_error(self, conn, text):
        """Task-32(B): card-pool failure.  Show the explicit error frame and
        keep the TCP connection open (no engine, no rematch, clicks ignored) so
        the mod does not fall back to 'sidecar disconnected'."""
        self._emit_error(conn, text, show_rematch=False)
        while conn.alive:
            try:
                conn.clicks.get(timeout=0.5)
            except queue.Empty:
                if self.last_png is not None:
                    conn.send_png(self.last_png)
                    time.sleep(0.8)
        return "disconnect"

    def _serve_after_error(self, conn, text):
        self._emit_error(conn, text)
        while conn.alive:
            try:
                line = conn.clicks.get(timeout=0.5)
            except queue.Empty:
                if self.last_png is not None:
                    conn.send_png(self.last_png)
                    time.sleep(0.8)
                continue
            parts = line.split()
            if len(parts) >= 4 and parts[0] == "CLICK":
                try:
                    x, y, button = int(parts[1]), int(parts[2]), int(parts[3])
                except ValueError:
                    continue
                if button != 0:
                    continue
                h = self._hit(x, y, 0)
                if h and (h.get("action") or {}).get("type") == "rematch":
                    return "rematch"
        return "disconnect"

    # -- top-level server --------------------------------------------------
    def _write_game_summary(self, seed, game_index, state, steps, msg_counts, query_counts):
        data = {
            "seed": seed, "game": game_index, "finished": bool(state.finished),
            "error": state.error, "winner": state.winner, "reason": state.reason,
            "steps": steps, "retries": self.retries, "human_answers": self.human_answers,
            "auto_human": self.auto_human, "auto_calls": self.auto_calls,
            "message_counts": dict(msg_counts), "query_counts": dict(query_counts),
            "elapsed": round(time.time() - getattr(self, "game_started", time.time()), 2),
            "ts": time.time(),
        }
        try:
            with open(os.path.join(self.log_dir, "last_game.json"), "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False, indent=2)
        except Exception:
            pass

    def serve_forever(self):
        self.stop_requested = False
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            srv.bind((self.args.host, self.args.port))
            srv.listen(1)
        except OSError as e:
            self.log("BIND FAILED on %s:%d: %s" % (self.args.host, self.args.port, e))
            self.log("(stop the stub / other sidecar on this port, or pass --port)")
            return 2
        self.log("LISTENING on %s:%d  (human=seat0, bot=seat1; deck0=%r, deck1=%r)" % (
            self.args.host, self.args.port, self.args.deck0, self.args.deck1))
        try:
            while not self.stop_requested:
                srv.settimeout(0.5)
                try:
                    sock, addr = srv.accept()
                except socket.timeout:
                    continue
                except OSError:
                    break
                self.game_started = time.time()
                sock.settimeout(None)
                try:
                    self._serve_connection(sock, addr)
                except Exception as e:
                    self.log("connection handler exception: %r\n%s" % (e, traceback.format_exc()))
                    try:
                        sock.close()
                    except OSError:
                        pass
                self.game_started = time.time()
        finally:
            try:
                srv.close()
            except OSError:
                pass
            self.log("server stopped; games=%d" % self.games_played)
        return 0


def main(argv=None):
    ap = argparse.ArgumentParser(description="MCDUEL standalone Python duel sidecar (YGOPro2 ocgcore)")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=45871)
    ap.add_argument("--data-root", default=os.environ.get("YGOPRO2_ROOT", DEFAULT_ROOT))
    ap.add_argument("--cards-dir", default=os.environ.get("MCDUEL_CARDS_DIR", ""),
                    help="config card-pack root (recursive cards.json + images/<id>.jpg|png|jpeg); "
                         "default MCDUEL_CARDS_DIR or empty = do not read packs. Rules/cdb/scripts still come from --data-root.")
    ap.add_argument("--deck0", default="Blue Eyes", help="human seat0 deck (.ydk name or path)")
    ap.add_argument("--deck1", default="Shaddoll", help="bot seat1 deck (.ydk name or path)")
    ap.add_argument("--seed", type=int, default=None, help="fixed seed (base for rematches); default random")
    ap.add_argument("--save-frames", action="store_true", help="save every sent frame to logs/frames/")
    ap.add_argument("--ui", choices=("classic", "direct"), default="classic",
                    help="UI renderer: classic (old right-panel UI, default/fallback) or direct (task-20 YGOPro-style UI; single-player host only)")
    ap.add_argument("--log-dir", default=None, help="isolated log/frame directory (default logs/)")
    ap.add_argument("--auto-human", action="store_true",
                    help="debug: auto-answer human queries with first legal choice (no clicks needed)")
    ap.add_argument("--max-games", type=int, default=0, help="exit after N games (0 = unlimited)")
    args = ap.parse_args(argv)
    host = Host(args)
    try:
        rc = host.serve_forever()
    finally:
        host.log.close()
    return rc


if __name__ == "__main__":
    sys.exit(main())
