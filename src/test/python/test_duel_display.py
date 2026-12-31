import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'main/resources/mcduel'))
import world_bridge as w


class DisplayTest(unittest.TestCase):
    def test_draw_not_search(self):
        for side in (0, 1):
            event = w.draw_event(dict(player=side, codes=[43262273, 12345678]))
            self.assertEqual((event['src'], event['count']), (side*15, 2))
            self.assertNotIn('43262273', json.dumps(event))
            self.assertEqual(event['reveal']['cards'][0]['code'], 0)
        self.assertIsNone(w.draw_event(dict(player=0, codes=[])))
        self.assertIsNone(w.deck_move(dict(name='MOVE', reason=0x2000000), {42}))

    def test_continuous(self):
        def query(owner, zone, seq, flags):
            position = [8, 1, 8, 1, 1][seq]
            loc = owner + zone*256 + (seq if seq != 4 else 3)*65536 + position*16777216
            return (100+seq, loc, int(seq==2))
        visible = w.public_hand(query, 1, 5, {100, 101, 102, 104})
        self.assertEqual(visible, [0, 101, 102, 0, 0])
        players = [dict(counts=[0, 5, 0], mzone=[]) for _ in range(2)]
        lists = [dict(hand=[0]), dict(hand=visible)]
        zones = w.public_zones(lists, players, {100, 101, 102, 104})
        self.assertEqual(sorted(zones[1]['hand']), [101, 102])
        seat = w.seat_lists(lists, 0, dict(players=players))
        self.assertEqual(seat, {'opp_public': [101, 102]})
        self.assertEqual(w.seat_lists([{}, dict(hand=[0]*5)], 0, dict(players=players)), {})
        self.assertEqual(w.public_hand(lambda *a: (), 0, 2, {1}), [0, 0])

    def test_search_after_animation_does_not_prompt_or_grant(self):
        for owner in (0, 1):
            viewer = 1-owner
            checks = w.HandChecks()
            move = {'name':'MOVE', 'from':256+owner, 'to':512+owner+4*65536, 'code':42, 'reason':0x40}
            transfer = w.deck_move(move, {42})
            checks.observe(move, {42}, transfer)
            # The engine can refresh the table and drain the animation queue
            # before the search script sends its CONFIRM_CARDS notice.
            queue = [transfer]
            [event] = w.deck_pages(queue)
            queue.clear()
            self.assertEqual(event['reveal']['cards'][0]['route'], 'HAND')
            checks.observe(dict(name='SHUFFLE_DECK', player=owner), {42})
            notice = dict(name='CONFIRM_CARDS', player=viewer, cards=[(42, owner, 2, 4)])
            self.assertIsNone(checks.observe(notice, {42}))
            query = dict(name='SELECT_CARD', player=viewer, cards=[(42, move['to'])])
            self.assertFalse(checks.selection(query, viewer, [0]*4+[42], {}, {42}))
            # Even a one-card hand can be examined by a later effect.
            self.assertEqual(checks.observe(notice, {42}), notice)

    def test_search_scope_and_multiple_copies(self):
        checks = w.HandChecks()
        move = {'name':'MOVE', 'from':257, 'to':513, 'code':42, 'reason':0x40}
        for seq in (0, 1):
            move['to'] = 513 + seq*65536
            checks.observe(move, {42}, w.deck_move(move, {42}))
        checks.observe(dict(name='SHUFFLE_HAND', player=1), {42})
        notice = dict(name='CONFIRM_CARDS', player=0, cards=[(42, 1, 2, 0), (42, 1, 2, 1)])
        self.assertIsNone(checks.observe(notice, {42}))
        checks.observe(move, {42}, w.deck_move(move, {42}))
        checks.observe(dict(name='CHAIN_SOLVED'), {42})
        single = dict(notice, cards=notice['cards'][:1])
        self.assertEqual(checks.observe(single, {42}), single)
        checks.observe(move, {42}, w.deck_move(move, {42}))
        self.assertEqual(checks.observe(notice, {42}), notice)

    def test_one_shot(self):
        confirm = dict(name='CONFIRM_CARDS', player=0, cards=[(42, 1, 2, 0), (42, 1, 2, 1)])
        pages = w.Confirmations()
        pages.add(confirm, {42})
        [(recipient, cards, _)] = pages.take()
        self.assertEqual((recipient, len(cards)), (0, 2))
        checks = w.HandChecks()
        query = dict(name='SELECT_CARD', player=0, cards=[(42, 513), (42, 66049), (43, 131585)])
        def visible(link=None):
            return checks.selection(query, 0, [42,42,43], link or {}, {42,43})
        self.assertFalse(visible())
        checks.observe(confirm, {42})
        self.assertEqual(visible(), {0:42, 1:42})
        checks.observe(dict(name='SHUFFLE_HAND', player=1), {42})
        self.assertFalse(visible())
        checks.observe(confirm, {42})
        checks.observe(dict(name='CHAIN_SOLVED'), {42})
        self.assertFalse(visible())
        link = dict(code=43262273, owner=0, status='solving')
        self.assertEqual(len(visible(link)), 3)
        self.assertFalse(visible(dict(link, owner=1)))
        self.assertFalse(visible(dict(link, status='disabled')))
        self.assertFalse(checks.selection(query, 0, [41,41,44], link, {42,43}))

    def test_chain(self):
        chain = w.Chain()
        chain.links = {1:dict(src=7, code=42, number=1, zone=0), 2:dict(src=22, code=11, number=2, zone=0)}
        move = {'name':'MOVE', 'from':8<<8, 'to':16<<8, 'code':42}
        list(chain.observe(move, None, {42}))
        chain.retire(2)
        [remaining] = chain.snapshot(world=True)
        self.assertEqual((remaining['number'], remaining['code'], remaining['src']), (1,42,-1))


if __name__ == '__main__':
    unittest.main()
