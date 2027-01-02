"""Tests of lifts_vs_official.py: the chaining rule, the matching and the ranks of the work list, the state registers
and the third source (on recorded samples). No network; the only files are in a temporary folder.

  python -I -X utf8 v2/tools/test_lifts_vs_official.py
"""
import contextlib, io, json, os, shutil, sys, tempfile, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lifts_vs_official as L

M = L.metres(0.0)


def ll(xy):
    """Metres (x east, y north) as the [lat, lon] that M turns back into them."""
    return [[y / 111200.0, x / 111320.0] for x, y in xy]


def ours(id, xy, kind='gondola', status='operating', name=None):
    return {'id': id, 'name': id if name is None else name, 'geom': 'LineString', 'liftType': kind, 'status': status, 'src': [], 'll': ll(xy)}


def surveyed(id, xy, kind='big', state=''):
    return {'id': id, 'name': id, 'kind': kind, 'state': state, 'confirmed': '', 'pts': [q + [None] for q in ll(xy)]}


def run(lifts, off):
    rows, missing = L.compare(lifts, off, M)
    return {r['id']: r for r in rows}, missing


def work(lifts, off):
    rows, missing = L.compare(lifts, off, M)
    return L.work_of({'rows': rows, 'survey_missing_from_ours': missing}, 's', 'Site')


class Geometry(unittest.TestCase):
    def test_turn(self):
        self.assertAlmostEqual(L.turn_deg((0, 0), (10, 0), (10, 0), (20, 0)), 0.0)
        self.assertAlmostEqual(L.turn_deg((0, 0), (10, 0), (10, 0), (10, 10)), 90.0)
        self.assertAlmostEqual(L.turn_deg((0, 0), (10, 0), (10, 0), (0, 0)), 180.0)
        self.assertEqual(L.turn_deg((0, 0), (0, 0), (0, 0), (5, 5)), 180.0)

    def test_unloop_cuts_an_up_and_back_line_at_its_top(self):
        loop = [(0, 0), (300, 10), (600, 0), (300, -10), (2, 1)]
        self.assertEqual(L.unloop(loop), ([(0, 0), (300, 10), (600, 0)], 2))

    def test_unloop_leaves_an_open_line(self):
        line = [(0, 0), (300, 10), (600, 0)]
        self.assertEqual(L.unloop(line), (line, 2))
        self.assertEqual(L.unloop([(0, 0), (5, 0), (1, 0)])[1], 2)          # (too small to be a lift drawn twice)

    def test_sagitta(self):
        self.assertEqual(L.sagitta([(0, 0), (100, 0)]), 0.0)
        self.assertAlmostEqual(L.sagitta([(0, 0), (50, 30), (100, 0)]), 30.0)

    def test_overrun(self):
        a = [(0, 0), (500, 0)]; b = [(0, 0), (560, 0)]
        self.assertEqual(L.overrun((500, 0), (560, 0), a, b), 'survey')
        self.assertEqual(L.overrun((560, 0), (500, 0), b, a), 'ours')
        self.assertIsNone(L.overrun((500, 60), (500, 0), [(0, 0), (500, 60)], a))
        self.assertIsNone(L.overrun((500, 0), (510, 0), a, b))               # (near enough: not a case at all)

    def test_legs_of_an_up_and_back_line(self):
        loop = [(0, 0), (300, 10), (600, 0), (300, -10), (2, 1)]
        self.assertEqual(L.legs(loop, 2), [[(0, 0), (300, 10), (600, 0)], [(2, 1), (300, -10), (600, 0)]])
        self.assertEqual(L.legs([(0, 0), (600, 0)], 1), [[(0, 0), (600, 0)]])

    def test_sample_and_along_share(self):
        self.assertEqual(L.sample([(0, 0), (50, 0), (100, 0)], 4), [(0, 0), (25, 0), (50, 0), (75, 0), (100, 0)])
        self.assertEqual(L.sample([(3, 3), (3, 3)]), [(3, 3)])
        self.assertEqual(L.along_share([(0, 0), (100, 0)], [[(0, 5), (100, 5)]], 10), 1.0)
        self.assertLess(L.along_share([(0, 0), (1000, 500)], [[(0, 0), (1000, 0)]], 60), 0.2)

    def test_one_name(self):
        self.assertTrue(L.one_name(['Poutran', 'Poutran 1']))
        self.assertTrue(L.one_name(['Isards', ' isards ']))
        self.assertFalse(L.one_name(['Valiserabahn I', 'Valiserabahn II']))
        self.assertFalse(L.one_name(['Fil Neige', 'Buisses']))
        self.assertFalse(L.one_name(['', 'Buisses']))
        self.assertFalse(L.one_name([None, None]))


class Chains(unittest.TestCase):
    def test_two_sections_in_line_are_one_chain(self):
        c = L.chains([[(0, 0), (1000, 0)], [(1010, 5), (2000, 0)]], ['big', 'big'])
        self.assertEqual(c, [((0, False), (1, False))])

    def test_direction_of_drawing_does_not_matter(self):
        c = L.chains([[(1000, 0), (0, 0)], [(1010, 5), (2000, 0)]], ['big', 'big'])
        self.assertEqual(c, [((0, True), (1, False))])

    def test_a_bend_at_the_middle_station_up_to_the_limit(self):
        self.assertEqual(len(L.chains([[(0, 0), (1000, 0)], [(1000, 0), (1600, 800)]], ['big', 'big'])), 1)     # 53 degrees
        self.assertEqual(L.chains([[(0, 0), (1000, 0)], [(1000, 0), (1300, 900)]], ['big', 'big']), [])          # 72 degrees

    def test_no_chain_across_a_gap_a_class_or_back_down(self):
        self.assertEqual(L.chains([[(0, 0), (1000, 0)], [(1000 + L.JOIN_M + 5, 0), (2000, 0)]], ['big', 'big']), [])
        self.assertEqual(L.chains([[(0, 0), (1000, 0)], [(1000, 0), (2000, 0)]], ['big', 'drag']), [])
        self.assertEqual(L.chains([[(0, 0), (1000, 0)], [(1000, 5), (0, 5)]], ['big', 'big']), [])           # (twin lines, end to end)

    def test_three_sections_give_the_pairs_and_the_whole(self):
        c = L.chains([[(0, 0), (500, 0)], [(500, 0), (1000, 0)], [(1000, 0), (1500, 0)]], ['big'] * 3)
        self.assertEqual(sorted(len(x) for x in c), [2, 2, 3])

    def test_units_keep_the_single_lines_and_mark_the_joint(self):
        u = L.units([[(0, 0), (1000, 0)], [(2000, 0), (1010, 0)]], ['big', 'big'])
        self.assertEqual([len(x['members']) for x in u], [1, 1, 2])
        self.assertEqual(u[2]['xy'][0], (0, 0)); self.assertEqual(u[2]['xy'][-1], (2000, 0))
        self.assertEqual(u[2]['joints'], [((1000, 0), (1010, 0))])          # (both stations, not the point between them)
        self.assertEqual(u[2]['parts'], [[(0, 0), (1000, 0)], [(1010, 0), (2000, 0)]])
        self.assertAlmostEqual(u[2]['shortest'], 990.0)


class Matching(unittest.TestCase):
    def test_a_plain_lift(self):
        rows, missing = run([ours('a', [(0, 0), (800, 0)])], [surveyed('A', [(803, 4), (0, 3)])])
        self.assertEqual((rows['a']['match'], rows['a']['match_kind'], rows['a']['end_a_m'], rows['a']['end_b_m']), ('A', 'line', 3.0, 5.0))
        self.assertEqual(missing, [])

    def test_our_two_sections_against_one_surveyed_line(self):
        # the old matcher left both unmatched, or lent the middle station to a lift nearby
        rows, missing = run([ours('one', [(0, 0), (1400, 0)]), ours('two', [(1400, 0), (3000, 0)])],
                            [surveyed('WHOLE', [(0, 2), (3000, 2)]), surveyed('OTHER', [(1400, 50), (1400, 900)])])
        for k in ('one', 'two'):
            self.assertEqual((rows[k]['match'], rows[k]['match_kind'], rows[k]['our_chain']), ('WHOLE', 'chain', ['one', 'two']))
        self.assertEqual((rows['one']['end_a_m'], rows['one']['end_b_m']), (2.0, None))       # (no surveyed middle station: not measured)
        self.assertEqual((rows['two']['end_a_m'], rows['two']['end_b_m']), (None, 2.0))
        self.assertEqual(L.row_ends(rows['one']), [2.0])
        self.assertEqual(work([ours('one', [(0, 0), (1400, 0)]), ours('two', [(1400, 0), (3000, 0)])], [surveyed('WHOLE', [(0, 2), (3000, 2)])]), [])

    def test_one_lift_of_ours_against_two_surveyed_sections(self):
        rows, missing = run([ours('whole', [(0, 0), (3000, 0)])], [surveyed('S1', [(0, 1), (1500, 1)]), surveyed('S2', [(3001, 1), (1505, 1)])])
        self.assertEqual((rows['whole']['match'], rows['whole']['match_kind']), (['S1', 'S2'], 'chain'))
        self.assertLess(max(rows['whole']['end_a_m'], rows['whole']['end_b_m']), 2.0)
        self.assertEqual(missing, [])

    def test_sections_on_both_sides_measure_the_middle_station_too(self):
        rows, _ = run([ours('one', [(0, 0), (1500, 0)]), ours('two', [(1500, 0), (3000, 0)])],
                      [surveyed('S1', [(0, 0), (1500, 0)]), surveyed('S2', [(1500, 0), (3000, 0)]), surveyed('BOTH', [(0, 0), (3000, 0)])])
        self.assertEqual((rows['one']['match'], rows['one']['match_kind'], rows['one']['end_b_m']), ('S1', 'line', 0.0))       # (alone before a chain)
        rows, _ = run([ours('one', [(0, 0), (1000, 0)]), ours('two', [(1000, 0), (3000, 0)])],
                      [surveyed('S1', [(0, 0), (1508, 0)]), surveyed('S2', [(1508, 0), (2100, 0)]), surveyed('S3', [(2100, 0), (3000, 0)])])
        self.assertEqual(rows['one']['match'], ['S1', 'S2', 'S3'])
        self.assertEqual((rows['one']['end_a_m'], rows['one']['end_b_m']), (0.0, None))      # (another number of sections: their middle stations are elsewhere)

    def test_a_middle_station_far_from_the_surveyed_one_is_measured_not_dropped(self):
        # two lifts that share a station, ours 200 m from the surveyed one: no line fits alone, the chains do
        lifts = [ours('low', [(0, 0), (800, 0)], 'chair_lift'), ours('high', [(800, 0), (2000, 0)], 'chair_lift')]
        off = [surveyed('LOW', [(0, 0), (1000, 0)]), surveyed('HIGH', [(1000, 0), (2000, 0)])]
        rows, missing = run(lifts, off)
        self.assertEqual((rows['low']['match_kind'], rows['low']['end_a_m'], rows['low']['end_b_m']), ('chain', 0.0, 200.0))
        self.assertEqual((rows['high']['match_kind'], rows['high']['end_a_m'], rows['high']['end_b_m']), ('chain', 200.0, 0.0))
        self.assertEqual(missing, [])
        self.assertEqual([(w['lift'], w['rank']) for w in work(lifts, off)], [('low', 4), ('high', 4)])

    def test_a_middle_station_is_measured_against_the_station_of_its_own_section(self):
        # the two surveyed stations at a joint are 30 m apart: each of ours against its own, not the point between
        rows, _ = run([ours('low', [(0, 0), (800, 0)]), ours('high', [(800, 0), (2000, 0)])],
                      [surveyed('HIGH', [(2000, 0), (1030, 0)]), surveyed('LOW', [(0, 0), (1000, 0)])])
        self.assertEqual((rows['low']['end_b_m'], rows['high']['end_a_m']), (200.0, 230.0))

    def test_short_pieces_are_not_compared_section_for_section(self):
        # a platform piece of ours and the lift, against two real surveyed sections: the piece has no station there
        rows, _ = run([ours('a', [(0, 0), (10, 0)], name='F'), ours('b', [(10, 0), (1500, 0)], name='F')],
                      [surveyed('S1', [(0, 0), (700, 0)]), surveyed('S2', [(700, 0), (1500, 0)])])
        self.assertEqual((rows['a']['match'], rows['a']['end_a_m'], rows['a']['end_b_m']), (['S1', 'S2'], 0.0, None))

    def test_a_short_lift_beside_the_base_does_not_hide_a_far_station(self):
        lifts = [ours('short', [(-20, 0), (80, 0)], 'chair_lift'), ours('long', [(110, 0), (1500, 0)], 'chair_lift')]
        off = [surveyed('LONG', [(0, 0), (1500, 0)])]
        rows, missing = run(lifts, off)
        self.assertEqual((rows['long']['match'], rows['long']['match_kind'], rows['long']['end_a_m'], rows['long']['end_b_m']), ('LONG', 'line', 110.0, 0.0))
        self.assertIsNone(rows['short']['match'])                # (another lift: it is not counted as matched to LONG)
        self.assertEqual(missing, [])
        self.assertEqual([(w['lift'], w['rank']) for w in work(lifts, off) if w['lift'] == 'long'], [('long', 4)])
        # the same off the line, with drag lifts
        lifts = [ours('rope', [(-10, 0), (40, 50)], 'rope_tow'), ours('t', [(60, 80), (1000, 0)], 't-bar')]
        off = [surveyed('T', [(0, 0), (1000, 0)], 'drag')]
        rows, _ = run(lifts, off)
        self.assertEqual((rows['t']['match_kind'], rows['t']['end_a_m']), ('line', 100.0))
        self.assertEqual([(w['lift'], w['rank']) for w in work(lifts, off)], [('t', 4)])

    def test_a_lift_that_fits_alone_keeps_its_own_surveyed_line(self):
        # two drag lifts that follow each other, the surveyed stations 40 m apart; ours starts 61 m before its own
        rows, _ = run([ours('a', [(0, 0), (950, 0)], 't-bar'), ours('b', [(979, 0), (2000, 0)], 't-bar')],
                      [surveyed('T1', [(0, 0), (1000, 0)], 'drag'), surveyed('T2', [(1040, 0), (2000, 0)], 'drag')])
        self.assertEqual((rows['b']['match'], rows['b']['match_kind'], rows['b']['end_a_m']), ('T2', 'line', 61.0))
        self.assertEqual((rows['a']['match'], rows['a']['match_kind'], rows['a']['end_b_m']), ('T1', 'line', 50.0))

    def test_pieces_with_one_name_are_one_lift(self):
        # the lift and a short piece of it drawn apart: the lift alone is 30 m short, the two together fit
        rows, _ = run([ours('x', [(0, 0), (30, 0)], name='Poutran'), ours('y', [(30, 0), (1500, 0)], name='Poutran 1')], [surveyed('P', [(0, 0), (1500, 0)])])
        for k in ('x', 'y'):
            self.assertEqual((rows[k]['match'], rows[k]['match_kind'], rows[k]['our_chain']), ('P', 'chain', ['x', 'y']))

    def test_a_chain_of_ours_must_run_along_the_surveyed_line(self):
        # our two sections bend 700 m away from the straight surveyed line and come back to its top
        lifts = [ours('one', [(0, 0), (1500, 700)]), ours('two', [(1500, 700), (3000, 0)])]
        self.assertEqual(len(L.chains([[(0, 0), (1500, 700)], [(1500, 700), (3000, 0)]], ['big', 'big'])), 1)
        rows, missing = run(lifts, [surveyed('WHOLE', [(0, 0), (3000, 0)])])
        self.assertEqual((rows['one']['match'], rows['two']['match']), (None, None))
        self.assertEqual([x['id'] for x in missing], ['WHOLE'])

    def test_a_surveyed_line_that_is_matched_is_never_missing(self):
        # the short middle section of a surveyed chain has no end near an end of ours
        rows, missing = run([ours('whole', [(0, 0), (3000, 0)])],
                            [surveyed('S1', [(0, 0), (1400, 0)]), surveyed('S2', [(1400, 0), (1600, 0)]), surveyed('S3', [(1600, 0), (3000, 0)])])
        self.assertEqual(rows['whole']['match'], ['S1', 'S2', 'S3'])
        self.assertEqual(missing, [])
        # matched, though its middle is far from our bent line
        rows, missing = run([ours('a', [(0, 0), (400, 100), (800, 0)])], [surveyed('A', [(0, 0), (800, 0)])])
        self.assertEqual((rows['a']['match'], missing), ('A', []))

    def test_our_lift_on_the_second_leg_of_a_surveyed_loop(self):
        loop = surveyed('LOOP', [(0, 0), (300, 80), (600, 0), (300, 0), (1, 0)], 'drag')
        rows, missing = run([ours('t', [(0, 0), (300, 0), (600, 0)], 't-bar')], [loop])
        self.assertEqual((rows['t']['match'], rows['t']['line_max_m']), ('LOOP', 0.0))
        self.assertEqual(missing, [])
        # not matched to anything of ours, but one of its legs runs along a lift of ours that shares its station
        _, missing = run([ours('g', [(0, 0), (300, 0), (600, 0), (900, 0)], 'chair_lift')], [loop])
        self.assertEqual(missing, [])
        # ours ends 60 m short on that leg: the same line drawn longer, read on the leg beside ours
        w = work([ours('t', [(0, 0), (300, 0), (540, 0)], 't-bar')], [loop])
        self.assertEqual([(x['rank'], x['end_b_m']) for x in w], [(7, 60.0)])

    def test_two_lifts_that_follow_each_other_stay_two(self):
        rows, _ = run([ours('low', [(0, 0), (900, 0)]), ours('high', [(910, 0), (2000, 0)])], [surveyed('LOW', [(0, 0), (900, 0)]), surveyed('HIGH', [(910, 0), (2000, 0)])])
        self.assertEqual((rows['low']['match'], rows['high']['match']), ('LOW', 'HIGH'))
        self.assertEqual((rows['low']['match_kind'], rows['high']['match_kind']), ('line', 'line'))

    def test_a_chair_does_not_borrow_the_stations_of_drag_lifts_beside_it(self):
        chair = ours('chair', [(0, 0), (900, 0)], 'chair_lift')
        off = [surveyed('D1', [(40, 80), (-300, 300)], 'drag'), surveyed('D2', [(880, 90), (1300, 400)], 'drag')]
        rows, _ = run([chair], off)
        self.assertIsNone(rows['chair']['match'])
        self.assertEqual([w['rank'] for w in work([chair], off) if w.get('lift') == 'chair'], [5])

    def test_the_drag_lift_is_matched_to_the_drag_line_and_the_line_in_service(self):
        t = ours('t', [(0, 0), (600, 0)], 't-bar')
        rows, _ = run([t], [surveyed('GONDOLA', [(0, 3), (600, 3)], 'big'), surveyed('DRAG', [(0, 6), (600, 6)], 'drag')])
        self.assertEqual(rows['t']['match'], 'DRAG')
        rows, _ = run([t], [surveyed('PLAN', [(0, 3), (600, 3)], 'Téléski', 'En projet'), surveyed('NOW', [(0, 6), (600, 6)], 'Téléski', 'En service')])
        self.assertEqual(rows['t']['match'], 'NOW')

    def test_a_surveyed_loop_is_its_way_up(self):
        rows, _ = run([ours('t', [(0, 0), (300, 40), (600, 0)], 't-bar')], [surveyed('LOOP', [(0, 0), (300, 41), (602, 0), (300, 0), (1, 0)], 'drag')])
        self.assertEqual((rows['t']['match'], rows['t']['end_a_m'], rows['t']['end_b_m']), ('LOOP', 0.0, 2.0))
        self.assertNotIn('bent', rows['t'])

    def test_a_carpet_is_not_matched_to_one_station(self):
        rows, _ = run([ours('c', [(0, 0), (15, 0)], 'magic_carpet')], [surveyed('BIG', [(10, 12), (900, 300)])])
        self.assertIsNone(rows['c']['match'])

    def test_missing_from_our_map(self):
        _, missing = run([ours('a', [(0, 0), (800, 0)])], [surveyed('A', [(0, 0), (800, 0)]), surveyed('B', [(100, 200), (900, 300)]), surveyed('FAR', [(0, 5000), (900, 5000)])])
        self.assertEqual([x['id'] for x in missing], ['B'])


class Ranks(unittest.TestCase):
    def test_drag_lift_the_survey_runs_past_our_end(self):
        w = work([ours('t', [(0, 0), (500, 0)], 't-bar')], [surveyed('T', [(0, 1), (560, 1)], 'drag')])
        self.assertEqual([(x['rank'], x['end_b_m']) for x in w], [(7, 60.0)])
        self.assertIn('the surveyed line runs 60 m past our end', w[0]['case'])

    def test_drag_lift_ours_runs_past_the_surveyed_end(self):
        w = work([ours('t', [(0, 0), (560, 0)], 'platter')], [surveyed('T', [(0, 1), (500, 1)], 'drag')])
        self.assertEqual([x['rank'] for x in w], [7])
        self.assertIn('our line runs 60 m past the surveyed end', w[0]['case'])

    def test_a_drag_station_off_the_line_is_still_a_far_station(self):
        w = work([ours('t', [(0, 0), (500, 0)], 't-bar')], [surveyed('T', [(0, 1), (500, 70)], 'drag')])
        self.assertEqual([x['rank'] for x in w], [4])

    def test_a_chair_of_another_length_is_a_far_station_and_says_so(self):
        w = work([ours('c', [(0, 0), (1000, 0)], 'chair_lift')], [surveyed('C', [(0, 1), (1090, 1)])])
        self.assertEqual([x['rank'] for x in w], [4])
        self.assertIn('along the same line', w[0]['case'])

    def test_a_long_difference_on_a_drag_lift_is_a_far_station(self):
        w = work([ours('t', [(0, 0), (500, 0)], 't-bar')], [surveyed('T', [(0, 1), (645, 1)], 'drag')])           # more than RUN_MAX_M
        self.assertEqual([x['rank'] for x in w], [4])
        self.assertIn('145 m from the surveyed one, along the same line', w[0]['case'])
        w = work([ours('t', [(0, 0), (300, 0)], 't-bar')], [surveyed('T', [(0, 1), (370, 1)], 'drag')])           # 23% of the lift
        self.assertEqual([x['rank'] for x in w], [4])
        w = work([ours('t', [(0, 0), (500, 0)], 't-bar')], [surveyed('T', [(0, 1), (500 + L.RUN_MAX_M, 1)], 'drag')])
        self.assertEqual([x['rank'] for x in w], [7])

    def test_rank_7_is_for_a_drag_lift_of_ours_only(self):
        w = work([ours('c', [(0, 0), (500, 0)], 'chair_lift')], [surveyed('T', [(0, 1), (560, 1)], 'drag')])
        self.assertEqual([x['rank'] for x in w], [4])
        self.assertIn('along the same line', w[0]['case'])

    def test_under_the_work_limit_nothing_is_listed(self):
        self.assertEqual(work([ours('t', [(0, 0), (500, 0)], 't-bar')], [surveyed('T', [(0, 1), (540, 1)], 'drag')]), [])

    def test_our_bent_line_against_a_straight_surveyed_one(self):
        w = work([ours('t', [(0, 0), (300, 60), (600, 0)], 't-bar')], [surveyed('T', [(0, 0), (600, 0)], 'drag')])
        self.assertEqual([x['rank'] for x in w], [8])
        self.assertEqual(w[0]['line_max_m'], 60.0)

    def test_two_bent_lines_that_agree_are_not_a_case(self):
        self.assertEqual(work([ours('t', [(0, 0), (300, 60), (600, 0)], 't-bar')], [surveyed('T', [(0, 0), (300, 58), (600, 0)], 'drag')]), [])

    def test_state_and_missing_ranks_are_as_before(self):
        w = work([ours('a', [(0, 0), (800, 0)], 'chair_lift')], [surveyed('A', [(0, 0), (800, 0)], 'Télésiège', 'Détruit'), surveyed('B', [(100, 200), (900, 300)], 'Télésiège', 'En service'),
                                                                surveyed('D', [(100, -200), (900, -300)], 'Téléski', 'En service')])
        self.assertEqual(sorted(x['rank'] for x in w), [1, 3, 6])
        w = work([ours('a', [(0, 0), (800, 0)], 'chair_lift', 'disused')], [surveyed('A', [(0, 0), (800, 0)], 'Télésiège', 'En service')])
        self.assertEqual([x['rank'] for x in w], [2])

    def test_every_rank_has_a_name(self):
        self.assertEqual(sorted(L.RANKS), [1, 2, 3, 4, 5, 6, 7, 8])


class Sheets(unittest.TestCase):
    def test_a_short_lift_is_one_square_that_holds_it(self):
        c = L.sheet_crops([[47.0, 11.0], [47.004, 11.002]], 800)
        self.assertEqual(len(c), 1)
        self.assertAlmostEqual(c[0][0], 47.002); self.assertAlmostEqual(c[0][1], 11.001)
        self.assertAlmostEqual(c[0][2], 1.04); self.assertEqual(c[0][3], 'whole')
        self.assertEqual(L.sheet_crops([[47.0, 11.0], [47.001, 11.0]], 120)[0][2], 0.7)

    def test_a_long_lift_is_two_squares_on_its_stations(self):
        c = L.sheet_crops([[47.0, 11.0], [47.02, 11.01]], 2400)
        self.assertEqual(c, [(47.0, 11.0, L.SHEET_STATION_KM, 'end A'), (47.02, 11.01, L.SHEET_STATION_KM, 'end B')])

    def test_the_limit_and_a_case_without_a_length(self):
        self.assertEqual(len(L.sheet_crops([[47.0, 11.0], [47.01, 11.0]], L.SHEET_LONG_M)), 1)
        self.assertEqual(len(L.sheet_crops([[47.0, 11.0], [47.01, 11.0]], L.SHEET_LONG_M + 1)), 2)
        self.assertEqual(len(L.sheet_crops([[47.0, 11.0], [47.01, 11.0]], None)), 1)


# ---- recorded samples (cut to the fields that matter) ----------------------------------------------------------------
# Overpass `out meta geom`, 2027-01-02. (c) OpenStreetMap contributors, ODbL. The names of the editors are replaced.
OVERPASS_SAMPLE = {
    'version': 0.6, 'generator': 'Overpass API', 'elements': [
        {'type': 'way', 'id': 227817176, 'timestamp': '2026-12-09T10:00:00Z', 'version': 9, 'changeset': 1, 'user': 'someone', 'uid': 1,
         'geometry': [{'lat': 47.3299093, 'lon': 13.3201526}, {'lat': 47.3233329, 'lon': 13.2907161}],
         'tags': {'aerialway': 'cable_car', 'aerialway:occupancy': '145', 'name': 'G-Link Wagrain', 'start_date': '2013'}},
        {'type': 'way', 'id': 226625461, 'timestamp': '2026-12-30T10:00:00Z', 'version': 8, 'changeset': 2, 'user': 'someone', 'uid': 1,
         'geometry': [{'lat': 47.2674493, 'lon': 12.7603501}, {'lat': 47.26265, 'lon': 12.7607283}],
         'tags': {'access': 'private', 'disused:aerialway': 't-bar', 'name': 'Lechnerberg 2 (stillgelegt)', 'oneway': 'yes'}},
        {'type': 'way', 'id': 27313351, 'timestamp': '2024-11-07T10:00:00Z', 'version': 14, 'changeset': 3, 'user': 'someone', 'uid': 1,
         'geometry': [{'lat': 47.40636, 'lon': 9.9257085}, {'lat': 47.4012006, 'lon': 9.9374313}],
         'tags': {'removed:aerialway': 'chair_lift', 'was:name': 'Doppelsesselbahn Niedere'}},
        {'type': 'way', 'id': 224491888, 'timestamp': '2015-06-01T10:00:00Z', 'version': 3, 'changeset': 4, 'user': 'someone', 'uid': 1,
         'geometry': [{'lat': 47.2740442, 'lon': 13.4456418}, {'lat': 47.2732684, 'lon': 13.4463446}],
         'tags': {'aerialway:occupancy': '8', 'name': 'Weltcupexpress', 'railway': 'funicular', 'ref': '16'}},
        {'type': 'way', 'id': 5, 'timestamp': '2020-01-01T10:00:00Z', 'version': 1, 'geometry': [{'lat': 47.0, 'lon': 13.0}, {'lat': 47.0, 'lon': 13.001}],
         'tags': {'aerialway': 'station', 'building': 'yes'}},
        {'type': 'node', 'id': 6, 'lat': 47.0, 'lon': 13.0, 'tags': {'aerialway': 'pylon'}}]}
# vogis:seilbahn (Land Vorarlberg, CC BY 4.0) and Liftanlagen Land Salzburg (CC BY 4.0), 2027-01-02
VORARLBERG_SAMPLE = [
    {'type': 'Feature', 'id': 'seilbahn.23', 'geometry': {'type': 'MultiLineString', 'coordinates': [[[9.85027422, 47.44136332], [9.84977531, 47.43853245]]]},
     'properties': {'name': 'Berchtoldshöhe', 'typ': 'Schlepplift', 'subtyp': 'Schlepplift mit hoher Seilführung', 'zustand': 'außer Betrieb'}},
    {'type': 'Feature', 'id': 'seilbahn.3', 'geometry': {'type': 'MultiLineString', 'coordinates': [[[10.14594012, 47.21257311], [10.13908944, 47.22421427]]]},
     'properties': {'name': 'Schlossköpfe', 'typ': 'Seilbahn', 'subtyp': 'Doppelsessellift', 'zustand': 'in Betrieb'}},
    {'type': 'Feature', 'id': 'seilbahn.278', 'geometry': {'type': 'MultiLineString', 'coordinates': [[[9.81045154, 47.44964961], [9.80421807, 47.45057157]]]},
     'properties': {'name': 'Zoll-Bereute', 'typ': 'Materialseilbahn', 'subtyp': 'landwirtschaftliche Materialseilbahn', 'zustand': 'außer Betrieb'}},
    {'type': 'Feature', 'id': 'seilbahn.9', 'geometry': {'type': 'MultiLineString', 'coordinates': [[[9.9, 47.3], [9.91, 47.3]]]},
     'properties': {'name': 'Alt', 'typ': 'Schlepplift', 'subtyp': 'Schlepplift mit niederer Seilführung', 'zustand': '2009 in Betrieb'}}]
SALZBURG_SAMPLE = [
    {'type': 'Feature', 'id': 1, 'geometry': {'type': 'LineString', 'coordinates': [[13.652270187476201, 47.12461256248983], [13.649000237080406, 47.12829251221927]]},
     'properties': {'Name': 'Sonnenalm', 'Anlagenart': 'Sessellift (fixgeklemmt)', 'Status': 'laufend'}},
    {'type': 'Feature', 'geometry': {'type': 'LineString', 'coordinates': [[13.167290989712619, 47.232992573974904], [13.164509359109596, 47.22808197910896]]},
     'properties': {'Name': 'Sonnenbahn-Großarltal', 'Anlagenart': 'Sessellift (fixgeklemmt)', 'Status': 'ruhend'}}]


def register(xy, state, kind='big', name='R'):
    return {'name': name, 'kind': kind, 'state': state, 'state_word': state, 'source': 'salzburg', 'pts': [tuple(q) for q in ll(xy)]}


def way(id, xy, tags, edited='2026-06-01'):
    return {'id': id, 'tags': tags, 'pts': ll(xy), 'edited': edited, 'version': 1}


class Registers(unittest.TestCase):
    def test_vorarlberg_sample(self):
        r = L.register_rows(VORARLBERG_SAMPLE, 'vorarlberg', 'name', ('typ', 'subtyp'), 'zustand')
        self.assertEqual([(x['name'], x['kind'], x['state']) for x in r],
                         [('Berchtoldshöhe', 'drag', 'außer Betrieb'), ('Schlossköpfe', 'big', 'in_service'), ('Alt', 'drag', '')])      # (no goods ropeway)
        self.assertEqual(r[0]['pts'][0], (47.44136332, 9.85027422))
        self.assertEqual(r[2]['state_word'], '2009 in Betrieb')

    def test_salzburg_sample(self):
        r = L.register_rows(SALZBURG_SAMPLE, 'salzburg', 'Name', ('Anlagenart',), 'Status')
        self.assertEqual([(x['name'], x['kind'], x['state'], x['source']) for x in r],
                         [('Sonnenalm', 'big', 'in_service', 'salzburg'), ('Sonnenbahn-Großarltal', 'big', 'ruhend', 'salzburg')])

    def test_a_surveyed_line_takes_the_state_of_the_register_line_on_it(self):
        off = [surveyed('A', [(0, 0), (800, 0)]), surveyed('B', [(0, 500), (800, 500)]), surveyed('C', [(0, 900), (800, 900)], 'big', 'En service')]
        n = L.add_state(off, [register([(5, 3), (790, -4)], 'ruhend'), register([(0, 900), (800, 900)], 'ruhend'), register([(0, 300), (800, 300)], 'in_service')], M)
        self.assertEqual(n, 1)
        self.assertEqual((off[0]['state'], off[0]['state_source'], off[0]['state_name']), ('ruhend', 'salzburg', 'R'))
        self.assertEqual(off[1]['state'], '')                 # (no register line on it)
        self.assertEqual(off[2]['state'], 'En service')       # (a state the survey gave is kept)

    def test_the_register_line_of_the_same_class_and_one_that_says_nothing(self):
        off = [surveyed('A', [(0, 0), (800, 0)], 'drag')]
        L.add_state(off, [register([(0, 0), (800, 0)], 'ruhend', 'big'), register([(0, 10), (800, 10)], 'in_service', 'drag')], M)
        self.assertEqual(off[0]['state'], 'in_service')
        off = [surveyed('A', [(0, 0), (800, 0)], 'drag')]
        self.assertEqual(L.add_state(off, [register([(0, 0), (800, 0)], '', 'drag')], M), 0)
        self.assertEqual(off[0]['state'], '')

    def test_a_state_gives_austria_ranks_1_and_2(self):
        off = [surveyed('A', [(0, 0), (800, 0)], 'drag'), surveyed('B', [(0, 500), (800, 500)], 'drag'), surveyed('C', [(0, 900), (800, 900)])]
        L.add_state(off, [register([(0, 0), (800, 0)], 'ruhend', 'drag'), register([(0, 500), (800, 500)], 'in_service', 'drag'),
                          register([(0, 900), (800, 900)], 'ad Acta')], M)
        w = work([ours('a', [(0, 0), (800, 0)], 't-bar'), ours('b', [(0, 500), (800, 500)], 't-bar', 'disused')], off)
        self.assertEqual([(x['rank'], x['lift'], x['state_source']) for x in w], [(1, 'a', 'salzburg'), (2, 'b', 'salzburg')])
        self.assertEqual(w[0]['case'], 'we show it working, the survey says: ruhend')      # (and C, not in service, is not "missing")


class OsmSource(unittest.TestCase):
    def test_the_recorded_answer(self):
        ways = L.osm_ways(json.dumps(OVERPASS_SAMPLE).encode())
        self.assertEqual([w['id'] for w in ways], [227817176, 226625461, 27313351, 224491888, 5])
        self.assertEqual(sorted(ways[0]), ['edited', 'id', 'pts', 'tags', 'version'])          # (nothing of who edited it)
        self.assertEqual((ways[0]['pts'][0], ways[0]['edited'], ways[0]['version']), ([47.3299093, 13.3201526], '2026-12-09', 9))
        rows = L.osm_rows(ways)
        self.assertEqual([(r['id'], r['liftType'], r['status'], r['name']) for r in rows],
                         [('way/227817176', 'cable_car', 'operating', 'G-Link Wagrain'), ('way/226625461', 't-bar', 'disused', 'Lechnerberg 2 (stillgelegt)'),
                          ('way/27313351', 'chair_lift', 'removed', ''), ('way/224491888', 'funicular', 'operating', 'Weltcupexpress')])
        self.assertEqual(rows[0]['src'], ['osm:way/227817176'])

    def test_an_answer_cut_short_is_no_answer(self):
        self.assertIsNone(L.osm_ways(b'{"elements": [], "remark": "runtime error: Query timed out"}'))
        self.assertIsNone(L.osm_ways(b'{}'))

    def test_the_ways_osm_writes_a_lifecycle(self):
        self.assertEqual(L.osm_lift({'aerialway': 'gondola'}), ('gondola', 'operating'))
        self.assertEqual(L.osm_lift({'aerialway': 't-bar', 'disused': 'yes'}), ('t-bar', 'disused'))
        self.assertEqual(L.osm_lift({'abandoned:aerialway': 'platter'}), ('platter', 'abandoned'))
        self.assertEqual(L.osm_lift({'demolished:aerialway': 'drag_lift'}), ('drag_lift', 'removed'))
        self.assertEqual(L.osm_lift({'aerialway': 'construction', 'construction': 'chair_lift'}), ('chair_lift', 'construction'))
        self.assertEqual(L.osm_lift({'aerialway': 'proposed'}), ('yes', 'proposed'))
        self.assertEqual(L.osm_lift({'railway': 'disused', 'disused': 'funicular', 'disused:railway': 'funicular'}), ('funicular', 'disused'))
        self.assertEqual(L.osm_lift({'abandoned:railway': 'funicular'}), ('funicular', 'abandoned'))
        for not_a_lift in ({'aerialway': 'station'}, {'aerialway': 'goods'}, {'removed:aerialway': 'goods'}, {'disused:aerialway': 'station'}, {'aerialway': 'zip_line'},
                           {'railway': 'rail'}, {'railway': 'construction', 'construction': 'rail'}, {'highway': 'path'}):
            self.assertIsNone(L.osm_lift(not_a_lift), not_a_lift)

    def test_one_query_for_the_box(self):
        q = L.overpass_query(47.0, 13.0, 47.1, 13.2)
        self.assertEqual(q.count('(47.00000,13.00000,47.10000,13.20000)'), 4)
        self.assertTrue(q.startswith('[out:json]') and q.endswith('out meta geom;'))
        self.assertIn('way["aerialway"]', q); self.assertIn('razed', q); self.assertIn('funicular', q)

    def source(self, answers, **more):
        """An Overpass whose server gives the listed (status, body) answers; the clock moves only when it sleeps."""
        self.now, self.slept, self.asked = 0.0, [], []

        def post(query):
            self.asked.append(query); self.now += 1.0
            return answers.pop(0)

        def sleep(s):
            self.slept.append(s); self.now += s
        return L.Overpass(post=post, sleep=sleep, clock=lambda: self.now, **more)

    def test_at_least_five_seconds_between_calls(self):
        ok = (200, json.dumps(OVERPASS_SAMPLE).encode())
        s = self.source([ok, ok, ok])
        self.assertEqual(len(s.ask(47.0, 13.0, 47.1, 13.2)), 5)
        self.assertEqual(self.slept, [])
        s.ask(47.0, 13.0, 47.1, 13.2)
        self.assertEqual(self.slept, [L.OSM_GAP_S])           # (counted from the end of the call before)
        self.now += 60.0
        s.ask(47.0, 13.0, 47.1, 13.2)
        self.assertEqual(self.slept, [L.OSM_GAP_S])           # (long enough already)
        self.assertGreaterEqual(L.OSM_GAP_S, 5.0)
        self.assertEqual(L.Overpass(gap=1.0).gap, L.OSM_GAP_S)
        self.assertEqual(L.Overpass(gap=12.0).gap, 12.0)

    def test_two_refusals_and_no_more_calls(self):
        ok = (200, json.dumps(OVERPASS_SAMPLE).encode())
        s = self.source([(429, b''), ok, (504, b''), ok])
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertIsNone(s.ask(47.0, 13.0, 47.1, 13.2))
            self.assertIsNotNone(s.ask(47.0, 13.0, 47.1, 13.2))
            self.assertIsNone(s.ask(47.0, 13.0, 47.1, 13.2))
            self.assertIsNone(s.ask(47.0, 13.0, 47.1, 13.2))       # (stopped: the server is not asked)
        self.assertEqual((len(self.asked), s.refused, s.calls), (3, 2, 3))

    def test_without_fetch_nothing_is_asked(self):
        s = self.source([], fetch=False)
        self.assertIsNone(s.ask(47.0, 13.0, 47.1, 13.2))
        self.assertEqual(self.asked, [])

    def test_the_user_agent_names_no_one(self):
        self.assertNotIn('@', L.OSM_UA)
        self.assertRegex(L.OSM_UA, r'^[a-z-]+/[0-9.]+ \(')


class OsmSays(unittest.TestCase):
    def rows(self, *ways):
        return L.osm_rows(list(ways))

    def test_a_lift_of_ours_by_the_way_it_was_made_from(self):
        a = dict(ours('a', [(0, 0), (800, 0)], 'chair_lift'), src=['osm:way/7'])
        got = L.osm_for_lift(a, self.rows(way(7, [(0, 0), (800, 0)], {'aerialway': 'chair_lift', 'name': 'A'}), way(8, [(0, 0), (800, 0)], {'disused:aerialway': 'chair_lift'})), M)
        self.assertEqual((got['state'], got['how'], got['way'], got['moved_m'], got['edited']), ('operating', 'id', 'way/7', 0.0, '2026-06-01'))
        got = L.osm_for_lift(a, self.rows(way(7, [(0, 0), (700, 0)], {'disused:aerialway': 'chair_lift'})), M, {'way/7': 'Survey name'})
        self.assertEqual((got['state'], got['moved_m'], got['survey_today']), ('disused', 100.0, 'Survey name'))
        # the number now belongs to a lift somewhere else: it says nothing of ours
        got = L.osm_for_lift(a, self.rows(way(7, [(0, 900), (800, 900)], {'abandoned:aerialway': 'chair_lift'})), M)
        self.assertEqual((got['state'], got['how'], got['now'], got['moved_m']), ('unclear', 'id', 'abandoned', 900.0))
        self.assertEqual(L.decide(5, got), ('human', None))

    def test_a_lift_of_ours_whose_way_is_gone(self):
        a = dict(ours('a', [(0, 0), (800, 0)], 'chair_lift'), src=['osm:way/7'])
        self.assertEqual(L.osm_for_lift(a, [], M)['state'], 'gone')
        self.assertEqual(L.osm_for_lift(a, self.rows(way(9, [(0, 300), (800, 300)], {'aerialway': 'chair_lift'})), M)['state'], 'gone')
        # drawn again under another number: the two ends fit
        got = L.osm_for_lift(a, self.rows(way(9, [(10, 5), (790, 0)], {'aerialway': 'gondola'}), way(10, [(0, 0), (800, 0)], {'abandoned:aerialway': 'chair_lift'})), M)
        self.assertEqual((got['state'], got['how'], got['way']), ('operating', 'place', 'way/9'))
        # cut in two ways: they run along our whole line
        got = L.osm_for_lift(a, self.rows(way(11, [(0, 0), (300, 0)], {'aerialway': 'chair_lift'}), way(12, [(300, 0), (800, 0)], {'aerialway': 'chair_lift'})), M)
        self.assertEqual((got['state'], got['how']), ('operating', 'along'))
        got = L.osm_for_lift(a, self.rows(way(11, [(0, 0), (300, 0)], {'razed:aerialway': 'chair_lift'}), way(12, [(300, 0), (800, 0)], {'disused:aerialway': 'chair_lift'})), M)
        self.assertEqual(got['state'], 'unclear')

    def says(self, o, off, ways, our_src=(), elsewhere=None):
        rows = self.rows(*ways)
        return L.osm_for_survey(o, rows, L.compare(rows, off, M)[0], M, our_src, elsewhere)

    def test_a_surveyed_line_osm_has_too(self):
        off = [surveyed('S', [(0, 0), (800, 0)]), surveyed('T', [(0, 500), (800, 500)])]
        w = [way(7, [(5, 0), (795, 3)], {'aerialway': 'gondola', 'name': 'New'}), way(8, [(0, 0), (800, 0)], {'removed:aerialway': 'chair_lift'})]
        got = self.says(off[0], off, w)
        self.assertEqual((got['state'], got['how'], got['ways'], got['name'], got['on_our_map']), ('operating', 'match', ['way/7'], 'New', False))
        self.assertTrue(self.says(off[0], off, w, our_src={'osm:way/7'})['on_our_map'])
        self.assertEqual(self.says(off[0], off, w, elsewhere={'osm:way/7': 'other'})['on_other_site'], 'other')
        self.assertEqual(self.says(off[0], off, w[1:])['state'], 'removed')
        self.assertEqual(self.says(off[1], off, w), {'state': 'gone', 'how': None, 'ways': []})

    def test_a_surveyed_line_osm_draws_otherwise(self):
        off = [surveyed('S', [(0, 0), (2000, 0)])]
        got = self.says(off[0], off, [way(7, [(0, 20), (1200, 20)], {'aerialway': 'gondola', 'name': 'Half'})], our_src={'osm:way/7'})
        self.assertEqual((got['state'], got['how'], got['ways'], got['on_our_map']), ('unclear', 'along', ['way/7'], True))

    def test_a_lift_the_survey_drew_twice(self):
        off = [surveyed('S', [(0, 0), (1000, 0)]), surveyed('S again', [(0, 10), (600, 10)])]
        w = [way(7, [(0, 0), (1000, 0)], {'aerialway': 'gondola'})]
        self.assertEqual(self.says(off[0], off, w)['state'], 'operating')
        got = self.says(off[1], off, w)
        self.assertEqual((got['state'], got['ways']), ('double', ['way/7']))
        self.assertEqual(L.decide(3, got), ('drop', None))
        # a short lift beside a long surveyed line does not make the long one a double
        off = [surveyed('Long', [(0, 0), (2000, 0)]), surveyed('Short', [(0, 20), (300, 20)], 'drag')]
        got = self.says(off[0], off, [way(8, [(0, 20), (300, 20)], {'aerialway': 't-bar'})])
        self.assertEqual(got['state'], 'unclear')

    def test_the_classes(self):
        d = L.decide
        self.assertEqual(d(1, None), ('no_osm', None))
        self.assertEqual(d(3, {'state': 'unclear'}), ('human', None))
        # we show it working; the survey says it is not in service, or does not have it
        for rank in (1, 5):
            self.assertEqual(d(rank, {'state': 'operating'}), ('drop', None))
            self.assertEqual(d(rank, {'state': 'disused'}), ('fix', 'set_status:disused'))
            self.assertEqual(d(rank, {'state': 'construction'}), ('fix', 'set_status:construction'))
            self.assertEqual(d(rank, {'state': 'gone'}), ('fix', 'remove'))
            self.assertEqual(d(rank, {'state': 'removed'}), ('fix', 'remove'))
        self.assertEqual(d(1, {'state': 'operating'}, old=True), ('human', None))
        self.assertEqual(d(5, {'state': 'operating'}, old=True), ('drop', None))
        self.assertEqual(d(5, {'state': 'operating', 'survey_today': 'X', 'moved_m': 120.0}), ('fix', 'redraw_from_osm'))
        self.assertEqual(d(5, {'state': 'operating', 'survey_today': 'X', 'moved_m': 3.0}), ('drop', None))
        # we show it closed; the survey says in service
        self.assertEqual(d(2, {'state': 'operating'}), ('fix', 'set_status:operating'))
        self.assertEqual(d(2, {'state': 'abandoned'}), ('drop', None))
        self.assertEqual(d(2, {'state': 'gone'}), ('human', None))
        self.assertEqual(d(2, {'state': 'proposed'}), ('human', None))
        # the survey has a lift our map lacks
        for rank in (3, 6):
            self.assertEqual(d(rank, {'state': 'operating'}), ('fix', 'add_lift'))
            self.assertEqual(d(rank, {'state': 'gone'}), ('drop', None))
            self.assertEqual(d(rank, {'state': 'removed'}), ('drop', None))
            self.assertEqual(d(rank, {'state': 'operating', 'on_our_map': True}), ('human', None))
            self.assertEqual(d(rank, {'state': 'operating', 'on_other_site': 'x'}), ('drop', None))
            self.assertEqual(d(rank, {'state': 'disused'}), ('fix', 'add_lift:disused'))
            self.assertEqual(d(rank, {'state': 'disused'}, survey_in_service=True), ('human', None))
            self.assertEqual(d(rank, {'state': 'construction'}), ('human', None))

    def test_every_action_and_class_has_hebrew(self):
        for a in ('add_lift', 'add_lift:disused', 'add_lift:abandoned', 'remove', 'redraw_from_osm', 'set_status:operating', 'set_status:disused',
                  'set_status:abandoned', 'set_status:construction', 'set_status:proposed'):
            self.assertIn(a, L.ACTION_HE)
        self.assertEqual(sorted(L.CLASS_HE), ['drop', 'fix', 'human', 'no_osm'])
        for r in L.THIRD_RANKS:
            self.assertIn(r, L.RANK_HE)

    def test_stale(self):
        self.assertFalse(L.stale('2026-03-01', '2027-01-02'))
        self.assertTrue(L.stale('2024-12-31', '2027-01-02'))
        self.assertFalse(L.stale('2025-01-02', '2027-01-02'))
        self.assertTrue(L.stale('2026-03-01', '2027-01-02', '2026-06-01'))       # (edited before the survey confirmed its line)
        self.assertFalse(L.stale('', '2027-01-02'))
        self.assertFalse(L.stale(None, None))


class Third(unittest.TestCase):
    """The whole mode on a small site in a temporary folder: the report's work list in, the decision list out."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.keep = (L.SRC, L.CACHE, L.AIR)
        L.SRC, L.AIR = os.path.join(self.dir, 'src'), os.path.join(self.dir, 'air')
        L.CACHE = os.path.join(L.AIR, 'official')
        for d in (L.SRC, os.path.join(L.CACHE, 'FR'), os.path.join(self.dir, 'rep')):
            os.makedirs(d)

    def tearDown(self):
        L.SRC, L.CACHE, L.AIR = self.keep
        shutil.rmtree(self.dir, ignore_errors=True)

    def put(self, *path, doc):
        with open(os.path.join(self.dir, *path), 'w', encoding='utf-8') as f:
            json.dump(doc, f)

    def test_the_decision_list(self):
        lifts = [dict(ours('a', [(0, 0), (800, 0)], 'chair_lift'), src=['osm:way/1']),                 # the survey: destroyed; OSM: disused
                 dict(ours('b', [(0, 500), (800, 500)], 'chair_lift'), src=['osm:way/2']),             # unknown to the survey; OSM: still there
                 dict(ours('c', [(0, 900), (800, 900)], 'chair_lift'), src=['osm:way/3']),             # unknown to the survey; gone from OSM
                 dict(ours('d', [(0, 1300), (800, 1300)], 't-bar'), src=['osm:way/5'])]                # the survey: not run; OSM: working, last edited long ago
        off = [surveyed('A', [(0, 0), (800, 0)], 'Télésiège', 'Détruit'), surveyed('N', [(0, -300), (800, -300)], 'Télésiège', 'En service'),
               surveyed('O', [(0, 1600), (800, 1600)], 'Télésiège', 'En service'), surveyed('D', [(0, 1300), (800, 1300)], 'Téléski', 'Non exploité')]
        ways = [way(1, [(0, 0), (800, 0)], {'disused:aerialway': 'chair_lift'}), way(2, [(0, 500), (800, 500)], {'aerialway': 'chair_lift'}),
                way(4, [(0, -300), (800, -300)], {'aerialway': 'gondola', 'name': 'New one'}), way(5, [(0, 1300), (800, 1300)], {'aerialway': 't-bar'}, '2019-05-05')]
        box = [-0.02, -0.01, 0.02, 0.02]
        self.put('src', 's.skimap.json', doc={'bbox': box, 'lifts': lifts, 'runs': []})
        self.put('src', 't.skimap.json', doc={'bbox': box, 'lifts': [], 'runs': []})
        self.put('air', 'official', 'FR', 's.json', doc=off)
        rows, missing = L.compare(lifts, off, L.metres(0.0))
        wl = L.work_of({'rows': rows, 'survey_missing_from_ours': missing}, 's', 'Site')
        self.assertEqual(sorted(w['rank'] for w in wl), [1, 1, 3, 3, 5, 5])
        self.put('rep', 'worklist.json', doc=wl + [{'site': 't', 'site_name': 'Other', 'rank': 5, 'lift': 'x', 'name': 'X', 'ends': [[0, 0], [0, 0.01]]},
                                                   {'site': 's', 'site_name': 'Site', 'rank': 4, 'lift': 'a', 'name': 'a'}])
        asked = []

        def post(query):
            asked.append(query)
            if len(asked) == 1:
                return 200, json.dumps({'elements': [{'type': 'way', 'id': w['id'], 'timestamp': w['edited'] + 'T00:00:00Z', 'version': 1, 'user': 'someone', 'tags': w['tags'],
                                                      'geometry': [{'lat': q[0], 'lon': q[1]} for q in w['pts']]} for w in ways]}).encode()
            return 429, b''
        out = os.path.join(self.dir, 'decisions')
        with contextlib.redirect_stdout(io.StringIO()):
            doc = L.third_osm(os.path.join(self.dir, 'rep'), 'FR', out, [1, 2, 3, 5], True, source=L.Overpass(post=post, sleep=lambda s: None))
        got = {d.get('lift') or d['survey']: (d['decision'], d['action']) for d in doc['decisions']}
        self.assertEqual(got, {'a': ('fix', 'set_status:disused'), 'b': ('drop', None), 'c': ('fix', 'remove'), 'd': ('human', None), 'N': ('fix', 'add_lift'),
                               'O': ('drop', None), 'x': ('no_osm', None)})
        self.assertEqual(doc['counts'], {'fix': {'1': 1, '3': 1, '5': 1}, 'human': {'1': 1}, 'drop': {'3': 1, '5': 1}, 'no_osm': {'5': 1}})
        self.assertEqual((doc['cases'], doc['sites'], doc['sites_without_osm'], doc['other_ranks']), (7, 2, 1, {'4': 1}))
        self.assertEqual(len(asked), 2)                       # one query a site
        kept = L.read_json(L.AIR, 'osm', 'FR', 's.json')
        self.assertEqual(len(kept['ways']), 4); self.assertNotIn('someone', json.dumps(kept))
        self.assertFalse(os.path.exists(os.path.join(L.AIR, 'osm', 'FR', 't.json')))
        self.assertEqual(L.read_json(out, 'FR.json')['counts'], doc['counts'])
        with open(os.path.join(out, 'FR.md'), encoding='utf-8') as f:
            md = f.read()
        self.assertIn('להוסיף רכבל', md); self.assertIn('New one', md); self.assertIn('עריכה ישנה', md)
        # a second run asks only for the site that is not in the cache
        with contextlib.redirect_stdout(io.StringIO()):
            L.third_osm(os.path.join(self.dir, 'rep'), 'FR', out, [1, 2, 3, 5], False)
        self.assertEqual(len(asked), 2)


if __name__ == '__main__':
    unittest.main()
