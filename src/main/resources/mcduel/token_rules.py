"""Token-only supplements for this duel's disposable rules database."""
from contextlib import closing
import json
from pathlib import Path
import sqlite3

TOKEN = 0x4000
ROOT = Path(__file__).resolve().parent


def install(host, db):
    # The normal pack importer deliberately drops rows outside cards.json. Keep
    # that gate intact. Only the core's private card reader needs these rows.
    packs = host.direct_renderer.card_packs
    rows = {row[0]: row for row in json.loads((ROOT/'tokens.json').read_text(encoding='utf-8'))}
    for pack in packs.packs:
        source = (Path(pack.dir)/'cdb/cards.cdb').resolve().as_uri() + '?mode=ro'
        with closing(sqlite3.connect(source, uri=True)) as original:
            for row in original.execute('''SELECT id, alias, setcode, type, atk, def, level, race, attribute, name
                                           FROM datas LEFT JOIN texts USING(id) WHERE type & 16384'''):
                rows[row[0]] = row

    extra = []
    allowed = host.rule_gate['allowed_ids']
    for code, alias, group, typ, atk, defense, level, race, attribute, name in rows.values():
        if code in allowed or not typ & TOKEN:
            continue  # never shadow an explicitly imported card, even on a code collision
        extra.append((code, alias, group, typ, atk, defense, level, race, attribute))
        # Avoid the old database's nearest-number fallback to the summoning spell.
        card = dict(id=code, alias=alias, name=name or '衍生物', type=typ, level=level,
                    attribute=attribute, race=race, atk=atk, desc='', str=['']*16)
        card['def'] = defense
        host.db.cards[code] = card
    with db:
        db.executemany('''INSERT INTO datas (id,alias,setcode,type,atk,def,level,race,attribute,ot,category)
                          VALUES (?,?,?,?,?,?,?,?,?,0,0)''', extra)
    for code, card in host.db.cards.items():
        if card['type'] & TOKEN:
            ensure_picture(packs, code)


def ensure_picture(packs, code):
    # The renderer checks this cache for all sizes, including rotated defense
    # cards, selection thumbnails and the left panel. Preserve pack artwork.
    if not packs.image_path(code):
        packs._image_cache[code] = str(ROOT/'token.png')
