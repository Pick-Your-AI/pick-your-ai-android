import copy
import unittest

from scripts.compare_performance_samples import compare


def packet():
    group = dict(journey="fictional cold start", dataset="fictional-v1", device="fictional",
                 os_build="fictional", configuration="fictional", mode="cold", unit="ms",
                 samples=list(range(30)))
    return dict(baseline=group, candidate=copy.deepcopy(group), max_p95_increase=2)


class ComparisonTests(unittest.TestCase):
    def test_nearest_rank_and_boundary(self):
        p = packet()
        p['candidate']['samples'] = [x + 2 for x in range(30)]
        self.assertEqual(compare(p)['baseline_p95'], '28')
        self.assertFalse(compare(p)['regression'])
        p['candidate']['samples'] = [x + 3 for x in range(30)]
        self.assertTrue(compare(p)['regression'])

    def test_identity_mismatch_rejected(self):
        for field in ('journey', 'dataset', 'device', 'os_build', 'configuration', 'mode', 'unit'):
            p = packet()
            p['candidate'][field] = 'different'
            with self.subTest(field=field), self.assertRaises(ValueError):
                compare(p)

    def test_invalid_samples_and_threshold(self):
        for value in (True, -1, float('nan'), float('inf'), '1', 1e13, 0.0000001):
            p = packet()
            p['candidate']['samples'][0] = value
            with self.subTest(value=value), self.assertRaises(ValueError):
                compare(p)
            p = packet()
            p['max_p95_increase'] = value
            with self.assertRaises(ValueError):
                compare(p)
        p = packet()
        p['candidate']['samples'].pop()
        with self.assertRaises(ValueError):
            compare(p)

    def test_tail_is_not_hidden_by_median(self):
        p = packet()
        p['candidate']['samples'][-2:] = [100, 101]
        self.assertTrue(compare(p)['regression'])


if __name__ == '__main__':
    unittest.main()
