"""Synthetic parsing tests; do not require a connected Android device."""
import importlib.util
import pathlib
import unittest

spec = importlib.util.spec_from_file_location("tv_metrics", pathlib.Path(__file__).parents[1] / "cinema-tv-metrics.py")
metrics = importlib.util.module_from_spec(spec)
spec.loader.exec_module(metrics)


class TvMetricsTest(unittest.TestCase):
    def test_multiple_plasma_processes_and_no_other_packages(self):
        text = """** MEMINFO in pid 1 [app.plasmatv.cinema] **
            TOTAL PSS: 100000 TOTAL RSS: 200000
            ** MEMINFO in pid 2 [app.plasmatv.cinema:engine] **
            TOTAL 45000 2000 0 0
            ** MEMINFO in pid 3 [com.example.other] **
            TOTAL PSS: 7777
            """
        self.assertEqual(metrics.parse_pss(text), {
            "app.plasmatv.cinema": 100000, "app.plasmatv.cinema:engine": 45000
        })

    def test_missing_process_is_not_zero(self):
        self.assertEqual(metrics.parse_pss("No process found for: app.plasmatv.cinema"), {})

    def test_device_version_and_ram(self):
        self.assertEqual(metrics.parse_device("MemTotal: 1048576 kB\n", "    versionName=2.0.17\n    versionCode=17 minSdk=28",
                                              "arm64-v8a\n"), (1048576, "2.0.17", 17, "arm64-v8a"))
        with self.assertRaises(RuntimeError):
            metrics.parse_device("", "Unable to find package", "")
