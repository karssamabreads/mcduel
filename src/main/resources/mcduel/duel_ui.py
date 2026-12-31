"""Private seat overlay. Keep the original prompt/hit boxes and field geometry."""
import io
import json
import queue
import time
from copy import copy
from PIL.PngImagePlugin import PngInfo
import struct
from PIL import Image, ImageDraw, ImageChops
from render_direct import (DirectUI, COL_X0, COL_PITCH, ROW_MY_SPELL, ROW_MY_MON,
                           ROW_OPP_SPELL, ROW_OPP_MON, ROW_EXTRA, EXTRA_ZONE_X,
                           CARD_W, CARD_H, PILE_POS, BOARD_X0, BOARD_Y0)

INK = (8, 16, 30)
PANEL = (15, 30, 49)
WHITE = (237, 245, 255)
DIM = (156, 178, 205)
AQUA = (89, 232, 220)
CORAL = (255, 135, 128)
GOLD = (255, 208, 108)
TARGET = (255, 96, 159)
EFFECT_PILES = {'grave':'墓地', 'removed':'除外区', 'extra':'额外卡组',
                'opp_grave':'对方墓地', 'opp_removed':'对方除外区', 'deck':'卡组'}
NORMAL, RAISED, LOWERED = (102, 183, 255), (95, 244, 145), (255, 103, 112)


def combat_run(value, printed):
    if value < 0:
        return '?', NORMAL
    color = NORMAL if printed < 0 or value == printed else RAISED if value > printed else LOWERED
    return str(value), color

# The Minecraft controls are drawn at half the source resolution: surrender
# ends at x=260, inspect starts at x=462. Leave an 8px gutter on each side.
HEADER_LEFT, HEADER_RIGHT = 260 * 2 + 8, 462 * 2 - 8
HEADER_CENTER = (HEADER_LEFT + HEADER_RIGHT) // 2
HEADER_TEXT = HEADER_RIGHT - HEADER_LEFT - 16
PHASE = {'pending': ('等待连锁', AQUA), 'solving': ('正在结算', GOLD),
         'done': ('已结算', (125, 238, 164)), 'negated': ('发动无效', CORAL),
         'disabled': ('效果无效', CORAL)}


def location(link, viewer):
    slot = link['src']
    own = link['owner'] == viewer
    if slot < 0:
        if link['zone'] in (16, 32):
            return PILE_POS[('' if own else 'opp_') + ('grave' if link['zone'] == 16 else 'removed')]
        return None
    k = slot % 15
    if k in (5, 6):
        return EXTRA_ZONE_X[k - 5 if own else 6 - k], ROW_EXTRA
    if k == 12:
        return PILE_POS['field' if own else 'opp_field']
    i = k if k < 5 else k - 7 if k < 12 else (k - 13) * 4
    row = (ROW_MY_MON if own else ROW_OPP_MON) if k < 5 else (ROW_MY_SPELL if own else ROW_OPP_SPELL)
    return COL_X0 + (i if own else 4 - i) * COL_PITCH, row


NEXT_CHECK = (875, 513, 1047, 552)
CHECK_SECONDS = 15


def wait_for_check(clicks):
    # This consumes presentation clicks only, never a selector response.
    deadline = time.monotonic() + CHECK_SECONDS
    x1, y1, x2, y2 = NEXT_CHECK
    while time.monotonic() < deadline:
        try:
            _, x, y, button = clicks.get(timeout=max(0, deadline-time.monotonic())).split()
        except queue.Empty:
            return
        if button == '0' and x1 <= int(x) <= x2 and y1 <= int(y) <= y2:
            return


class DuelUI(DirectUI):
    def __init__(self, base, db, timeline):
        super().__init__(base, db)
        self.timeline = timeline
        self.field_layer = None
        self.anchor = None
        self.lists = {}
        self.disabled = {}
        self.monster_stats = {}
        self.tuners = {}
        self.combat = {}
        self.details = {}
        self.scales = {}
        self.inspection = None
        self.waiting = False
        self.check_wait = False
        self.menu_serial = 0
        self.menu_prompt = None
        self.menu_rows = []
        self.folded = None

    def apply(self, action, prompt):
        kind = action.get('type')
        if kind == 'open_selector' and action.get('scope') == 'choose_effect':
            rows = action['rows']
            if not prompt or not all(0 <= row['index'] < len(prompt.options) for row in rows):
                return False
            self.overlay = dict(mode='choose_effect', title='请选择要发动的效果', rows=rows,
                                parent=self.overlay, parent_page=self.sel_page)
            self.menu = None
            self.sel_page = 0
        elif kind == 'close_overlay' and (self.overlay or {}).get('mode') == 'choose_effect':
            self.overlay, self.sel_page = self.overlay['parent'], self.overlay['parent_page']
        elif kind == 'selector_page' and 'choice_page' in action:
            self.sel_page = action['choice_page']
        elif kind == 'open_selector' and action.get('scope') == 'pile_effects':
            # The menu is private to this prompt. Keep the original response indices
            # (including optional chain confirmations), never infer them from art.
            if not prompt or not action.get('groups'):
                return False
            groups = action['groups']
            self.overlay = dict(mode='options', indices=list(groups), effects=groups,
                                title=action['title'], own_selector=True)
            self.menu = None
            self.sel_page = 0
        elif kind == 'fold_selector' and prompt and self._overlay_prev:
            # Keep the actual prompt (including exact option indices), never
            # send an engine response or close the selection to inspect a card.
            self.folded = (prompt, self.overlay, self.sel_page)
        elif kind == 'resume_selector' and self.folded and self.folded[0] is prompt:
            _, self.overlay, self.sel_page = self.folded
            self.folded = None
        else:
            return super().apply(action, prompt)
        self.hover_key = self.hover_xy = self._overlay_default_left = None
        return True

    def _button(self, img, draw, x, y, w, h, label, action=None, enabled=True, selected=False,
                kind='button', hotspots=None, meta=None, hover=False, fsize=12, number=None):
        # The host and Minecraft's local menu use the same colored left rail.
        if label == '取消操作' and action and action.get('type') == 'cancel':
            label = '不发动' if self._prompt and self._prompt.kind == 'chain' else '取消选择'
        rect = dict(x1=x, y1=y, x2=x+w, y2=y+h)
        hot = hover or self._pointer_in(rect)
        if not enabled:
            bg, accent, fg = (16, 27, 43), (50, 70, 94), (100, 124, 152)
        elif label in ('否', '不发动', '不连锁', '结束回合', '取消选择', '取消'):
            bg, accent, fg = ((98, 48, 64) if hot else (63, 34, 48)), CORAL, (255, 193, 190)
        elif selected or label.startswith(('确认', '是', '发动', '继续')) or number is not None:
            bg, accent, fg = ((26, 92, 92) if hot else (18, 60, 66)), AQUA, WHITE
        else:
            bg, accent, fg = ((32, 76, 101) if hot else (21, 45, 68)), (AQUA if hot else NORMAL), WHITE
        draw.rectangle((x, y, x+w-1, y+h-1), fill=bg)
        draw.rectangle((x, y, x+3, y+h-1), fill=accent)
        if hot and enabled:
            draw.rectangle((x, y, x+w-1, y+h-1), outline=accent)
        if number is None:
            self.label(draw, x+w//2+1, y+h//2, label, max(fsize, min(15, h//2)), fg, 'mm', w-12, selected)
        else:
            cy = y+h//2
            draw.rounded_rectangle((x+14, cy-13, x+46, cy+13), radius=5, fill=accent)
            self.label(draw, x+30, cy, str(number), 16, INK, 'mm', 30, True)
            lines = self.base.wrap(draw, label, self.base.font(15, False), w-78, 2)
            for i, line in enumerate(lines):
                self.label(draw, x+60, cy+(2*i-len(lines)+1)*10, line, 15, fg, 'lm', w-78)
        if enabled and action is not None and hotspots is not None:
            hit = dict(rect, kind=kind, button=0, action=action, label=label, enabled=True, selected=bool(selected))
            hotspots.append(hit)
            if meta is not None:
                meta.setdefault('buttons', []).append(hit)

    def _dialog(self, draw, left, top, right, bottom, title, info=''):
        # Dim the playmat only. The live card, LP and chain stay readable.
        draw.rectangle((306, 34, 1084, 719), fill=(2, 7, 16, 166))
        draw.rounded_rectangle((left+4, top+6, right+4, bottom+6), radius=10, fill=(2, 7, 16, 180))
        draw.rounded_rectangle((left, top, right, bottom), radius=9, fill=INK, outline=(58, 122, 143), width=2)
        draw.rectangle((left+2, top+6, right-2, top+42), fill=PANEL)
        draw.rectangle((left+2, top+6, left+6, top+42), fill=AQUA)
        self.label(draw, left+19, top+24, title, 17, WHITE, 'lm', right-left-(220 if info else 38), True)
        if info:
            self.label(draw, right-18, top+24, info, 14, AQUA, 'rm', 182)

    def _choices(self, img, draw, title, text, buttons, hotspots, meta, back=False, numbered=False):
        hotspots.clear()
        self.hover_regions = []
        self.hand_regions = []
        pages = max(1, (len(buttons)+5)//6)
        page = self.sel_page = min(pages-1, max(0, self.sel_page))
        visible = buttons[page*6:page*6+6]
        lines = self.base.wrap(draw, text, self.base.font(15, False), 560, 4) if text else []
        footer = back or pages > 1
        step = 62 if numbered else 47
        height = 76 + len(lines)*22 + len(visible)*step + (48 if footer else 0)
        top = 351-height//2
        info = '%d / %d 页' % (page+1, pages) if pages > 1 else ''
        self._dialog(draw, 390, top, 998, top+height, title, info)
        y = top+58
        for line in lines:
            self.label(draw, 414, y+5, line, 15, DIM, 'lm', 560)
            y += 22
        for i, (label, action, enabled) in enumerate(visible):
            self._button(img, draw, 412, y, 564, step-8, label, action, enabled, kind='option',
                         hotspots=hotspots, meta=meta, number=page*6+i+1 if numbered else None)
            y += step
        if footer:
            y += 8
            if back:
                self._button(img, draw, 412, y, 116, 32, '返回', dict(type='close_overlay'), hotspots=hotspots, meta=meta)
            if pages > 1:
                for x, delta, label in ((724,-1,'上一页'), (856,1,'下一页')):
                    self._button(img, draw, x, y, 120, 32, label, dict(type='selector_page', choice_page=page+delta),
                                 0 <= page+delta < pages, hotspots=hotspots, meta=meta)

    def render(self, state, db, prompt=None, inspect_code=None, final=False, public=None):
        if final:
            # Render the final LP and table, not the standalone host's game-over
            # dialog. Minecraft plays the result after the last damage popup.
            state = copy(state)
            state.finished = False
            prompt = None
        # The host must retain the original yes/no prompt for timing, option
        # indices and stale-menu checks. Only the private drawing pass adapts it.
        view = copy(prompt) if prompt and prompt.kind == 'effectyn' else prompt
        if self.folded and self.folded[0] is not prompt:
            self.folded = None
        if self.folded:
            view = None  # The table is inspection-only until this seat resumes.
        self.hand_regions = []
        img, hits, meta = super().render(state, db, view, inspect_code, False, public)
        if self.folded and not self._pub:
            draw = ImageDraw.Draw(img)
            draw.rectangle((HEADER_LEFT, 0, HEADER_RIGHT, 33), fill=INK)
            self.label(draw, HEADER_LEFT+8, 16, '选卡已收起  ·  已选 %d 张' % len(prompt.selected),
                       15, WHITE, 'lm', 248, True)
            self._button(img, draw, HEADER_RIGHT-122, 2, 120, 29, '继续选卡',
                         dict(type='resume_selector'), enabled=True, hotspots=hits, meta=meta)
        if final:
            hits.clear()
        # These rectangles are taken from the actual layout, including fanned hands,
        # mirrored extra monster zones and selectors. Do not serialize engine actions.
        regions = []
        def region(r, key, code, busy=False):
            item = dict(x=r['x1'], y=r['y1'], w=r['x2']-r['x1'], h=r['y2']-r['y1'],
                        key=key, code=code or 0, busy=busy)
            if code and self._is_tuner(db, code, r):
                item['tuner'] = True
            if code and r.get('loc') in (4, 8):
                index = r['ctrl']*15 + (7 if r['loc']==8 else 0) + r['seq']
                extra = self.details.get(index)
                if extra and extra[0] == code:
                    item.update(extra[1])
                stats = self.monster_stats.get(index)
                live = self.combat.get(index)
                if live and live[0] == code:
                    item['combat'] = live[1]
                if stats and stats[0] == code and 0 < stats[2] <= 255:
                    item['level'] = stats[2]
            regions.append(item)
        if not final and not self._pub:
            regions.extend(self.hand_regions)
            for r in self.hover_regions:
                key = r.get('key') or ''
                busy = any(h.get('button')==0 and h['x1']==r['x1'] and h['y1']==r['y1'] and
                           (h.get('action') or {}).get('type')!='view_list' for h in hits)
                region(r, key, r.get('code'), busy)
            for h in hits:
                action = h.get('action') or {}
                if action.get('type')=='view_list' and action.get('zone') in self.lists:
                    region(h, action['zone'], 0)
        menus, rows = {}, []
        if not final and not self._pub and prompt and not self.menu:
            for hit in hits:
                action = hit.get('action') or {}
                key = action.get('key')
                if action.get('type') != 'card_click' or key in menus:
                    continue
                items = self._menu_data.get(key) or []
                if not items:
                    continue
                # Labels only: the actions and responses stay in this seat's host.
                menus[key] = dict(start=len(rows), labels=[it['label'] for it in items],
                                  viewRow=next((i for i,it in enumerate(items)
                                                if it['action']['type']=='view_list'), -1))
                rows.extend(it['action'] for it in items)
        if self.menu_prompt is not prompt or self.menu_rows != rows:
            self.menu_serial = self.menu_serial % 2147483647 + 1
            self.menu_prompt, self.menu_rows = prompt, rows
        self.inspection = dict(seat=self.human, zones={} if final or self._pub else self.lists,
                               regions=regions, menus=menus, menuSerial=self.menu_serial)
        return img, hits, meta

    def menu_hit(self, prompt, serial, row):
        if (prompt is None or self.menu_prompt is not prompt or serial != self.menu_serial or
                not 0 <= row < len(self.menu_rows)):
            return None
        return dict(action=self.menu_rows[row], enabled=True, button=0, kind='menu_item')

    @staticmethod
    def png(image, inspection=None):
        buf = io.BytesIO()
        info = PngInfo()
        if inspection is not None:
            # One private ancillary chunk keeps every hit box tied to the exact
            # image, even when the client drops an intermediate frame.
            info.add(b'mcDu', json.dumps(inspection, separators=(',', ':')).encode())
        image.save(buf, format='PNG', compress_level=1, pnginfo=info)
        return buf.getvalue()

    def encode(self, image, hover):
        # Hover updates are independent of each other, relative to the last full
        # action image for this seat. Clients can skip superseded mouse positions.
        if image.mode != 'RGB':
            image = image.convert('RGB')
        if not hover or self.anchor is None:
            self.anchor = image
            return self.png(image, getattr(self, 'inspection', None))
        changes = ImageChops.difference(image, self.anchor)
        packet = bytearray(b'MCD1')
        for left, right in ((0, 306), (306, 1088), (1088, 1280)):
            box = changes.crop((left, 0, right, 720)).getbbox()
            if box:
                x, y, end, bottom = box
                patch = self.png(image.crop((left + x, y, left + end, bottom)))
                packet.extend(struct.pack('>HHI', left + x, y, len(patch)))
                packet.extend(patch)
        return bytes(packet)

    def private_check(self, img, page, db):
        draw = ImageDraw.Draw(img)
        cards = page['cards']
        hand = any(c['source'] == '手牌' and c['owner'] != self.human for c in cards)
        draw.rounded_rectangle((315, 109, 1074, 568 if hand else 538), radius=12, fill=INK, outline=AQUA, width=2)
        title = ('临时查看  ·  对方手牌' if hand else '仅你可见  ·  确认卡片') + '    %d / %d' % (page['number'], page['total'])
        self.label(draw, 694, 148, title, 21, AQUA, 'mm', 700, True)
        # Replace all underlying field hits while this page is visible.
        self.inspection = dict(seat=self.human, zones={}, regions=[], menus={}, menuSerial=0)
        if hand:
            self.label(draw, 343, 532, '悬停查看效果  ·  %d 秒后自动继续' % CHECK_SECONDS, 16, DIM)
            draw.rounded_rectangle(NEXT_CHECK, radius=7, fill=AQUA)
            action = '下一页' if page['number'] < page['total'] else '确认并继续'
            self.label(draw, 961, 532, action, 18, INK, 'mm', 160, True)
        for i, card in enumerate(cards):
            x = 694 + (2*i+1-len(cards))*92
            img.paste(self.base.card_image(card['code'], 166, 241), (x-83, 194))
            self.label(draw, x, 461, db.name(card['code']), 15, WHITE, 'mm', 178, True)
            origin = ('对方' if card['owner'] != self.human else '我方') + card['source']
            self.label(draw, x, 490, origin, 16, GOLD, 'mm', 178)
            if hand:
                self.inspection['regions'].append(dict(x=x-83, y=194, w=166, h=241,
                    key='check:%d' % i, code=card['code'], busy=False))

    def _draw_header(self, img, draw, state, db, snap):
        draw.rectangle((0, 0, 1279, 33), fill=INK)
        draw.polygon(((15, 17), (23, 6), (31, 17), (23, 28)), fill=AQUA)
        draw.polygon(((21, 17), (26, 11), (31, 17), (26, 23)), fill=INK)
        self.label(draw, 41, 17, 'MCDUEL', 17, WHITE, bold=True)
        self.label(draw, 147, 17, '同世界决斗', 12, DIM)
        if self.check_wait:
            self.label(draw, HEADER_CENTER, 17, '对方正在确认手牌…', 16, GOLD, 'mm', HEADER_TEXT, True)
        elif self.waiting and not self._pub:
            draw.rounded_rectangle((HEADER_LEFT, 2, HEADER_RIGHT, 31), radius=5, fill=(48, 41, 24), outline=(164, 130, 51))
            self.label(draw, HEADER_CENTER, 17, '等待对方操作…', 16, (255, 226, 115), 'mm', HEADER_TEXT, True)
        else:
            self.label(draw, HEADER_CENTER, 17, state.status_line(db), 14, AQUA, 'mm', HEADER_TEXT, True)
        self.label(draw, 1263, 17, 'Esc  回到场边    F9  返回对战', 12, DIM, 'rm')

    def _draw_banner(self, img, draw, prompt, state, db, snap):
        if prompt is None or prompt.kind in ('idle', 'battle'):
            return
        title = prompt.title or ''
        if prompt.kind == 'place':
            title = '请选择放置位置'
        elif getattr(prompt, 'trigger_key', None):
            title = '诱发效果 · 点击亮起的卡片或区域'
            if prompt.focus_code:
                title += '  ｜  ' + db.name(prompt.focus_code)
        elif prompt.kind == 'chain':
            title = '请选择要发动的效果'
            if snap.get('chain'):
                title += '  ·  连锁 %d' % len(snap['chain'])
        elif prompt.kind == 'card' and title in ('选择卡片', '选择卡'):
            title = '请选择卡片'
        title = ' '.join(title.splitlines())
        draw.rounded_rectangle((HEADER_LEFT, 1, HEADER_RIGHT, 32), radius=5,
                               fill=(228, 234, 242), outline=(150, 170, 196))
        if draw.textlength(title, font=self.base.font(14, True)) <= HEADER_TEXT:
            self.label(draw, HEADER_CENTER, 16, title, 14, INK, 'mm', HEADER_TEXT, True)
        else:
            lines = self.base.wrap(draw, title, self.base.font(12, True), HEADER_TEXT, 3)
            if len(lines) > 2:
                lines = [lines[0], lines[1] + '…']
            for y, line in zip((16,) if len(lines) == 1 else (9, 23), lines):
                self.label(draw, HEADER_CENTER, y, line, 12, INK, 'mm', HEADER_TEXT, True)

    def _draw_opp_hand(self, img, draw, state, snap):
        key = 'opp_check' if self.lists.get('opp_check') else 'opp_public'
        cards = self.lists.get(key, ())
        if self._pub or not cards:
            return super()._draw_opp_hand(img, draw, state, snap)
        checking = key == 'opp_check'
        color = GOLD if checking else AQUA
        total = snap['players'][1-self.human]['counts'][1]
        title = ('临时查看' if checking else '对方公开手牌') + '  %d / %d' % (len(cards), total)
        n = min(len(cards), 14)
        left = 694 - (n*23+258)//2
        right = left+258+n*23
        draw.rounded_rectangle((left,34,right,61), radius=6, fill=INK, outline=color)
        self.label(draw, left+10, 47, title, 15, color, 'lm', 144, True)
        self.label(draw, right-10, 47, '点击查阅  ›', 15, WHITE, 'rm', 90, True)
        self.hand_regions.append(dict(key=key, x=left, y=34, w=right-left, h=28, code=0, busy=False))
        for i, code in enumerate(cards[:n]):
            x = left+156+23*i
            img.paste(self.base.card_image(code, 17, 24), (x, 36))
            self.hand_regions.append(dict(key=key, x=x, y=36, w=17, h=24, code=code, busy=False))

    def _draw_player_info(self, img, draw, snap, pi, py, title, avatar, color):
        color = AQUA if pi == self.human else CORAL
        player = snap['players'][pi]
        lp = player['lp'] if 0 <= player['lp'] < 2**31 else 0
        draw.rounded_rectangle((1099, py, 1265, py + 109), radius=9, fill=PANEL)
        # DuelScreen overlays the live skin at (1112, py+10) and the scrolling
        # name above the hand count. No frame traffic is needed for scrolling.
        self.label(draw, 1152, py + 36, '手牌  %d' % player['counts'][1], 12, DIM, 'lm', 100)
        self.label(draw, 1112, py + 64, 'LP', 13, color, bold=True)
        self.label(draw, 1252, py + 62, str(lp), 24, WHITE, 'rm', 108, True)
        draw.rounded_rectangle((1112, py + 86, 1252, py + 94), radius=4, fill=INK)
        if lp:
            draw.rounded_rectangle((1112, py + 86, 1112 + max(4, int(140 * min(1, lp / 8000))), py + 94), radius=4, fill=color)
        for x in (1147, 1182, 1217):
            draw.line((x, py + 86, x, py + 94), fill=PANEL)

    def _draw_board_slots(self, img, draw, state, db=None):
        if self.field_layer is None:
            # Bake the empty field once, not on every pointer movement.
            bg = Image.new('RGBA', (774, 678), INK)
            brush = ImageDraw.Draw(bg)
            for y in range(678):
                k = max(0, 1 - abs(288 - y) / 300)
                brush.line((0, y, 774, y), fill=(14 + int(k*6), 22 + int(k*25), 42 + int(k*26)))
            for r in (46, 54, 64):
                brush.ellipse((384-r, 288-r, 384+r, 288+r), outline=(34, 64, 86), width=1)
            brush.line((0, 287, 773, 287), fill=(33, 61, 83))
            brush.polygon(((384, 274), (394, 288), (384, 302), (374, 288)), outline=(77, 107, 122), width=2)
            self._board_bg = bg
            super()._draw_board_slots(img, draw, state, db)
            self.field_layer = img.crop((BOARD_X0, BOARD_Y0, 1084, 713))
        else:
            img.paste(self.field_layer, (BOARD_X0, BOARD_Y0))

    def _slot(self, draw, x, y, fill, outline, label=None, lab_col=None, icon=None, icon_col=None):
        color = GOLD if y == ROW_EXTRA else CORAL if y < ROW_EXTRA else AQUA
        border = tuple(int(c * .42) for c in color)
        draw.rounded_rectangle((x, y+2, x+72, y+101), radius=6, fill=(10, 22, 38), outline=border)
        draw.line((x+25, y+2, x+47, y+2), fill=color, width=2)
        if label:
            self.label(draw, x+36, y+52, label, 11, (121, 151, 173), 'mm')
        elif icon:
            self.label(draw, x+36, y+52, '×' if icon == '✕' else icon, 14, DIM, 'mm')

    def _is_tuner(self, db, code, region):
        if region and region.get('loc') in (4, 8):
            # This also covers field candidates inside a mixed selection grid.
            return self.tuners.get((region['ctrl'], region['loc'], region['seq'])) == code
        return bool(db.get(code).get('type', 0) & 0x1000)

    def _draw_left_panel(self, img, draw, state, db, snap, prompt, inspect_code, final, visuals, force=False):
        # DirectUI normally draws this twice; only the final pass knows the new hover.
        if force or final:
            # Only change the old embedded help line, never cover a card preview or a prompt.
            class HelpDraw:
                def __getattr__(self, name):
                    return getattr(draw, name)
                def text(self, xy, text, *args, **kwargs):
                    if text == '· F8 收藏 · F9 重开 · F10 VFX · ESC 关闭':
                        text = '· 终端管理卡组和收藏 · Esc 回到场边 · F9 返回'
                    elif text == '· ESC 关闭画面不断开连接；F9 重开':
                        text = '· Esc 回到场边，F9 返回当前决斗'
                    elif text == '· 点击卡组/墓地/额外/除外可查看或选择':
                        text = '· 点「查阅区域」查看墓地、额外和除外卡'
                    return draw.text(xy, text, *args, **kwargs)
            ui = self
            focus_key = (self.menu or {}).get('key') or self.hover_key or getattr(prompt, 'trigger_key', None)
            focus = next((r for r in self.hover_regions if r['key'] == focus_key), None)
            class PanelCards:
                has_card = False
                def __getattr__(self, name):
                    return getattr(db, name)
                def card_summary(self, code):
                    self.has_card = True
                    card = db.get(code)
                    summary = db.card_summary(code)
                    typ = card['type']
                    if not typ & 1:
                        return summary
                    unit = '连接值' if typ & 0x4000000 else '阶级' if typ & 0x800000 else '星级'
                    level = card['level'] & 255
                    summary = summary.replace(' · 等级 %d' % card['level'], '')
                    if typ & 0x4000000:
                        summary = summary.split(' / DEF ')[0]
                    # This generic preview may refer to a hand, pile or chain card.
                    # Only the field region has a unique live copy (SeatInspector).
                    summary = summary.replace('ATK ', '原攻 ').replace('DEF ', '原守 ')
                    source = focus if focus and focus.get('code') == code else None
                    if not source:
                        source = next((v for v in visuals if v.get('loc') in (4, 8) and v.get('code') == code), None)
                    if source and source.get('loc') == 4:
                        index = source['ctrl']*15 + source['seq']
                        extra, live = ui.details.get(index), ui.combat.get(index)
                        if extra and extra[0] == code and 'token' in extra[1] and live and live[0] == code:
                            atk, defense = live[1]['attack'], live[1]['defense']
                            return '衍生物 · %s 星 · 攻 %s / 守 %s' % (extra[1]['token']['level'] or '?',
                                atk if atk >= 0 else '?', defense if defense is not None and defense >= 0 else '?')
                    if ui._is_tuner(db, code, source):
                        summary = summary.replace('怪兽', '调整怪兽', 1)
                    return '%s %s · %s' % (unit, level or '?', summary)
            panel = PanelCards()
            super()._draw_left_panel(img, HelpDraw(), state, panel, snap, prompt, inspect_code, final, visuals, force=force)
            if panel.has_card:
                # Keep the complete original text block at its native size, above
                # the client's chat panel (y=588). Selection menus are unchanged.
                art = img.crop((20, 70, 288, 456)).resize((184, 266), Image.Resampling.LANCZOS)
                text = img.crop((10, 456, 299, 706))
                draw.rectangle((10, 70, 298, 704), fill=img.getpixel((12, 72)))
                img.paste(art, (62, 70))
                img.paste(text, (10, 336))

    def label(self, draw, x, y, text, size, color=WHITE, anchor='lm', width=None, bold=False):
        font = self.base.font(size, bold)
        if width:
            text = self.base._truncate(draw, text, font, width)
        draw.text((x, y), text, font=font, fill=color, anchor=anchor)

    def _defenders(self, img, draw, snap, visuals):
        # DirectUI supplies the current position on every frame, even for a position
        # change without a new summon. Rotate just the artwork, never the captions.
        bounds = {}
        for v in visuals:
            if v.get('loc') != 4 or v.get('position') not in (4, 8):
                continue
            x, y = v['x'], v['y']
            w, h = CARD_H, CARD_W
            left, top = x + (CARD_W-w)//2, y + (CARD_H-h)//2
            u, t = x-BOARD_X0, y-BOARD_Y0
            img.paste(self._board_bg.crop((u-2, t, u+CARD_W+2, t+CARD_H)), (x-2, y))
            code = v['draw_code'] if v['face_up'] else None
            face = self.base.card_image(code, h, w) if code else self.base.card_back(h, w)
            img.paste(face.transpose(Image.Transpose.ROTATE_90), (left, top))
            color = AQUA if v['ctrl'] == self.human else CORAL
            draw.rounded_rectangle((left-1, top-1, left+w, top+h), radius=3, outline=color, width=2)
            if not code:
                draw.rectangle((left+1, top+h-14, left+w-2, top+h-2), fill=INK)
                self.label(draw, left+5, top+h-8, '里侧守备', 10, color, bold=True)
            bounds[v['key']] = (left, top, w, h)
            v.update(x=left, y=top, w=w, h=h)
        for r in self._regions:
            if r['key'] in bounds:
                x, y, w, h = bounds[r['key']]
                r.update(x1=x, y1=y, x2=x+w, y2=y+h)
        return bounds

    def _combat_strip(self, img, v, index, typ):
        # Replace the whole old 12px printed-stat strip AND embedded material badge.
        # Keep the hit box and the row below intact, even for very large values.
        live = self.combat.get(index)
        if live and live[0] == v['draw_code']:
            stats = live[1]
            runs = [combat_run(stats['attack'], stats['printedAttack'])]
            if stats['defense'] is not None:
                runs.extend([('/', DIM), combat_run(stats['defense'], stats['printedDefense'])])
        else:
            runs = [('?' if typ & 0x4000000 else '? / ?', NORMAL)]
        x, y, w, h = (v[k] for k in ('x', 'y', 'w', 'h'))
        font = self.base.font(12, True)
        widths = [round(font.getlength(text)) for text, _ in runs]
        width = max(w, sum(widths) + 2*len(runs) + 4)
        band = Image.new('RGB', (width, 16), INK)
        brush = ImageDraw.Draw(band)
        left = (width - sum(widths)) // 2 - (len(runs) - 1)
        for (text, color), size in zip(runs, widths):
            brush.text((left, 8), text, font=font, fill=color, anchor='lm')
            left += size + 2
        if width > w:
            band = band.resize((w, 16), Image.Resampling.LANCZOS)
        img.paste(band, (x, y+h-16))

    def _extra_top(self, img, draw, pile):
        # Both seat lists are top-first. The owner's list also contains negative
        # (private) IDs: never turn one into a public face, even on their own side.
        key = pile['key']
        public = [code for code in self.lists.get(key, ()) if code > 0]
        if not public or not pile['count']:
            return
        x, y, w, h = (pile[k] for k in ('x', 'y', 'w', 'h'))
        self.base.paste_card(img, draw, x, y, w, h, public[0], face_up=True,
                             name_strip=False, atk_strip=False, border=AQUA)
        pile.update(face_up=True, draw_code=public[0])
        # Keep the stack's hit region and all selector actions, not a new field card.
        title = '你 额外' if key == 'extra' else '对手 额外'
        for cy, text, color in ((y+7, '%s %d' % (title, pile['count']), WHITE),
                                (y+h-7, '表侧 %d' % len(public), AQUA)):
            draw.rounded_rectangle((x+1, cy-6, x+w-1, cy+6), radius=3, fill=INK)
            self.label(draw, x+w//2, cy, text, 9, color, 'mm', w-6, True)

    def _attach_trigger(self, prompt, visuals):
        # Wait for the actual layout: a moved card or an unmapped location
        # must keep its original question rather than leave a dead turn.
        loc = prompt.msg['location']
        direct = (loc & 255, loc >> 8 & 255, loc >> 16 & 255)
        key = self._key_for_direct(direct)
        source = next((v for v in visuals if v['key'] == key), None)
        if not source:
            return
        responses = [opt.get('response') for opt in prompt.options]
        if len(responses) != 2 or ('int', 1) not in responses or ('int', 0) not in responses:
            return
        prompt.kind = 'chain'
        prompt.trigger_key = key
        prompt.activate_row = responses.index(('int', 1))
        prompt.options = [dict(opt, direct=direct, code=prompt.focus_code) for opt in prompt.options]
        # Unlike a chain pass (-1), declining SELECT_EFFECTYN sends zero.
        prompt.actions = [dict(label='不发动', action='cancel', enabled=True, response=('int', 0))]
        # Preview the triggering card, not the unrelated top card of the grave.
        if prompt.focus_code and source['stack']:
            source.update(code=prompt.focus_code, hidden=False, reveal=True, stack=False)
            for region in self._regions:
                if region['key'] == key:
                    region.update(code=prompt.focus_code, hidden=False, stack=False)

    @staticmethod
    def _activate(rows):
        # Keep option/chain_confirm actions intact: the number on screen is
        # local to this copy, not an index into the engine's complete prompt.
        if len(rows) == 1:
            return rows[0]
        return dict(type='open_selector', scope='choose_effect', rows=rows)

    def _pile_menu(self, key, prompt, items):
        effects = [item for item in items if item['kind'] in ('chain', 'effect')]
        if not effects:
            return items
        if key not in EFFECT_PILES:
            action = self._activate([item['action'] for item in effects])
            entry = dict(label='发动效果', kind='effect', action=action)
            return [entry if item is effects[0] else item for item in items
                    if item is effects[0] or item['kind'] not in ('chain', 'effect')]
        # Group by physical slot, not card number. Copies of one card can have
        # different legal effects, and one copy can offer more than one choice.
        slots = {}
        for item in effects:
            index = item['action']['index']
            opt = prompt.options[index]
            direct = tuple(opt['direct'][:3])
            slots.setdefault(direct, []).append(item['action'])
        groups = {rows[0]['index']: rows for rows in slots.values()}
        title = EFFECT_PILES[key] + '  ·  请选择要发动效果的卡片'
        if any(prompt.options[i].get('forced') for i in groups):
            title += '（必须）'
        menu = []
        if key in self.lists and key != 'deck':
            menu.append(dict(label='查看列表', kind='view', action=dict(type='view_list', zone=key)))
        menu.append(dict(label='发动效果', kind='selector', action=dict(
            type='open_selector', scope='pile_effects', key=key, groups=groups, title=title)))
        # Keep independent commands (notably Extra Deck summons). Declining a
        # chain is still available on the table and inside the new selector.
        menu.extend(it for it in items if it['kind'] not in ('chain','effect','cancel','view'))
        return menu

    def _menu_items(self, key, prompt, state, db, snap):
        if getattr(prompt, 'trigger_key', None) == key:
            return self._pile_menu(key, prompt, [
                dict(label='发动效果', kind='effect', action=dict(type='option', index=prompt.activate_row)),
                dict(label='不发动', kind='cancel', action=self._cancel_action(prompt))])
        items = super()._menu_items(key, prompt, state, db, snap)
        if not prompt:
            return items
        if prompt.kind == 'idle' and key in ('field:%d:8:0' % self.human, 'field:%d:8:6' % self.human):
            base = self.human*15
            if base+7+int(key.rsplit(':', 1)[1]) in self.scales and any(base+k in self.scales for k in (11,14)):
                for item in items:
                    if item.get('kind') == 'sp_summon':
                        item['label'] = '灵摆召唤'
        # The direct flag permits a direct attack. If monsters are present the
        # click still declares an attack, not a guaranteed choice of opponent LP.
        if prompt.kind == 'battle' and any(cell[0] for cell in snap['players'][1-self.human]['mzone']):
            for item in items:
                if item.get('kind') == 'attack' and prompt.options[item['action']['index']].get('direct_attack'):
                    item['label'] = '攻击（可直攻）'
        # The old battle menu calls every option an attack, and the extra deck
        # shortcut otherwise offers summons only. Keep their actual effect rows.
        if prompt.kind == 'battle' or (prompt.kind == 'idle' and key == 'extra'):
            effects = {i for i, opt in enumerate(prompt.options) if opt.get('op') == 'chain'
                       and self._key_for_direct(opt.get('direct')) == key}
            if effects:
                items = [it for it in items if it['action'].get('index') not in effects]
                for i in sorted(effects, reverse=True):
                    items.insert(0, dict(label=prompt.options[i]['label'], kind='chain', action=dict(type='option', index=i)))
        return self._pile_menu(key, prompt, items)

    @staticmethod
    def _ready(draw, v):
        x, y, w, h = (v[k] for k in ('x', 'y', 'w', 'h'))
        # A bright keyline on a dark underlay stays legible on art and on backs.
        # The inward ticks avoid the level and the live combat strip.
        draw.rounded_rectangle((x-2, y-2, x+w+1, y+h+1), radius=6, outline=(59, 36, 3), width=6)
        draw.rounded_rectangle((x-1, y-1, x+w, y+h), radius=5, outline=(255, 221, 13), width=4)
        for edge, sign in ((x, 1), (x+w-1, -1)):
            mid = y+h//2
            draw.polygon([(edge, mid-8), (edge+sign*10, mid), (edge, mid+8)], fill=(255, 229, 33))
            draw.line((edge, mid-6, edge, mid+6), fill=(255, 255, 193), width=2)

    @staticmethod
    def _pick_frame(draw, x, y, w, h, selected):
        # Distinct from both the cyan idle border and the thin hover outline.
        # Stay outside the level badge and ATK/DEF strip, even in defense.
        tint = (56, 255, 160) if selected else (255, 227, 24)
        draw.rounded_rectangle((x-5, y-5, x+w+4, y+h+4), radius=8, outline=INK, width=7)
        draw.rounded_rectangle((x-4, y-4, x+w+3, y+h+3), radius=7, outline=tint, width=5)
        if selected:
            cx, cy = x+w-15, y+(16 if w>=110 else h//2)
            draw.rounded_rectangle((cx-12, cy-12, cx+11, cy+12), radius=5, fill=(7, 56, 45), outline=tint, width=2)
            draw.line([(cx-7,cy), (cx-2,cy+5), (cx+7,cy-6)], fill=WHITE, width=4)
        else:
            mid = y+h//2
            for edge, direction in ((x,1), (x+w-1,-1)):
                draw.polygon([(edge,mid-9), (edge+direction*9,mid), (edge,mid+9)], fill=tint)

    def _effect_cells(self, img, draw, prompt, groups, hotspots, meta, by):
        # The same per-card popup used on the field works on selector cells.
        # Only its labels are sent to the player; menu_hit checks the prompt.
        for hit in hotspots:
            if hit['kind'] != 'option':
                continue
            index = hit['action']['index']
            rows = groups[index]
            hit['action'] = self._activate(rows)
            hint = '发动效果'
            x, y, right = hit['x1'], hit['y2'], hit['x2']
            draw.rectangle((x+2, y-22, right-2, y-1), fill=INK)
            self.label(draw, (x+right)//2, y-12, ' '.join(hint.split()), 12, GOLD, 'mm', right-x-10, True)
        cancel = self._cancel_action(prompt)
        if cancel:
            self._button(img, draw, 781, by, 110, 30, '不发动', cancel,
                         enabled=True, hotspots=hotspots, meta=meta)

    def _draw_overlay(self, img, draw, state, db, prompt, overlay, hotspots, meta):
        # The base layout splits mixed choices between a grid and the table.
        # A visible selector owns all input, including the space between cells.
        hotspots.clear()
        if prompt and overlay.get('derived') and overlay.get('mode') == 'options':
            # A prompt-derived grid represents the entire engine choice. Manual
            # submenus (e.g. Extra Deck summons) intentionally have a narrower scope.
            # Order by zone, never by card ID: copies have distinct response indices.
            def field_first(index):
                key = self._key_for_direct(prompt.options[index].get('direct'))
                return 0 if key and key.startswith('field:') else 1
            indices = sorted(range(len(prompt.options)), key=field_first)
            title = overlay['title']
            if prompt.multi or prompt.kind == 'unselect':
                title += '   ·   已选 %d 张' % len(prompt.selected)
            overlay = dict(overlay, indices=indices, title=title)
        super()._draw_overlay(img, draw, state, db, prompt, overlay, hotspots, meta)
        if prompt and overlay.get('mode') == 'options' and self.hover_regions:
            by = max(cell['y2'] for cell in self.hover_regions)+20
            if overlay.get('effects'):
                self._effect_cells(img, draw, prompt, overlay['effects'], hotspots, meta, by)
            self._button(img, draw, 346, by, 116, 30, '收起选卡', dict(type='fold_selector'),
                         enabled=True, hotspots=hotspots, meta=meta)
        if not prompt or overlay.get('mode') != 'options':
            return
        # Keep each source readable even when several copies share the same art.
        colors = {2:GOLD, 4:AQUA, 8:AQUA, 16:(216, 184, 255), 32:CORAL, 64:NORMAL}
        selected = {'ov:%d' % i for i in prompt.selected}
        for cell in self.hover_regions:
            self._pick_frame(draw, cell['x1'], cell['y1'], cell['x2']-cell['x1'],
                             cell['y2']-cell['y1'], cell['key'] in selected)
            zone = cell.get('loc')
            if zone is None:
                continue
            label = self._loc_label((cell['ctrl'], zone, cell['seq']))
            if not label:
                continue
            x, y, right = cell['x1'], cell['y1'], cell['x2']
            color = colors.get(zone, WHITE)
            draw.rectangle((x, y-19, right, y-3), fill=PANEL)
            draw.rectangle((x, y-19, x+2, y-3), fill=color)
            self.label(draw, (x+right)//2+1, y-11, label, 11, color, 'mm', right-x-6, True)

    def _loc_label(self, direct):
        if direct and len(direct) >= 3 and direct[1] in (4, 8):
            owner, zone, seq = direct[:3]
            side = '我方' if owner == self.human else '对方'
            if zone == 4:
                place = '场上' if seq < 5 else '额外怪兽区'
            else:
                place = '场地区' if seq == 5 else '魔陷区'
            return '%s%s[%d]' % (side, place, seq + 1)
        return super()._loc_label(direct)

    def _draw_highlights(self, img, draw, visuals, candidate_keys, field_option_for_key, prompt, hovered_key, menu_open):
        if self._overlay_prev:
            return  # Never draw a field selection border over the selector.
        ready = set()
        if prompt and not self._pub and prompt.kind in ('idle', 'chain', 'battle'):
            ready = {self._key_for_direct(opt.get('direct')) for opt in prompt.options
                     if opt.get('op') == 'chain' or prompt.kind == 'chain'} & candidate_keys
        picking = set(field_option_for_key) if prompt and not self._pub else set()
        super()._draw_highlights(img, draw, visuals, candidate_keys - ready - picking, field_option_for_key,
                                 prompt, hovered_key, menu_open)
        for v in visuals:
            if v['key'] in picking:
                selected = field_option_for_key[v['key']] in prompt.selected
                self._pick_frame(draw, v['x'], v['y'], v['w'], v['h'], selected)
            elif v['key'] in ready:
                self._ready(draw, v)

    def _draw_cards(self, img, draw, state, db, snap, prompt, final):
        visuals = super()._draw_cards(img, draw, state, db, snap, prompt, final)
        # DirectUI only draws the first occupied Field Spell zone. The two zones
        # can each hold a different card (and a different number of counters).
        for owner, player in enumerate(snap['players']):
            if len(player['szone']) <= 5 or not player['szone'][5][0]:
                continue
            key = 'field:%d:8:5' % owner
            if any(v['key'] == key for v in visuals):
                continue
            x, y = PILE_POS['field' if owner == self.human else 'opp_field']
            pos = player['szone'][5][1]
            up = pos in (1, 4, 5)
            raw = player['szone_codes'][5]
            code = raw if up or (not self._pub and owner == self.human) else None
            self.base.paste_card(img, draw, x, y, CARD_W, CARD_H, raw if up else None,
                                 face_up=up, position=pos, atk_strip=False)
            info = dict(key=key, ctrl=owner, loc=8, seq=5, code=code, hidden=not up,
                        stack=False, title=db.name(code) if code else '盖卡')
            self._regions.append(dict(info, x1=x, y1=y, x2=x+CARD_W, y2=y+CARD_H, count=None))
            visuals.append(dict(info, x=x, y=y, w=CARD_W, h=CARD_H, reveal=bool(code),
                                face_up=up, position=pos, draw_code=raw if up else None, target=None))
        bounds = self._defenders(img, draw, snap, visuals)
        self.tuners.clear()
        for v in visuals:
            if v.get('loc') == 2 and v['ctrl'] == self.human and not self._pub:
                visible = snap['players'][self.human].get('public_hand', ())
                if v['seq'] < len(visible) and visible[v['seq']] and visible[v['seq']] == v['code']:
                    x, y = v['x']+1, v['y']+2
                    draw.rounded_rectangle((x, y, x+32, y+17), radius=4, fill=INK, outline=AQUA)
                    self.label(draw, x+16, y+8, '公开', 12, AQUA, 'mm', 30, True)
            if v['key'] in ('extra', 'opp_extra') and not self._pub:
                self._extra_top(img, draw, v)
                continue
            if v.get('loc') not in (4, 8) or not v.get('face_up') or not v.get('draw_code'):
                continue
            index = 15*v['ctrl'] + (7 if v['loc']==8 else 0) + v['seq']
            x, y, code = v['x'], v['y'], v['draw_code']
            if v['loc'] == 4:
                card = db.get(code)
                typ, level = card['type'], card['level'] & 255
                self._combat_strip(img, v, index, typ)
                stats = self.monster_stats.get(index)
                if stats and stats[0] == code and 0 < stats[2] <= 255 and not typ & 0x4800000:
                    level = stats[2]
                if typ & 1 and level:
                    tag = ('L' if typ & 0x4000000 else 'R' if typ & 0x800000 else '★') + str(level)
                    draw.rounded_rectangle((x+1, y+1, x+30, y+16), radius=4, fill=INK, outline=GOLD)
                    self.label(draw, x+15, y+8, tag, 11, GOLD, 'mm', bold=True)
                # Use the current type when an effect grants/removes Tuner status.
                current_type = stats[1] if stats and stats[0] == code else typ
                if current_type & 0x1000:
                    self.tuners[(v['ctrl'], v['loc'], v['seq'])] = code
                    draw.rounded_rectangle((x+32, y+2, x+50, y+17), radius=4, fill=(9, 53, 62), outline=AQUA)
                    self.label(draw, x+41, y+9, '调', 12, AQUA, 'mm', bold=True)
            if v['loc'] == 8 and index in self.scales:
                tint = (102, 216, 255) if v['seq'] in (0, 6) else (255, 131, 137)
                mid = x + v['w']//2
                bottom = y + CARD_H - 3
                draw.rounded_rectangle((mid-30, bottom-25, mid+30, bottom), radius=5, fill=INK, outline=tint, width=2)
                self.label(draw, mid-16, bottom-13, '刻度', 11, tint, 'mm', bold=True)
                self.label(draw, mid+12, bottom-13, str(self.scales[index]), 19, WHITE, 'mm', 30, True)
            extra = self.details.get(index)
            if extra and extra[0] == code and extra[1].get('counters'):
                # A plain number on the left, distinct from the clickable ×N
                # material stack on the right. Rotate the card, never the digits.
                counts = extra[1]['counters']
                text = '/'.join(map(str, counts))
                top = y + v['h'] - (39 if v['loc'] == 4 else 52 if index in self.scales else 24)
                room = v['w'] - (38 if v['key'] in self.lists else 4)
                width = min(room, max(23, 8+10*len(text)))
                draw.rounded_rectangle((x+2, top, x+2+width, top+20), radius=6,
                                       fill=(47, 23, 78), outline=(221, 171, 255), width=2)
                size = min(15, max(10, (width-6)*3//(2*len(text))))
                self.label(draw, x+2+width//2, top+10, text, size, WHITE, 'mm', width-4, True)
            if self.disabled.get(index) == code:
                # Keep clear of the client's limit badge in the upper right.
                center = x + v['w']//2
                draw.rounded_rectangle((center-18, y+19, center+18, y+35), radius=4, fill=(146, 27, 51), outline=CORAL)
                self.label(draw, center, y+27, '无效', 12, WHITE, 'mm', bold=True)
        if prompt and prompt.kind == 'effectyn' and not self._pub and not final:
            self._attach_trigger(prompt, visuals)
        links = self.timeline.snapshot()
        if not links or final:
            return visuals
        # Under menus/selection dialogs, never add interactive regions to a replay.
        current = next((v for v in links if v['active']), links[0])
        stack = {}
        for link in links:
            point = location(link, self.human)
            if point is None:
                continue
            x, y = point
            slot = link['src']
            if slot >= 0:
                # The link is history, not a field occupant. Never paint over a
                # vacated slot, a new set card, or a different face-up card.
                k = slot % 15
                owner = snap['players'][slot // 15]
                row, seq = ('mzone', k) if k < 7 else ('szone', k-7)
                cell = owner[row][seq]
                if (not cell[0] or cell[1] not in (1, 4, 5) or not link['code']
                        or owner[row+'_codes'][seq] != link['code']):
                    continue
            level = stack.get(point, 0)
            stack[point] = level + 1
            color = PHASE[link['status']][1]
            key = 'field:%d:4:%d' % (link['owner'], slot % 15)
            x, y, w, h = bounds.get(key, (x, y, CARD_W, CARD_H)) if slot >= 0 else (x, y, CARD_W, CARD_H)
            if link == current:
                draw.rounded_rectangle((x - 3, y, x + w + 3, y + h - 1),
                                       radius=5, outline=color, width=3)
            # Stack multiple links of the same card without hiding the active badge.
            if level >= 4:
                continue
            bx = x - 27 if 400 <= x <= 980 else x + 3
            by = y + 12 + 23 * level
            selected = link == current
            draw.rounded_rectangle((bx, by, bx + 38, by + 21), radius=6, fill=color if selected else INK,
                                   outline=color, width=2)
            self.label(draw, bx + 19, by + 10, 'C%d' % link['number'], 14,
                       INK if selected else color, 'mm', bold=True)
        self.target_marks(draw, links, bounds)
        self.chain_panel(draw, links, current)
        return visuals

    def target_marks(self, draw, links, bounds):
        # Keep the markers inside the yellow response border. A pile badge
        # counts targets inside the pile, never marks the top card as the target.
        marks = {}
        piles = {1:'deck', 16:'grave', 32:'removed', 64:'extra'}
        for link in links:
            for t in link.get('targets', ()):
                slot, owner = t['slot'], t['owner']
                if slot >= 0:
                    x, y = location(dict(src=slot, owner=owner), self.human)
                    key = 'field:%d:4:%d' % (owner, slot % 15)
                    rect = bounds.get(key, (x, y, CARD_W, CARD_H))
                elif t['zone'] in piles:
                    key = ('' if owner == self.human else 'opp_') + piles[t['zone']]
                    rect = (*PILE_POS[key], CARD_W, CARD_H)
                else:
                    continue
                marks.setdefault((rect, slot < 0), []).append(link['number'])
        for ((x, y, w, h), pile), numbers in marks.items():
            if not pile:
                for dx in (-1, 1):
                    for dy in (-1, 1):
                        # Leave level, limit and combat strips unobstructed.
                        a, b = x+(6 if dx>0 else w-7), y+(19 if dy>0 else h-20)
                        for color, width in ((INK, 6), (TARGET, 3)):
                            draw.line([(a+dx*11,b), (a,b), (a,b+dy*10)], fill=color, width=width)
            mid, cy = x+w//2, y+h//2
            label = 'C%d 对象' % numbers[0]
            if len(set(numbers))>1:
                label = '/'.join('C%d' % n for n in dict.fromkeys(numbers))
            elif pile:
                label = 'C%d · %d张' % (numbers[0], len(numbers))
            r = min(w//2-5, 35 if len(numbers)>1 else 27)
            draw.rounded_rectangle((mid-r,cy-10,mid+r,cy+10), radius=5, fill=(49,8,33), outline=TARGET, width=2)
            self.label(draw, mid, cy, label, 11 if len(numbers)>1 else 12, WHITE, 'mm', 2*r-3, True)

    def chain_panel(self, draw, links, current):
        phase, color = PHASE[current['status']]
        draw.rounded_rectangle((1098, 340, 1266, 585), radius=10, fill=INK, outline=color)
        draw.rounded_rectangle((1107, 350, 1151, 375), radius=6, fill=color)
        self.label(draw, 1129, 362, 'C%d' % current['number'], 16, INK, 'mm', bold=True)
        self.label(draw, 1162, 362, phase, 15, color, bold=True)
        def name(link):
            if link['code']:
                return self.db.name(link['code'])
            return '手牌效果' if link['zone'] == 2 else '未公开卡片'
        self.label(draw, 1109, 393, name(current), 14, WHITE, width=144, bold=True)
        detail = current['detail'] or '等待公开效果信息'
        font = self.base.font(12, False)
        targets = current.get('targets', ())
        lines = 5 if not targets else 3 if len(targets)==1 else 2
        for i in range(lines):
            if not detail:
                break
            count = min(len(detail), 24)
            while count > 1 and draw.textlength(detail[:count], font=font) > 145:
                count -= 1
            text = detail[:count] if i < lines-1 else detail
            self.label(draw, 1109, 416 + 16 * i, text, 12, DIM, width=146)
            detail = detail[count:]
        if targets:
            y = 416 + lines*16
            self.label(draw, 1109, y, '取对象 · %d 张' % len(targets), 12, TARGET, bold=True)
            zones = {1:'卡组', 2:'手牌', 4:'怪兽', 8:'魔陷', 16:'墓地', 32:'除外', 64:'额外', 128:'素材'}
            for i, t in enumerate(targets[-2:]):
                where = ('我' if t['owner']==self.human else '对方') + zones[t['zone']]
                label = self.db.name(t['code']) if t['code'] else '未公开卡片'
                self.label(draw, 1109, y+16*(i+1), where+' · '+label, 12, WHITE, width=146)
        draw.line((1109, 494, 1255, 494), fill=(49, 71, 98))
        self.label(draw, 1109, 508, '结算顺序', 11, DIM)
        self.label(draw, 1255, 508, '%d 项' % len(links), 11, DIM, 'rm')
        for i, link in enumerate(links[:3]):
            y = 527 + 21 * i
            accent = color if link == current else DIM
            self.label(draw, 1109, y, 'C%d' % link['number'], 12, accent, bold=True)
            self.label(draw, 1144, y, name(link), 12, accent, width=111)
