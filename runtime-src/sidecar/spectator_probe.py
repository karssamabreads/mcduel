#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Read-only observer probe for host_pvp.py (acts as the 3rd+ connection).

The real mod only needs `[u32 BE len][PNG]` frames, so this probe does the
same: it connects, decodes frames, optionally sends CLICKs (which the host must
ignore), and audits every received public frame against the host's local debug
side channel (`hotspots_observer.json`, `observer_audit_*.jsonl`, saved
`pvp_frames/observer_*.png`).  It does not import the sidecar or the core.

What it verifies per frame:
  * every game frame matches an observer audit record whose `hand_codes` for
    BOTH players is empty, with 0 options / 0 actions / 0 buttons / 0 hotspots;
  * loading / waiting frames have role=observer, no options/buttons/hotspots;
  * no "你"/"对手" seat perspective appears in observer status/label/log;
  * observer CLICKs are sent while a seat prompt is pending (host log must show
    "observer CLICK ignored") and the duel still ends normally.
Pixel-level "every hand slot is a card back" is checked by
verify_observer_frames.py from the saved frames + audit.

Usage:
  python spectator_probe.py --port 45877 --out <dir> --log-dir <host log dir>
      [--send-clicks] [--stop-after-finals 1] [--linger 5] [--timeout 180]
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import socket
import struct
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_LOG_DIR = os.path.join(HERE, "logs")


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def recv_exact(sock, n, deadline):
    """Return (bytes|None, status) with status ok / timeout / eof / error."""
    buf = b""
    while len(buf) < n:
        if time.time() > deadline:
            return None, "timeout"
        try:
            chunk = sock.recv(n - len(buf))
        except socket.timeout:
            continue
        except OSError:
            return None, "error"
        if not chunk:
            return None, "eof"
        buf += chunk
    return buf, "ok"


class Probe:
    def __init__(self, args):
        self.args = args
        self.out = os.path.abspath(args.out)
        self.log_dir = os.path.abspath(args.log_dir) if args.log_dir else DEFAULT_LOG_DIR
        os.makedirs(self.out, exist_ok=True)
        self.frames = 0
        self.finals = 0
        self.records = []
        self.violations = []
        self.clicks = []
        self.unmatched = []
        self.server_closed = False
        self.file_index = {}      # sha256 -> (seq, kind, path)
        self.audit = {}           # seq -> audit record
        self.audit_path = None
        self.audit_mtime = 0.0
        self.frame_paths = []
        self._last_click = 0.0
        self._click_n = 0
        # task-22 follow-up: optional public-direct hover (MOVE) checks
        self.moves = []
        self.hover_checks = []
        self._last_move = 0.0
        self._move_n = 0
        self._move_pending = None
        self._hover_done = {}
        self.start = time.time()

    # -- host debug side channel (read-only) -------------------------------
    def refresh_file_index(self):
        fdir = os.path.join(self.log_dir, "pvp_frames")
        try:
            names = [n for n in os.listdir(fdir) if n.startswith("observer_") and n.endswith(".png")]
        except OSError:
            return
        for name in names:
            path = os.path.join(fdir, name)
            if path in self.file_index:
                continue
            try:
                with open(path, "rb") as f:
                    data = f.read()
            except OSError:
                continue
            parts = name[:-4].split("_")
            try:
                seq = int(parts[1])
            except (IndexError, ValueError):
                continue
            kind = "_".join(parts[2:]) or "?"
            self.file_index[path] = (seq, kind, sha256(data))

    def _by_hash(self, digest):
        for path, (seq, kind, h) in self.file_index.items():
            if h == digest:
                return seq, kind, path
        return None

    def refresh_audit(self):
        try:
            cands = [n for n in os.listdir(self.log_dir)
                     if n.startswith("observer_audit_") and n.endswith(".jsonl")]
            if not cands:
                return
            path = os.path.join(self.log_dir, max(
                cands, key=lambda n: os.path.getmtime(os.path.join(self.log_dir, n))))
        except OSError:
            return
        try:
            mtime = os.path.getmtime(path)
        except OSError:
            return
        if path == self.audit_path and mtime == self.audit_mtime:
            return
        self.audit_path = path
        self.audit_mtime = mtime
        recs = {}
        try:
            with open(path, "r", encoding="utf-8") as f:
                for line in f:
                    line = line.strip()
                    if not line:
                        continue
                    try:
                        rec = json.loads(line)
                    except ValueError:
                        continue
                    if "frame" in rec:
                        recs[rec["frame"]] = rec
        except OSError:
            return
        self.audit = recs

    def read_json(self, name):
        try:
            with open(os.path.join(self.log_dir, name), "r", encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return None

    # -- auditing ----------------------------------------------------------
    def _check_text(self, where, text):
        if text is None:
            return
        s = str(text)
        for w in ("你", "对手"):
            if w in s:
                self.violations.append("%s contains seat perspective %r: %r" % (where, w, s[:120]))

    def _check_direct_regions(self, where, regions, hover):
        """Public-direct privacy: no hand regions, hidden regions code=None,
        no seat perspective in titles/hover; hover key must be a known region."""
        keys = set()
        for r in (regions or []):
            key = str(r.get("key", ""))
            keys.add(key)
            if key.startswith("hand:"):
                self.violations.append("%s: public direct regions contain a hand region %r" % (where, key))
            if r.get("hidden") and r.get("code") is not None:
                self.violations.append("%s: hidden region %r leaked code %r" % (where, key, r.get("code")))
            self._check_text("%s region title" % where, r.get("title"))
        if hover is not None:
            self._check_text("%s hover title" % where, hover.get("title"))
            if hover.get("key") not in keys:
                self.violations.append("%s: hover key %r not in public regions" % (where, hover.get("key")))
            # a hidden target must stay masked (no code); a code-bearing hover must not be a masked title
            if hover.get("code") is not None and str(hover.get("title", "")) in ("盖卡",):
                self.violations.append("%s: hover of %r leaked code %r" % (where, hover.get("title"), hover.get("code")))

    def audit_game_frame(self, seq, kind, rec):
        is_direct = rec.get("ui") == "direct"
        if is_direct:
            self._check_direct_regions("frame %s (direct)" % seq, rec.get("regions"), rec.get("hover"))
        if rec.get("hand_codes") != [[], []]:
            self.violations.append("frame %s: observer hand_codes not empty: %r" % (seq, rec.get("hand_codes")))
        for key in ("options", "actions", "buttons"):
            if rec.get(key, 0) != 0:
                self.violations.append("frame %s: observer %s=%r" % (seq, key, rec.get(key)))
        if rec.get("hotspots"):
            self.violations.append("frame %s: observer hotspots=%r" % (seq, rec.get("hotspots")))
        allowed = (None, "final") if is_direct else ("spectator", "final")
        if rec.get("kind") not in allowed:
            self.violations.append("frame %s: unexpected public kind %r" % (seq, rec.get("kind")))
        self._check_text("frame %s status" % seq, rec.get("status"))
        self._check_text("frame %s label" % seq, rec.get("label"))
        for line in rec.get("log", []):
            self._check_text("frame %s log" % seq, line)

    def audit_meta_frame(self, meta, label):
        if not meta:
            return False
        if meta.get("role") != "observer" or not meta.get("spectator"):
            self.violations.append("%s: meta role/spectator wrong: %r" % (label, meta.get("role")))
        for key in ("options", "actions", "buttons", "hotspots"):
            if meta.get(key):
                self.violations.append("%s: meta %s non-empty: %r" % (label, key, meta.get(key)))
        hc = meta.get("hand_codes")
        if hc is not None and any(hc):
            self.violations.append("%s: meta hand_codes non-empty: %r" % (label, hc))
        if meta.get("ui") == "direct":
            self._check_direct_regions("%s meta (direct)" % label, meta.get("regions"), meta.get("hover"))
        self._check_text("%s status" % label, meta.get("status"))
        self._check_text("%s label" % label, meta.get("label"))
        return True

    # -- ignored CLICK test ------------------------------------------------
    def maybe_send_click(self, sock):
        if not self.args.send_clicks:
            return
        now = time.time()
        if now - self._last_click < self.args.click_cooldown:
            return
        target = None
        for seat in (0, 1):
            m = self.read_json("hotspots_%d.json" % seat)
            if not m or m.get("finished") or m.get("kind") in (None, "loading", "final", "error"):
                continue
            for h in m.get("hotspots", []):
                if h.get("button", 0) == 0 and h.get("kind") in ("option", "action", "place"):
                    target = ((h["x1"] + h["x2"]) // 2, (h["y1"] + h["y2"]) // 2,
                              "seat%d %s %r" % (seat, h.get("kind"), h.get("label")))
                    break
            if target:
                break
        if target is None:
            target = (640, 360, "center")
        self._click_n += 1
        line = "CLICK %d %d 0\n" % (target[0], target[1])
        try:
            sock.sendall(line.encode("ascii"))
        except OSError as e:
            self.violations.append("failed to send ignored CLICK: %r" % (e,))
            return
        self._last_click = now
        self.clicks.append({"n": self._click_n, "x": target[0], "y": target[1],
                            "target": target[2], "at": round(now - self.start, 2)})

    # -- public-direct hover test (MOVE only; never CLICK/inspect) ----------
    def maybe_send_move(self, sock, meta):
        """Send observer MOVE lines to verify public-only hover (--send-moves).

        Three checks, in order:
          1. empty_hand: MOVE over the opponent hand area (no public region) must
             leave hover empty -- hand backs are not hoverable;
          2. public: MOVE over a face-up public field card must set hover to that
             card's code/title (left panel card info for public cards only);
          3. hidden: MOVE over a hidden pile (e.g. opponent deck) must set hover
             with code=None (masked) -- never a real card code.
        MOVE never enters the click queue; the host only re-renders the public
        observer frame (OBSERVER MOVE in the host log).
        """
        if not self.args.send_moves or not meta or meta.get("ui") != "direct":
            return
        now = time.time()
        if self._move_pending is not None:
            p = self._move_pending
            hov = meta.get("hover")
            ok = False
            if p["kind"] == "empty_hand":
                ok = hov is None
            elif p["kind"] == "public":
                ok = bool(hov and hov.get("key") == p["key"] and hov.get("code") == p["code"]
                          and hov.get("title") == p["title"])
            elif p["kind"] == "hidden":
                ok = bool(hov and hov.get("key") == p["key"] and hov.get("code") is None)
            if ok:
                self._hover_done[p["kind"]] = True
                self.hover_checks.append({
                    "kind": p["kind"], "target_key": p.get("key"), "target_code": p.get("code"),
                    "target_title": p.get("title"), "got": dict(hov) if hov else None,
                    "at": round(now - self.start, 2), "ok": True})
                self._move_pending = None
                self._last_move = now
            elif now - p["t"] > 3.0:
                self.violations.append("observer hover check %s failed: target=%r got=%r" % (
                    p["kind"], p.get("key"), hov))
                self._hover_done[p["kind"]] = "failed"
                self._move_pending = None
                self._last_move = now
            return
        if now - self._last_move < self.args.move_cooldown:
            return
        target = None
        if "empty_hand" not in self._hover_done:
            counts = meta.get("hand_counts") or [0, 0]
            if counts[1] > 0:
                target = {"kind": "empty_hand", "x": 694, "y": 48, "key": None,
                          "code": None, "title": None,
                          "why": "opponent hand area (20x28 backs, no region)"}
        if target is None and "public" not in self._hover_done:
            regs = [r for r in meta.get("regions", [])
                    if r.get("code") is not None and not r.get("hidden")
                    and str(r.get("key", "")).startswith("field:")]
            if regs:
                r = regs[0]
                target = {"kind": "public", "x": (r["x1"] + r["x2"]) // 2,
                          "y": (r["y1"] + r["y2"]) // 2, "key": r["key"],
                          "code": r.get("code"), "title": r.get("title", ""),
                          "why": "face-up public field card"}
        if target is None and "hidden" not in self._hover_done:
            regs = [r for r in meta.get("regions", [])
                    if r.get("hidden") and r.get("code") is None
                    and str(r.get("key", "")) in ("opp_deck", "deck", "opp_extra", "extra",
                                                   "opp_removed", "removed", "opp_grave", "grave")]
            if regs:
                r = sorted(regs, key=lambda x: 0 if x.get("key") in ("opp_deck", "deck") else 1)[0]
                target = {"kind": "hidden", "x": (r["x1"] + r["x2"]) // 2,
                          "y": (r["y1"] + r["y2"]) // 2, "key": r["key"],
                          "code": r.get("code"), "title": r.get("title", ""),
                          "why": "hidden pile (code=None expected)"}
        if target is None:
            return
        self._move_n += 1
        line = "MOVE %d %d\n" % (target["x"], target["y"])
        try:
            sock.sendall(line.encode("ascii"))
        except OSError as e:
            self.violations.append("failed to send observer MOVE: %r" % (e,))
            return
        self._last_move = now
        self._move_pending = {"kind": target["kind"], "key": target.get("key"),
                              "code": target.get("code"), "title": target.get("title"),
                              "x": target["x"], "y": target["y"], "t": now, "n": self._move_n}
        self.moves.append({"n": self._move_n, "kind": target["kind"], "x": target["x"],
                           "y": target["y"], "target_key": target.get("key"),
                           "target_code": target.get("code"), "why": target.get("why", ""),
                           "at": round(now - self.start, 2)})

    # -- main --------------------------------------------------------------
    def run(self):
        deadline = time.time() + self.args.timeout
        sock = None
        connect_deadline = min(deadline, time.time() + 15.0)
        while time.time() < connect_deadline:
            try:
                sock = socket.create_connection((self.args.host, self.args.port), timeout=3)
                break
            except OSError:
                time.sleep(0.2)
        if sock is None:
            self.violations.append("could not connect to %s:%d" % (self.args.host, self.args.port))
            return self.finish()
        sock.settimeout(0.5)
        stop_deadline = None
        try:
            while time.time() < deadline:
                if stop_deadline is not None and time.time() >= stop_deadline:
                    break
                if self.args.max_frames and self.frames >= self.args.max_frames:
                    break
                hdr, st = recv_exact(sock, 4, deadline)
                if st != "ok":
                    if st in ("eof", "error"):
                        self.server_closed = True
                    break
                n = struct.unpack(">I", hdr)[0]
                if n <= 0 or n > 20 * 1024 * 1024:
                    self.violations.append("bad frame length %d" % n)
                    break
                png, st = recv_exact(sock, n, deadline)
                if st != "ok":
                    self.violations.append("short frame (%s)" % st)
                    break
                self.frames += 1
                frame_path = os.path.join(self.out, "obs_%05d.png" % self.frames)
                with open(frame_path, "wb") as f:
                    f.write(png)
                self.frame_paths.append(frame_path)
                digest = sha256(png)
                self.refresh_file_index()
                self.refresh_audit()
                hit = self._by_hash(digest)
                seq = kind = None
                rec = None
                if hit is not None:
                    seq, kind, _host_path = hit
                    rec = self.audit.get(seq)
                meta = self.read_json("hotspots_observer.json")
                if rec is not None:
                    self.audit_game_frame(seq, kind, rec)
                    info = {"n": self.frames, "seq": seq, "kind": rec.get("kind"),
                            "ui": rec.get("ui"), "hover": rec.get("hover"),
                            "hand_counts": rec.get("hand_counts"), "hand_codes": rec.get("hand_codes"),
                            "status": rec.get("status"), "finished": rec.get("finished"),
                            "source": "audit"}
                elif hit is not None:
                    # host saved the frame, but it is a loading frame (not audited)
                    self.audit_meta_frame(meta, "frame %s loading" % self.frames)
                    info = {"n": self.frames, "seq": seq, "kind": kind or "loading",
                            "hand_counts": meta.get("hand_counts") if meta else None,
                            "hand_codes": meta.get("hand_codes") if meta else None,
                            "status": meta.get("status") if meta else None,
                            "finished": False, "source": "host-saved-frame"}
                else:
                    # waiting-for-players frame (not saved as a numbered frame).
                    # The host writes the observables atomically, but a frame may
                    # reach us in the tiny window before hotspots_observer.json is
                    # replaced; if the bytes equal the host's current pvp_last_observer
                    # loading image, classify it as the waiting frame instead of a
                    # spurious unmatched frame.
                    last_is_same = False
                    try:
                        with open(os.path.join(self.log_dir, "pvp_last_observer.png"), "rb") as f:
                            last_is_same = f.read() == png
                    except OSError:
                        pass
                    if (meta and meta.get("kind") == "loading") or last_is_same:
                        meta_loading = bool(meta and meta.get("kind") == "loading")
                        if meta_loading:
                            self.audit_meta_frame(meta, "frame %s waiting" % self.frames)
                        info = {"n": self.frames, "seq": 0, "kind": "loading",
                                "hand_counts": meta.get("hand_counts") if meta_loading else None,
                                "hand_codes": meta.get("hand_codes") if meta_loading else None,
                                "status": meta.get("status") if meta_loading else None,
                                "finished": False,
                                "source": "meta-waiting" if meta_loading else "waiting-frame-match",
                                "label": meta.get("label") if meta_loading else None}
                    else:
                        self.unmatched.append({"n": self.frames, "sha256": digest})
                        info = {"n": self.frames, "seq": None, "kind": "unmatched",
                                "source": "unmatched"}
                self.records.append(info)
                kind = info.get("kind")
                if kind == "final":
                    self.finals += 1
                    if self.args.stop_after_finals and self.finals >= self.args.stop_after_finals:
                        stop_deadline = time.time() + max(0.0, self.args.linger)
                        if self.args.linger <= 0:
                            break
                self.maybe_send_click(sock)
                self.maybe_send_move(sock, meta)
                if self.args.max_frames and self.frames >= self.args.max_frames:
                    break
        finally:
            try:
                sock.close()
            except OSError:
                pass
        return self.finish()

    def finish(self):
        if self.args.send_moves:
            for k in ("empty_hand", "public", "hidden"):
                if not self._hover_done.get(k):
                    self.violations.append("missing observer hover check: %s" % k)
        data = {
            "probe": "observer", "host": self.args.host, "port": self.args.port,
            "log_dir": self.log_dir, "out": self.out,
            "frames_received": self.frames, "finals_seen": self.finals,
            "kinds": self._kinds(), "hand_counts_seen": sorted(
                {tuple(r.get("hand_counts") or []) for r in self.records if r.get("hand_counts")}),
            "clicks_sent": self.clicks, "moves_sent": self.moves,
            "hover_checks": self.hover_checks, "violations": self.violations,
            "unmatched_frames": self.unmatched, "server_closed": self.server_closed,
            "records": self.records,
            "elapsed": round(time.time() - self.start, 2),
            "ok": (not self.violations and self.frames > 0
                   and (not self.args.stop_after_finals or self.finals >= self.args.stop_after_finals)
                   and not self.unmatched),
        }
        try:
            with open(os.path.join(self.out, "probe_summary.json"), "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False, indent=2)
        except Exception as e:
            print("write summary failed: %r" % (e,))
        print("[observer-probe] frames=%d finals=%d clicks=%d violations=%d unmatched=%d elapsed=%.1fs ok=%s" % (
            self.frames, self.finals, len(self.clicks), len(self.violations),
            len(self.unmatched), time.time() - self.start, data["ok"]))
        for v in self.violations[:10]:
            print("  VIOLATION: " + v)
        return 0 if data["ok"] else 1

    def _kinds(self):
        out = {}
        for r in self.records:
            k = str(r.get("kind"))
            out[k] = out.get(k, 0) + 1
        return out


def main(argv=None):
    ap = argparse.ArgumentParser(description="read-only observer probe for host_pvp.py")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=45872)
    ap.add_argument("--out", required=True, help="directory to save received observer frames + summary")
    ap.add_argument("--log-dir", default=None, help="host --log-dir (debug side channel; default mcduel-host/logs)")
    ap.add_argument("--timeout", type=float, default=180.0)
    ap.add_argument("--stop-after-finals", type=int, default=1,
                    help="stop after N final frames (0 = never stop on final)")
    ap.add_argument("--linger", type=float, default=0.0,
                    help="seconds to keep reading after the N-th final (captures waiting frames)")
    ap.add_argument("--max-frames", type=int, default=0)
    ap.add_argument("--send-clicks", action="store_true",
                    help="send CLICKs while a seat prompt is pending (host must ignore them)")
    ap.add_argument("--click-cooldown", type=float, default=1.0)
    ap.add_argument("--send-moves", action="store_true",
                    help="send observer MOVEs (public-direct observer): empty hand area, face-up "
                         "public field card, hidden pile; verify public-only hover via observer meta")
    ap.add_argument("--move-cooldown", type=float, default=0.5)
    args = ap.parse_args(argv)
    return Probe(args).run()


if __name__ == "__main__":
    sys.exit(main())
