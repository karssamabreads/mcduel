#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Pillow renderer for the 1280x720 platform-style duel frame.

Card images come from the optional config card packs (`--cards-dir`, see
`cardpack.py`), then from the legacy YGOPro2 `picture/card/<code>.jpg` when the
data root has one, then from the built-in code placeholder.  Card names/texts
come from `cards.cdb`, and system strings from `config/strings.conf`.  The card
back is `texture/duel/unknown.jpg` when present, otherwise the local
`assets/card_back.png` (the same asset DirectUI always uses).  All layout /
hotspot geometry is computed here; the host only maps clicks to actions.

The renderer is deliberately self-contained and deterministic: given the same
state + prompt it produces the same image and hotspot list.
"""

from __future__ import annotations

import os
import sys
from collections import OrderedDict

HERE = os.path.dirname(os.path.abspath(__file__))
DEPS = os.path.join(HERE, "_pydeps")
if DEPS not in sys.path:
    sys.path.insert(0, DEPS)

from PIL import Image, ImageDraw, ImageFont  # noqa: E402

from game import (
    GameState, Prompt, loc_decode, PHASE_NAMES,
)
from engine import (
    DEFAULT_ROOT, LOCATION_GRAVE, LOCATION_HAND, LOCATION_MZONE,
    LOCATION_REMOVED, LOCATION_SZONE,
)
import ocg_protocol as proto  # noqa: E402
from cardpack import CardPacks  # noqa: E402

W, H = 1280, 720

# ---- layout ---------------------------------------------------------------
CARD_W, CARD_H = 65, 94
COL_X0, COL_PITCH = 466, 71
EXTRA_X0 = 572
ROW_OPP_MON = 82
ROW_OPP_SPELL = 180
ROW_EXTRA = 278
ROW_MY_SPELL = 376
ROW_MY_MON = 474
HAND_Y = 578
HAND_W, HAND_H = 62, 88
LEFT_X, LEFT_Y, LEFT_W, LEFT_H = 10, 40, 292, 670
RIGHT_X, RIGHT_Y, RIGHT_W, RIGHT_H = 958, 38, 314, 676
BOTTOM_Y = 676
HEADER_H = 34

# palette
C_BG_TOP = (7, 14, 26)
C_BG_BOT = (18, 34, 55)
C_PANEL = (10, 22, 38)
C_PANEL2 = (14, 30, 50)
C_BORDER = (54, 92, 130)
C_ACCENT = (92, 190, 255)
C_GOLD = (255, 206, 92)
C_GREEN = (104, 230, 160)
C_RED = (255, 110, 110)
C_TEXT = (236, 243, 252)
C_DIM = (155, 176, 198)
C_MONSTER_BORDER = (232, 176, 96)
C_SPELL_BORDER = (86, 210, 180)
C_TRAP_BORDER = (220, 122, 210)
C_ZONE = (9, 22, 37)
C_ZONE_BORDER = (38, 64, 92)


def _font_path(name):
    for base in (r"C:\Windows\Fonts", os.path.expandvars(r"%LOCALAPPDATA%\Microsoft\Windows\Fonts")):
        p = os.path.join(base, name)
        if os.path.isfile(p):
            return p
    return None


class Renderer:
    def __init__(self, root=DEFAULT_ROOT, cards_dir=None):
        self.root = root
        self._font_cache = {}
        self._img_cache = OrderedDict()
        self._img_cache_max = 400
        # Optional config card packs (task-29).  None/empty disables pack lookup;
        # card_image() then keeps the legacy picture/card -> placeholder path.
        self.cards_dir = cards_dir or None
        self.card_packs = CardPacks(self.cards_dir)
        self.card_dir = os.path.join(root, "picture", "card")
        self.back_path = os.path.join(root, "texture", "duel", "unknown.jpg")
        if not os.path.isfile(self.back_path):
            self.back_path = os.path.join(root, "texture", "duel", "mask.png")
        if not os.path.isfile(self.back_path):
            # runtime root without texture/duel: use the same local card back as
            # DirectUI instead of the drawn "YGO" fallback.
            self.back_path = os.path.join(HERE, "assets", "card_back.png")
        self._load_back = None
        self.last_meta = {}

    # -- fonts -------------------------------------------------------------
    @staticmethod
    def _is_spectator(state):
        """True for the read-only public/observer view (human < 0 / None).

        Seat views (human 0/1, single-player and PvP) never take the
        spectator branches, so their frames stay byte-identical.
        """
        if getattr(state, "spectator", False):
            return True
        h = getattr(state, "human", 0)
        return h is None or (isinstance(h, int) and h < 0)

    def font(self, size, bold=False):
        key = (size, bold)
        if key in self._font_cache:
            return self._font_cache[key]
        names = ["msyhbd.ttc", "msyh.ttc"] if bold else ["msyh.ttc", "msyhbd.ttc"]
        f = None
        for n in names:
            p = _font_path(n)
            if p:
                try:
                    f = ImageFont.truetype(p, size, index=0)
                    break
                except Exception:
                    pass
        if f is None:
            try:
                f = ImageFont.load_default()
            except Exception:
                f = None
        self._font_cache[key] = f
        return f

    # -- image loading -----------------------------------------------------
    def _cache_get(self, key):
        v = self._img_cache.get(key)
        if v is not None:
            self._img_cache.move_to_end(key)
        return v

    def _cache_put(self, key, value):
        self._img_cache[key] = value
        while len(self._img_cache) > self._img_cache_max:
            self._img_cache.popitem(last=False)

    def card_back(self, w, h):
        key = ("back", w, h)
        im = self._cache_get(key)
        if im is None:
            try:
                im = Image.open(self.back_path).convert("RGB").resize((w, h), Image.Resampling.LANCZOS)
            except Exception:
                im = Image.new("RGB", (w, h), (20, 28, 44))
                d = ImageDraw.Draw(im)
                d.rectangle((2, 2, w - 3, h - 3), outline=(110, 140, 180), width=2)
                d.text((w // 2, h // 2), "YGO", font=self.font(max(8, w // 5), True),
                       fill=(200, 215, 235), anchor="mm")
            self._cache_put(key, im)
        return im

    def card_image(self, code, w, h):
        key = ("card", code, w, h)
        im = self._cache_get(key)
        if im is not None:
            return im
        # Config card packs (--cards-dir) take priority; legacy root/picture/card
        # is only a fallback when the data root actually has that image.  A
        # runtime root without picture/ therefore uses only packs + placeholder.
        p = self.card_packs.image_path(code) if self.card_packs is not None else None
        if not p:
            p = os.path.join(self.card_dir, "%d.jpg" % int(code))
            if not os.path.isfile(p):
                # some databases use the alias image
                p = None
        if p:
            try:
                im = Image.open(p).convert("RGB").resize((w, h), Image.Resampling.LANCZOS)
            except Exception:
                im = None
        if im is None:
            im = Image.new("RGB", (w, h), (26, 34, 50))
            d = ImageDraw.Draw(im)
            d.rectangle((1, 1, w - 2, h - 2), outline=(140, 160, 190), width=1)
            d.text((w // 2, h // 2), str(int(code)), font=self.font(max(7, w // 5), True),
                   fill=(200, 215, 235), anchor="mm")
        self._cache_put(key, im)
        return im

    # -- text helpers ------------------------------------------------------
    def _truncate(self, draw, text, font, max_w):
        text = "" if text is None else str(text)
        if draw.textlength(text, font=font) <= max_w:
            return text
        out = text
        while out and draw.textlength(out + "…", font=font) > max_w:
            out = out[:-1]
        return (out + "…") if out else "…"

    def wrap(self, draw, text, font, max_w, max_lines=99):
        text = ("" if text is None else str(text)).replace("\r\n", "\n").replace("\r", "\n")
        lines = []
        for para in text.split("\n"):
            if not para:
                lines.append("")
                continue
            cur = ""
            for ch in para:
                if draw.textlength(cur + ch, font=font) <= max_w:
                    cur += ch
                else:
                    lines.append(cur)
                    cur = ch
                    if len(lines) >= max_lines:
                        break
            if len(lines) >= max_lines:
                break
            lines.append(cur)
        if len(lines) > max_lines:
            lines = lines[:max_lines]
            if lines:
                lines[-1] = self._truncate(draw, lines[-1] + "…", font, max_w)
        return lines

    # -- drawing primitives -----------------------------------------------
    def rounded(self, draw, box, radius=8, fill=None, outline=None, width=1):
        draw.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)

    def paste_card(self, img, draw, x, y, w, h, code, face_up=True, position=0,
                   name_strip=True, atk_strip=True, border=None, selected=False,
                   dim=False):
        """Paste a card image (or back) at (x,y,w,h), optionally with overlays."""
        if face_up and code:
            cim = self.card_image(code, w, h)
        else:
            cim = self.card_back(w, h)
        img.paste(cim, (x, y))
        # border
        if border or selected:
            col = C_GOLD if selected else border
            draw.rounded_rectangle((x - 1, y - 1, x + w, y + h), radius=4, outline=col, width=2 if selected else 1)
        if face_up and code:
            strip_h = max(11, min(15, h // 7))
            if name_strip:
                d2 = ImageDraw.Draw(img, "RGBA")
                d2.rectangle((x, y, x + w, y + strip_h), fill=(4, 10, 18, 205))
                f = self.font(9 if h < 80 else 10, False)
                nm = self._truncate(draw, self._name_cache.get(code, ""), f, w - 6)
                d2.text((x + 3, y + 1), nm, font=f, fill=(240, 246, 255))
            if atk_strip and position & 0x1 or (atk_strip and position & 0x4):
                # monster stats (only when the face-up monster data is a monster)
                st = self._stat_cache.get(code)
                if st is not None and st[0]:
                    d2 = ImageDraw.Draw(img, "RGBA")
                    sh = 12
                    d2.rectangle((x, y + h - sh, x + w, y + h), fill=(4, 10, 18, 190))
                    f2 = self.font(9, True)
                    txt = "%s/%s" % (st[1], st[2])
                    txt = self._truncate(draw, txt, f2, w - 6)
                    d2.text((x + 3, y + h - sh + 1), txt, font=f2, fill=(255, 224, 150))
        if dim:
            d2 = ImageDraw.Draw(img, "RGBA")
            d2.rectangle((x, y, x + w, y + h), fill=(0, 0, 0, 90))

    def _prepare_card_meta(self, db, codes):
        """Fill small caches used by paste_card for the given card codes."""
        if not hasattr(self, "_name_cache"):
            self._name_cache = {}
            self._stat_cache = {}
        for code in codes:
            if not code or code in self._name_cache:
                continue
            c = db.get(code)
            self._name_cache[code] = c.get("name", str(code))
            t = c.get("type", 0)
            if t & 0x1:
                atk = "?" if c.get("atk", 0) < 0 else str(c.get("atk", 0))
                df = "?" if c.get("def", 0) < 0 else str(c.get("def", 0))
                self._stat_cache[code] = (True, atk, df)
            else:
                self._stat_cache[code] = (False, "", "")

    # -- main render -------------------------------------------------------
    def render(self, state, db, prompt=None, inspect_code=None, final=False):
        """Return (PIL image, hotspots list, meta dict)."""
        self._prepare_card_meta(db, self._collect_codes(state))
        img = self._background()
        draw = ImageDraw.Draw(img, "RGBA")
        hotspots = []   # {"x1","y1","x2","y2","kind","button","action","label","enabled"}
        meta = {"kind": None, "label": "", "options": [], "actions": [], "frame": 0,
                "log": list(state.logs)[-4:]}
        snap = state.snapshot or self._empty_snapshot()
        self._draw_header(img, draw, state, db)
        self._draw_left(img, draw, state, db, snap)
        self._draw_board(img, draw, state, db, snap, prompt, inspect_code, hotspots, meta)
        self._draw_opp_hand(img, draw, state, snap)
        self._draw_hand(img, draw, state, db, snap, prompt, hotspots)
        self._draw_right(img, draw, state, db, prompt, inspect_code, hotspots, meta, final)
        self._draw_bottom(img, draw, state, db)
        if final or state.finished:
            self._draw_final_overlay(img, draw, state, db, hotspots, meta)
        if self._is_spectator(state) and meta.get("kind") is None:
            meta["kind"] = "spectator"
            meta["label"] = "观战中"
        self.last_meta = meta
        return img, hotspots, meta

    def loading(self, text="正在准备对局…", spectator=False):
        img = self._background()
        draw = ImageDraw.Draw(img, "RGBA")
        draw.text((W // 2, 250), "MCDUEL", font=self.font(64, True), fill=(240, 246, 255), anchor="mm")
        draw.text((W // 2, 315), "PvP 观战 · 仅公开信息" if spectator else "独立 Python 决斗侧车",
                  font=self.font(24, False), fill=C_ACCENT, anchor="mm")
        draw.text((W // 2, 360), "YGOPro2 ocgcore · 本机数据 · 观战者只读" if spectator
                  else "YGOPro2 ocgcore · 本机数据 · human vs 测试 bot", font=self.font(16, False),
                  fill=C_DIM, anchor="mm")
        draw.rounded_rectangle((470, 420, 810, 478), radius=14, fill=(16, 36, 60), outline=C_BORDER, width=1)
        draw.text((W // 2, 449), text, font=self.font(18, False), fill=C_TEXT, anchor="mm")
        draw.text((W // 2, 510), "观战者只读 · 仅公开信息 · CLICK 将被忽略" if spectator
                  else "连接 127.0.0.1:45871 · 点击将映射为源图 1280×720 坐标", font=self.font(12, False),
                  fill=C_DIM, anchor="mm")
        return img, [], {"kind": "loading", "label": text, "options": [], "actions": []}

    def error(self, text, db=None, show_rematch=True, footer=None):
        """Error screen.  show_rematch=False is used by the task-32 rule gate:
        no clickable rematch; the host keeps the connection and displays the
        missing-card message until the player relaunches/imports packs."""
        img = self._background()
        draw = ImageDraw.Draw(img, "RGBA")
        draw.text((W // 2, 240), "MCDUEL", font=self.font(56, True), fill=C_TEXT, anchor="mm")
        draw.text((W // 2, 300), "对局无法继续", font=self.font(28, True), fill=C_RED, anchor="mm")
        lines = self.wrap(draw, text, self.font(14, False), 900, 5)
        for i, line in enumerate(lines):
            draw.text((W // 2, 350 + i * 24), line, font=self.font(14, False), fill=C_TEXT, anchor="mm")
        foot = footer or ("请检查日志；可点“再来一局”重试，或断开重连开新的一局。"
                          if show_rematch else "请导入卡包后重启；未导入的卡不能使用。")
        draw.text((W // 2, 500), foot, font=self.font(13, False), fill=C_DIM, anchor="mm")
        hotspots = []
        meta = {"kind": "error", "label": text, "options": [], "actions": [], "buttons": []}
        if show_rematch:
            self._button(img, draw, 500, 550, 280, 46, "再来一局", enabled=True, kind="rematch",
                         action={"type": "rematch"}, hotspots=hotspots, meta=meta)
        return img, hotspots, meta

    # -- background --------------------------------------------------------
    def _background(self):
        g = Image.new("RGB", (1, H))
        for y in range(H):
            t = y / max(1, H - 1)
            g.putpixel((0, y), tuple(int(C_BG_TOP[i] * (1 - t) + C_BG_BOT[i] * t) for i in range(3)))
        img = g.resize((W, H))
        draw = ImageDraw.Draw(img, "RGBA")
        # subtle board glow
        draw.rounded_rectangle((326, 34, 952, 674), radius=18, fill=(8, 20, 35, 180),
                               outline=(46, 78, 110, 200), width=1)
        draw.rounded_rectangle((340, 46, 938, 662), radius=14, outline=(30, 54, 80, 190), width=1)
        return img

    @staticmethod
    def _empty_snapshot():
        p = {"lp": 8000, "mzone": [(0, 0, 0)] * 7, "szone": [(0, 0)] * 8,
             "counts": [40, 5, 0, 0, 15, 0], "mzone_codes": [None] * 7,
             "szone_codes": [None] * 8, "hand_codes": [], "grave_top": None,
             "removed_top": None}
        return {"rule": 5, "players": [dict(p), dict(p)], "chain": []}

    def _collect_codes(self, state):
        out = set()
        snap = state.snapshot
        if not snap:
            return out
        for p in snap["players"]:
            for c in p.get("mzone_codes", []):
                if c:
                    out.add(c)
            for c in p.get("szone_codes", []):
                if c:
                    out.add(c)
            for c in p.get("hand_codes", []):
                if c:
                    out.add(c)
            for c in (p.get("grave_top"), p.get("removed_top")):
                if c:
                    out.add(c)
        for ch in snap.get("chain", []):
            if ch and ch[0]:
                out.add(ch[0])
        return out

    # -- top/left/bottom ---------------------------------------------------
    def _draw_header(self, img, draw, state, db):
        draw.rectangle((0, 0, W, HEADER_H), fill=(6, 12, 22, 235))
        draw.line((0, HEADER_H, W, HEADER_H), fill=(44, 78, 112), width=1)
        draw.text((14, 8), "MCDUEL", font=self.font(18, True), fill=(244, 248, 255))
        if self._is_spectator(state):
            mode_txt = "PvP 观战（仅公开信息）"
        else:
            mode_txt = "PvP 双人" if getattr(state, "pvp", False) else "human vs bot"
        draw.text((112, 12), "独立 Python 决斗侧车 · YGOPro2 ocgcore · " + mode_txt,
                  font=self.font(11, False), fill=C_DIM)
        status = state.status_line(db)
        draw.text((W - 16, 9), status, font=self.font(14, True), fill=C_ACCENT, anchor="ra")

    def _draw_left(self, img, draw, state, db, snap):
        # two panels, opponent top, player bottom
        spectator = self._is_spectator(state)
        for pi, top in ((1, 42), (0, 384)):
            p = snap["players"][pi]
            box = (LEFT_X, top, LEFT_X + LEFT_W, top + 320)
            self.rounded(draw, box, 12, fill=C_PANEL, outline=C_BORDER, width=1)
            if spectator:
                # neutral public view: no "you/opponent", no rematch/seat hints
                title = "PLAYER %d" % pi
                col = C_GOLD if pi == 1 else C_ACCENT
            elif getattr(state, "pvp", False):
                title = ("你 · PLAYER %d" % pi) if pi == state.human else ("对手 · PLAYER %d" % pi)
                col = C_RED if pi == state.bot else C_ACCENT
            else:
                title = "对手 · 测试 BOT" if pi == state.bot else "你 · HUMAN"
                col = C_RED if pi == state.bot else C_ACCENT
            draw.text((LEFT_X + 14, top + 10), title, font=self.font(15, True), fill=col)
            draw.text((LEFT_X + LEFT_W - 14, top + 13), "手牌 %d" % p["counts"][1],
                      font=self.font(11, False), fill=C_DIM, anchor="ra")
            draw.text((LEFT_X + 14, top + 36), "LP", font=self.font(10, False), fill=C_DIM)
            draw.text((LEFT_X + 40, top + 26), str(p["lp"]), font=self.font(30, True),
                      fill=(255, 236, 170) if pi == (0 if spectator else state.human) else (255, 190, 190))
            # four pile minis
            piles = [
                ("卡组", p["counts"][0], None, True),
                ("额外", p["counts"][4], None, True),
                ("墓地", p["counts"][2], p.get("grave_top"), False),
                ("除外", p["counts"][3], p.get("removed_top"), False),
            ]
            mx0, my = LEFT_X + 14, top + 84
            mw, mh, mp = 44, 64, 62
            for i, (lab, cnt, top_code, is_back) in enumerate(piles):
                x = mx0 + i * mp
                if cnt <= 0:
                    draw.rounded_rectangle((x, my, x + mw, my + mh), radius=4, fill=(8, 18, 30),
                                           outline=C_ZONE_BORDER, width=1)
                    draw.text((x + mw // 2, my + mh // 2), "0", font=self.font(14, True),
                              fill=(90, 112, 135), anchor="mm")
                elif is_back or not top_code:
                    img.paste(self.card_back(mw, mh), (x, my))
                    if top_code:
                        img.paste(self.card_image(top_code, mw, mh), (x, my))
                    d2 = ImageDraw.Draw(img, "RGBA")
                    d2.rectangle((x, my + mh - 15, x + mw, my + mh), fill=(4, 10, 18, 210))
                    d2.text((x + mw // 2, my + mh - 8), "×%d" % cnt, font=self.font(10, True),
                            fill=(255, 240, 200), anchor="mm")
                else:
                    img.paste(self.card_image(top_code, mw, mh), (x, my))
                    d2 = ImageDraw.Draw(img, "RGBA")
                    d2.rectangle((x, my + mh - 15, x + mw, my + mh), fill=(4, 10, 18, 210))
                    d2.text((x + mw // 2, my + mh - 8), "×%d" % cnt, font=self.font(10, True),
                            fill=(255, 240, 200), anchor="mm")
                draw.text((x + mw // 2, my + mh + 5), lab, font=self.font(10, False), fill=C_DIM, anchor="ma")
            # an extra deck / grave / banished detail line
            draw.text((LEFT_X + 14, top + 188), "卡组 %d · 额外 %d · 墓地 %d · 除外 %d" % (
                p["counts"][0], p["counts"][4], p["counts"][2], p["counts"][3]),
                font=self.font(10, False), fill=(116, 140, 164))
            # top grave / removed names (public info)
            try:
                gt = db.name(p["grave_top"]) if p.get("grave_top") else "—"
                rt = db.name(p["removed_top"]) if p.get("removed_top") else "—"
                draw.text((LEFT_X + 14, top + 212), "墓地顶：" + self._truncate(draw, gt, self.font(10), 238),
                          font=self.font(10, False), fill=C_DIM)
                draw.text((LEFT_X + 14, top + 232), "除外顶：" + self._truncate(draw, rt, self.font(10), 238),
                          font=self.font(10, False), fill=C_DIM)
            except Exception:
                pass
            # chain summary
            chain = snap.get("chain") or []
            if chain:
                draw.text((LEFT_X + 14, top + 262), "连锁 %d：" % len(chain), font=self.font(10, True), fill=C_GOLD)
                for i, ch in enumerate(chain[-3:]):
                    nm = db.name(ch[0])
                    draw.text((LEFT_X + 14, top + 278 + i * 14),
                              "%d. %s" % (i + 1, self._truncate(draw, nm, self.font(10), 230)),
                              font=self.font(10, False), fill=(255, 232, 180))
            else:
                draw.text((LEFT_X + 14, top + 262), "连锁：无", font=self.font(10, False), fill=(104, 124, 146))

    def _draw_bottom(self, img, draw, state, db):
        draw.rectangle((0, BOTTOM_Y, W, H), fill=(5, 10, 18, 235))
        draw.line((0, BOTTOM_Y, W, BOTTOM_Y), fill=(40, 68, 98), width=1)
        logs = list(state.logs)[-2:]
        for i, line in enumerate(logs):
            draw.text((14, BOTTOM_Y + 8 + i * 16),
                      self._truncate(draw, line, self.font(11), 900),
                      font=self.font(11, False), fill=(176, 198, 220) if i == 0 else (124, 146, 170))
        hint = state.hint
        if hint and not logs:
            draw.text((14, BOTTOM_Y + 14), self._truncate(draw, "提示：" + hint, self.font(11), 900),
                      font=self.font(11, False), fill=(176, 198, 220))

    def _draw_opp_hand(self, img, draw, state, snap):
        spectator = self._is_spectator(state)
        # spectator sees PLAYER 1's hand as backs only, PLAYER 0 is the bottom row
        other = 1 if spectator else 1 - state.human
        count = snap["players"][other]["counts"][1]
        if count <= 0:
            return
        n = min(count, 12)
        bw, bh, pitch = 26, 38, 17
        total = (n - 1) * pitch + bw
        x0 = 640 - total // 2
        for i in range(n):
            img.paste(self.card_back(bw, bh), (x0 + i * pitch, 40))
        draw.text((x0 - 8, 50), "PLAYER 1 手牌" if spectator else "对手手牌",
                  font=self.font(10, False), fill=C_DIM, anchor="ra")

    def _draw_hand(self, img, draw, state, db, snap, prompt, hotspots):
        spectator = self._is_spectator(state)
        # spectator: both hands are backs; the bottom row is PLAYER 0
        pi = 0 if spectator else state.human
        p = snap["players"][pi]
        count = p["counts"][1]
        if count <= 0:
            return
        # for spectators the hand is *never* read from the snapshot, even if a
        # caller mistakenly put codes there: codes stay None -> card backs only
        codes = [] if spectator else list(p.get("hand_codes") or [])
        while len(codes) < count:
            codes.append(None)
        codes = codes[:count]
        area_x0, area_x1 = 310, 950
        cw, ch = HAND_W, HAND_H
        avail = area_x1 - area_x0
        pitch = 66
        if count > 1:
            pitch = min(66, max(24, (avail - cw) // (count - 1)))
        total = cw + pitch * (count - 1)
        x0 = area_x0 + (avail - total) // 2
        if spectator and x0 - area_x0 >= 90:
            draw.text((x0 - 8, HAND_Y + HAND_H // 2), "PLAYER 0 手牌",
                      font=self.font(10, False), fill=C_DIM, anchor="ra")
        # direct mapping for candidate cards in hand (card/tribute prompts)
        direct = {}
        if not spectator and prompt and prompt.kind in ("card", "tribute", "chain", "battle"):
            for oi, opt in enumerate(prompt.options):
                d = opt.get("direct")
                if d and d[1] == LOCATION_HAND and d[0] == state.human:
                    direct[d[2]] = oi
        for i, code in enumerate(codes):
            x = x0 + i * pitch
            y = HAND_Y
            faceup = code is not None
            selected = False
            opt_i = direct.get(i)
            border = None
            if opt_i is not None:
                border = C_ACCENT
                if prompt and prompt.multi and opt_i in prompt.selected:
                    border = C_GOLD
                    selected = True
            self.paste_card(img, draw, x, y, cw, ch, code, face_up=faceup, position=0x1,
                            name_strip=True, atk_strip=False, border=border, selected=selected)
            if code:
                hotspots.append({"x1": x, "y1": y, "x2": x + cw, "y2": y + ch, "kind": "inspect",
                                 "button": 1, "action": {"type": "inspect", "code": code},
                                 "label": db.name(code), "enabled": True})
            if opt_i is not None:
                hotspots.append({"x1": x, "y1": y, "x2": x + cw, "y2": y + ch, "kind": "card",
                                 "button": 0, "action": {"type": "option", "index": opt_i},
                                 "label": "手牌选择", "enabled": True})

    # -- board -------------------------------------------------------------
    def _draw_board(self, img, draw, state, db, snap, prompt, inspect_code, hotspots, meta):
        # row labels
        if self._is_spectator(state):
            labels = [
                (ROW_OPP_MON, "PLAYER 1 怪兽区"), (ROW_OPP_SPELL, "PLAYER 1 魔陷区"),
                (ROW_EXTRA, "额外怪兽区"), (ROW_MY_SPELL, "PLAYER 0 魔陷区"),
                (ROW_MY_MON, "PLAYER 0 怪兽区"),
            ]
        else:
            labels = [
                (ROW_OPP_MON, "对手怪兽区"), (ROW_OPP_SPELL, "对手魔陷区"),
                (ROW_EXTRA, "额外怪兽区"), (ROW_MY_SPELL, "你的魔陷区"),
                (ROW_MY_MON, "你的怪兽区"),
            ]
        for y, lab in labels:
            draw.text((452, y + CARD_H // 2), lab, font=self.font(12, False), fill=(126, 152, 178), anchor="rm")

        # zone slots
        for row_y, label in ((ROW_OPP_MON, "M"), (ROW_OPP_SPELL, "S"), (ROW_MY_SPELL, "S"), (ROW_MY_MON, "M")):
            for seq in range(5):
                x = COL_X0 + seq * COL_PITCH
                draw.rounded_rectangle((x, row_y, x + CARD_W, row_y + CARD_H), radius=5,
                                       fill=C_ZONE, outline=C_ZONE_BORDER, width=1)
        for seq in range(5, 7):
            x = EXTRA_X0 + (seq - 5) * COL_PITCH
            draw.rounded_rectangle((x, ROW_EXTRA, x + CARD_W, ROW_EXTRA + CARD_H), radius=5,
                                   fill=(14, 24, 32), outline=(96, 84, 48), width=1)
        # hand + pile area outlines
        draw.rounded_rectangle((310, HAND_Y - 6, 950, HAND_Y + HAND_H + 4), radius=8,
                               fill=(6, 14, 24, 120), outline=(28, 46, 68), width=1)

        # direct mapping for field candidates
        direct = {}
        if prompt and prompt.kind in ("card", "tribute", "chain", "battle"):
            for oi, opt in enumerate(prompt.options):
                d = opt.get("direct")
                if d and d[1] in (LOCATION_MZONE, LOCATION_SZONE):
                    direct[(d[0], d[1], d[2])] = oi

        # draw monster/spell rows
        for pi in (1, 0):
            p = snap["players"][pi]
            mrow = ROW_OPP_MON if pi == 1 else ROW_MY_MON
            srow = ROW_OPP_SPELL if pi == 1 else ROW_MY_SPELL
            for seq in range(5):
                self._draw_zone_card(img, draw, state, db, p, pi, LOCATION_MZONE, seq,
                                     COL_X0 + seq * COL_PITCH, mrow, prompt, direct, hotspots, meta)
                self._draw_zone_card(img, draw, state, db, p, pi, LOCATION_SZONE, seq,
                                     COL_X0 + seq * COL_PITCH, srow, prompt, direct, hotspots, meta)
            # extra monster zones: show whichever player occupies the shared slot
            for seq in (5, 6):
                x = EXTRA_X0 + (seq - 5) * COL_PITCH
                show_pi = None
                for cand in (0, 1):
                    cp = snap["players"][cand]
                    if cp["mzone"][seq][0]:
                        show_pi = cand
                        break
                if show_pi is not None:
                    self._draw_zone_card(img, draw, state, db, snap["players"][show_pi], show_pi,
                                         LOCATION_MZONE, seq, x, ROW_EXTRA, prompt, direct, hotspots, meta)

        # place highlights
        if prompt and prompt.kind == "place" and prompt.place:
            self._draw_place_highlights(img, draw, state, snap, prompt, hotspots, meta)

    def _draw_zone_card(self, img, draw, state, db, p, pi, loc, seq, x, y, prompt, direct, hotspots, meta):
        present = p["mzone"][seq][0] if loc == LOCATION_MZONE else p["szone"][seq][0]
        if not present:
            return
        pos = p["mzone"][seq][1] if loc == LOCATION_MZONE else p["szone"][seq][1]
        code = (p.get("mzone_codes") if loc == LOCATION_MZONE else p.get("szone_codes"))[seq]
        face_up = bool(pos & 0x5)  # face-up attack/defense; face-down = 0xA
        # opponent face-down cards are shown as backs; own set cards also as backs
        hidden = not face_up
        opt_i = direct.get((pi, loc, seq))
        selected = False
        border = None
        if opt_i is not None:
            border = C_ACCENT
            if prompt and prompt.multi and opt_i in prompt.selected:
                border = C_GOLD
                selected = True
        if face_up and code:
            t = db.get(code).get("type", 0)
            default_border = C_MONSTER_BORDER if loc == LOCATION_MZONE else (C_SPELL_BORDER if t & 0x2 else C_TRAP_BORDER)
        else:
            default_border = (60, 86, 112) if hidden else C_MONSTER_BORDER
        self.paste_card(img, draw, x, y, CARD_W, CARD_H, code, face_up=face_up, position=pos,
                        name_strip=True, atk_strip=(loc == LOCATION_MZONE), border=border or default_border,
                        selected=selected)
        spectator = self._is_spectator(state)
        # spectators are read-only: no inspect (CLICKs are ignored anyway)
        if code and not hidden and not spectator:
            hotspots.append({"x1": x, "y1": y, "x2": x + CARD_W, "y2": y + CARD_H, "kind": "inspect",
                             "button": 1, "action": {"type": "inspect", "code": code},
                             "label": db.name(code), "enabled": True})
        elif code and hidden and pi == state.human and not spectator:
            # own face-down card: identity is known to its owner
            hotspots.append({"x1": x, "y1": y, "x2": x + CARD_W, "y2": y + CARD_H, "kind": "inspect",
                             "button": 1, "action": {"type": "inspect", "code": code},
                             "label": db.name(code), "enabled": True})
        if opt_i is not None:
            hotspots.append({"x1": x, "y1": y, "x2": x + CARD_W, "y2": y + CARD_H, "kind": "card",
                             "button": 0, "action": {"type": "option", "index": opt_i},
                             "label": "场上选择", "enabled": True})
        # xyz material count badge (shared zone occupied by either player)
        ov = p["mzone"][seq][2] if loc == LOCATION_MZONE else 0
        if ov:
            d2 = ImageDraw.Draw(img, "RGBA")
            d2.rounded_rectangle((x + CARD_W - 26, y + CARD_H - 30, x + CARD_W - 3, y + CARD_H - 16),
                                 radius=5, fill=(4, 10, 18, 210), outline=(180, 150, 80), width=1)
            d2.text((x + CARD_W - 14, y + CARD_H - 23), "×%d" % ov, font=self.font(9, True),
                    fill=(255, 226, 150), anchor="mm")

    def _place_entries(self, prompt, snap, state):
        """Return visual place slots: list of (owner, loc, seq, visual_key)."""
        pl = prompt.place
        flag, player = pl["flag"], pl["player"]
        selected = set(tuple(t) for t in prompt.selected_places)
        slots = {}

        def usable(owner, loc, seq):
            bit = seq + (0 if owner == player else 16) + (0 if loc == LOCATION_MZONE else 8)
            return (flag & (1 << bit)) == 0

        for owner in (0, 1):
            for loc, rng in ((LOCATION_MZONE, 7), (LOCATION_SZONE, 8)):
                for seq in range(rng):
                    if not usable(owner, loc, seq):
                        continue
                    if loc == LOCATION_MZONE and seq >= 5:
                        vkey = ("extra", seq)
                        # one visual slot; prefer the human/player owner when both allowed
                        if vkey in slots:
                            cur = slots[vkey]
                            if cur[0] != player and owner == player:
                                slots[vkey] = (owner, loc, seq, vkey)
                            continue
                        slots[vkey] = (owner, loc, seq, vkey)
                    else:
                        vkey = ("zone", owner, loc, seq)
                        slots[vkey] = (owner, loc, seq, vkey)
        # selected entries must remain clickable for deselection; use their owner
        for (owner, loc, seq) in selected:
            if loc == LOCATION_MZONE and seq >= 5:
                vkey = ("extra", seq)
            else:
                vkey = ("zone", owner, loc, seq)
            slots[vkey] = (owner, loc, seq, vkey)
        return list(slots.values())

    def _visual_rect(self, vkey):
        kind = vkey[0]
        if kind == "extra":
            seq = vkey[1]
            return (EXTRA_X0 + (seq - 5) * COL_PITCH, ROW_EXTRA, CARD_W, CARD_H)
        _, owner, loc, seq = vkey
        x = COL_X0 + seq * COL_PITCH
        if loc == LOCATION_MZONE:
            y = ROW_OPP_MON if owner == 1 else ROW_MY_MON
        else:
            y = ROW_OPP_SPELL if owner == 1 else ROW_MY_SPELL
        return (x, y, CARD_W, CARD_H)

    def _draw_place_highlights(self, img, draw, state, snap, prompt, hotspots, meta):
        selected = set(tuple(t) for t in prompt.selected_places)
        for owner, loc, seq, vkey in self._place_entries(prompt, snap, state):
            x, y, w, h = self._visual_rect(vkey)
            sel = (owner, loc, seq) in selected
            col = C_GOLD if sel else C_GREEN
            draw.rounded_rectangle((x - 2, y - 2, x + w + 1, y + h + 1), radius=6,
                                   outline=col, width=3)
            draw.text((x + w // 2, y + h // 2), "★" if sel else "+", font=self.font(22, True),
                      fill=col, anchor="mm")
            hotspots.append({"x1": x, "y1": y, "x2": x + w, "y2": y + h, "kind": "place",
                             "button": 0, "action": {"type": "place", "owner": owner, "loc": loc, "seq": seq},
                             "label": "放置", "enabled": True, "selected": bool(sel)})

    # -- right panel -------------------------------------------------------
    def _button(self, img, draw, x, y, w, h, label, enabled=True, selected=False, kind="button",
                action=None, hotspots=None, button=0, meta=None):
        if selected:
            fill, outline, fg = (84, 62, 18), C_GOLD, (255, 240, 190)
        elif enabled:
            fill, outline, fg = (22, 52, 82), (78, 142, 196), (238, 246, 255)
        else:
            fill, outline, fg = (18, 28, 40), (48, 62, 78), (104, 118, 134)
        draw.rounded_rectangle((x, y, x + w, y + h), radius=6, fill=fill, outline=outline, width=1)
        f = self.font(12, False)
        txt = self._truncate(draw, label, f, w - 14)
        draw.text((x + 8, y + (h - 15) // 2), txt, font=f, fill=fg)
        if enabled and hotspots is not None and action is not None:
            hobj = {"x1": x, "y1": y, "x2": x + w, "y2": y + h, "kind": kind, "button": button,
                    "action": action, "label": label, "enabled": True, "selected": bool(selected)}
            hotspots.append(hobj)
            if meta is not None:
                meta.setdefault("buttons", []).append({"label": label, "kind": kind, "action": action,
                                                       "x1": x, "y1": y, "x2": x + w, "y2": y + h})

    def _draw_right(self, img, draw, state, db, prompt, inspect_code, hotspots, meta, final):
        x, y, w, h = RIGHT_X, RIGHT_Y, RIGHT_W, RIGHT_H
        spectator = self._is_spectator(state)
        self.rounded(draw, (x, y, x + w, y + h), 12, fill=C_PANEL, outline=C_BORDER, width=1)
        ix = x + 12
        iw = w - 24
        # title
        if final or state.finished:
            title = "对局结束"
        elif spectator:
            title = "观战中"
        elif prompt:
            title = prompt.title
        else:
            title = "对手行动中…" if state.turn_player != state.human else "等待行动"
        draw.text((ix, y + 10), title, font=self.font(17, True), fill=C_ACCENT)
        # prompt text
        if final or state.finished:
            text = state.error if state.error else "对局已结束。"
        elif spectator:
            text = "观战模式：仅显示公开信息；双方手牌只显示卡背与数量。"
        elif prompt:
            text = prompt.text
        else:
            text = "对手正在行动…" if state.turn_player != state.human else "等待你的行动…"
        tf = self.font(11, False)
        lines = self.wrap(draw, text, tf, iw, 3)
        ty = y + 38
        for line in lines:
            draw.text((ix, ty), line, font=tf, fill=C_TEXT)
            ty += 15
        if prompt and not spectator and not (final or state.finished) and prompt.place:
            draw.text((ix, ty + 2), "需放置 %d 张；点击高亮格子。" % prompt.place["count"],
                      font=self.font(10, False), fill=C_GREEN)
            ty += 16
        # options (paged)
        btn_y = max(y + 92, ty + 6)
        if prompt and not spectator and not (final or state.finished):
            meta["kind"] = prompt.kind
            meta["label"] = prompt.title
            page = prompt.visible_options()
            for j, opt in enumerate(page):
                oi = prompt.page * prompt.page_size + j
                label = opt["label"]
                if prompt.multi and oi in prompt.selected:
                    label = "★ " + label
                selected = prompt.multi and oi in prompt.selected
                action = {"type": "option", "index": oi}
                self._button(img, draw, ix, btn_y, iw, 28, label, enabled=True, selected=selected,
                             kind="option", action=action, hotspots=hotspots, meta=meta)
                meta["options"].append({"index": oi, "label": opt["label"],
                                        "selected": selected, "button": "option"})
                meta["buttons"][-1]["selected"] = bool(selected)
                btn_y += 32
            # page controls
            if prompt.page_count() > 1:
                self._button(img, draw, ix, btn_y, 82, 26, "◀ 上一页", enabled=prompt.page > 0,
                             kind="page", action={"type": "page", "delta": -1}, hotspots=hotspots, meta=meta)
                self._button(img, draw, ix + iw - 82, btn_y, 82, 26, "下一页 ▶", enabled=prompt.page + 1 < prompt.page_count(),
                             kind="page", action={"type": "page", "delta": 1}, hotspots=hotspots, meta=meta)
                draw.text((ix + iw // 2, btn_y + 13), "%d / %d" % (prompt.page + 1, prompt.page_count()),
                          font=self.font(10, False), fill=C_DIM, anchor="mm")
                btn_y += 32
            # actions (cancel/confirm)
            for act in prompt.actions:
                enabled = bool(act.get("enabled", True))
                a = {"type": "confirm"} if act.get("action") == "confirm" else (
                    {"type": "cancel"} if act.get("action") == "cancel" else {"type": act.get("action")})
                if act.get("response") is not None:
                    a["response"] = act["response"]
                self._button(img, draw, ix, btn_y, iw, 28, act["label"], enabled=enabled,
                             kind="action", action=a, hotspots=hotspots, meta=meta)
                meta["actions"].append({"label": act["label"], "enabled": enabled,
                                        "action": act.get("action")})
                btn_y += 32
        elif not (final or state.finished):
            # opponent turn / no prompt: hint
            if spectator:
                hint = "观战者只读：仅公开信息，不能操作。"
            else:
                hint = "等待对手操作…" if getattr(state, "pvp", False) else "对手正在思考 / 处理效果…"
            draw.text((ix, btn_y + 4), hint, font=self.font(11, False), fill=C_DIM)
            btn_y += 26

        # card detail
        dy = max(btn_y + 8, y + 360)
        draw.line((ix, dy - 6, ix + iw, dy - 6), fill=(38, 62, 88), width=1)
        code = None if spectator else (
            inspect_code if inspect_code else (prompt.focus_code if prompt and not (final or state.finished) else None))
        if code:
            c = db.get(code)
            draw.text((ix, dy), self._truncate(draw, c["name"], self.font(14, True), iw),
                      font=self.font(14, True), fill=(255, 232, 170))
            draw.text((ix, dy + 21), self._truncate(draw, db.card_summary(code), self.font(10, False), iw),
                      font=self.font(10, False), fill=C_ACCENT)
            desc = c.get("desc", "").replace("\r", " ").replace("\n", " ")
            df = self.font(11, False)
            avail_h = (y + h - 12) - (dy + 42)
            max_lines = max(2, min(12, avail_h // 15))
            dlines = self.wrap(draw, desc, df, iw, max_lines)
            for k, line in enumerate(dlines):
                draw.text((ix, dy + 42 + k * 15), line, font=df, fill=(208, 220, 234))
            if not desc:
                draw.text((ix, dy + 42), "（此卡没有描述文本）", font=df, fill=C_DIM)
        elif spectator:
            draw.text((ix, dy), "观战提示", font=self.font(13, True), fill=(190, 210, 232))
            tips = ["观战模式：只读，CLICK 会被忽略",
                    "双方手牌仅显示卡背与数量",
                    "场地/墓地/除外/连锁/卡组数量为公开信息",
                    "已公开的手牌/效果按公开规则显示"]
            for i, t in enumerate(tips):
                draw.text((ix, dy + 24 + i * 18), "· " + t, font=self.font(10, False), fill=C_DIM)
        else:
            draw.text((ix, dy), "操作提示", font=self.font(13, True), fill=(190, 210, 232))
            tips = ["左键：点击按钮 / 高亮卡牌 / 高亮格子",
                    "右键：查看任意卡牌详情",
                    "ESC 关闭画面不会断开连接；F9 可重新打开",
                    "连接断开后重连会开始全新的一局"]
            for i, t in enumerate(tips):
                draw.text((ix, dy + 24 + i * 18), "· " + t, font=self.font(10, False), fill=C_DIM)

    def _draw_final_overlay(self, img, draw, state, db, hotspots, meta):
        spectator = self._is_spectator(state)
        overlay = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        od = ImageDraw.Draw(overlay)
        od.rectangle((0, 0, W, H), fill=(2, 6, 12, 175))
        img.paste(Image.alpha_composite(img.convert("RGBA"), overlay).convert("RGB"))
        draw = ImageDraw.Draw(img, "RGBA")
        if state.error:
            title = "对局中断"
            sub = state.error
            col = C_RED
        elif spectator:
            # neutral public result; no "you won / opponent won" perspective
            title = "对局结束"
            sub = "%s（PLAYER %s 获胜）" % (
                db.victory_text(state.reason) if state.reason is not None else "对局结束",
                state.winner if state.winner is not None else "?")
            col = C_GOLD
        else:
            win = state.winner == state.human
            title = "你赢了！" if win else "对手获胜"
            if getattr(state, "pvp", False):
                seat_txt = "seat %d" % state.winner if state.winner is not None else "?"
            else:
                seat_txt = "human seat 0" if win else "bot seat 1"
            sub = "%s（%s）" % (db.victory_text(state.reason) if state.reason is not None else "对局结束",
                               seat_txt)
            col = C_GOLD if win else (255, 170, 170)
        draw.rounded_rectangle((360, 210, 920, 480), radius=18, fill=(8, 20, 36, 245),
                               outline=C_BORDER, width=2)
        draw.text((W // 2, 260), title, font=self.font(42, True), fill=col, anchor="mm")
        draw.text((W // 2, 320), sub, font=self.font(15, False), fill=C_TEXT, anchor="mm")
        if spectator:
            # read-only: no rematch button, no rematch hotspot, no clickable UI
            draw.text((W // 2, 380), "观战者只读 · 本局结束", font=self.font(15, False),
                      fill=C_DIM, anchor="mm")
            draw.text((W // 2, 440), "等待玩家开始下一局；观察者无法操作。", font=self.font(11, False),
                      fill=C_DIM, anchor="mm")
        else:
            self._button(img, draw, 500, 370, 280, 46, "再来一局", enabled=True, kind="rematch",
                         action={"type": "rematch"}, hotspots=hotspots, meta=meta)
            draw.text((W // 2, 445), "点击“再来一局”在同一连接开新局；断开重连也会开新局。",
                      font=self.font(11, False), fill=C_DIM, anchor="mm")
        meta["kind"] = "final"
        meta["label"] = title
