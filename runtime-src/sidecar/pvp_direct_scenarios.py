#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Targeted direct-UI scenarios for a PvP seat (task-22).

Seat 0 connects to `host_pvp.py --ui direct`; a second seat driver (usually
`pvp_direct_driver.py --seat 1 --strategy end`) provides the opponent.  This
script exercises the read/see/click paths that a full game does not guarantee:

  1. MOVE to own extra deck + click it -> attached region menu
  2. menu "查看列表" -> view_list (own extra only) -> paging -> close
  3. menu "特殊召唤" (if legal) -> own-selector overlay -> back
  4. MOVE to own hand + click -> attached hand menu -> backdrop close (no response)
  5. optional hand lookup overlay: when a card prompt with non-field candidates
     appears, save the overlay frame(s) (real game / driver covers the clicks)

It never sends a response of its own except the menu/view interactions above
(closing a menu/overlay does not submit).  All frames/meta are saved as
evidence.  Only the seat's own connection is used.
"""
from __future__ import annotations

import argparse
import json
import os
import socket
import struct
import sys
import time


def recv_exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            return None
        buf += chunk
    return buf


def center(r):
    return (int((r["x1"] + r["x2"]) / 2), int((r["y1"] + r["y2"]) / 2))


class Scenario:
    def __init__(self, args):
        self.args = args
        self.log_dir = os.path.abspath(args.log_dir)
        self.out = os.path.abspath(args.out)
        os.makedirs(self.out, exist_ok=True)
        self.meta_path = os.path.join(self.log_dir, "hotspots_%d.json" % args.seat)
        self.frames = 0
        self.sock = None
        self.last_png = None
        self.last_meta = None

    def log(self, *parts):
        line = " ".join(str(p) for p in parts)
        try:
            print("[%s] " % time.strftime("%H:%M:%S") + line, flush=True)
        except UnicodeEncodeError:
            print(("[%s] " % time.strftime("%H:%M:%S") + line).encode(
                "ascii", "backslashreplace").decode("ascii"), flush=True)

    def read_meta(self):
        try:
            with open(self.meta_path, "r", encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return None

    def wait_meta(self, pred, timeout=20):
        t0 = time.time()
        while time.time() - t0 < timeout:
            m = self.read_meta()
            if m and pred(m):
                return m
            time.sleep(0.03)
        return None

    def save(self, name):
        time.sleep(0.15)  # let the reader thread catch up with the newest frame
        if self.last_png:
            path = os.path.join(self.out, name)
            with open(path, "wb") as f:
                f.write(self.last_png)
            return path
        return None

    def send(self, line):
        self.sock.sendall((line + "\n").encode("ascii"))

    def pump_until(self, pred, timeout=20):
        """Keep reading frames/meta until pred(meta) is true (saves last frame)."""
        t0 = time.time()
        while time.time() - t0 < timeout:
            m = self.read_meta()
            if m and pred(m):
                self.last_meta = m
                return m
            time.sleep(0.03)
        return None

    def reader(self):
        while True:
            hdr = recv_exact(self.sock, 4)
            if hdr is None:
                self.log("server closed")
                return
            n = struct.unpack(">I", hdr)[0]
            png = recv_exact(self.sock, n)
            if png is None:
                return
            self.frames += 1
            self.last_png = png
            # keep the latest meta matching this frame (same seq logic for game 0;
            # scenario only runs in the first game / first idle prompt)
            for _ in range(20):
                m = self.read_meta()
                if m and m.get("seq") == self.frames:
                    self.last_meta = m
                    break
                time.sleep(0.02)

    def click_region(self, r, note=""):
        x, y = center(r)
        self.send("CLICK %d %d 0" % (x, y))
        self.log("CLICK region %s (%d,%d) %s" % (r.get("key"), x, y, note))
        time.sleep(0.12)

    def move_region(self, r, note=""):
        x, y = center(r)
        self.send("MOVE %d %d" % (x, y))
        self.log("MOVE region %s (%d,%d) %s" % (r.get("key"), x, y, note))

    def click_hot(self, h, note=""):
        x, y = center(h)
        self.send("CLICK %d %d 0" % (x, y))
        self.log("CLICK (%d,%d) %s [%s/%s]" % (x, y, note, h.get("kind"), h.get("label")))
        time.sleep(0.12)

    @staticmethod
    def find_region(m, key=None, prefix=None):
        for r in m.get("regions", []):
            k = str(r.get("key", ""))
            if key is not None and k != key:
                continue
            if prefix is not None and not k.startswith(prefix):
                continue
            return r
        return None

    @staticmethod
    def find_hot(m, kind=None, label=None, atype=None):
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

    def run(self):
        self.sock = socket.create_connection((self.args.host, self.args.port), timeout=5)
        self.sock.settimeout(5)
        import threading
        threading.Thread(target=self.reader, daemon=True).start()
        results = {"steps": [], "frames": 0, "ok": False}
        # wait for our first idle prompt with no menu/overlay
        m = self.wait_meta(lambda x: x.get("ui") == "direct" and x.get("kind") == "idle"
                           and x.get("menu") is None and x.get("overlay") is None, 25)
        if not m:
            self.log("no direct idle prompt seen")
            return 1
        self.save("01-idle.png")
        results["steps"].append({"step": "idle", "seq": m.get("seq"), "status": m.get("status"),
                                 "hand_keys": [r.get("key") for r in m.get("regions", [])
                                               if str(r.get("key", "")).startswith("hand:")]})
        self.log("idle seq=%s status=%s hand_regions=%s" % (
            m.get("seq"), m.get("status"), results["steps"][-1]["hand_keys"]))
        # 1) extra region -> hover -> attached menu
        r = self.find_region(m, key="extra")
        if r:
            self.move_region(r, "hover extra")
            m = self.wait_meta(lambda x: (x.get("hover") or {}).get("key") == "extra", 5) or self.read_meta()
            self.save("02-hover-extra.png")
            self.log("hover extra -> hover=%r" % (m.get("hover"),))
            results["steps"].append({"step": "hover_extra", "hover": m.get("hover")})
            self.click_region(r, "open extra list/menu")
            m = self.wait_meta(lambda x: x.get("menu") is not None or x.get("overlay") is not None, 6) or self.read_meta()
            # task-25: single-click GY/removed/extra: when "查看列表" is the only
            # available action the hotspot itself is view_list and the overlay opens
            # directly (no attached menu).  With prompt actions the menu appears.
            if m.get("overlay") is not None:
                self.save("03-extra-single-view.png")
                self.log("extra single-click view_list overlay=%r" % (m.get("overlay"),))
                results["steps"].append({"step": "extra_single_click_view", "overlay": m.get("overlay")})
            else:
                self.save("03-extra-menu.png")
                items = [(h.get("label"), (h.get("action") or {}).get("type"))
                         for h in m.get("hotspots", []) if h.get("kind") == "menu_item"]
                self.log("extra menu items=%r" % (items,))
                results["steps"].append({"step": "extra_menu", "items": items})
                hv = self.find_hot(m, kind="menu_item", label="查看列表")
                if hv:
                    self.click_hot(hv, "view extra list")
                    m = self.wait_meta(lambda x: x.get("overlay") is not None, 6) or self.read_meta()
            if m.get("overlay") is not None:
                self.save("04-extra-view.png")
                self.log("extra view overlay=%r" % (m.get("overlay"),))
                results["steps"].append({"step": "extra_view", "overlay": m.get("overlay")})
                hn = self.find_hot(m, label="下一页")
                if hn:
                    self.click_hot(hn, "next page")
                    m = self.wait_meta(lambda x: (x.get("overlay") or {}).get("page") == 2, 5) or self.read_meta()
                    self.save("05-extra-view-page2.png")
                    self.log("extra view page 2 overlay=%r" % (m.get("overlay"),))
                    results["steps"].append({"step": "extra_view_page2", "overlay": m.get("overlay")})
                hc = self.find_hot(m, label="关闭") or self.find_hot(m, atype="close_overlay")
                if hc:
                    self.click_hot(hc, "close view")
                    m = self.wait_meta(lambda x: x.get("overlay") is None and x.get("menu") is None, 6) or self.read_meta()
            hs = self.find_hot(m, kind="menu_item", label="特殊召唤")
            if hs:
                # reopen extra menu if the view close also closed it
                if m.get("menu") is None:
                    m = self.wait_meta(lambda x: x.get("kind") == "idle" and x.get("menu") is None, 6) or self.read_meta()
                    r2 = self.find_region(m, key="extra")
                    if r2:
                        self.click_region(r2, "reopen extra menu")
                        m = self.wait_meta(lambda x: x.get("menu") is not None or x.get("overlay") is not None, 6) or self.read_meta()
                        hs = self.find_hot(m, kind="menu_item", label="特殊召唤")
                if hs:
                    self.click_hot(hs, "extra special summon list")
                    m = self.wait_meta(lambda x: x.get("overlay") is not None, 6) or self.read_meta()
                    self.save("06-extra-summon-selector.png")
                    self.log("extra summon selector overlay=%r" % (m.get("overlay"),))
                    results["steps"].append({"step": "extra_selector", "overlay": m.get("overlay")})
                    hb = self.find_hot(m, label="返回") or self.find_hot(m, label="关闭") or self.find_hot(m, atype="close_overlay")
                    if hb:
                        self.click_hot(hb, "back out of own selector")
                        m = self.wait_meta(lambda x: x.get("overlay") is None and x.get("menu") is None, 6) or self.read_meta()
        else:
            self.log("no extra region on idle prompt")
        # 2) hand card -> hover -> attached menu -> backdrop close (no response)
        m = self.wait_meta(lambda x: x.get("kind") == "idle" and x.get("menu") is None
                           and x.get("overlay") is None, 8) or self.read_meta()
        r = self.find_region(m, prefix="hand:")
        if r:
            self.move_region(r, "hover hand")
            m = self.wait_meta(lambda x: (x.get("hover") or {}).get("key") == r.get("key"), 5) or self.read_meta()
            self.save("07-hover-hand.png")
            self.log("hover hand -> hover=%r" % (m.get("hover"),))
            results["steps"].append({"step": "hover_hand", "hover": m.get("hover")})
            self.click_region(r, "open hand menu")
            m = self.wait_meta(lambda x: x.get("menu") is not None, 6) or self.read_meta()
            self.save("08-hand-menu.png")
            items = [(h.get("label"), (h.get("action") or {}).get("type"))
                     for h in m.get("hotspots", []) if h.get("kind") == "menu_item"]
            self.log("hand menu items=%r" % (items,))
            results["steps"].append({"step": "hand_menu", "items": items})
            bd = self.find_hot(m, kind="backdrop", atype="close_menu")
            if bd:
                self.click_hot(bd, "close menu (no response)")
                m = self.wait_meta(lambda x: x.get("menu") is None, 5) or self.read_meta()
                self.save("09-menu-closed.png")
                results["steps"].append({"step": "menu_closed", "menu": m.get("menu")})
            else:
                self.log("no backdrop close hotspot; closing via close_menu hot")
        else:
            self.log("no hand region on idle prompt")
        results["frames"] = self.frames
        results["ok"] = True
        with open(os.path.join(self.out, "scenario_summary.json"), "w", encoding="utf-8") as f:
            json.dump(results, f, ensure_ascii=False, indent=2)
        self.log("scenario done: %r" % (results,))
        return 0


def main(argv=None):
    ap = argparse.ArgumentParser(description="targeted direct-UI scenarios for one PvP seat")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=45888)
    ap.add_argument("--seat", type=int, default=0)
    ap.add_argument("--log-dir", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args(argv)
    return Scenario(args).run()


if __name__ == "__main__":
    sys.exit(main())
