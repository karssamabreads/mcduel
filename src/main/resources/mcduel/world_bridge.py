"""One process per accepted Minecraft duel. Only its parent owns the two seats.
Channels 0/1 are private UI, 2 is strictly public, 3 is a fixed error, 4 is preflight, 5 is rematch.
"""
import ctypes
import os
import sys
import struct
import json
import queue
import threading
import time
from types import SimpleNamespace


def face_up(position):
    # POS_FACEUP (0x05) is also a valid position by itself for spells/traps.
    # Accept either or both face-up bits, never a mixed or unknown position.
    return position in (0x01, 0x04, 0x05)


def visible_id(code, position, allowed):
    return code if face_up(position) and code in allowed else 0


def piles(players, allowed):
    # Only the graveyard has a public top. Never copy deck or extra deck identities.
    result = []
    for p in players:
        counts = p['counts']
        top = p.get('grave_top')
        result.append(dict(deck=counts[0], extra=counts[4], grave=counts[2],
                           graveTop=top if counts[2] and top in allowed else 0))
    return result


def combat_values(card, typ, attack, defense):
    # The CDB is the printed baseline. QUERY_BASE_ATTACK can itself be changed
    # by effects; a Link card's printed DEF column contains arrow bits, not DEF.
    def value(n):
        return n if isinstance(n, int) and 0 <= n < 2**31 else -1
    link = (typ | card.get('type', 0)) & 0x4000000
    return dict(attack=value(attack), defense=None if link else value(defense),
                printedAttack=value(card.get('atk')), printedDefense=-1 if link else value(card.get('def')))


class BattleDisplay:
    """Keep the declaration separate from the host's frequently refreshed query cache."""
    def __init__(self):
        self.attack = None
        self.shown = {}

    def update(self, message, combat, players, engine, db, allowed):
        kind = message['name']
        if kind == 'ATTACK':
            self.attack = message
            self.shown = combat.copy()
            return False
        if kind in ('ATTACK_DISABLED', 'DAMAGE_STEP_END', 'NEW_TURN', 'WIN') or (
                kind == 'NEW_PHASE' and message['phase'] not in (8, 16, 32, 64, 128)):
            self.attack = None
            self.shown.clear()
            return False
        if kind == 'POS_CHANGE' and self.attack and message['location'] == 4:
            # A set defender can flip and be destroyed between two queries. Only
            # follow an explicit public position change of this very defender.
            owner, seq = message['controller'], message['sequence']
            if (owner in (0, 1) and 0 <= seq < 7 and slot(self.attack['target']) == owner*15 + seq
                    and face_up(message['cur_pos']) and message['code'] in allowed):
                player = players[owner]
                occupied, pos, count = player['mzone'][seq]
                if occupied and pos == message['prev_pos'] and player['mzone_codes'][seq] == message['code']:
                    player['mzone'][seq] = (occupied, message['cur_pos'], count)
            return False
        if kind == 'DAMAGE_STEP_START' and self.attack:
            # Some effects are already active before damage calculation. Query only
            # the two public monsters, never the whole (possibly post-battle) field.
            source = self.attack
            buf = ctypes.create_string_buffer(65536)
        elif kind == 'BATTLE':
            # This message preserves calculation-only changes even when a MOVE in
            # the same batch has already removed the defender from the live core.
            source = message
        else:
            return False

        changed = False
        for key in ('attacker', 'target'):
            loc = source[key]
            index = slot(loc)
            if index < 0 or index % 15 >= 7:
                continue
            owner, seq = divmod(index, 15)
            player = players[owner]
            occupied, pos, _ = player['mzone'][seq]
            code = player['mzone_codes'][seq]
            # A location with no position byte is not proof of visibility. Require
            # an occupied face-up slot on the shared table, even for direct attacks.
            if not occupied or not face_up(pos) or not code or (loc >> 24 and not face_up(loc >> 24)):
                continue
            live = combat.get(index)
            if live is None and code in allowed:
                card = db.get(code) or {}
                live = (code, combat_values(card, 0, card.get('atk'), card.get('def')))
            if not live or live[0] != code:
                continue
            if kind == 'DAMAGE_STEP_START':
                data = query_card(engine, buf, owner, 4, seq, 0x31b)
                if len(data) != 6 or data[0] != code or slot(data[1]) != index or not face_up(data[1] >> 24):
                    continue
                attack, defense = data[4:6]
            else:
                attack, defense = message[key + '_atk'], message[key + '_def']
            stats = live[1].copy()
            for attr, n in (('attack', attack), ('defense', defense)):
                if stats[attr] is not None and 0 <= n < 2**31:
                    stats[attr] = n
            previous = self.shown.get(index, live)
            if previous[0] != code:
                previous = live
            # Both seat renderers and the public board share this dictionary.
            # Replace entries, never mutate an earlier frame's stats in place.
            combat[index] = (code, stats)
            if stats != previous[1] or stats != live[1]:
                changed = True
            self.shown[index] = combat[index]
        if kind == 'BATTLE':
            self.attack = None
            self.shown.clear()
        return changed


def query_card(engine, buf, owner, loc, seq, flags):
    # Legacy query_card: length, returned flags, then requested fields in flag order.
    if not getattr(engine, 'duel', None):
        return ()
    size = engine.dll.query_card(engine.duel, owner, loc, seq, flags, ctypes.cast(buf, ctypes.c_void_p), 0)
    if not 12 <= size <= len(buf) or size % 4:
        return ()
    words = struct.unpack_from('<%dI' % (size // 4), buf)
    return words[2:] if words[:2] == (size, flags) else ()


def field_details(query, owner, loc, seq, index, code, db, stats, combat, disabled, details, allowed):
    # Always match BOTH location and identity: two copies can have different effects.
    def matches(data):
        return (len(data) >= 2 and data[0] == code and slot(data[1]) == index
                and face_up(data[1] >> 24))

    extra = {}
    if loc == 4 and (stats is not None or combat is not None):
        # CODE, POSITION, TYPE, LEVEL, ATTRIBUTE, RACE, ATK/DEF, BASE_ATK/DEF
        data = query(owner, loc, seq, 0xfdb)
        if len(data) == 10 and matches(data):
            typ, level, attr, race, atk, defense, base_atk, base_def = data[2:]
            card = (db.get(code) or {}) if db else {}
            # A type-changing effect need not retain every printed flag. Never
            # use the legacy DB's nearby-code fallback as proof of identity.
            original = card if card.get('id') == code else {}
            token = bool((typ | original.get('type', 0)) & 0x4000)
            if not token and code not in allowed:
                return
            if token:
                name = original.get('name')
                extra['token'] = dict(name=(name or '衍生物')[:60], level=level & 255,
                                      attribute=attr, race=race, tuner=bool(typ & 0x1000))
                card = {'atk': base_atk, 'def': base_def}
            if stats is not None:
                stats[index] = (code, typ, level)
            if combat is not None:
                combat[index] = (code, combat_values(card, typ, atk, defense))
    if code not in allowed and 'token' not in extra:
        return
    # QUERY_COUNTERS is a variable length list, NOT the number of Xyz materials.
    # The high half is the count and the low half identifies the kind of counter.
    data = query(owner, loc, seq, 0xa0003)  # CODE | POSITION | COUNTERS | STATUS
    if matches(data) and len(data) >= 4 and data[2] == len(data)-4:
        if disabled is not None and data[-1] & 1:
            disabled[index] = code
        counts = [word >> 16 for word in data[3:-1] if word >> 16]
        if counts:
            extra['counters'] = counts
    if extra and details is not None:
        details[index] = (code, extra)


def public_hand(query, owner, count, allowed):
    # Keep placeholders only inside the host for exact selector/sequence matching.
    hand = [0] * count
    for seq in range(count):
        data = query(owner, 2, seq, 0x100003)  # CODE | POSITION | IS_PUBLIC
        if not data:
            data = query(owner, 2, seq, 3)
        if len(data) not in (2, 3) or data[0] not in allowed:
            continue
        if (data[1] & 0xffffff) != (owner | (2 << 8) | (seq << 16)):
            continue
        # Some legacy cores express a public hand card solely as face-up.
        if (len(data) == 3 and data[2] == 1) or face_up(data[1] >> 24):
            hand[seq] = data[0]
    return hand


class HandChecks:
    """A one-shot grant can follow a confirmation into its selector, never another hand."""
    def __init__(self):
        self.clear()

    def clear(self):
        self.grants = [{}, {}]
        # An animation flush is not the end of an effect. Keep one receipt per
        # searched copy until its notice arrives, even across frames and shuffles.
        self.searches = [[], []]

    def _search_notice(self, cards):
        if not cards or not any(self.searches):
            return False
        remaining = [codes.copy() for codes in self.searches]
        for code, owner, zone, _ in cards:
            if zone != 2 or owner not in (0, 1) or code not in remaining[owner]:
                # A real hand inspection may include a recently searched copy.
                # Never strip it out of a larger inspection.
                return False
            remaining[owner].remove(code)
        self.searches = remaining
        return True

    def observe(self, m, allowed, move=None):
        """Return only notices that still need a separate confirmation page."""
        kind = m['name']
        if kind == 'CONFIRM_CARDS':
            if self._search_notice(m['cards']):
                return None  # Already shown by HAND; no pause or selector grant.
            for code, owner, zone, seq in m['cards']:
                if owner in (0, 1) and zone == 2 and code in allowed and m.get('player') in (1-owner, 2):
                    self.grants[1-owner][seq] = code
            return m
        if kind in ('DRAW', 'SHUFFLE_HAND'):
            self.grants[1-m['player']].clear()
            if kind == 'DRAW':
                self.searches[m['player']].clear()
        elif kind == 'MOVE':
            for loc in (m['from'], m['to']):
                if (loc >> 8 & 255) == 2 and loc & 255 in (0, 1):
                    self.grants[1-(loc & 255)].clear()
            src = m['from']
            if (src >> 8 & 255) == 2 and src & 255 in (0, 1):
                codes = self.searches[src & 255]
                if m['code'] in codes:
                    codes.remove(m['code'])
            if move and move['route'] == 'HAND':
                self.searches[move['recipient']].append(move['code'])
        elif kind in ('CHAINING', 'CHAIN_SOLVING', 'CHAIN_SOLVED', 'CHAIN_END', 'NEW_PHASE', 'NEW_TURN', 'WIN', 'SWAP'):
            self.clear()

    def selection(self, m, viewer, actual, link, allowed):
        # A prompt alone is NOT permission to look. Some Appointer scripts go
        # directly to SELECT_CARD without sending a separate CONFIRM_CARDS.
        if m['name'] != 'SELECT_CARD' or m.get('player') != viewer:
            return {}
        appointer = (link.get('code') == 43262273 and link.get('owner') == viewer
                     and link.get('status') == 'solving')
        visible = {}
        for code, loc in m['cards']:
            seq = loc >> 16 & 255
            if (loc & 65535) != ((1-viewer) | 512) or seq >= len(actual):
                continue
            if code and code in allowed and code == actual[seq] and (appointer or self.grants[viewer].get(seq) == code):
                visible[seq] = code
        return visible


def read_lists(engine, players, allowed, monster_stats=None, disabled=None, combat=None, db=None, details=None):
    # Read each card once per authoritative snapshot, never on a mouse movement.
    buf = ctypes.create_string_buffer(65536)
    def query(owner, loc, seq, flags):
        return query_card(engine, buf, owner, loc, seq, flags)

    result = []
    for i, p in enumerate(players):
        zones = {'hand': public_hand(query, i, p['counts'][1], allowed)}
        for key, loc, count in [('grave',16,2), ('removed',32,3), ('extra',64,4)]:
            cards = []
            for n in range(p['counts'][count]):
                data = query(i, loc, n, 3)  # QUERY_CODE | QUERY_POSITION
                code = data[0] if data and data[0] in allowed else 0
                # Positive: public. Negative: visible only to this pile's owner.
                public = key == 'grave' or (len(data)==2 and face_up(data[1] >> 24))
                cards.append(code if public else -code)
            zones[key] = cards
        for name, loc, offset in [('mzone', 4, 0), ('szone', 8, 7)]:
            for seq, cell in enumerate(p[name]):
                if not cell[0] or not face_up(cell[1]):
                    continue
                index = 15*i + offset + seq
                code = p[name+'_codes'][seq]
                if not code:
                    continue
                field_details(query, i, loc, seq, index, code, db, monster_stats, combat,
                              disabled, details, allowed)
        for seq, (occupied, _, count) in enumerate(p['mzone']):
            if occupied and count:
                data = query(i, 4, seq, 0x10000)  # QUERY_OVERLAY_CARD: count + material codes
                materials = data[1:] if data and data[0] == count and len(data)==count+1 else [0]*count
                zones['field:%d:4:%d' % (i, seq)] = [v if v in allowed else 0 for v in materials]
        result.append(zones)
    return result


def public_zones(lists, players, allowed):
    # Create a new allowlisted object, never serialize a seat list or a negative private code.
    def public(raw):
        return [code for code in reversed(raw) if code > 0 and code in allowed]
    zones = []
    for owner, player in enumerate(players):
        src = lists[owner]
        grave = public(src.get('grave', ()))
        top = player.get('grave_top')
        if not grave and player['counts'][2] and top in allowed and top > 0:
            grave = [top]
        materials = []
        for i, cell in enumerate(player['mzone']):
            key = 'field:%d:4:%d' % (owner, i)
            materials.append(public(src.get(key, ())) if cell[0] and face_up(cell[1]) else [])
        zones.append(dict(grave=grave, removed=public(src.get('removed', ())),
                          extra=public(src.get('extra', ())), materials=materials,
                          hand=public(src.get('hand', ()))))
    return zones


def seat_lists(lists, viewer, snapshot):
    # Nothing from here is ever appended to the public Board or the other seat's frame.
    out = {}
    for i in (viewer, 1-viewer):
        own = i == viewer
        for key, raw in lists[i].items():
            if key == 'hand':
                snapshot['players'][i]['public_hand'] = raw
                if not own and any(raw):
                    out['opp_public'] = [c for c in raw if c > 0]
                continue
            if key.startswith('field:'):
                out[key] = raw
                continue
            cards = raw if own else [max(0, c) for c in raw]
            if key == 'removed':
                player = snapshot['players'][i]
                # The table shows a back even to the owner; their own list may inspect it.
                player['removed_top'] = cards[-1] if cards and cards[-1] > 0 else None
                player['removed_public'] = [c > 0 for c in cards]
            if not own and key == 'extra':
                cards = [c for c in cards if c > 0]
            out[('' if own else 'opp_')+key] = list(reversed(cards))
    return out


def field(players, allowed, disabled=None, scales=None, combat=None, details=None):
    cards = []
    for owner, player in enumerate(players):
        for key, offset in (("mzone", 0), ("szone", 7)):
            for i, cell in enumerate(player[key]):
                if cell[0]:
                    pos = cell[1]
                    index = owner * 15 + offset + i
                    raw = player[key + '_codes'][i]
                    code = visible_id(raw, pos, allowed)
                    extra = (details or {}).get(index)
                    values = extra[1] if face_up(pos) and extra and extra[0] == raw else {}
                    if key == 'mzone' and 'token' in values:
                        code = raw  # verified TYPE_TOKEN, never a deck permission
                    cards.append(dict(slot=index, code=code, hidden=not face_up(pos),
                                      defense=pos in (4, 8), **values))
                    if face_up(pos) and key == 'mzone' and combat:
                        live = combat.get(cards[-1]['slot'])
                        if live and live[0] == player['mzone_codes'][i]:
                            cards[-1]['combat'] = live[1]
                    if code and scales and cards[-1]['slot'] in scales:
                        cards[-1]['scale'] = scales[cards[-1]['slot']]
                    if code and disabled and disabled.get(cards[-1]['slot']) == code:
                        cards[-1]['disabled'] = True
    return cards


def slot(loc):
    owner, zone, index = loc & 255, loc >> 8 & 255, loc >> 16 & 255
    if owner in (0, 1) and ((zone == 4 and index < 7) or (zone == 8 and index < 8)):
        return owner * 15 + (7 if zone == 8 else 0) + index
    return -1


def event(m, allowed):
    # Never copy raw engine messages, text, query candidates or location integers.
    kind = m['name']
    loc = m.get('location', 0)
    src, dst, code, count = -1, -1, 0, 0
    if kind in ('SUMMONING', 'SPSUMMONING', 'FLIPSUMMONING', 'SET', 'CHAINING'):
        src = slot(loc)
        if kind != 'SET' and (src >= 0 or (loc >> 8 & 255) == 16):
            code = visible_id(m.get('code'), loc >> 24 & 255, allowed)
        # CHAINING announces an actual activation, not a candidate. The trigger
        # location survives paying a cost (e.g. discard from hand to grave).
        if kind == 'CHAINING':
            zone = loc >> 8 & 255
            trigger = m.get('trig_location', zone)
            if trigger in (1, 2, 16, 32, 64):
                src = -1
                announced = (m.get('trig_controller') in (0, 1) and m.get('trig_location') == trigger
                             and 1 <= m.get('chain_count', 0) <= 255)
                if zone == 16 or (announced and zone in (32, 64) and face_up(loc >> 24 & 255)) or (
                        announced and zone == trigger and trigger in (1, 2)):
                    code = m['code'] if m.get('code') in allowed else 0
        # If a public cost already moved the card to the graveyard, preserve
        # the original field position reported by the engine for the badge.
        if kind == 'CHAINING' and code and src == -1 and m.get('trig_location') in (4, 8):
            owner, index = m.get('trig_controller', -1), m.get('trig_sequence', -1)
            if owner in (0, 1) and 0 <= index < 8:
                src = slot(owner | (m['trig_location'] << 8) | (index << 16))
        count = m.get('chain_count', 0)
    elif kind == 'ATTACK':
        src, dst = slot(m['attacker']), slot(m['target'])
    elif kind in ('DAMAGE', 'PAY_LPCOST', 'RECOVER', 'LPUPDATE'):
        src, count = m['player'] * 15 + 2, m['amount']
        if kind == 'LPUPDATE' and not 0 <= count < 2**31:
            count = 0
    elif kind in ('CHAIN_SOLVING', 'CHAIN_SOLVED', 'CHAIN_NEGATED', 'CHAIN_DISABLED'):
        count = m['chain_count']
    elif kind not in ('CHAIN_END', 'ATTACK_DISABLED'):
        return None
    return dict(kind=kind, src=src, dst=dst, code=code, count=count)


def draw_event(m):
    # No card identities, even when a drawn card will subsequently become public.
    owner, count = m.get('player'), len(m.get('codes', ()))
    if owner not in (0, 1) or not count:
        return None
    back = dict(owner=owner, recipient=owner, code=0, route='DRAW')
    page = dict(number=1, total=1, durationMs=800 + 90 * min(4, count-1), drawn=count, cards=[back])
    return dict(kind='DRAW', src=owner*15, dst=-1, code=0, count=count, reveal=page)


def deck_move(m, allowed):
    """Only completed main-deck transfers. Never publish candidates or pile indices."""
    if m['name'] != 'MOVE' or m.get('reason', 0) & 0x2000000:  # REASON_DRAW
        return None
    src, dst = m['from'], m['to']
    owner, recipient = src & 255, dst & 255
    if (src >> 8 & 255) != 1 or owner not in (0, 1) or recipient not in (0, 1):
        return None
    zone, pos = dst >> 8 & 255, dst >> 24 & 255
    code = m['code']
    if zone == 2:
        # Normal draws use DRAW. Also exclude rule/setup hand moves without an effect or cost.
        if not m.get('reason', 0) & 0xc0:
            return None
        route = 'HAND'
    elif zone in (4, 8) and slot(dst) >= 0 and pos in (2, 8, 10):
        route = 'SET'
    elif zone == 8 and slot(dst) >= 0 and face_up(pos):
        route = 'PLACE'
    elif zone == 16:
        route = 'GRAVE'
    elif zone == 64:
        route = 'EXTRA'
    elif zone == 32:
        if not face_up(pos):
            return dict(owner=owner, recipient=recipient, code=0, route='HIDDEN_BANISH')
        route = 'BANISH'
    else:
        return None
    if not code or code not in allowed:
        return None
    return dict(owner=owner, recipient=recipient, code=code, route=route)


def deck_pages(cards):
    # Preserve transfer order, including repeated copies and mixed destinations.
    pages = (len(cards) + 3) // 4
    duration = 1900 if len(cards) == 1 else 2350 if pages <= 2 else 1650
    for index in range(pages):
        page = dict(number=index+1, total=pages, durationMs=duration, cards=cards[index*4:index*4+4])
        yield dict(kind='DECK_REVEAL', src=-1, dst=-1, code=0, count=len(cards), reveal=page)


class Confirmations:
    """Match only explicit core confirmations, never selection prompts or deck queries."""
    ZONES = {1:'主卡组', 2:'手牌', 4:'怪兽区', 8:'魔法陷阱区', 16:'墓地', 32:'除外区', 64:'额外卡组', 128:'超量素材'}
    TOP = {'CONFIRM_DECKTOP':(1, '主卡组顶'), 'CONFIRM_EXTRATOP':(64, '额外卡组顶')}
    SUBSPACE = 89693655

    def __init__(self):
        self.pending = []
        self.battle = False
        self.round = 0
        self.resolving = set()

    def start(self, code):
        self.battle = code == self.SUBSPACE
        self.round = 0
        self.pending.clear()
        self.resolving.clear()

    def add(self, m, allowed):
        top = self.TOP.get(m['name'])
        viewer = m.get('player')
        if viewer not in (0, 1, 2):
            return
        entries = []
        for code, owner, zone, seq in m['cards']:
            if owner not in (0, 1) or not code or code not in allowed:
                continue
            if top:
                zone, source = top
            else:
                if zone & 128:
                    zone = 128
                source = self.ZONES.get(zone)
            if not source:
                continue
            if (owner, code) in self.resolving and zone == 2:
                continue
            # The sequence is used only here for matching mirrored notices.
            key = (owner, zone, seq, code)
            both = bool(top or viewer == 2 or zone == 16)
            entries.append((key, source, 3 if both else 1 << viewer))
        if not entries:
            return
        if self.pending:
            last = self.pending[-1]
            if (len(last)==len(entries) and {e[0] for e in last} == {e[0] for e in entries}
                    and last[0][2] != entries[0][2]):
                self.pending[-1] = [(key, source, 3) for key, source, _ in last]
                return
        self.pending.append(entries)

    def take(self, final=False):
        groups, self.pending = self.pending, []
        if self.battle:
            # Some scripts send a group, others send one confirmation to each
            # opponent. A refresh between the two must NEVER expose a lone pick.
            pair = {}
            for group in groups:
                for key, source, mask in group:
                    owner, zone, _, code = key
                    if zone != 1 or self.round >= 3:
                        continue
                    pair[owner] = dict(owner=owner, recipient=owner, code=code, route='CONFIRM', source=source)
                    if len(pair)==2:
                        self.round += 1
                        cards = [pair[0], pair[1]]
                        self.resolving = {(v['owner'],v['code']) for v in cards}
                        yield None, cards, self.round
                        pair.clear()
            if pair and not final:
                self.pending = [groups[-1]]
            return
        for group in groups:
            public, private = [], [[], []]
            for (owner, zone, _, code), source, mask in group:
                card = dict(owner=owner, recipient=owner, code=code, route='CONFIRM', source=source)
                # A player checking their own hidden pile alone is not a public reveal.
                if zone == 2 and mask in (1, 2):
                    private[mask-1].append(card)
                elif mask == (1 << owner) and zone in (1, 32, 64):
                    private[owner].append(card)
                else:
                    public.append(card)
            if public:
                yield None, public, 0
            for player, cards in enumerate(private):
                if cards:
                    yield player, cards, 0


def link_pattern(card, materials, db):
    # For Link monsters the CDB DEF column encodes the eight printed arrows.
    raw = card.get('def', 0)
    markers = raw & 0x1ef if raw > 0 else 0
    n = markers.bit_count()
    # A Link material can contribute ONE or its full Link rating, never a
    # partial rating. Resolve an exact split without inventing extra cards.
    paths = {0: []}
    for code in materials:
        mat = (db.get(code) or {}) if code else {}
        rating = (mat.get('level', 0) & 255) if mat.get('type', 0) & 0x4000000 else 1
        paths = {s + w: path + [w] for s, path in paths.items()
                 for w in (1, rating) if w and s + w <= n}
    # For alternate procedures or concealed materials let the client distribute
    # the rays visually. No hidden identity or rating is consulted.
    return dict(markers=markers, weights=paths.get(n, []))


class PendulumWatch:
    """Start on the scale's idle command. Only public arrivals can open a beam."""
    def __init__(self):
        self.scales = {}
        self.arrivals = {}
        self.gate = None
        self.shown = {}

    def begin(self, owner, prompt, response, players, allowed):
        if not prompt or prompt.kind != 'idle' or not players:
            return None
        for option in prompt.options:
            if option.get('response') != response or option.get('op') != 'sp_summon':
                continue
            ctrl, zone, seq = option['direct']
            # The group summon procedure runs on the left scale, not on a
            # Pendulum monster in the hand/Extra Deck. Zero is a valid scale.
            if ctrl != owner or zone != 8 or seq not in (0, 6):
                return None
            base = owner * 15
            pillars = [c for c in field(players, allowed, scales=self.scales)
                       if c['slot']//15 == owner and 'scale' in c and c['code']]
            if not any(c['slot']==base+7+seq and c['code']==option['code'] for c in pillars):
                return None
            if not any(c['slot'] in (base+11, base+14) for c in pillars):
                return None
            self.gate = owner
            self.shown.clear()
            self.arrivals.clear()
            return dict(kind='PENDULUM_OPEN', src=base, dst=-1, code=0, count=0,
                        materials=[], pendulum=dict(slots=[], pillars=pillars))

    def query(self, m):
        # SELECT_UNSELECT_CARD may return -1 for either finish or cancel.
        # Let the next core request, not that ambiguous answer, close the gate.
        if m['name'] in ('SELECT_IDLECMD', 'SELECT_BATTLECMD', 'SELECT_CHAIN'):
            self.gate = None

    def land(self, index, code, defense):
        if self.gate != index//15 or not code or index in self.shown:
            return None
        self.shown[index] = code
        return dict(kind='PENDULUM_DROP', src=index, dst=-1, code=code, count=len(self.shown),
                    materials=[code], pendulum=dict(slots=[index], pillars=[], defense=defense))

    def apply(self, m, allowed, players):
        kind = m['name']
        if kind in ('NEW_PHASE', 'NEW_TURN', 'WIN', 'CHAINING', 'SPSUMMONED'):
            self.gate = None
        if kind in ('NEW_PHASE', 'NEW_TURN', 'WIN'):
            self.arrivals.clear()
            self.shown.clear()
        if kind in ('MOVE', 'SPSUMMONING'):
            if kind == 'MOVE':
                old = slot(m['from'])
                self.arrivals.pop(old, None)
                self.shown.pop(old, None)
            dest = m['to'] if kind == 'MOVE' else m['location']
            index = slot(dest)
            pos = dest >> 24 & 255
            code = visible_id(m.get('code'), pos, allowed)
            if index >= 0 and index % 15 < 7 and code:
                self.arrivals[index] = code
                if kind == 'SPSUMMONING' or (m['from'] >> 8 & 255) in (2, 64):
                    return self.land(index, code, pos == 4)
        if kind != 'HINT' or m.get('hint_type') != 9 or m.get('player') not in (0, 1):
            return None
        owner = m['player']
        base = owner * 15
        desc = m['description']
        if desc >> 16 == 0x5044:
            side = (desc >> 13) & 1
            columns = (7+4*side, 13+side)
            for col in columns:
                self.scales.pop(base+col, None)
            col = 7 + ((desc >> 8) & 7)
            if desc & 0x1000 and col in columns:
                self.scales[base+col] = desc & 255
        if desc >> 16 != 0x5045 or not players:
            return None
        self.gate = None
        # A late success hint must not replay an already delivered group.
        slots = [base+i for i in range(7) if desc & (1 << i) and base+i in self.arrivals
                 and self.shown.get(base+i) != self.arrivals[base+i]]
        if not slots:
            return None
        codes = [self.arrivals.pop(i) for i in slots]
        public = {c['slot']: c for c in field(players, allowed, scales=self.scales)
                  if c['code'] and 'scale' in c and c['slot']//15 == owner}
        pillars = [public[i] for i in (base+7, base+13, base+11, base+14) if i in public]
        return dict(kind='PENDULUM', src=slots[0], dst=-1, code=codes[0], count=len(codes),
                    materials=codes, pendulum=dict(slots=slots, pillars=pillars))


class MaterialSummon:
    """Match material moves to a confirmed summon, even across engine batches."""
    def __init__(self):
        self.monster_stats = {}
        self.reset()

    def reset(self):
        self.link = []
        self.synchro = []
        self.tuner_levels = []
        self.fusion = []
        self.ritual = []
        self.tribute = False
        self.xyz = []
        self.overlay_target = None
        self.arrival = None
        self.pending = None

    @staticmethod
    def public(loc):
        zone = loc >> 8 & 255
        return zone == 16 or (zone in (4, 8, 32, 64) and face_up(loc >> 24 & 255))

    def move(self, m, allowed, db):
        src, dst, reason = m['from'], m['to'], m.get('reason', 0)
        before, after = src >> 8 & 255, dst >> 8 & 255
        code = m['code'] if m['code'] in allowed else 0
        stats = self.monster_stats.pop(slot(src), None)
        if reason & 0x100000 and not before & 0x80:  # REASON_RITUAL, not detached overlays
            self.ritual.append(code if self.public(src) or self.public(dst) else 0)
        if before == 4 and reason & 0x10:  # REASON_SUMMON
            self.tribute = True
        if reason & 0x10000000 and not before & 0x80:  # REASON_LINK, not a detached overlay
            self.link.append(code if self.public(src) or self.public(dst) else 0)
        if reason & 0x80000:  # REASON_SYNCHRO
            public = code if self.public(src) or self.public(dst) else 0
            self.synchro.append(public)
            # Do not send even the level or tuner flag of a concealed material.
            card = (db.get(public) or {}) if public else {}
            typ, level = card.get('type', 0), card.get('level', 0) & 255
            if public and stats and stats[0] == public and self.public(src):
                typ = stats[1]
                if 0 < stats[2] <= 255:
                    level = stats[2]
            self.tuner_levels.append((level or -1) if typ & 0x1000 else 0)
        if reason & 0x40000:  # REASON_FUSION
            self.fusion.append(code if self.public(src) or self.public(dst) else 0)
        if after == 4 and slot(dst) >= 0:
            self.arrival = (code, slot(dst), src & 0xffffff)
        if not after & 0x80 or before & 0x80:
            return  # A rank-up transfers the old stack first. Only animate new materials.
        # Duel.Overlay normally attaches to a card still in EXTRA (0x40 | 0x80).
        # Some cores only report OVERLAY or set REASON_XYZ. The high byte is
        # an index into the stack, NOT a face-up flag. Never send it to viewers.
        if after not in (0xc0, 0x80) and not (after == 0x84 and reason & 0x200000):
            return
        target = dst & 0xff7fff
        if target != self.overlay_target:
            self.xyz.clear()
            self.overlay_target = target
        self.xyz.append(code if self.public(src) else 0)

    def matches_xyz(self, item):
        target = self.overlay_target
        if not self.xyz or target & 255 != item['src'] // 15:
            return False
        if target & 0x400:  # already attached in a monster zone
            return slot(target) == item['src']
        if self.arrival and self.arrival[:2] == (item['code'], item['src']):
            origin = self.arrival[2]
            return (origin >> 8 & 255) == 64 and (not target & 0x4000 or target == origin)
        return True

    def apply(self, m, allowed, db):
        kind = m['name']
        if kind == 'MOVE':
            self.move(m, allowed, db)
        if kind == 'SUMMONING' and self.tribute:
            self.reset()
            return dict(event(m, allowed), kind='TRIBUTE_SUMMON')
        if kind in ('CHAIN_SOLVED', 'CHAIN_END', 'NEW_TURN', 'NEW_PHASE', 'CHAINING', 'WIN', 'SUMMONING', 'FLIPSUMMONING'):
            self.reset()
        if kind == 'SPSUMMONED':
            result = self.pending
            self.reset()
            return result
        item = event(m, allowed)
        if kind == 'SPSUMMONING':
            pending = None
            if item['code'] and item['src'] >= 0 and item['src'] % 15 < 7:
                card = db.get(item['code']) or {}
                card_type = card.get('type', 0)
                from_extra = (not self.arrival or self.arrival[:2] == (item['code'], item['src'])
                              and (self.arrival[2] >> 8 & 255) == 64)
                if card_type & 0x4000000 and self.link and from_extra:
                    pending = dict(item, kind='LINK', materials=self.link, count=len(self.link),
                                   linkPattern=link_pattern(card, self.link, db))
                elif card_type & 0x800000 and self.matches_xyz(item):
                    pending = dict(item, kind='XYZ', materials=self.xyz, count=len(self.xyz))
                elif card_type & 0x2000 and self.synchro and from_extra:
                    pending = dict(item, kind='SYNCHRO', materials=self.synchro,
                                   count=len(self.synchro), tunerLevels=self.tuner_levels)
                elif card_type & 0x40 and self.fusion:
                    pending = dict(item, kind='FUSION', materials=self.fusion, count=len(self.fusion))
                elif card_type & 0x80 and self.ritual:
                    pending = dict(item, kind='RITUAL_SUMMON', materials=self.ritual, count=len(self.ritual))
            self.reset()
            self.pending = pending
            if pending:
                return None
        return item


def effect_detail(db, code, desc):
    # Never resolve a private description id or send arbitrary prompt text.
    if not code:
        return ''
    record = db.get(code)
    same = desc >= 10000 and desc >> 4 in (code, record.get('alias'))
    text = db.text(desc) if same or 0 < desc < 10000 else ''
    if not text or '%' in text:
        if same:
            return '效果选项 %d' % ((desc & 15) + 1)
        text = record.get('desc', '')
        if '②' in text:
            return '卡片效果（未指定编号）'
    text = ' '.join(text.split()) or '卡片效果'
    return text if len(text) <= 52 else text[:51] + '…'


class TargetGroup:
    """One activation's confirmed targets, in core order. Never send pile indices."""
    def __init__(self):
        self.pending = {}
        self.sealed = False

    def add(self, locations, engine, allowed):
        if self.sealed:
            return
        buf = ctypes.create_string_buffer(65536)
        for loc in locations:
            owner, zone, seq, pos = loc & 255, loc >> 8 & 255, loc >> 16 & 255, loc >> 24
            if owner not in (0, 1) or zone not in Confirmations.ZONES and zone != 0x84:
                continue
            index = slot(loc)
            if zone in (4, 8) and index < 0:
                continue
            # Two copies in the same pile are distinct. Position changes alone
            # do not make a second target. For materials the high byte is an index.
            material = zone in (128, 0x84)
            key = loc if material else loc & 0xffffff
            if key in self.pending:
                continue
            code = 0
            if material:
                zone = 128
                if seq < 7:
                    data = query_card(engine, buf, owner, 4, seq, 0x10002)
                    if (len(data) >= 2 and face_up(data[0] >> 24) and slot(data[0]) == owner*15+seq
                            and data[1] == len(data)-2 and pos < data[1]):
                        code = data[2+pos]
            elif zone == 16 or zone in (4, 8, 32, 64) and face_up(pos):
                # Check the exact cell, not grave_top or a reversed, filtered public list.
                data = query_card(engine, buf, owner, zone, seq, 3)
                if len(data) == 2 and data[1] & 0xffffff == key and (zone == 16 or face_up(data[1] >> 24)):
                    code = data[0]
            self.pending[key] = dict(owner=owner, zone=zone, slot=index, code=code if code in allowed else 0)

    def finish(self, link):
        if self.sealed:
            return
        self.sealed = True
        targets = list(self.pending.values())
        self.pending.clear()
        total = len(targets)
        if not total:
            return
        link['targets'] = []
        duration = 1550 if total == 1 else 1300 if total <= 4 else 1050
        for i, target in enumerate(targets, 1):
            link['targets'].append(target)
            zone, owner = target['zone'], target['owner']
            source = '场地区' if target['slot'] % 15 == 12 else Confirmations.ZONES[zone]
            card = dict(owner=owner, recipient=owner, code=target['code'], route='TARGET', source=source)
            page = dict(number=i, total=total, durationMs=duration, cards=[card],
                        chainNumber=link['number'], targetSlot=target['slot'])
            yield dict(kind='TARGET', src=link['src'], dst=target['slot'], code=target['code'],
                       count=link['number'], reveal=page)


class Chain:
    """One public chain timeline for both seats and every world viewer."""
    def __init__(self):
        self.links = {}
        self.resolved_off_field = {}
        self.current = 0
        self.collecting = None

    def observe(self, message, engine, allowed):
        kind = message['name']
        if self.collecting is not None:
            number, group = self.collecting
            if kind == 'BECOME_TARGET':
                group.add(message['locations'], engine, allowed)
            # The core may split one selection into several BECOME_TARGET packets.
            # Seal before the next response window, not on each packet or query.
            elif (kind == 'CHAINED' and message['chain_count'] == number or
                  kind in ('CHAINING', 'CHAIN_SOLVING', 'CHAIN_NEGATED', 'CHAIN_DISABLED')):
                self.collecting = None
                if number in self.links:
                    yield from group.finish(self.links[number])
        # Never leave a marker on a replacement card in the old field slot.
        if kind not in ('MOVE', 'SWAP', 'SHUFFLE_SET_CARD'):
            return
        if kind == 'MOVE':
            src, dst = slot(message['from']), slot(message['to'])
            changes = {src:dst if (src % 15 < 7) == (dst % 15 < 7) else -1}
        elif kind == 'SWAP':
            a, b = slot(message['info1']), slot(message['info2'])
            changes = {a:b, b:a}
        else:
            changes = {slot(loc):-1 for loc in message['zones']}
        for link in self.links.values():
            # Detach the badge permanently, even if an identical copy takes this
            # square. Keep the effect, owner and chain number for resolution.
            if link['src'] >= 0 and link['src'] in changes and changes[link['src']] != link['src']:
                link['src'] = -1
            for target in link.get('targets', ()):
                old = target['slot']
                if old >= 0 and old in changes:
                    target['slot'] = changes[old]
                    if changes[old] >= 0:
                        target['owner'] = changes[old] // 15

    @staticmethod
    def spotlight(item, link, route):
        # Chain resolution messages only carry a number. Reuse exactly the identity
        # announced by this link, even after the card has left its original zone.
        source = Confirmations.ZONES.get(link['zone'], '场上' if link['src'] >= 0 else '效果')
        card = dict(owner=link['owner'], recipient=link['owner'], code=link['code'], route=route, source=source)
        duration = 1850 if route == 'ACTIVATE' else 1950
        item['reveal'] = dict(number=1, total=1, durationMs=duration, cards=[card], chainNumber=link['number'])
        return duration / 1000

    def apply(self, item, message, db):
        kind, number = item['kind'], item['count']
        if kind == 'CHAIN_END':
            self.current = 0
            self.links.clear()
            self.collecting = None
            self.resolved_off_field.clear()
            return 0
        if kind in ('CHAINING', 'CHAIN_NEGATED', 'CHAIN_DISABLED', 'CHAIN_SOLVING', 'CHAIN_SOLVED'):
            self.current = number
        if kind == 'CHAINING' and 1 <= number <= 255:
            loc = message.get('location', 0)
            zone = message.get('trig_location', loc >> 8 & 255)
            owner = message.get('trig_controller', loc & 1)
            code = item['code']
            self.collecting = (number, TargetGroup())
            self.links[number] = dict(number=number, src=item['src'], code=code,
                                      owner=item['src'] // 15 if item['src'] >= 0 else owner & 1,
                                      zone=zone if item['src'] < 0 and zone in (1, 2, 16, 32, 64) else 0,
                                      detail=effect_detail(db, code, message.get('description', 0)),
                                      status='pending')
            return self.spotlight(item, self.links[number], 'ACTIVATE')
        if number not in self.links:
            return 0
        link = self.links[number]
        if kind in ('CHAIN_NEGATED', 'CHAIN_DISABLED'):
            link['status'] = 'negated' if kind == 'CHAIN_NEGATED' else 'disabled'
            return .85
        if kind == 'CHAIN_SOLVING':
            if link['status'] == 'pending':
                link['status'] = 'solving'
            route = {'negated':'NEGATED', 'disabled':'DISABLED'}.get(link['status'], 'RESOLVE')
            return self.spotlight(item, link, route)
        if kind == 'CHAIN_SOLVED':
            if link['status'] in ('pending', 'solving'):
                link['status'] = 'done'
            return .38
        return 0

    def retire(self, number):
        link = self.links.pop(number, None)
        if link and link['zone']:
            link.pop('targets', None)
            self.resolved_off_field[number] = dict(link, active=False)

    def snapshot(self, world=False):
        live = [dict(self.links[n], active=n == self.current) for n in sorted(self.links, reverse=True)]
        if not world:
            return live
        for link in live:
            if 'targets' in link:
                # Only the transient page carries art. Retain markers, not a second card list.
                link['targets'] = [dict(slot=t['slot'], owner=t['owner'], zone=t['zone']) for t in link['targets']]
        return live + list(self.resolved_off_field.values())


def send(kind, data):
    wire.write(struct.pack('>BI', kind, len(data)) + data)
    wire.flush()


def optional_pass(prompt):
    """Only the actual negative response offered by an optional activation prompt."""
    if not prompt:
        return None
    name = prompt.msg.get('name')
    if name == 'SELECT_CHAIN' and not any(c[1] for c in prompt.msg.get('chains', ())):
        if any(a.get('enabled') and a.get('response') == ('int', -1) for a in prompt.actions):
            return ('int', -1)
    if name == 'SELECT_EFFECTYN' and any(o.get('response') == ('int', 0) for o in prompt.options):
        return ('int', 0)
    return None


class SeatPipe:
    def __init__(self, seat):
        self.seat = seat
        self.alive = True
        self.timing = True
        self.clicks = queue.Queue(maxsize=16)
        self.move = (0, None)
        self.last = None

    def latest_move(self):
        return self.move

    def send_png(self, png):
        if self.last != png:
            send(self.seat, png)
            self.last = png
        return True


def inputs(seats, starts):
    for line in sys.stdin.buffer:
        if line.strip() in (b'START', b'START 0', b'START 1'):
            starts.put(line.strip()==b'START 1')
            continue
        seat, op, x, y, button = line.decode('ascii').split()
        target = seats[int(seat)]
        if op == 'TIMING':
            target.timing = x != '0'
        elif op == 'MOVE':
            target.move = (target.move[0] + 1, (int(x), int(y)))
        elif op == 'CLICK' and not target.clicks.full():
            target.clicks.put_nowait('CLICK %s %s %s' % (x, y, button))
    os._exit(0)  # parent closed the pipe or stopped unexpectedly


def main():
    global wire
    wire = sys.stdout.buffer
    sys.stdout = sys.stderr
    here = os.path.dirname(os.path.abspath(__file__))
    sys.path.insert(0, here)
    import host_pvp
    import game
    import botcore
    import cardpack
    import duel_ui
    import pvp_direct

    # The bundled selector normally assumes all banished cards are public.
    original_hidden = game.is_hidden_candidate
    def masked(ctrl, loc, seq, snap, human):
        if loc == 2 and ctrl in (0, 1) and ctrl != human:
            player = snap['players'][ctrl] if snap else {}
            public = player.get('public_hand', ())
            return not (isinstance(seq, int) and ((0 <= seq < len(public) and public[seq])
                        or player.get('checked_hand', {}).get(seq)))
        if loc == 32 and ctrl in (0, 1) and ctrl != human:
            flags = snap['players'][ctrl].get('removed_public', ()) if snap else ()
            return not (isinstance(seq, int) and 0 <= seq < len(flags) and flags[seq])
        return original_hidden(ctrl, loc, seq, snap, human)
    game.is_hidden_candidate = masked
    original_label = game.candidate_label
    def candidate_label(code, ctrl, loc, seq, snap, db, human, with_loc=True):
        if loc == 32 and masked(ctrl, loc, seq, snap, human):
            return '对方里侧除外卡'
        return original_label(code, ctrl, loc, seq, snap, db, human, with_loc)
    game.candidate_label = candidate_label
    original_prompt = host_pvp.build_human_prompt
    def seat_prompt(m, state, db, human):
        host.pendulum.query(m)
        owner = 1-human
        actual = host.seats[owner].state.snapshot['players'][owner]['hand_codes']
        link = host.timeline.links.get(host.timeline.current, {})
        choices = host.hand_checks.selection(m, human, actual, link, host.rule_gate['allowed_ids'])
        state.snapshot['players'][owner]['checked_hand'] = choices
        prompt = original_prompt(m, state, db, human=human)
        if prompt and choices:
            prompt.hand_choices = choices
            prompt.title = '临时查看对方手牌 · 请选择卡片'
        if prompt and prompt.kind == 'unselect' and prompt.finishable:
            # The same -1 response finishes this selection. Don't let the legacy
            # overlay add a second, misleading Cancel button with that response.
            prompt.cancelable = False
        if prompt and prompt.kind == 'battle':
            # Bind labels to the actual response, not the button's row: either
            # transition may be unavailable, and EP skips Main Phase 2.
            labels = {('int', 2): '进入主要阶段2', ('int', 3): '结束回合'}
            choices = []
            if m.get('attackable'):
                choices.append('选择攻击怪兽')
            if m.get('chains'):
                choices.append('发动效果')
            for action in prompt.actions:
                if action.get('response') in labels:
                    action['label'] = labels[action['response']]
                    choices.append(action['label'])
            prompt.text = '可选操作：' + '、'.join(choices) + '。'
            if m.get('to_m2') and m.get('to_ep'):
                prompt.text += '结束回合会跳过主要阶段2。'
        # Battle commands carry a separate list of effects before the attack list.
        # Use the engine's own list and response index, never infer from card text.
        if m['name']=='SELECT_BATTLECMD' and m.get('chains'):
            prompt = prompt or game.Prompt('battle', '战斗阶段', '请选择要发动的效果', m)
            for i, (code, owner, zone, seq, desc) in enumerate(m['chains']):
                direct = (owner, zone, seq)
                label = '发动效果｜'+candidate_label(code, *direct, state.snapshot, db, human, False)
                visible = game.focus_visible(code, *direct, state.snapshot, human)
                text = db.text(desc) if visible else ''
                if text:
                    label += '（%s）' % text[:18]
                prompt.options.append(dict(label=label, response=('int', i << 16), code=code,
                                           direct=direct, op='chain', effect_text=text))
        return prompt
    host_pvp.build_human_prompt = seat_prompt
    # The legacy menu must not re-query unmasked cards behind the read-only viewer.
    pvp_direct.zone_codes = lambda engine, state, zone: None
    pvp_direct.DIRECT_ACTIONS += ('fold_selector', 'resume_selector')

    starts = queue.Queue()
    class WorldHost(host_pvp.PvPHost):
        def _play(self, conns, seed, game_index):
            if game_index:
                send(5, b'R')
            reverse = starts.get()
            if reverse:
                self.args.deck0, self.args.deck1 = self.args.deck1, self.args.deck0
            for conn in conns:
                conn.last = None
                conn.move = (0, None)
                while not conn.clicks.empty():
                    conn.clicks.get_nowait()
            return super()._play(conns, seed, game_index)

        def _flush_deck(self, view):
            if not self.deck_moves or view is None:
                return
            moves, self.deck_moves = self.deck_moves, []
            for item in deck_pages(moves):
                self.events.append(item)
                self._show_step(view, item['reveal']['durationMs'] / 1000)

        def _flush_confirm(self, view, final=False):
            if not self.confirm.pending or view is None:
                return
            self._flush_deck(view)
            for private, cards, battle_round in self.confirm.take(final):
                if battle_round:
                    for card in cards:
                        value = (self.db.get(card['code']) or {}).get('atk', -1)
                        if isinstance(value, int) and value >= 0:
                            card['printedAttack'] = value
                for item in deck_pages(cards):
                    page = item['reveal']
                    page['durationMs'] = 2800 if battle_round else 2350 if len(cards)<=8 else 1900
                    page['battleRound'] = battle_round
                    if private is not None:
                        # The page and its inspection regions go only to the authorized seat.
                        seat, other = self.seats[private], self.seats[1-private]
                        hand = any(c['source'] == '手牌' and c['owner'] != private for c in page['cards'])
                        self.private_check = (private, page)
                        if hand:
                            other.direct.ui.check_wait = True
                            self._emit_one(other)
                            self._drain(seat)
                        self._emit_one(seat)
                        if hand:
                            duel_ui.wait_for_check(seat.conn.clicks)
                            other.direct.ui.check_wait = False
                            self._drain(other)
                            self._emit_one(other)
                        else:
                            time.sleep(page['durationMs']/1000)
                        self.private_check = None
                        self._drain(seat)
                        self._emit_one(seat)
                    else:
                        self.events.append(item)
                        self._show_step(view, page['durationMs']/1000)

        def _refresh(self, engine, seats, view=None):
            # A prompt or the end of an engine batch may be the next thing after MOVE.
            self._flush_confirm(view)
            self._flush_deck(view)
            if getattr(self, 'engine', None) is not engine:
                if not engine.dll.preload_script(engine.duel, b'script/mcduel_pendulum.lua'):
                    self.log('无法加载灵摆演出监听脚本')
            self.engine, self.seats = engine, seats
            for seat in seats:
                if not isinstance(seat.direct.ui, duel_ui.DuelUI):
                    seat.direct.ui = duel_ui.DuelUI(self.direct_renderer, self.db, self.timeline)
            super()._refresh(engine, seats, view=view)
            players = seats[0].state.snapshot['players']
            stats, self.disabled, self.combat, self.details = {}, {}, {}, {}
            lists = read_lists(engine, players, self.rule_gate['allowed_ids'], stats, self.disabled,
                               self.combat, self.db, self.details)
            for code, extra in self.details.values():
                if 'token' in extra and code not in self.db.cards:
                    token_rules.ensure_picture(self.direct_renderer.card_packs, code)
            if hasattr(self, 'summons'):
                self.summons.monster_stats = stats
            self.zones = public_zones(lists, players, self.rule_gate['allowed_ids'])
            for seat in seats:
                seat.direct.ui.lists = seat_lists(lists, seat.viewer, seat.state.snapshot)
                checked = getattr(seat.pending, 'hand_choices', None)
                if checked:
                    seat.state.snapshot['players'][1-seat.viewer]['checked_hand'] = checked
                    seat.direct.ui.lists['opp_check'] = list(checked.values())
                seat.direct.ui.disabled = self.disabled
                seat.direct.ui.monster_stats = stats
                seat.direct.ui.combat = self.combat
                seat.direct.ui.details = self.details
                seat.direct.ui.scales = self.pendulum.scales

        def _pass_timing(self, seat):
            if seat.conn.timing or seat.state.finished:
                return False
            response = optional_pass(seat.pending)
            if response is None:
                return False
            self._drain(seat)
            self._submit(seat, self.engine, seat.pending, response, '时点关闭：不发动')
            return True

        def _pump_moves(self, seats):
            # A player can turn timing off even while the prompt is open.
            for seat in seats:
                if seat.pending and self._pass_timing(seat):
                    self._emit_one(seat)
            super()._pump_moves(seats)

        def _hit(self, seat, x, y, button):
            if x < 0:
                return seat.direct.ui.menu_hit(seat.pending, -x, y) if button == 0 else None
            return super()._hit(seat, x, y, button)

        def _submit(self, seat, engine, prompt, response, label):
            super()._submit(seat, engine, prompt, response, label)
            self.hand_checks.clear()
            seat.state.snapshot['players'][1-seat.viewer].pop('checked_hand', None)
            seat.direct.ui.lists.pop('opp_check', None)
            seat.direct.reset()
            opening = self.pendulum.begin(seat.viewer, prompt, response,
                                           self.public_view.state.snapshot['players'], self.rule_gate['allowed_ids'])
            if opening:
                self.events.append(opening)
                self._show_step(self.public_view, 2.98)

        def _show_step(self, view, duration):
            # The engine can return an entire chain in a single process() call. Flush
            # each step here, after both seats saw the message but before the next.
            # Only this duel's child process waits, never the Minecraft server tick.
            # A batched ATTACK + DAMAGE may already have destroyed the target in
            # the engine. Preserve the last table until the arrow has finished.
            # Hold the old table until the airborne cards land. In particular, never
            # refresh recursively while flushing a batch of deck moves.
            item = self.events[-1]
            next_target = item['kind'] == 'TARGET' and item['reveal']['number'] > 1
            if not next_target and item['kind'] not in ('DRAW', 'ATTACK', 'FUSION', 'XYZ', 'SYNCHRO', 'LINK', 'PENDULUM', 'PENDULUM_OPEN', 'PENDULUM_DROP', 'RITUAL_SUMMON', 'DECK_REVEAL'):
                self._refresh(self.engine, self.seats, view=view)
            if item['kind'] == 'DECK_REVEAL' and item['reveal']['number'] > 1:
                self._emit_observer(view)
            else:
                # Clear the previous selection menu on the first page; only send
                # a private frame if it actually changed (SeatPipe.send_png).
                self._emit_all(self.seats, view=view)
            self._hold_frame(duration)

        def _hold_frame(self, duration):
            time.sleep(duration)
            for seat in self.seats:
                if seat.pending is None:
                    self._drain(seat)

        def _new_observer_view(self):
            view = super()._new_observer_view()
            self.events = []
            self.deck_moves = []
            self.confirm = Confirmations()
            self.hand_checks = HandChecks()
            self.private_check = None
            self.zones = []
            self.combat = {}
            self.phase_key = None
            self.timeline = Chain()
            self.summons = summons = MaterialSummon()
            self.public_view = view
            self.pendulum = PendulumWatch()
            battle = BattleDisplay()
            self.previous = None
            apply = view.state.apply_message

            def apply_public(m, db):
                allowed = self.rule_gate['allowed_ids']
                move = deck_move(m, allowed)
                notice = self.hand_checks.observe(m, allowed, move)
                item = summons.apply(m, allowed, db)
                group = self.pendulum.apply(m, allowed, (view.state.snapshot or {}).get('players'))
                if item and item['kind']=='SPSUMMONING' and self.pendulum.shown.get(item['src'])==item['code']:
                    item = None
                if group:
                    item = group
                    self.events[:] = [e for e in self.events if not (e['kind']=='SPSUMMONING'
                                      and e['src'] in group['pendulum']['slots'])]
                kind = m['name']
                boundary = kind in ('CHAIN_SOLVED', 'CHAIN_END', 'CHAIN_SOLVING', 'WIN', 'NEW_TURN', 'NEW_PHASE')
                if notice is not None or kind in Confirmations.TOP:
                    self.confirm.add(m, allowed)
                elif item or boundary or kind in ('MOVE', 'DRAW', 'SPSUMMONING', 'SHUFFLE_DECK', 'SHUFFLE_HAND'):
                    # Publish the pair before processing any move/damage, even when
                    # all of these messages arrived in the same core buffer.
                    self._flush_confirm(view, final=boundary)
                if boundary:
                    link = self.timeline.links.get(m.get('chain_count'), {})
                    self.confirm.start(link.get('code') if kind=='CHAIN_SOLVING' else None)
                if move and (move['owner'],move['code']) in self.confirm.resolving:
                    move = None  # the just-compared cards are not a second search
                if (item and item['kind'] != 'SET') or kind in ('WIN', 'NEW_TURN', 'NEW_PHASE', 'SPSUMMONING'):
                    self._flush_deck(view)
                for target in self.timeline.observe(m, self.engine, allowed):
                    self._flush_confirm(view)
                    self._flush_deck(view)
                    self.events.append(target)
                    self._show_step(view, target['reveal']['durationMs'] / 1000)
                apply(m, db)
                if view.state.snapshot and battle.update(m, self.combat, view.state.snapshot['players'],
                                                         self.engine, db, allowed):
                    # Do not refresh until both players and spectators have seen the
                    # damage frame. The next query restores actual surviving stats.
                    self._emit_all(self.seats, view=view)
                    self._hold_frame(1.5)
                if m['name'] == 'NEW_PHASE':
                    # Preserve every actual transition even if the core processes several phases
                    # before sending a frame. Battle and damage steps share one entrance.
                    phase = {1:1, 2:2, 4:3, 8:4, 16:4, 32:4, 64:4, 128:4, 256:5, 512:6}.get(m['phase'])
                    key = (view.state.turn_id, phase)
                    if phase and key != self.phase_key:
                        self.phase_key = key
                        self.events.append(dict(kind='PHASE', src=view.state.turn_player*15,
                                                dst=view.state.turn_id, code=0, count=phase))
                if kind == 'DRAW':
                    draw = draw_event(m)
                    if draw:
                        self._flush_deck(view)
                        self.events.append(draw)
                        self._show_step(view, draw['reveal']['durationMs'] / 1000)
                if move:
                    self.deck_moves.append(move)
                if item:
                    self.events.append(item)
                    pause = self.timeline.apply(item, m, db)
                    if item['kind'] == 'ATTACK' and item['src'] >= 0:
                        pause = 1.20
                    elif item['kind'] == 'PENDULUM_DROP':
                        pause = 1.24
                    elif item['kind'] in ('LINK', 'PENDULUM', 'RITUAL_SUMMON'):
                        pause = 4.0
                    elif item['kind'] in ('FUSION', 'XYZ', 'SYNCHRO'):
                        pause = 3.0
                    if pause:
                        self._show_step(view, pause)
                        if item['kind'] == 'PENDULUM_DROP':
                            # A batch may contain multiple automatic placements. Advance
                            # just this public square, never query future cards early.
                            owner, col = divmod(item['src'], 15)
                            for participant in (*self.seats, view):
                                player = participant.state.snapshot['players'][owner]
                                player['mzone'][col] = (1, 4 if item['pendulum']['defense'] else 1, 0)
                                player['mzone_codes'][col] = item['code']
                        if item['kind'] == 'CHAIN_SOLVED':
                            self.timeline.retire(item['count'])

            view.state.apply_message = apply_public
            return view

        def _emit_loading(self, seat):
            # OPEN already shows Minecraft's waiting screen. The standalone demo
            # splash is not a playable frame and must not become a seat's anchor.
            pass

        def _emit_loading_observer(self, *args, **kwargs):
            pass

        def _emit_observer(self, view, final=False):
            state = view.state
            if state.error or not state.snapshot:
                send(3, '规则引擎中断，请主机查看对局日志。'.encode())
                return
            players = state.snapshot['players']
            allowed = self.rule_gate['allowed_ids']
            data = dict(lp=[max(0, p['lp']) if p['lp'] < 2**31 else 0 for p in players],
                        turn=state.turn_id, active=state.turn_player, phase=game.phase_name(state.phase),
                        winner=state.winner if state.finished else -1, chain=len(self.timeline.links),
                        gate=self.pendulum.gate,
                        links=self.timeline.snapshot(world=True), piles=piles(players, allowed), zones=self.zones,
                        cards=field(players, allowed, self.disabled, self.pendulum.scales, self.combat, self.details), events=[e for i,e in enumerate(self.events)
                            if i >= len(self.events)-32 or e['kind'] in ('PHASE','DAMAGE','PAY_LPCOST','RECOVER','LPUPDATE')])
            self.events.clear()
            raw = json.dumps(data, ensure_ascii=False, separators=(',', ':')).encode()
            if raw != self.previous or data['events']:
                send(2, raw)
                self.previous = raw

        # No private prompt dumps or hover screenshots on a shared server.
        def _write_meta(self, *args, **kwargs):
            pass

        def _save_frame(self, *args, **kwargs):
            pass

        def _flush_hover(self, seats, min_interval=.035):
            self.hover_only = True
            try:
                super()._flush_hover(seats, min_interval)
            finally:
                self.hover_only = False

        def _emit_one(self, seat, final=False):
            if not final and seat.pending:
                self._pass_timing(seat)
            other = self.seats[1-seat.viewer]
            seat.direct.ui.waiting = bool(not final and not seat.state.finished and not seat.pending
                and other.pending and (other.conn.timing or optional_pass(other.pending) is None))
            inspect = seat.inspect_code
            if not seat.pending and self.timeline.links:
                links = self.timeline.snapshot()
                current = next((v for v in links if v['active']), links[0])
                inspect = current['code'] or inspect
            image, seat.hotspots, _ = seat.direct.render(seat.state, self.db,
                prompt=seat.pending, inspect_code=inspect, final=final or seat.state.finished)
            if self.private_check and seat.viewer == self.private_check[0]:
                seat.direct.ui.private_check(image, self.private_check[1], self.db)
            seat.frame_seq += 1
            seat.last_png = seat.direct.ui.encode(image, getattr(self, 'hover_only', False) and not final)
            seat.last_sent = seat.last_hover_emit = time.time()
            seat.hover_dirty = False
            seat.conn.send_png(seat.last_png)

    root = os.path.abspath(os.path.join(here, '..', 'ygopro'))
    args = SimpleNamespace(data_root=root, cards_dir=sys.argv[1], log_dir=sys.argv[2],
                           deck0='Seat0', deck1='Seat1', ui='direct', observer_ui='classic',
                           port=0, seed=None, save_frames=False)
    host = WorldHost(args)
    if not (host.rule_materialize.get('ok') and host.rule_gate.get('enabled') and host.rule_gate.get('ok')):
        send(3, '主机卡包缺少规则数据或出战所需的卡，请检查完整卡包。'.encode())
        return
    # The host JSON and the actual rules database must agree on playable zones.
    import sqlite3
    from contextlib import closing
    needed = set()
    with closing(sqlite3.connect(os.path.join(root, 'cdb', 'cards.cdb'))) as db:
        import token_rules
        token_rules.install(host, db)
        for name in (args.deck0, args.deck1):
            deck = botcore.parse_ydk(cardpack._resolve_deck_path(root, name))
            if not 40 <= len(deck['main']) <= 60 or len(deck['extra']) > 15:
                send(3, '出战卡组数量不合法。'.encode())
                return
            for zone in ('main', 'extra'):
                for code in set(deck[zone]):
                    row = db.execute('SELECT type FROM datas WHERE id=?', (code,)).fetchone()
                    if not row or row[0] & 0x4000 or bool(row[0] & 0x4802040) != (zone == 'extra'):
                        send(3, '卡组分区与主机规则数据库不符，请检查卡包类型。'.encode())
                        return
                    needed.add(code)
    if not needed or not needed.issubset(host.rule_gate['allowed_ids']):
        send(3, '出战卡组不符合主机卡表。'.encode())
        return
    send(4, json.dumps(sorted(needed)).encode())
    seats = [SeatPipe(0), SeatPipe(1)]
    threading.Thread(target=inputs, args=(seats, starts), daemon=True).start()
    host._serve_pair(*seats)


if __name__ == '__main__':
    main()
