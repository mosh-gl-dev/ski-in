"""Tests of lifts_vs_official.py: the chaining rule, the matching and the ranks of the work list. No network, no files.

  python -I -X utf8 v2/tools/test_lifts_vs_official.py
"""
import os, sys, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lifts_vs_official as L

M = L.metres(0.0)


def ll(xy):
    """Metres (x east, y north) as the [lat, lon] that M turns back into them."""
    return [[y / 111200.0, x / 111320.0] for x, y in xy]


def ours(id, xy, kind='gondola', status='operating'):
    return {'id': id, 'name': id, 'geom': 'LineString', 'liftType': kind, 'status': status, 'src': [], 'll': ll(xy)}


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
        self.assertEqual(u[2]['joints'], [(1005, 0)])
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
        self.assertEqual((rows['one']['end_a_m'], rows['one']['end_b_m']), (0.0, None))      # (their middle stations are elsewhere)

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


if __name__ == '__main__':
    unittest.main()
