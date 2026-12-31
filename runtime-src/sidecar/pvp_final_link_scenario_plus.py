#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""PvP direct-UI scenario for task-25 fixes: Linkuriboh extra summon + unselect
material prompt + single-click GY/removed/extra view lists.

Seat 0 connects to `host_pvp.py --ui direct --deck0 e0/direct/extra_test.ydk`
(40x 传说的白石 main; Linkuriboh in extra).  A second seat (`pvp_direct_driver.py
--seat 1 --strategy end`) provides the opponent and never ends the turn before
seat 0 finishes.  The scenario:

  1. initial idle: click extra (only 查看列表 available) -> overlay opens directly
     (no attached menu), page/close  [single-click view_list];
  2. normal summon 传说的白石 (hand -> 通常召唤 -> place);
  3. click extra -> attached menu with 特殊召唤/查看列表 -> 特殊召唤 -> selector;
  4. pick Linkuriboh -> SELECT_UNSELECT_CARD prompt (kind=unselect): click the
     material option, click 完成选择 (confirm), place the Link monster;
  5. after Linkuriboh is on the field (GY has the material), single-click own
     GY / extra / removed / opponent GY -> direct view_list overlays.

Frames saved include the unselect material selector and both seat mirrors are
saved by the host's --save-frames (seat0/seat1 in hostlogs/pvp_frames).
"""
from __future__ import annotations

import argparse
import json
import os
import socket
import struct
import sys
import threading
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


class LinkScenario:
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
                self.last_meta = m
                return m
            time.sleep(0.03)
        return None

    def save(self, name):
        time.sleep(0.15)
        if self.last_png:
            with open(os.path.join(self.out, name), "wb") as f:
                f.write(self.last_png)
            return name
        return None

    def send(self, line):
        self.sock.sendall((line + "\n").encode("ascii"))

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
            for _ in range(20):
                m = self.read_meta()
                if m and m.get("seq") == self.frames:
                    self.last_meta = m
                    break
                time.sleep(0.02)

    def click(self, h_or_r, note=""):
        x, y = center(h_or_r)
        self.send("CLICK %d %d 0" % (x, y))
        self.log("CLICK (%d,%d) %s [key=%s kind=%s label=%s]" % (
            x, y, note, h_or_r.get("key", "-"), h_or_r.get("kind", "-"), h_or_r.get("label", "-")))
        time.sleep(0.12)

    def move(self, r, note=""):
        x, y = center(r)
        self.send("MOVE %d %d" % (x, y))
        self.log("MOVE (%d,%d) %s [key=%s]" % (x, y, note, r.get("key")))
        time.sleep(0.1)

    @staticmethod
    def region(m, key=None, prefix=None, title=None):
        for r in m.get("regions", []):
            k = str(r.get("key", ""))
            if key is not None and k != key:
                continue
            if prefix is not None and not k.startswith(prefix):
                continue
            if title is not None and title not in str(r.get("title", "")):
                continue
            return r
        return None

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

    def close_overlay(self, m, note="close view"):
        hc = self.hot(m, label="关闭") or self.hot(m, atype="close_overlay")
        if hc is None:
            hc = self.hot(m, kind="backdrop")
        if hc is not None:
            self.click(hc, note)
            return self.wait_meta(lambda x: x.get("overlay") is None and x.get("menu") is None, 6) or self.read_meta()
        self.log("no close hotspot for overlay")
        return m

    def idle(self, timeout=10):
        return self.wait_meta(lambda x: x.get("kind") == "idle" and x.get("menu") is None
                              and x.get("overlay") is None and x.get("seq", 0) > 3, timeout)

    def run(self):
        self.sock = socket.create_connection((self.args.host, self.args.port), timeout=5)
        self.sock.settimeout(5)
        threading.Thread(target=self.reader, daemon=True).start()
        res = {"steps": [], "frames": 0, "ok": False}
        m = self.wait_meta(lambda x: x.get("ui") == "direct" and x.get("kind") == "idle"
                           and x.get("menu") is None and x.get("overlay") is None, 25)
        if not m:
            self.log("no direct idle prompt")
            return 1
        self.save("01-idle.png")

        # 1) single-click extra (no special summon yet) -> direct view list
        r = self.region(m, key="extra")
        self.move(r, "hover extra")
        self.click(r, "single-click extra")
        m = self.wait_meta(lambda x: x.get("overlay") is not None or x.get("menu") is not None, 6) or self.read_meta()
        if m.get("overlay") is not None:
            self.save("02-extra-single-view.png")
            self.log("extra single-click overlay=%r" % (m.get("overlay"),))
            res["steps"].append({"step": "extra_single_click", "overlay": m.get("overlay")})
            hn = self.hot(m, label="下一页")
            if hn:
                self.click(hn, "next page")
                m = self.wait_meta(lambda x: (x.get("overlay") or {}).get("page") == 2, 5) or self.read_meta()
                self.save("03-extra-page2.png")
            m = self.close_overlay(m)
        else:
            self.save("02-extra-menu.png")
            self.log("extra menu (unexpected at initial idle) items=%r" % (
                [(h.get("label"), (h.get("action") or {}).get("type"))
                 for h in m.get("hotspots", []) if h.get("kind") == "menu_item"],))
            hv = self.hot(m, kind="menu_item", label="查看列表")
            if hv:
                self.click(hv, "view extra")
                m = self.wait_meta(lambda x: x.get("overlay") is not None, 6) or self.read_meta()
                self.save("02-extra-view.png")
                m = self.close_overlay(m)

        # 2) normal summon 传说的白石
        m = self.idle() or self.read_meta()
        r = self.region(m, prefix="hand:", title="传说的白石") or self.region(m, prefix="hand:")
        if r is None:
            self.log("no hand region")
            return 2
        self.move(r, "hover tuner")
        self.click(r, "open hand menu")
        m = self.wait_meta(lambda x: x.get("menu") is not None, 6) or self.read_meta()
        self.save("04-hand-menu.png")
        hs = self.hot(m, kind="menu_item", label="通常召唤")
        if hs is None:
            self.log("no 通常召唤 item; menu items=%r" % (
                [(h.get("label"), (h.get("action") or {}).get("type"))
                 for h in m.get("hotspots", []) if h.get("kind") == "menu_item"],))
            return 3
        self.click(hs, "normal summon tuner")
        m = self.wait_meta(lambda x: x.get("kind") == "place", 6) or self.read_meta()
        self.save("05-place-tuner.png")
        hp = self.hot(m, kind="place")
        if hp is None:
            self.log("no place hotspot")
            return 4
        self.click(hp, "place tuner")
        m = self.wait_meta(lambda x: x.get("kind") == "idle" and x.get("seq", 0) > 3, 8) or self.read_meta()
        self.save("06-idle-with-tuner.png")
        res["steps"].append({"step": "normal_summon", "tuner": r.get("key")})

        # 3) extra -> menu -> 特殊召唤 -> selector
        r = self.region(m, key="extra")
        self.move(r, "hover extra (special summon legal)")
        self.click(r, "open extra menu")
        m = self.wait_meta(lambda x: x.get("menu") is not None or x.get("overlay") is not None, 6) or self.read_meta()
        self.save("07-extra-menu.png")
        items = [(h.get("label"), (h.get("action") or {}).get("type"))
                 for h in m.get("hotspots", []) if h.get("kind") == "menu_item"]
        self.log("extra menu items=%r" % (items,))
        res["steps"].append({"step": "extra_menu", "items": items})
        hs = self.hot(m, kind="menu_item", label="特殊召唤")
        if hs is None:
            self.log("no 特殊召唤 menu item")
            return 5
        self.click(hs, "extra special summon")
        m = self.wait_meta(lambda x: x.get("overlay") is not None, 6) or self.read_meta()
        self.save("08-extra-summon-selector.png")
        self.log("selector overlay=%r options=%r" % (
            m.get("overlay"), [(h.get("kind"), (h.get("action") or {}).get("type"), h.get("label"))
                               for h in m.get("hotspots", []) if (h.get("action") or {}).get("type") == "option"][:5]))
        opt = self.hot(m, atype="option") or self.hot(m, kind="option")
        if opt is None:
            self.log("no selector option")
            return 6
        self.click(opt, "pick Linkuriboh")
        m = self.wait_meta(lambda x: x.get("kind") == "unselect", 8) or self.read_meta()
        self.save("09-unselect-prompt.png")
        self.log("unselect: kind=%r options=%r actions=%r" % (
            m.get("kind"), [(o.get("index"), o.get("label"), o.get("selected")) for o in m.get("options", [])],
            [(a.get("label"), a.get("action"), a.get("enabled")) for a in m.get("actions", [])]))
        res["steps"].append({"step": "unselect_prompt",
                             "options": [(o.get("index"), o.get("label"), o.get("selected"))
                                         for o in m.get("options", [])],
                             "actions": [(a.get("label"), a.get("action"), a.get("enabled"))
                                         for a in m.get("actions", [])]})

        # 4) resolve unselect (ONE index per click; no confirm for Linkuriboh) and place
        done_link = False
        for _ in range(14):
            kind = m.get("kind")
            if kind == "unselect":
                sel = [o.get("index") for o in m.get("options", []) if not o.get("selected")]
                if sel:
                    hopt = next((h for h in m.get("hotspots", [])
                                 if (h.get("action") or {}).get("type") == "option"
                                 and (h.get("action") or {}).get("index") == sel[0]), None)
                    if hopt is not None:
                        self.click(hopt, "select material option %s" % sel[0])
                        self.save("10-material-selected.png")
                        m = self.wait_meta(lambda x: x.get("seq") != m.get("seq") and x.get("kind") is not None, 8) or self.read_meta()
                        continue
                hfin = self.hot(m, atype="submit") or self.hot(m, atype="cancel")
                if hfin is None:
                    self.log("no material option or finish/cancel in unselect; actions=%r" % (m.get("actions"),))
                    return 7
                self.click(hfin, "finish/cancel unselect")
                m = self.wait_meta(lambda x: x.get("seq") != m.get("seq") and x.get("kind") is not None, 8) or self.read_meta()
                continue
            if kind == "place":
                self.save("11-place-link.png")
                hp = self.hot(m, kind="place")
                if hp is None:
                    self.log("no place hotspot for link")
                    return 8
                self.click(hp, "place link monster")
                m = self.wait_meta(lambda x: x.get("seq", 0) != m.get("seq", 0) and x.get("kind") is not None, 8) or self.read_meta()
                continue
            if kind in ("card", "tribute"):
                self.save("11-%s.png" % kind)
                hop = self.hot(m, atype="option")
                if hop is None:
                    self.log("no option in %s" % kind)
                    return 9
                self.click(hop, "%s option" % kind)
                m = self.wait_meta(lambda x: x.get("seq", 0) != m.get("seq", 0) and x.get("kind") is not None, 8) or self.read_meta()
                continue
            if m.get("overlay") is not None:
                hop = self.hot(m, atype="option") or self.hot(m, kind="option")
                if hop is None:
                    self.log("no overlay option")
                    return 10
                self.click(hop, "overlay option")
                m = self.wait_meta(lambda x: x.get("seq", 0) != m.get("seq", 0) and x.get("kind") is not None, 8) or self.read_meta()
                continue
            if kind == "idle":
                done_link = True
                break
            # other prompt (position/effectyn/yesno/option): try first option / confirm
            hop = self.hot(m, atype="option") or self.hot(m, atype="confirm")
            if hop is not None:
                self.click(hop, "generic option")
                m = self.wait_meta(lambda x: x.get("seq", 0) != m.get("seq", 0), 8) or self.read_meta()
                continue
            time.sleep(0.3)
            m = self.read_meta() or m
        m = self.wait_meta(lambda x: x.get("kind") == "idle" and x.get("menu") is None
                           and x.get("overlay") is None, 8) or self.read_meta()
        self.save("12-after-link.png")
        self.log("after link: done=%s idle kind=%r seq=%r" % (done_link, m.get("kind"), m.get("seq")))
        res["steps"].append({"step": "link_done", "idle": done_link, "kind": m.get("kind")})

        # 5) single-click view lists after Linkuriboh (GY has the material)
        for zone, fname, label in (("grave", "13-grave-single-view.png", "GY"),
                                   ("extra", "14-extra-single-view.png", "extra"),
                                   ("removed", "15-removed-single-view.png", "removed"),
                                   ("opp_grave", "16-opp-grave-single-view.png", "opp GY"), ("opp_removed", "17-opp-removed-single-view.png", "opp removed")):
            m = self.wait_meta(lambda x: x.get("kind") == "idle" and x.get("menu") is None
                               and x.get("overlay") is None, 6) or self.read_meta()
            r = self.region(m, key=zone)
            if r is None:
                continue
            self.move(r, "hover %s" % label)
            self.click(r, "single-click %s" % label)
            m = self.wait_meta(lambda x: x.get("overlay") is not None or x.get("menu") is not None, 6) or self.read_meta()
            if m.get("overlay") is not None:
                self.save(fname)
                self.log("%s single-click overlay=%r" % (label, m.get("overlay")))
                res["steps"].append({"step": "%s_single_click" % zone, "overlay": m.get("overlay")})
                m = self.close_overlay(m)
            else:
                self.save(fname.replace(".png", "-menu.png"))
                items = [(h.get("label"), (h.get("action") or {}).get("type"))
                         for h in m.get("hotspots", []) if h.get("kind") == "menu_item"]
                self.log("%s menu items=%r" % (label, items))
                res["steps"].append({"step": "%s_menu" % zone, "items": items})
                hv = self.hot(m, kind="menu_item", label="查看列表")
                if hv is not None:
                    self.click(hv, "view %s" % label)
                    m = self.wait_meta(lambda x: x.get("overlay") is not None, 6) or self.read_meta()
                    self.save(fname)
                    res["steps"].append({"step": "%s_view" % zone, "overlay": m.get("overlay")})
                    m = self.close_overlay(m)
        res["frames"] = self.frames
        res["ok"] = bool(done_link)
        with open(os.path.join(self.out, "link_scenario_summary.json"), "w", encoding="utf-8") as f:
            json.dump(res, f, ensure_ascii=False, indent=2)
        self.log("link scenario done: %r" % (res,))
        return 0 if res["ok"] else 11


def main(argv=None):
    ap = argparse.ArgumentParser(description="PvP direct Linkuriboh/unselect/single-click scenario")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=45888)
    ap.add_argument("--seat", type=int, default=0)
    ap.add_argument("--log-dir", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args(argv)
    return LinkScenario(args).run()


if __name__ == "__main__":
    sys.exit(main())

