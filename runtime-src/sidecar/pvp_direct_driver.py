#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Direct-UI test driver for one PvP seat (task-22).

Connects as a seat to a `host_pvp.py --ui direct` instance, receives the
1280x720 PNG frames, reads the host's local debug side channel
(`hotspots_<seat>.json`: ui/kind/label/status/hotspots/regions/hover/menu/
overlay/chain_confirm) and drives the direct UI with the same `MOVE x y` /
`CLICK x y button` lines the mod sends.

Strategies:
  end  - end the turn at every idle prompt (decline optional chains/effects,
         still answer mandatory card/tribute/place/modal prompts)
  play - normal-summon / activate hand cards, enter battle and attack, then
         end the turn

The driver never reads/writes another seat's state and never touches the
observer; it is a protocol-level client (no sidecar/core imports).
"""
from __future__ import annotations

import argparse
import json
import os
import socket
import struct
import time

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_LOG_DIR = os.path.join(HERE, "logs")


def recv_exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            return None
        buf += chunk
    return buf


def center(h):
    return (int((h["x1"] + h["x2"]) / 2), int((h["y1"] + h["y2"]) / 2))


class Driver:
    def __init__(self, args):
        self.args = args
        self.seat = args.seat
        self.log_dir = os.path.abspath(args.log_dir) if args.log_dir else DEFAULT_LOG_DIR
        self.out = os.path.abspath(args.out) if args.out else os.path.join(self.log_dir, "direct_out")
        os.makedirs(self.out, exist_ok=True)
        self.meta_path = os.path.join(self.log_dir, "hotspots_%d.json" % self.seat)
        self.frames = 0
        self.clicks = 0
        self.moves = 0
        self.last_click_seq = -1
        self.seen_game = None
        self.game_base = 0
        self.done = False
        self.start = time.time()
        self.log_lines = []
        self.tried_menu_keys = set()
        self._hover_sent_for = None
        self.rematch_left = args.rematch
        self.final_meta = None
        self.kinds_seen = {}
        self.menu_seen = 0
        self.overlay_seen = 0
        self.hover_seen = 0

    # -- io ----------------------------------------------------------------
    def log(self, *parts):
        line = " ".join(str(p) for p in parts)
        out = "[%s] " % time.strftime("%H:%M:%S") + line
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

    def send(self, line):
        self.sock.sendall((line + "\n").encode("ascii"))

    # -- decision helpers --------------------------------------------------
    @staticmethod
    def hot(m, kind=None, label=None, atype=None):
        for h in m.get("hotspots", []):
            a = h.get("action") or {}
            if kind is not None and h.get("kind") != kind:
                continue
            if label is not None and label not in (h.get("label") or ""):
                continue
            if atype is not None and a.get("type") != atype:
                continue
            if not h.get("enabled", True):
                continue
            return h
        return None

    def click(self, m, h, note=""):
        x, y = center(h)
        self.send("CLICK %d %d 0" % (x, y))
        self.clicks += 1
        self.last_click_seq = m.get("seq")
        self.log("frame %d: kind=%s click (%d,%d) %s [%s/%s]" % (
            self.frames, m.get("kind"), x, y, note, h.get("kind"), h.get("label")))
        time.sleep(self.args.click_delay)

    def move_to(self, m, region, note=""):
        x, y = center(region)
        self.send("MOVE %d %d" % (x, y))
        self.moves += 1
        self.log("frame %d: MOVE (%d,%d) %s [%s]" % (self.frames, x, y, note, region.get("key")))

    def choose_menu(self, m):
        """Pick a menu item for the current attached menu."""
        items = [h for h in m.get("hotspots", []) if h.get("kind") == "menu_item" and h.get("enabled", True)]
        if not items:
            return None
        strat = self.args.strategy
        bylabel = {h.get("label", ""): h for h in items}
        atype = {h.get("label", ""): (h.get("action") or {}).get("type") for h in items}
        if strat == "end":
            # chain menu: decline with "不连锁" if offered
            for lab in ("不连锁", "取消", "不发动"):
                if lab in bylabel:
                    return bylabel[lab]
            # other menus: close (backdrop) instead of taking an action
            bd = self.hot(m, kind="backdrop", atype="close_menu")
            return bd
        # play: activate a chain (chain_confirm / forced option) or the first useful idle action
        prio = ("通常召唤", "特殊召唤", "直接攻击", "攻击", "发动效果", "变更表示", "盖放魔陷", "盖放怪兽",
                "查看列表")
        for p in prio:
            for h in items:
                lab = h.get("label", "")
                if lab.startswith(p):
                    if p == "查看列表":
                        continue
                    return h
        return items[0]

    def choose_overlay(self, m):
        """Pick inside an overlay selector / view list."""
        if m.get("overlay", {}).get("mode") == "view":
            return self.hot(m, label="关闭") or self.hot(m, label="返回") or self.hot(m, atype="close_overlay")
        # confirm first if enabled (multi-select reached min..max)
        conf = None
        for h in m.get("hotspots", []):
            if (h.get("action") or {}).get("type") == "confirm" and h.get("enabled", True):
                conf = h
                break
        if conf is not None:
            return conf
        # otherwise toggle the first unselected option; single-select clicks submit
        pool = [h for h in m.get("hotspots", []) if h.get("kind") == "option" and h.get("enabled", True)]
        for h in pool:
            if not h.get("selected"):
                return h
        if pool:
            return pool[0]
        # nothing selectable: cancel/close if possible
        for lab in ("取消", "关闭", "返回"):
            h = self.hot(m, label=lab)
            if h:
                return h
        return self.hot(m, atype="cancel") or self.hot(m, atype="close_overlay")

    def choose(self, m):
        """Return a hotspot (CLICK) or a region (MOVE) or None."""
        if m.get("ui") != "direct":
            return None
        kind = m.get("kind")
        if m.get("chain_confirm"):
            if self.args.strategy == "end":
                return self.hot(m, label="否") or self.hot(m, label="不")
            return self.hot(m, label="是")
        if m.get("menu") is not None:
            return self.choose_menu(m)
        if m.get("overlay") is not None:
            return self.choose_overlay(m)
        if kind in ("final", "error") or m.get("finished"):
            return None
        if kind in (None, "loading"):
            return None
        strat = self.args.strategy
        # optional hover test: first idle frame with no hover yet -> MOVE to own hand
        if self.args.hover and kind == "idle" and not m.get("hover") and self._hover_sent_for != m.get("seq"):
            regions = [r for r in m.get("regions", []) if str(r.get("key", "")).startswith("hand:")]
            if not regions:
                regions = [r for r in m.get("regions", []) if str(r.get("key", "")).startswith("field:")]
            if regions:
                self._hover_sent_for = m.get("seq")
                return regions[0]
        if kind == "idle":
            if strat == "end":
                return self.hot(m, kind="action", label="结束回合") or self.hot(m, kind="action", label="进入战斗")
            # play: try untried clickable hand cards first (opens the attached menu)
            for h in m.get("hotspots", []):
                a = h.get("action") or {}
                if h.get("kind") == "card" and a.get("type") == "card_click" and h.get("enabled", True):
                    key = a.get("key")
                    if str(key).startswith("hand:") and key not in self.tried_menu_keys:
                        self.tried_menu_keys.add(key)
                        return h
            return self.hot(m, kind="action", label="进入战斗") or self.hot(m, kind="action", label="结束回合")
        if kind == "battle":
            if strat == "play":
                h = self.hot(m, kind="card", atype="card_click")
                if h is not None:
                    return h
            return (self.hot(m, kind="action", label="结束战斗") or
                    self.hot(m, kind="action", label="进入主要阶段2") or
                    self.hot(m, kind="action", label="进入主要阶段"))
        if kind == "chain":
            if strat == "end":
                h = self.hot(m, kind="action", label="取消操作") or self.hot(m, kind="action", atype="cancel")
                if h is not None:
                    return h
            # forced chain (no cancel) or play: click a candidate card -> menu
            return (self.hot(m, kind="card", atype="card_click") or
                    self.hot(m, kind="option") or self.hot(m, atype="cancel"))
        if kind in ("card", "tribute"):
            if m.get("overlay") is None:
                # field candidates are plain option hotspots (single click submits);
                # multi-select uses a confirm action that becomes enabled at min..max
                for h in m.get("hotspots", []):
                    if (h.get("action") or {}).get("type") == "confirm" and h.get("enabled", True):
                        return h
                for h in m.get("hotspots", []):
                    if h.get("kind") == "option" and h.get("enabled", True) and not h.get("selected"):
                        return h
                return (self.hot(m, kind="option") or self.hot(m, kind="card") or
                        self.hot(m, kind="action", label="取消"))
            return None
        if kind == "place":
            return self.hot(m, kind="place") or self.hot(m, atype="cancel")
        if kind == "position":
            return self.hot(m, kind="option")
        if kind == "effectyn":
            if strat == "end":
                return self.hot(m, kind="option", label="不发动") or self.hot(m, kind="option")
            return self.hot(m, kind="option", label="发动") or self.hot(m, kind="option")
        if kind == "yesno":
            if strat == "end":
                return self.hot(m, kind="option", label="否") or self.hot(m, kind="option")
            return self.hot(m, kind="option", label="是") or self.hot(m, kind="option")
        if kind == "option":
            return self.hot(m, kind="option") or self.hot(m, kind="action")
        # fallback: first enabled button-0 hotspot that is not a card_click
        for h in m.get("hotspots", []):
            if h.get("button", 0) == 0 and h.get("enabled", True) and h.get("kind") not in ("backdrop", "card", "inspect"):
                return h
        return None

    # -- main --------------------------------------------------------------
    def run(self):
        sock = None
        deadline_connect = time.time() + 15
        while time.time() < deadline_connect:
            try:
                sock = socket.create_connection((self.args.host, self.args.port), timeout=5)
                break
            except OSError:
                time.sleep(0.2)
        if sock is None:
            self.log("could not connect to %s:%d" % (self.args.host, self.args.port))
            return 1
        self.sock = sock
        sock.settimeout(5.0)
        deadline = time.time() + self.args.timeout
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
            if self.args.save_frames:
                with open(os.path.join(self.out, "seat%d_%05d.png" % (self.seat, self.frames)), "wb") as f:
                    f.write(png)
            if self.args.save_last:
                with open(os.path.join(self.log_dir, "pvp_last_%d.png" % self.seat), "wb") as f:
                    f.write(png)
            meta = None
            for _ in range(25):
                m = self.read_meta()
                if m:
                    g = m.get("game")
                    if g != self.seen_game:
                        # new game: host_pvp seat frame_seq restarts at 1
                        self.seen_game = g
                        self.game_base = 0
                        self.last_click_seq = -1
                        self.tried_menu_keys = set()
                        self._hover_sent_for = None
                        self.moves = 0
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
            kind = meta.get("kind")
            self.kinds_seen[str(kind)] = self.kinds_seen.get(str(kind), 0) + 1
            if meta.get("menu") is not None:
                self.menu_seen += 1
            if meta.get("overlay") is not None:
                self.overlay_seen += 1
            if meta.get("hover"):
                self.hover_seen += 1
            if kind == "loading":
                self.log("frame %d: loading" % self.frames)
                continue
            if meta.get("finished") or kind in ("final", "error"):
                self.final_meta = meta
                self.log("frame %d: FINAL kind=%s status=%s" % (
                    self.frames, kind, meta.get("status")))
                if self.rematch_left > 0:
                    h = self.hot(meta, label="再来一局")
                    if h is not None:
                        self.rematch_left -= 1
                        self.log("clicking rematch (%d left)" % self.rematch_left)
                        self.click(meta, h, "rematch")
                        self.tried_menu_keys = set()
                        continue
                self.done = True
                break
            if meta.get("seq") == self.last_click_seq:
                continue
            target = self.choose(meta)
            if target is None:
                if self.frames % 5 == 0:
                    self.log("frame %d: kind=%s no action (menu=%r overlay=%r) waiting" % (
                        self.frames, kind, bool(meta.get("menu")), bool(meta.get("overlay"))))
                continue
            if "action" not in target and "x1" in target and "key" in target:
                # hover region (no action dict => region)
                self.move_to(meta, target, "hover")
            else:
                self.click(meta, target, "direct")
        if time.time() >= deadline:
            self.log("TIMEOUT after %.1fs" % self.args.timeout)
        self.log("done: frames=%d clicks=%d moves=%d kinds=%s menu_frames=%d overlay_frames=%d hover_frames=%d elapsed=%.1fs" % (
            self.frames, self.clicks, self.moves, self.kinds_seen, self.menu_seen, self.overlay_seen,
            self.hover_seen, time.time() - self.start))
        try:
            sock.close()
        except OSError:
            pass
        return 0 if self.done else 1


def main(argv=None):
    ap = argparse.ArgumentParser(description="direct-UI seat driver for host_pvp.py --ui direct")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=45888)
    ap.add_argument("--seat", type=int, required=True, choices=(0, 1))
    ap.add_argument("--log-dir", default=None, help="host --log-dir (hotspots_<seat>.json side channel)")
    ap.add_argument("--strategy", choices=("end", "play"), default="end")
    ap.add_argument("--rematch", type=int, default=0)
    ap.add_argument("--timeout", type=float, default=180.0)
    ap.add_argument("--click-delay", type=float, default=0.08)
    ap.add_argument("--hover", action="store_true",
                    help="send MOVE to own hand before the first idle action (exercises hover routing)")
    ap.add_argument("--out", default=None, help="directory for saved frames (default <log-dir>/direct_out)")
    ap.add_argument("--save-frames", action="store_true")
    ap.add_argument("--save-last", action="store_true",
                    help="also overwrite <log-dir>/pvp_last_<seat>.png (debug; default off to avoid host-file races)")
    args = ap.parse_args(argv)
    return Driver(args).run()


if __name__ == "__main__":
    raise SystemExit(main())
