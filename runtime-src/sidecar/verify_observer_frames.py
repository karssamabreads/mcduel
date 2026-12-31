#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Post-run verifier for spectator evidence (no core, no sockets).

Reads a test host's `--log-dir` (observer audit + saved `pvp_frames/observer_*`)
and an observer probe output dir (frames received over TCP), then checks:

  A. audit invariants for EVERY rendered observer game frame:
     hand_codes == [[], []], 0 options, 0 actions, 0 buttons, 0 hotspots,
     no "你/对手" in status/label/log, kind in {spectator, final};
  B. pixel check: every hand slot (both hands) in every non-final public frame
     (host-saved and probe-received) is byte-identical to the card-back image
     at the exact layout position; the received frame equals the host-saved
     frame (same sha256) for every matched frame;
  C. masked-log check: no card name from either deck appears in a masked
     event line (盖放 / 里侧 / 抽了 / 发动了效果), i.e. private hand/set names
     never reached the observer log;
  D. probe summary: no violations, no unmatched frames, finals seen.

Usage:
  python verify_observer_frames.py --log-dir <host log dir> --probe-out <probe out dir>
      [--data-root ygopro2] [--decks "Blue Eyes" Shaddoll]
"""
from __future__ import annotations

import argparse
import glob
import hashlib
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)
if os.path.join(HERE, "_pydeps") not in sys.path:
    sys.path.insert(0, os.path.join(HERE, "_pydeps"))

from PIL import Image  # noqa: E402

from game import CardDB  # noqa: E402
from render import Renderer  # noqa: E402
from selftest_spectator import hand_layout  # noqa: E402
import render_direct as rd  # noqa: E402  (B875 public/direct layout constants)


def load_audit(log_dir):
    cands = glob.glob(os.path.join(log_dir, "observer_audit_*.jsonl"))
    if not cands:
        raise SystemExit("no observer_audit_*.jsonl in %s" % log_dir)
    path = max(cands, key=os.path.getmtime)
    recs = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                recs.append(json.loads(line))
    return path, recs


def load_deck_names(data_root, decks):
    db = CardDB(data_root)
    names = set()
    for deck in decks:
        p = deck if os.path.isfile(deck) else os.path.join(data_root, "deck", deck + ".ydk")
        if not os.path.isfile(p):
            print("warning: deck not found: %s" % p)
            continue
        with open(p, "r", encoding="utf-8", errors="replace") as f:
            for line in f:
                line = line.strip()
                if not line or line.startswith("#") or line.startswith("!"):
                    continue
                try:
                    code = int(line)
                except ValueError:
                    continue
                nm = db.name(code)
                if nm and not nm.startswith("卡 #"):
                    names.add(nm)
    return names


def direct_hand_layout(counts):
    """Hand-back layouts of the public DIRECT observer (B875 geometry).

    PLAYER 1 (top) = opponent-hand strip 20x28 @y34, centred on BOARD_CX, pitch 13.
    PLAYER 0 (bottom) = own-hand row 72x104 @y602, pitch min(70, ...), area 410..930.
    Both hands are card backs only in public direct mode.
    """
    out = []
    n1 = min(int(counts[1]), 10)
    if n1 > 0:
        bw, bh, pitch = 20, 28, 13
        total = (n1 - 1) * pitch + bw
        out.append(((rd.BOARD_CX - total // 2, rd.OPP_HAND_Y, bw, bh, n1, pitch),
                    "PLAYER 1 (top)"))
    n0 = int(counts[0])
    if n0 > 0:
        w, h = rd.HAND_W, rd.HAND_H
        pitch = 70
        if n0 > 1:
            pitch = min(70, max(24, (rd.HAND_AREA_X1 - rd.HAND_AREA_X0 - w) // (n0 - 1)))
        total = w + pitch * (n0 - 1)
        x0 = rd.HAND_AREA_X0 + (rd.HAND_AREA_X1 - rd.HAND_AREA_X0 - total) // 2
        out.append(((x0, rd.HAND_Y, w, h, n0, pitch), "PLAYER 0 (bottom)"))
    return out


def check_frame_backs(path, counts, renderer, direct=False):
    """All hand slots of this public frame must be exactly card backs."""
    img = Image.open(path).convert("RGB")
    if direct:
        layouts = direct_hand_layout(counts)
    else:
        layouts = []
        for layout, label in ((hand_layout(counts[1], True), "PLAYER 1 (top)"),
                              (hand_layout(counts[0], False), "PLAYER 0 (bottom)")):
            if layout is not None:
                layouts.append((layout, label))
    checked = 0
    for layout, label in layouts:
        x0, y, w, h, n, pitch = layout
        back = renderer.card_back(w, h).convert("RGB")
        if pitch >= w:
            for i in range(n):
                crop = img.crop((x0 + i * pitch, y, x0 + i * pitch + w, y + h)).convert("RGB")
                if crop.tobytes() != back.tobytes():
                    return False, "%s card %d is not a card back" % (label, i)
                checked += 1
        else:
            strip = Image.new("RGB", (w + (n - 1) * pitch, h))
            for i in range(n):
                strip.paste(back, (i * pitch, 0))
            crop = img.crop((x0, y, x0 + w + (n - 1) * pitch, y + h)).convert("RGB")
            if crop.tobytes() != strip.tobytes():
                return False, "%s overlapping strip is not all card backs" % label
            checked += n
    return True, checked


def check_direct_audit(r, problems):
    """Privacy invariants for one public-direct audit record."""
    f = r["frame"]
    regions = r.get("regions")
    if not isinstance(regions, list):
        problems.append("audit frame %s direct regions missing/not a list" % f)
        regions = []
    keys = set()
    for reg in regions:
        key = str(reg.get("key", ""))
        keys.add(key)
        if key.startswith("hand:"):
            problems.append("audit frame %s direct regions contain hand region %r" % (f, key))
        if reg.get("hidden") and reg.get("code") is not None:
            problems.append("audit frame %s hidden region %r leaked code %r" % (f, key, reg.get("code")))
        for w in ("你", "对手"):
            if w in str(reg.get("title", "")):
                problems.append("audit frame %s region title has %r: %r" % (f, w, reg.get("title")))
    hover = r.get("hover")
    if hover is not None:
        if hover.get("key") not in keys:
            problems.append("audit frame %s hover key %r not in public regions" % (f, hover.get("key")))
        if hover.get("code") is not None and str(hover.get("title", "")) in ("盖卡",):
            problems.append("audit frame %s masked hover leaked code %r" % (f, hover.get("code")))
        for w in ("你", "对手"):
            if w in str(hover.get("title", "")):
                problems.append("audit frame %s hover title has %r: %r" % (f, w, hover.get("title")))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--log-dir", required=True)
    ap.add_argument("--probe-out", required=True)
    ap.add_argument("--data-root", default=r"ygopro2")
    ap.add_argument("--decks", nargs="+", default=["Blue Eyes", "Shaddoll"])
    args = ap.parse_args()

    audit_path, audit = load_audit(args.log_dir)
    recs = {}
    problems = []
    for r in audit:
        recs[r["frame"]] = r

    # A. audit invariants
    for r in audit:
        f = r["frame"]
        is_direct = r.get("ui") == "direct"
        if is_direct:
            check_direct_audit(r, problems)
        if r.get("hand_codes") != [[], []]:
            problems.append("audit frame %s hand_codes=%r" % (f, r.get("hand_codes")))
        for k in ("options", "actions", "buttons"):
            if r.get(k, 0) != 0:
                problems.append("audit frame %s %s=%r" % (f, k, r.get(k)))
        if r.get("hotspots"):
            problems.append("audit frame %s hotspots=%r" % (f, r.get("hotspots")))
        allowed = (None, "final") if is_direct else ("spectator", "final")
        if r.get("kind") not in allowed:
            problems.append("audit frame %s kind=%r" % (f, r.get("kind")))
        for key in ("status", "label"):
            s = str(r.get(key, ""))
            for w in ("你", "对手"):
                if w in s:
                    problems.append("audit frame %s %s has %r: %r" % (f, key, w, s))
        for line in r.get("log", []):
            for w in ("你", "对手"):
                if w in line:
                    problems.append("audit frame %s log has %r: %r" % (f, w, line))

    # C. masked-log check against deck card names
    deck_names = load_deck_names(args.data_root, args.decks)
    masked_hits = []
    for r in audit:
        for line in r.get("log", []):
            if any(k in line for k in ("盖放", "里侧", "抽了", "发动了效果")):
                for nm in deck_names:
                    if nm and nm in line:
                        masked_hits.append((r["frame"], nm, line))
    if masked_hits:
        problems.append("masked observer log lines contain deck card names: %r" % (masked_hits[:5],))

    # B. pixel checks on host-saved observer frames + probe-received frames
    r_classic = Renderer(args.data_root)          # classic unknown.jpg backs
    r_direct = Renderer(args.data_root)           # public direct assets/card_back.png
    r_direct.back_path = os.path.join(HERE, "assets", "card_back.png")
    r_direct._load_back = None
    r_direct._img_cache.clear()
    saved_dir = os.path.join(args.log_dir, "pvp_frames")
    host_checked = 0
    host_skipped_final = 0
    for r in audit:
        if r.get("kind") == "final":
            host_skipped_final += 1
            continue
        matches = glob.glob(os.path.join(saved_dir, "observer_%05d_*.png" % r["frame"]))
        if not matches:
            problems.append("missing saved observer frame %s" % r["frame"])
            continue
        counts = r.get("hand_counts") or [0, 0]
        is_direct = r.get("ui") == "direct"
        ok, info = check_frame_backs(matches[0], counts, r_direct if is_direct else r_classic,
                                     direct=is_direct)
        if not ok:
            problems.append("host frame %s: %s" % (r["frame"], info))
        else:
            host_checked += info

    probe_summary_path = os.path.join(args.probe_out, "probe_summary.json")
    probe = None
    probe_checked = 0
    probe_skipped_final = 0
    matched_saved = 0
    if os.path.isfile(probe_summary_path):
        with open(probe_summary_path, "r", encoding="utf-8") as f:
            probe = json.load(f)
        if probe.get("violations"):
            problems.append("probe violations: %r" % (probe["violations"],))
        if probe.get("unmatched_frames"):
            problems.append("probe unmatched frames: %r" % (probe["unmatched_frames"],))
        for rec in probe.get("records", []):
            if rec.get("kind") == "final":
                probe_skipped_final += 1
                continue
            if not rec.get("hand_counts"):
                continue
            n = rec["n"]
            path = os.path.join(args.probe_out, "obs_%05d.png" % n)
            if not os.path.isfile(path):
                problems.append("missing probe frame %s" % path)
                continue
            is_direct = rec.get("ui") == "direct"
            ok, info = check_frame_backs(path, rec["hand_counts"],
                                         r_direct if is_direct else r_classic, direct=is_direct)
            if not ok:
                problems.append("probe frame %s (seq %s): %s" % (n, rec.get("seq"), info))
            else:
                probe_checked += info
            # received bytes must equal the host-saved observer frame
            seq = rec.get("seq")
            if seq:
                saved = glob.glob(os.path.join(saved_dir, "observer_%05d_*.png" % seq))
                if saved:
                    with open(path, "rb") as f1, open(saved[0], "rb") as f2:
                        if hashlib.sha256(f1.read()).hexdigest() == hashlib.sha256(f2.read()).hexdigest():
                            matched_saved += 1
                        else:
                            problems.append("probe frame %s sha != host-saved frame %s" % (n, seq))
    else:
        problems.append("missing probe_summary.json in %s" % args.probe_out)

    # D. latest observer side channel: no rematch/buttons/hand regions; direct
    # public regions keep hidden code=None and never contain a hand region.
    meta_summary = {}
    meta_path = os.path.join(args.log_dir, "hotspots_observer.json")
    meta = None
    try:
        with open(meta_path, "r", encoding="utf-8") as f:
            meta = json.load(f)
    except Exception:
        problems.append("missing/invalid hotspots_observer.json")
    if meta is not None:
        blob = json.dumps(meta, ensure_ascii=False)
        for bad in ("rematch", "再来一局"):
            if bad in blob:
                problems.append("observer meta contains %r" % bad)
        is_direct = meta.get("ui") == "direct"
        if is_direct:
            keys = set()
            for reg in meta.get("regions") or []:
                key = str(reg.get("key", ""))
                keys.add(key)
                if key.startswith("hand:"):
                    problems.append("observer meta direct regions contain hand region %r" % key)
                if reg.get("hidden") and reg.get("code") is not None:
                    problems.append("observer meta hidden region %r leaked code %r" % (key, reg.get("code")))
                for w in ("你", "对手"):
                    if w in str(reg.get("title", "")):
                        problems.append("observer meta region title has %r: %r" % (w, reg.get("title")))
            hover = meta.get("hover")
            if hover is not None and hover.get("key") not in keys:
                problems.append("observer meta hover key %r not in public regions" % hover.get("key"))
        meta_summary = {"ui": meta.get("ui"), "kind": meta.get("kind"), "label": meta.get("label"),
                        "hand_codes": meta.get("hand_codes"), "hand_counts": meta.get("hand_counts"),
                        "regions": len(meta.get("regions") or []), "hover": meta.get("hover"),
                        "options": len(meta.get("options") or []),
                        "buttons": len(meta.get("buttons") or []),
                        "hotspots": len(meta.get("hotspots") or [])}

    modes = {}
    for r in audit:
        m = "direct" if r.get("ui") == "direct" else "classic"
        modes[m] = modes.get(m, 0) + 1
    kinds = {}
    for r in audit:
        k = r.get("kind")
        kinds[k] = kinds.get(k, 0) + 1
    data = {
        "audit": audit_path, "audit_frames": len(audit),
        "finals": sum(1 for r in audit if r.get("kind") == "final"),
        "kinds": kinds,
        "modes": modes,
        "observer_meta": meta_summary,
        "deck_cards_checked_for_masked_logs": len(deck_names),
        "host_hand_slots_checked": host_checked,
        "host_final_frames_skipped_pixel_overlay": host_skipped_final,
        "probe_hand_slots_checked": probe_checked,
        "probe_final_frames_skipped_pixel_overlay": probe_skipped_final,
        "probe_frames_matching_host_saved": matched_saved,
        "probe": {k: probe.get(k) for k in ("frames_received", "finals_seen", "clicks_sent",
                                            "moves_sent", "hover_checks", "kinds",
                                            "hand_counts_seen", "ok")} if probe else None,
        "problems": problems,
        "ok": not problems,
    }
    out_path = os.path.join(args.probe_out, "verify_summary.json")
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    print("verify_observer_frames: %s (audit_frames=%d, finals=%d, kinds=%s, host hand slots=%d, "
          "probe hand slots=%d, probe frames matching host=%d, deck names checked=%d)" % (
              "OK" if data["ok"] else "FAIL", len(audit), data["finals"], data["kinds"],
              host_checked, probe_checked, matched_saved, len(deck_names)))
    if problems:
        for p in problems[:15]:
            print("  PROBLEM: " + str(p))
    return 0 if data["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
