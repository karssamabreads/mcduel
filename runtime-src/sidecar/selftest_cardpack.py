#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Headless selftest for cardpack.py (no network, no live, no Minecraft)."""
from __future__ import annotations

import json
import os
import shutil
import sqlite3
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from cardpack import CardPacks, materialize_rules, check_rule_pool  # noqa: E402

checks = []


def check(ok, what):
    checks.append((bool(ok), what))
    print(("PASS " if ok else "FAIL ") + what)


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(data, fh, ensure_ascii=False)


def touch(path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, "wb").close()


def _make_cdb(path, rows):
    """rows: [(id, name)] -> minimal datas/texts cdb in the YGOPro schema."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    con = sqlite3.connect(path)
    con.execute("create table datas(id integer primary key,ot integer,alias integer,setcode integer,type integer,atk integer,def integer,level integer,race integer,attribute integer,category integer)")
    con.execute("create table texts(id integer primary key,name text,desc text,str1 text,str2 text,str3 text,str4 text,str5 text,str6 text,str7 text,str8 text,str9 text,str10 text,str11 text,str12 text,str13 text,str14 text,str15 text,str16 text)")
    for cid, name in rows:
        con.execute("insert into datas values(?,11,0,0,1,1000,1000,4,1,1,0)", (cid,))
        con.execute("insert into texts(id,name,desc) values(?,?,'')", (cid, name))
    con.commit()
    con.close()


def test_materialize():
    tmp = tempfile.mkdtemp(prefix="mcduel-materialize-")
    try:
        packs = os.path.join(tmp, "packs")
        root = os.path.join(tmp, "ygopro")
        os.makedirs(os.path.join(root, "script"))
        for name in ("constant.lua", "procedure.lua", "utility.lua", "c9999.lua"):
            open(os.path.join(root, "script", name), "w", encoding="utf-8").write("-- " + name)
        os.makedirs(os.path.join(root, "expansions", "script"))
        open(os.path.join(root, "expansions", "script", "c8888.lua"), "w", encoding="utf-8").write("-- old")
        # pack 1: 1001/1002; pack 2: 1002/1003 (later cdb/script overrides 1002)
        write(os.path.join(packs, "p1", "cards.json"), {"format": "mcduel-cardpack/2",
              "cards": [{"id": 1001, "name": "P1A"}, {"id": 1002, "name": "P1B"}]})
        _make_cdb(os.path.join(packs, "p1", "cdb", "cards.cdb"), [(1001, "P1A"), (1002, "P1B")])
        os.makedirs(os.path.join(packs, "p1", "script"))
        open(os.path.join(packs, "p1", "script", "c1001.lua"), "w", encoding="utf-8").write("-- P1 c1001")
        write(os.path.join(packs, "p2", "cards.json"), {"format": "mcduel-cardpack/2",
              "cards": [{"id": 1002, "name": "P2B"}, {"id": 1003, "name": "P2C"}]})
        _make_cdb(os.path.join(packs, "p2", "cdb", "cards.cdb"), [(1002, "P2B"), (1003, "P2C")])
        os.makedirs(os.path.join(packs, "p2", "script"))
        open(os.path.join(packs, "p2", "script", "c1002.lua"), "w", encoding="utf-8").write("-- P2 c1002")
        os.makedirs(os.path.join(root, "deck"), exist_ok=True)
        deck = os.path.join(root, "deck", "custom.ydk")
        open(deck, "w", encoding="utf-8").write("#main\n1001\n1003\n#extra\n!side\n")
        r = materialize_rules(packs, root)
        check(r["ok"], "materialize v2 packs succeeds")
        check(r["allowed_count"] == 3 and r["datas_count"] == 3 and r["texts_count"] == 3,
              "materialize allowed=3 datas/texts=3")
        check(r["script_count"] == 2 and r["vanilla_ids"] == [1003], "script 2 + vanilla 1003")
        con = sqlite3.connect(os.path.join(root, "cdb", "cards.cdb"))
        check(con.execute("select name from texts where id=1002").fetchone()[0] == "P2B",
              "later pack cdb row wins")
        con.close()
        check(os.path.isfile(os.path.join(root, "script", "c1001.lua"))
              and os.path.isfile(os.path.join(root, "script", "c1002.lua")),
              "selected scripts copied")
        check(not os.path.exists(os.path.join(root, "script", "c9999.lua"))
              and not os.path.exists(os.path.join(root, "expansions", "script", "c8888.lua")),
              "old c*.lua removed (script + expansions)")
        check(os.path.isfile(os.path.join(root, "script", "constant.lua"))
              and os.path.isfile(os.path.join(root, "script", "procedure.lua"))
              and os.path.isfile(os.path.join(root, "script", "utility.lua")),
              "base scripts preserved")
        g = check_rule_pool(root, [deck, deck], packs)
        check(g["ok"], "custom deck with small pool passes gate")
        g2 = check_rule_pool(root, ["Blue Eyes", "Shaddoll"], packs)
        check(not g2["ok"], "missing fixed decks make gate fail")
        v1 = os.path.join(tmp, "v1")
        write(os.path.join(v1, "cards.json"), {"format": "mcduel-cardpack/1", "cards": [{"id": 1001, "name": "V1"}]})
        r1 = materialize_rules(v1, root)
        check(not r1["ok"] and "cdb/script" in r1["message"], "old v1 pack (no cdb) rejected with cdb/script message")
        empty = os.path.join(tmp, "empty")
        os.makedirs(empty)
        re_ = materialize_rules(empty, root)
        check(not re_["ok"] and re_["allowed_count"] == 0, "empty pack root rejected")
        legacy = check_rule_pool(root, ["Blue Eyes", "Shaddoll"], "")
        check(not legacy["enabled"] and legacy["ok"], "omitted cards-dir = legacy no gate")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def main():
    tmp = tempfile.mkdtemp(prefix="mcduel-cardpack-")
    try:
        # early pack (00/ sorts before a/ in the full-path order): legacy map
        write(os.path.join(tmp, "00", "cards.json"), {"89631139": "Root Blue Eyes"})
        touch(os.path.join(tmp, "00", "images", "89631139.jpg"))
        # a/ pack: main format, duplicate id + a new id
        write(os.path.join(tmp, "a", "cards.json"), {
            "format": "mcduel-cardpack/1",
            "cards": [
                {"id": 89631139, "name": "A Blue Eyes", "desc": "ignored"},
                {"id": 46986414, "name": "A Dark Magician"},
            ],
        })
        touch(os.path.join(tmp, "a", "images", "89631139.png"))
        touch(os.path.join(tmp, "a", "images", "46986414.jpg"))
        # b/ pack: legacy map, later name/image override; jpg beats png in same pack
        write(os.path.join(tmp, "b", "cards.json"), {"89631139": "B Blue Eyes"})
        touch(os.path.join(tmp, "b", "images", "89631139.jpg"))
        touch(os.path.join(tmp, "b", "images", "89631139.png"))
        touch(os.path.join(tmp, "b", "images", "55144522.jpeg"))
        # top-level list + malformed pack
        write(os.path.join(tmp, "c", "cards.json"), [{"id": "83764718", "name": "C Monster Reborn"}])
        os.makedirs(os.path.join(tmp, "bad"), exist_ok=True)
        with open(os.path.join(tmp, "bad", "cards.json"), "w", encoding="utf-8") as fh:
            fh.write("{not json")
        # empty pack root
        empty = os.path.join(tmp, "empty")
        os.makedirs(empty, exist_ok=True)

        p = CardPacks(tmp)
        check(len(p.packs) == 4, "4 valid packs loaded (bad pack ignored)")
        check(p.names.get(89631139) == "B Blue Eyes", "later pack overrides duplicate name")
        check(p.names.get(46986414) == "A Dark Magician", "nested pack new card name")
        check(p.names.get(83764718) == "C Monster Reborn", "top-level list pack accepted")
        check(p.duplicates == 2, "duplicate override count = 2")
        img = p.image_path(89631139)
        check(img is not None and os.path.normpath(img).endswith(os.path.join("b", "images", "89631139.jpg")),
              "later pack image wins; jpg before png in same pack")
        img2 = p.image_path(46986414)
        check(img2 is not None and os.path.normpath(img2).endswith(os.path.join("a", "images", "46986414.jpg")),
              "nested pack image found")
        img3 = p.image_path(55144522)
        check(img3 is not None and img3.endswith(".jpeg"), "jpeg fallback accepted")
        check(p.image_path(19144623) is None, "unknown image returns None")
        check(p.name(19144623) == "#19144623", "unknown name falls back to #id")
        check(CardPacks(empty).packs == [], "empty root -> no packs")
        check(CardPacks("").packs == [], "empty cards dir -> no packs")
        # old-style {"cards": {id: {name}}} + metadata keys
        write(os.path.join(tmp, "d", "cards.json"), {
            "name": "pack title", "author": "x", "cards": {"12345": {"name": "Obj Card"}}
        })
        p2 = CardPacks(os.path.join(tmp, "d"))
        check(p2.name(12345) == "Obj Card", "cards object form accepted")
        check(p2.names.get(0) is None and "pack title" not in p2.names.values(), "metadata keys ignored")
        # simple root with only malformed JSON: pack is skipped
        badonly = os.path.join(tmp, "badonly")
        os.makedirs(badonly, exist_ok=True)
        with open(os.path.join(badonly, "cards.json"), "w", encoding="utf-8") as fh:
            fh.write("{broken")
        check(CardPacks(badonly).packs == [], "malformed root pack ignored")
        # empty array is a valid pack with zero cards (mod counts the pack too)
        emptyarr = os.path.join(tmp, "emptyarr")
        os.makedirs(emptyarr, exist_ok=True)
        write(os.path.join(emptyarr, "cards.json"), [])
        check(CardPacks(emptyarr).names == {}, "empty array yields no names")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    test_materialize()

    failed = [w for ok, w in checks if not ok]
    print("\n%d/%d checks passed" % (len(checks) - len(failed), len(checks)))
    if failed:
        print("FAILED:", failed)
        return 1
    print("CARDPACK SELFTEST OK")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
