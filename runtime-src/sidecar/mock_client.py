#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Protocol-level test client for the MCDUEL sidecar.

Connects to the sidecar, decodes `[u32 BE len][PNG]` frames, optionally saves
them, and sends `CLICK x y 0` lines for the human seat.  It reads the host's
debug side-channel (`logs/hotspots.json`) to know where the current buttons
are; that file is *not* part of the mod protocol, it is only a test aid.

Strategies:
  end  - end the turn / decline optional effects (fast path to a finished duel)
  play - summon / attack / activate the first option when available
"""

from __future__ import annotations

import argparse
import json
import os
import socket
import struct
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
LOG_DIR = os.path.join(HERE, "logs")
META_PATH = os.path.join(LOG_DIR, "hotspots.json")
LAST_FRAME = os.path.join(LOG_DIR, "mock_last.png")


def recv_exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            return None
        buf += chunk
    return buf


class Mock:
    def __init__(self, args):
        self.args = args
        self.frames = 0
        self.clicks = 0
        self.last_click_seq = -1
        # host_pvp resets each seat's frame_seq on rematch/new game; track the
        # meta "game" so the mock matches the new game's frame numbers instead
        # of stalling on the old total.  Single-player / game 0 behave as before.
        self.seen_game = None
        self.game_base = 0
        self.done = False
        self.start = time.time()
        self.log_lines = []
        # --log-dir selects the host's debug side-channel dir (must match the
        # host's --log-dir); default keeps the historical logs/ behavior.
        self.log_dir = os.path.abspath(args.log_dir) if getattr(args, "log_dir", None) else LOG_DIR
        # single mode (no --seat) keeps the original shared paths; PvP mode
        # reads the per-seat debug side channel written by host_pvp.py.
        self.seat = args.seat
        if self.seat is None or self.seat < 0:
            self.seat = None
            self.meta_path = os.path.join(self.log_dir, "hotspots.json")
            self.last_frame_path = os.path.join(self.log_dir, "mock_last.png")
            self.frame_prefix = "mock_"
            self.game_json = os.path.join(self.log_dir, "last_game.json")
        else:
            self.meta_path = os.path.join(self.log_dir, "hotspots_%d.json" % self.seat)
            self.last_frame_path = os.path.join(self.log_dir, "pvp_last_%d.png" % self.seat)
            self.frame_prefix = "pvp_seat%d_" % self.seat
            self.game_json = os.path.join(self.log_dir, "pvp_last_game.json")

    def log(self, *parts):
        line = " ".join(str(p) for p in parts)
        out = ("[%s] " % time.strftime("%H:%M:%S")) + line
        try:
            print(out, flush=True)
        except UnicodeEncodeError:
            print(out.encode("ascii", "backslashreplace").decode("ascii"), flush=True)
        self.log_lines.append(line)

    def read_meta(self):
        try:
            with open(self.meta_path, "r", encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return None

    def send_click(self, x, y, button=0):
        line = "CLICK %d %d %d\n" % (int(x), int(y), int(button))
        try:
            self.sock.sendall(line.encode("ascii"))
            self.clicks += 1
            self.log("-> " + line.strip())
            return True
        except OSError as e:
            self.log("send click failed: %r" % (e,))
            return False

    def choose_hotspot(self, meta):
        """Return a hotspot dict (button=0) according to strategy, or None."""
        spots = [h for h in meta.get("hotspots", []) if h.get("button", 0) == 0 and h.get("enabled", True)]
        if not spots:
            return None
        kind = meta.get("kind") or ""
        strategy = self.args.strategy
        opts = [h for h in spots if h.get("kind") == "option"]
        acts = [h for h in spots if h.get("kind") == "action"]
        places = [h for h in spots if h.get("kind") == "place"]

        def by_label(pool, text):
            for h in pool:
                if text in (h.get("label") or ""):
                    return h
            return None

        if kind == "loading":
            return None
        if kind in ("final", "error"):
            return by_label(spots, "再来一局")
        if kind == "idle":
            if strategy == "end":
                h = by_label(spots, "结束回合")
                if h:
                    return h
                return opts[0] if opts else (acts[0] if acts else None)
            for h in opts:
                if "结束回合" not in (h.get("label") or "") and "进入战斗" not in (h.get("label") or ""):
                    return h
            h = by_label(spots, "进入战斗阶段")
            if h:
                return h
            return by_label(spots, "结束回合") or (opts[0] if opts else None)
        if kind == "battle":
            if strategy == "play":
                h = by_label(opts, "攻击")
                if h:
                    return h
            return by_label(spots, "结束战斗阶段") or by_label(spots, "进入主要阶段2") or (opts[0] if opts else None)
        if kind == "chain":
            if strategy == "end":
                return by_label(spots, "不发动") or (opts[0] if opts else None)
            return opts[0] if opts else by_label(spots, "不发动")
        if kind == "effectyn":
            if strategy == "play":
                return by_label(opts, "发动") or (opts[0] if opts else None)
            return by_label(opts, "不发动") or (opts[0] if opts else None)
        if kind == "yesno":
            if strategy == "play":
                return by_label(opts, "是") or (opts[0] if opts else None)
            return by_label(opts, "否") or (opts[0] if opts else None)
        if kind in ("option", "position"):
            return opts[0] if opts else None
        if kind in ("card", "tribute"):
            # multi-select: confirm once allowed; otherwise pick an *unselected* option
            for a in acts:
                if (a.get("action") or {}).get("type") == "confirm" and a.get("enabled", True):
                    return a
            for h in opts:
                if not h.get("selected"):
                    return h
            if opts:
                return opts[0]
            return by_label(acts, "取消") or (acts[0] if acts else None)
        if kind == "place":
            for h in places:
                if not h.get("selected"):
                    return h
            return places[0] if places else None
        # unknown / auto-answered kinds: first option or action
        return (opts[0] if opts else (acts[0] if acts else (spots[0] if spots else None)))

    def run(self):
        sock = socket.create_connection((self.args.host, self.args.port), timeout=10)
        self.sock = sock
        sock.settimeout(5.0)
        os.makedirs(self.log_dir, exist_ok=True)
        if self.args.save_frames:
            os.makedirs(os.path.join(self.log_dir, "frames"), exist_ok=True)
        rematch_left = self.args.rematch
        deadline = time.time() + self.args.timeout
        pending_click = None
        while not self.done and time.time() < deadline:
            hdr = recv_exact(sock, 4)
            if hdr is None:
                self.log("server closed connection")
                break
            n = struct.unpack(">I", hdr)[0]
            if n <= 0 or n > 20 * 1024 * 1024:
                self.log("bad frame length %d" % n)
                break
            png = recv_exact(sock, n)
            if png is None:
                self.log("short frame")
                break
            self.frames += 1
            try:
                with open(self.last_frame_path, "wb") as f:
                    f.write(png)
                if self.args.save_frames:
                    fn = os.path.join(self.log_dir, "frames", self.frame_prefix + "%05d.png" % self.frames)
                    with open(fn, "wb") as f:
                        f.write(png)
            except Exception as e:
                self.log("save frame failed: %r" % (e,))
            # the host writes hotspots.json just before sending the frame; if
            # it has already moved on to a newer frame, wait for a matching seq
            meta = None
            for _ in range(15):
                m = self.read_meta()
                if m:
                    g = m.get("game")
                    if g != self.seen_game:
                        # first frame of a (new) game.  host_pvp resets the seat
                        # frame_seq on rematch (first frame seq == 1); single
                        # player host.py keeps frame_seq running across games.
                        self.seen_game = g
                        self.game_base = 0
                        self.last_click_seq = -1
                        if m.get("seq") == 1 and self.frames > 1:
                            self.game_base = self.frames - 1
                    if m.get("seq") == self.frames - self.game_base:
                        meta = m
                        break
                time.sleep(0.02)
            if meta is None:
                if self.frames % 10 == 0:
                    self.log("frame %d: meta not matching yet" % self.frames)
                continue
            if meta.get("kind") == "loading":
                self.log("frame %d: loading (%s)" % (self.frames, meta.get("label")))
                continue
            if meta.get("finished") or meta.get("kind") in ("final", "error"):
                if meta.get("kind") == "error":
                    self.log("frame %d: ERROR frame: %s" % (self.frames, meta.get("label")))
                self.log("frame %d: FINAL kind=%s status=%s" % (
                    self.frames, meta.get("kind"), meta.get("status")))
                if rematch_left > 0:
                    h = self.choose_hotspot(meta)
                    if h:
                        rematch_left -= 1
                        self.log("clicking rematch (%d left after this)" % rematch_left)
                        self.send_click((h["x1"] + h["x2"]) // 2, (h["y1"] + h["y2"]) // 2, 0)
                        self.last_click_seq = meta.get("seq")
                        pending_click = None
                        continue
                self.done = True
                break
            if meta.get("seq") == self.last_click_seq:
                continue
            h = self.choose_hotspot(meta)
            if h is None:
                self.log("frame %d: kind=%s no clickable hotspot (waiting)" % (
                    self.frames, meta.get("kind")))
                continue
            x = (h["x1"] + h["x2"]) // 2
            y = (h["y1"] + h["y2"]) // 2
            self.log("frame %d: kind=%s label=%r -> click (%d,%d) [%s]" % (
                self.frames, meta.get("kind"), h.get("label"), x, y,
                (h.get("action") or {}).get("type")))
            self.last_click_seq = meta.get("seq")
            if not self.send_click(x, y, 0):
                break
            time.sleep(self.args.click_delay)
        if time.time() >= deadline:
            self.log("TIMEOUT after %.1fs" % self.args.timeout)
        self.log("done: frames=%d clicks=%d frames_expected=%d elapsed=%.1fs" % (
            self.frames, self.clicks, self.frames, time.time() - self.start))
        try:
            with open(self.game_json, "r", encoding="utf-8") as f:
                g = json.load(f)
            self.log("last_game: finished=%s winner=%s reason=%s steps=%s retries=%s human_answers=%s auto_human=%s" % (
                g.get("finished"), g.get("winner"), g.get("reason"), g.get("steps"),
                g.get("retries"), g.get("human_answers"), g.get("auto_human")))
        except Exception:
            pass
        try:
            sock.close()
        except OSError:
            pass
        return 0 if self.done else 1


def main(argv=None):
    ap = argparse.ArgumentParser(description="mock client for MCDUEL sidecar")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=45871)
    ap.add_argument("--seat", type=int, default=None,
                    help="PvP mode: use per-seat meta/last-frame paths (host_pvp.py)")
    ap.add_argument("--strategy", choices=["end", "play"], default="end")
    ap.add_argument("--rematch", type=int, default=0, help="click 再来一局 N times before stopping")
    ap.add_argument("--log-dir", default=None,
                    help="host debug side-channel dir (must match host's --log-dir; default: mcduel-host/logs)")
    ap.add_argument("--save-frames", action="store_true")
    ap.add_argument("--click-delay", type=float, default=0.06)
    ap.add_argument("--timeout", type=float, default=180.0)
    args = ap.parse_args(argv)
    return Mock(args).run()


if __name__ == "__main__":
    sys.exit(main())
