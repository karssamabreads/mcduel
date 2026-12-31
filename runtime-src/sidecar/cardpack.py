#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Read MCDUEL config card packs for the Python sidecar.

This mirrors the mod's ``CardStore`` pack rules (task-27), but only keeps the
card id -> name table and card id -> image path index.  Rules, scripts, card
texts and the card pool still come from the YGOPro2 cdb/scripts under
``--data-root``; card packs are display data only.

Pack root (``--cards-dir`` / ``MCDUEL_CARDS_DIR``)::

    <instance>/config/mcduel/cards/
      cards.json                       optional root pack
      images/<id>.jpg|png|jpeg
      mcduel-cards/cards.json          main pack (any nested folder)
      mcduel-cards/images/<id>.jpg|png|jpeg

Every ``cards.json`` below the root is read in case-insensitive full-path
order; a later pack overrides an earlier id's name.  Images are searched in
reverse pack order (later pack wins), with extension order jpg -> png -> jpeg.
Supported JSON shapes are the same as the mod:
  * {"format":"mcduel-cardpack/1","cards":[{"id":..., "name":...}, ...]}
  * {"id": "name", ...} (also ``cards`` as an object; metadata keys skipped)
  * [{"id":..., "name":...}, ...]

No third-party dependency is used here (stdlib only).  This module never
imports Minecraft or touches a Minecraft instance.
"""
from __future__ import annotations

import json
import os
import re
import shutil
import sqlite3
import sys

PACK_FORMAT = "mcduel-cardpack/1"
IMAGE_EXTS = (".jpg", ".png", ".jpeg")
_META_KEYS = {"format", "name", "author", "description", "version"}


def _id_of(value):
    """Return a positive integer card id, or None (mirrors CardStore.idOf)."""
    try:
        if isinstance(value, bool) or value is None:
            return None
        if isinstance(value, (int, float)):
            n = int(value)
        else:
            s = str(value).strip()
            if s.startswith("#"):
                s = s[1:]
            n = int(s)
        return n if n > 0 else None
    except (TypeError, ValueError):
        return None


def _name_of(value):
    if not isinstance(value, str):
        return None
    s = value.strip()
    return s or None


def _add(out, id_value, name_value):
    cid = _id_of(id_value)
    name = _name_of(name_value)
    if cid is not None and name is not None:
        out[cid] = name


def read_pack(path):
    """Read one cards.json and return {cardId: name}; malformed entries ignored."""
    with open(path, "r", encoding="utf-8-sig") as fh:
        root = json.load(fh)
    out = {}
    if isinstance(root, list):
        for item in root:
            if isinstance(item, dict):
                _add(out, item.get("id"), item.get("name"))
        return out
    if not isinstance(root, dict):
        return out
    cards = root.get("cards")
    if isinstance(cards, list):
        for item in cards:
            if isinstance(item, dict):
                _add(out, item.get("id"), item.get("name"))
        return out
    if isinstance(cards, dict):
        for key, value in cards.items():
            if isinstance(value, dict):
                _add(out, key, value.get("name"))
            else:
                _add(out, key, value)
        return out
    # Simple {"89631139": "青眼白龙"} map.  Skip known metadata keys.
    for key, value in root.items():
        if key in _META_KEYS:
            continue
        if isinstance(value, dict):
            _add(out, key, value.get("name"))
        else:
            _add(out, key, value)
    return out


def read_pack_ids(path):
    """Read one cards.json and return the set of valid card ids.

    Gate semantics (task-32): every id in every cards.json is a usable card,
    even if its name is missing; the union is the allowed rules card pool.
    Malformed entries / metadata keys are ignored like read_pack().
    """
    with open(path, "r", encoding="utf-8-sig") as fh:
        root = json.load(fh)
    ids = set()

    def add(value):
        cid = _id_of(value)
        if cid is not None:
            ids.add(cid)

    if isinstance(root, list):
        for item in root:
            if isinstance(item, dict):
                add(item.get("id"))
        return ids
    if not isinstance(root, dict):
        return ids
    cards = root.get("cards")
    if isinstance(cards, list):
        for item in cards:
            if isinstance(item, dict):
                add(item.get("id"))
        return ids
    if isinstance(cards, dict):
        for key in cards:
            add(key)
        return ids
    for key in root:
        if key in _META_KEYS:
            continue
        add(key)
    return ids


class Pack:
    """One loaded cards.json and its sibling images/ directory."""

    __slots__ = ("file", "dir", "cards", "images")

    def __init__(self, file, folder, cards, images):
        self.file = file
        self.dir = folder
        self.cards = cards
        self.images = images

    def __repr__(self):
        return "Pack(%r, cards=%d, images=%d)" % (self.file, self.cards, self.images)


class CardPacks:
    """Index over a config card-pack root (read-only)."""

    def __init__(self, root=None):
        self.root = os.path.abspath(os.path.expanduser(root)) if root else None
        self.packs = []
        self.names = {}
        self.duplicates = 0
        self.card_ids = set()          # task-32: allowed rules card pool (all ids)
        self._image_cache = {}
        if self.root:
            self._scan()

    def _scan(self):
        if not os.path.isdir(self.root):
            return
        files = []
        for folder, _dirs, names in os.walk(self.root):
            if "cards.json" in names:
                files.append(os.path.join(folder, "cards.json"))
        # mod CardStore: files.sort((a,b) -> a.toString().compareToIgnoreCase(...))
        files.sort(key=lambda p: p.lower())
        for path in files:
            try:
                one = read_pack(path)
                ids = read_pack_ids(path)
            except Exception:
                # bad pack is ignored; other packs continue (same as mod)
                continue
            self.card_ids.update(ids)
            for cid, name in one.items():
                if cid in self.names:
                    self.duplicates += 1
                self.names[cid] = name
            folder = os.path.dirname(path)
            self.packs.append(Pack(path, folder, len(one), self._count_images(folder)))

    @staticmethod
    def _count_images(folder):
        images = os.path.join(folder, "images")
        try:
            return sum(1 for n in os.listdir(images)
                       if n.lower().endswith(IMAGE_EXTS) and
                       os.path.isfile(os.path.join(images, n)))
        except OSError:
            return 0

    def name(self, card_id, default=None):
        """Resolved name; unknown ids return ``default`` (or ``#id``)."""
        try:
            return self.names.get(int(card_id), default if default is not None else "#%d" % int(card_id))
        except (TypeError, ValueError):
            return default if default is not None else ""

    def image_path(self, card_id):
        """Image for a card: later pack first, per pack jpg -> png -> jpeg.

        Returns an absolute path, or None.  This intentionally searches the
        images/ directory even if the id is not in that pack's cards.json,
        matching CardStore.findImage().
        """
        try:
            cid = int(card_id)
        except (TypeError, ValueError):
            return None
        if cid in self._image_cache:
            return self._image_cache[cid]
        found = None
        for pack in reversed(self.packs):
            images = os.path.join(pack.dir, "images")
            for ext in IMAGE_EXTS:
                p = os.path.join(images, "%d%s" % (cid, ext))
                if os.path.isfile(p):
                    found = p
                    break
            if found:
                break
        self._image_cache[cid] = found
        return found

    def clear_image_cache(self):
        self._image_cache.clear()

    def log_lines(self):
        """Human-readable summary lines (for host logs / diagnostics)."""
        if not self.root:
            return []
        if not self.packs:
            return ["card packs: 0 packs, 0 cards, 0 duplicate overrides, root=%s (names/images fall back)"
                    % self.root]
        lines = ["card packs: %d packs, %d cards, %d duplicate overrides, root=%s"
                 % (len(self.packs), len(self.names), self.duplicates, self.root)]
        for i, pack in enumerate(self.packs, 1):
            lines.append("  [%d] %s (cards %d, images %d)" % (i, pack.file, pack.cards, pack.images))
        return lines

    def summary(self):
        return {
            "root": self.root,
            "packs": len(self.packs),
            "cards": len(self.names),
            "ids": len(self.card_ids),
            "duplicates": self.duplicates,
            "images": sum(p.images for p in self.packs),
        }


# ---------------------------------------------------------------------------
# Task-32 rules card-pool gate
# ---------------------------------------------------------------------------
def _resolve_deck_path(root, spec):
    """Resolve a deck spec like botcore._load_deck (root/<spec> or root/deck/<spec>.ydk)."""
    p = spec
    if not os.path.isabs(p):
        p1 = os.path.join(root, spec)
        p2 = os.path.join(root, "deck", spec + ".ydk")
        p = p1 if os.path.isfile(p1) else p2
    return p


def check_rule_pool(root, deck_specs, cards_dir):
    """Validate fixed decks against the cards in --cards-dir.

    Gate is active whenever cards_dir is explicitly non-empty (including an
    empty or missing directory); omitted/empty cards_dir keeps legacy behavior
    (no gate).  Returns a dict; ok=False means the host must not start a duel.
    Only main+extra are checked (side is ignored, same as parse_ydk).
    """
    enabled = cards_dir is not None and str(cards_dir).strip() != ""
    result = {
        "enabled": enabled, "ok": True, "message": "",
        "allowed_count": 0, "allowed_ids": set(),
        "missing_ids": [], "decks": [], "deck_errors": [],
        "cards_dir": cards_dir if enabled else None, "root": root,
    }
    if not enabled:
        return result
    packs = CardPacks(cards_dir)
    allowed = set(packs.card_ids)
    result["allowed_count"] = len(allowed)
    result["allowed_ids"] = allowed
    missing_all = set()
    errors = []
    for index, spec in enumerate(deck_specs):
        path = _resolve_deck_path(root, spec)
        info = {"index": index, "spec": spec, "path": path, "main": 0, "extra": 0,
                "missing": []}
        result["decks"].append(info)
        if not os.path.isfile(path):
            err = "deck not found: %s%s" % (spec, (" -> " + path) if path else "")
            errors.append(err)
            info["error"] = err
            continue
        try:
            from botcore import parse_ydk
            d = parse_ydk(path)
        except Exception as exc:
            err = "deck parse failed: %s (%r)" % (spec, exc)
            errors.append(err)
            info["error"] = err
            continue
        codes = list(d.get("main", [])) + list(d.get("extra", []))
        info["main"] = len(d.get("main", []))
        info["extra"] = len(d.get("extra", []))
        miss = sorted({int(c) for c in codes if int(c) not in allowed})
        info["missing"] = miss
        missing_all.update(miss)
    result["missing_ids"] = sorted(missing_all)
    result["deck_errors"] = errors
    if missing_all:
        result["ok"] = False
        ids = " ".join(str(x) for x in result["missing_ids"])
        if not allowed:
            head = "卡池未导入（config 卡包为空/无 cards.json）"
        else:
            head = "卡池缺少卡号"
        result["message"] = ("%s（%d 个）：%s\n请导入卡包后重启；未导入的卡不能使用。"
                             % (head, len(result["missing_ids"]), ids))
    elif errors:
        result["ok"] = False
        result["message"] = ("卡组文件无法读取：%s\n请检查卡组/导入卡包后重启。"
                             % "; ".join(errors))
    else:
        result["message"] = ("rule gate OK: allowed=%d cards, decks=%s"
                             % (len(allowed), ",".join(str(d.get("spec")) for d in result["decks"])))
    return result


CARD_POOL_RULE_ERROR = "卡包缺少规则数据（cdb/script），请用新版编辑器重导"


def materialize_rules(cards_dir, ygopro_root, log=None):
    """Task-32(B): build runtime rules data from imported card packs.

    Each pack directory has cards.json (mcduel-cardpack/2), images/,
    cdb/cards.cdb (SQLite datas/texts rows) and script/c<id>.lua (optional for
    vanilla cards).  Packs are read in the same full-path order as CardPacks;
    allowed ids are the union of cards.json ids.  Later packs override cdb
    rows and scripts.  The output is:
        <ygopro_root>/cdb/cards.cdb   (original datas/texts schema, allowed ids only)
        <ygopro_root>/script/c<id>.lua (selected scripts; base scripts preserved)
    All old c<digits>.lua in ygopro/script (and expansions/script if present)
    are removed before copying.  Missing cdb file or missing datas/texts rows
    is fatal (no runtime rules written); a missing script is vanilla and only
    logged.  Gate active only when cards_dir is explicitly non-empty.
    """
    enabled = cards_dir is not None and str(cards_dir).strip() != ""
    out = {
        "enabled": enabled, "ok": True, "message": "",
        "allowed_count": 0, "allowed_ids": set(),
        "cdb_out": None, "script_out": None,
        "datas_count": 0, "texts_count": 0, "script_count": 0,
        "vanilla_ids": [], "missing_cdb_packs": [], "missing_cdb_rows": [],
        "missing_cdb_texts": [], "errors": [], "packs": [],
        "scripts_removed": 0, "base_scripts_missing": [],
    }
    if not enabled:
        return out
    if not ygopro_root:
        out.update(ok=False, errors=["no ygopro_root for materialize_rules"],
                   message="规则数据根目录为空，无法生成卡池数据；请检查 --data-root。")
        return out
    root = os.path.abspath(ygopro_root)
    packs = CardPacks(cards_dir)
    allowed = set(packs.card_ids)
    out["allowed_count"] = len(allowed)
    out["allowed_ids"] = allowed
    if not allowed:
        out.update(ok=False,
                   message="卡池未导入（config 卡包为空/无 cards.json，cdb/script 无法生成）；请导入卡包后重启。")
        return out

    datas_rows, texts_rows = {}, {}
    schemas, indices = [], []
    script_map = {}
    errors, missing_packs = [], []
    for pack in packs.packs:
        info = {"file": pack.file, "dir": pack.dir, "cdb": None,
                "datas_rows": 0, "texts_rows": 0, "scripts": 0}
        out["packs"].append(info)
        cdb = os.path.join(pack.dir, "cdb", "cards.cdb")
        info["cdb"] = cdb
        if not os.path.isfile(cdb):
            missing_packs.append(pack.file)
            errors.append("pack missing cdb/cards.cdb: %s" % pack.file)
        else:
            con = None
            try:
                con = sqlite3.connect("file:%s?mode=ro" % cdb.replace("\\", "/"), uri=True)
                con.row_factory = sqlite3.Row
                tables = {r[0] for r in con.execute(
                    "select name from sqlite_master where type='table'")}
                if "datas" not in tables or "texts" not in tables:
                    raise RuntimeError("cards.cdb missing datas/texts tables")
                if not schemas:
                    schemas = [r[0] for r in con.execute(
                        "select sql from sqlite_master where type='table' and name in ('datas','texts') and sql is not null")]
                    indices = [r[0] for r in con.execute(
                        "select sql from sqlite_master where type='index' and tbl_name in ('datas','texts') and sql is not null")]
                dcols = [r[1] for r in con.execute("pragma table_info(datas)")]
                for row in con.execute("select * from datas"):
                    cid = int(row["id"])
                    if cid in allowed:
                        datas_rows[cid] = {k: row[k] for k in dcols}
                        info["datas_rows"] += 1
                tcols = [r[1] for r in con.execute("pragma table_info(texts)")]
                for row in con.execute("select * from texts"):
                    cid = int(row["id"])
                    if cid in allowed:
                        texts_rows[cid] = {k: row[k] for k in tcols}
                        info["texts_rows"] += 1
            except Exception as exc:
                errors.append("cards.cdb unreadable/invalid (%s): %r" % (cdb, exc))
            finally:
                if con is not None:
                    con.close()
        sdir = os.path.join(pack.dir, "script")
        for cid in allowed:
            sp = os.path.join(sdir, "c%d.lua" % cid)
            if os.path.isfile(sp):
                script_map[cid] = sp
                info["scripts"] += 1

    missing_data = sorted(allowed - set(datas_rows))
    missing_text = sorted(allowed - set(texts_rows))
    out["missing_cdb_rows"] = missing_data
    out["missing_cdb_texts"] = missing_text
    out["missing_cdb_packs"] = missing_packs
    out["vanilla_ids"] = sorted(allowed - set(script_map))
    if missing_packs or missing_data or missing_text or errors:
        out["ok"] = False
        parts = []
        if missing_packs:
            parts.append("%d 个包缺少 cdb/cards.cdb" % len(missing_packs))
        if missing_data:
            parts.append("缺少 datas 行 %d 个（%s）" % (
                len(missing_data), " ".join(str(x) for x in missing_data[:40])))
        if missing_text:
            parts.append("缺少 texts 行 %d 个（%s）" % (
                len(missing_text), " ".join(str(x) for x in missing_text[:40])))
        if errors:
            parts.append("; ".join(errors[:6]))
        out["errors"] = errors
        out["message"] = ("%s：%s\n请导入带 cdb/script 的 v2 卡包后重启。" %
                          (CARD_POOL_RULE_ERROR, "；".join(parts)))
        out["message"] = out["message"][:1800]
        return out

    # -- write merged cdb atomically -------------------------------------
    cdb_dir = os.path.join(root, "cdb")
    os.makedirs(cdb_dir, exist_ok=True)
    final_cdb = os.path.join(cdb_dir, "cards.cdb")
    tmp_cdb = final_cdb + ".tmp.%d" % os.getpid()
    try:
        if os.path.exists(tmp_cdb):
            os.remove(tmp_cdb)
        con = sqlite3.connect(tmp_cdb)
        try:
            for sql in schemas:
                if sql:
                    con.execute(sql)
            for sql in indices:
                if sql:
                    con.execute(sql)
            dcols = [r[1] for r in con.execute("pragma table_info(datas)")]
            tcols = [r[1] for r in con.execute("pragma table_info(texts)")]
            for cid in sorted(allowed):
                row = datas_rows[cid]
                vals = [row.get(c) for c in dcols]
                con.execute("insert or replace into datas (%s) values (%s)" % (
                    ",".join(dcols), ",".join("?" * len(dcols))), vals)
                row = texts_rows[cid]
                vals = [row.get(c) for c in tcols]
                con.execute("insert or replace into texts (%s) values (%s)" % (
                    ",".join(tcols), ",".join("?" * len(tcols))), vals)
            con.commit()
        finally:
            con.close()
        os.replace(tmp_cdb, final_cdb)
        out["cdb_out"] = final_cdb
        out["datas_count"] = len(allowed)
        out["texts_count"] = len(allowed)
    except Exception as exc:
        try:
            os.remove(tmp_cdb)
        except OSError:
            pass
        out["ok"] = False
        out["errors"] = errors + ["write cards.cdb failed: %r" % (exc,)]
        out["message"] = "%s：写入合并 cdb 失败（%r）。" % (CARD_POOL_RULE_ERROR, exc)
        return out

    # -- script dir: preserve base scripts, remove old c<digits>.lua -------
    sdir = os.path.join(root, "script")
    os.makedirs(sdir, exist_ok=True)
    removed = 0
    for d in (sdir, os.path.join(root, "expansions", "script")):
        if not os.path.isdir(d):
            continue
        for name in os.listdir(d):
            if re.match(r"^c\d+\.lua$", name, re.I) and os.path.isfile(os.path.join(d, name)):
                try:
                    os.remove(os.path.join(d, name))
                    removed += 1
                except OSError as exc:
                    out["errors"].append("remove old script %s: %r" % (name, exc))
    out["scripts_removed"] = removed
    copied = 0
    for cid in sorted(allowed):
        sp = script_map.get(cid)
        if not sp:
            continue
        try:
            shutil.copyfile(sp, os.path.join(sdir, "c%d.lua" % cid))
            copied += 1
        except Exception as exc:
            out["errors"].append("copy script c%d.lua: %r" % (cid, exc))
    out["script_count"] = copied
    out["script_out"] = sdir
    for base in ("constant.lua", "procedure.lua", "utility.lua"):
        if not os.path.isfile(os.path.join(sdir, base)):
            out["base_scripts_missing"].append(base)
    if out["errors"]:
        out["ok"] = False
        out["message"] = ("%s：复制/清理脚本出错（%s）。" % (CARD_POOL_RULE_ERROR, "; ".join(out["errors"][:6])))
        return out
    out["ok"] = True
    out["message"] = ("card pool: materialize OK: packs=%d allowed=%d datas=%d texts=%d scripts=%d vanilla=%d root=%s" %
                      (len(packs.packs), len(allowed), out["datas_count"], out["texts_count"],
                       copied, len(out["vanilla_ids"]), root))
    if log:
        log(out["message"])
        if out["vanilla_ids"]:
            log("card pool: no script (vanilla) ids=%s" % " ".join(str(x) for x in out["vanilla_ids"]))
        if out["base_scripts_missing"]:
            log("card pool: WARNING missing base scripts=%s" % out["base_scripts_missing"])
    return out


def _main(argv=None):
    import argparse
    ap = argparse.ArgumentParser(description="Inspect an MCDUEL config card-pack root")
    ap.add_argument("cards_dir", nargs="?", default=os.environ.get("MCDUEL_CARDS_DIR", ""))
    ap.add_argument("--id", type=int, action="append", default=[],
                    help="print resolved name/image for this id (repeatable)")
    args = ap.parse_args(argv)
    packs = CardPacks(args.cards_dir)
    for line in packs.log_lines():
        print(line)
    for cid in args.id:
        print("#%d name=%r image=%r" % (cid, packs.name(cid), packs.image_path(cid)))
    return 0


if __name__ == "__main__":
    raise SystemExit(_main(sys.argv[1:]))
