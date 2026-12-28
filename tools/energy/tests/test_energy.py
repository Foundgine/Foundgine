import os, sys, unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import energy_report as r


def flat(watts, t0=1000.0, t1=1100.0, step=0.5):
    n = int((t1 - t0) / step)
    return [
        (t0 + i * step, {"cpu": watts * 0.5, "gpu": watts * 0.5}) for i in range(n + 1)
    ]


class EnergyTests(unittest.TestCase):
    def test_constant_power_integrates_exactly(self):
        self.assertAlmostEqual(
            r.energy_joules(flat(100), 1010.25, 1020.75), 100 * 10.5, places=6
        )

    def test_ramp_integrates_to_the_trapezoid(self):
        samples = [(1000 + i, {"x": 10.0 * i}) for i in range(11)]
        self.assertAlmostEqual(r.energy_joules(samples, 1000, 1010), 500.0, places=6)

    def test_idle_is_subtracted_and_arms_compare(self):
        samples = (
            flat(50, 1000, 1010) + flat(150, 1010.5, 1030) + flat(50, 1030.5, 1040)
        )
        marks = [
            {"phase": "idle", "startUtc": 1000, "endUtc": 1009},
            {
                "arm": "a",
                "scenario": "s",
                "run": 1,
                "startUtc": 1011,
                "endUtc": 1016,
                "correct": True,
                "totalTokens": 1000,
            },
            {
                "arm": "b",
                "scenario": "s",
                "run": 1,
                "startUtc": 1016,
                "endUtc": 1026,
                "correct": False,
                "totalTokens": 3000,
            },
        ]
        rep = r.build_report(samples, marks)
        self.assertAlmostEqual(rep["idleWatts"], 50)
        self.assertAlmostEqual(rep["arms"]["a"]["activeJoules"], 100 * 5, places=3)
        self.assertAlmostEqual(rep["arms"]["b"]["activeJoules"], 100 * 10, places=3)
        self.assertIsNone(rep["arms"]["b"]["joulesPerCorrect"])
        self.assertAlmostEqual(
            rep["arms"]["a"]["joulesPer1kTokens"], 150 * 5 / 1000 * 1000, places=3
        )

    def test_runs_without_samples_are_reported_not_guessed(self):
        rep = r.build_report(
            flat(100, 1000, 1010),
            [{"arm": "a", "scenario": "s", "run": 1, "startUtc": 2000, "endUtc": 2005}],
        )
        self.assertEqual(rep["runs"], [])
        self.assertEqual(len(rep["skipped"]), 1)

    def test_iso_timestamps(self):
        self.assertEqual(r.parse_time("1970-01-01T00:00:10Z"), 10.0)


if __name__ == "__main__":
    unittest.main()
