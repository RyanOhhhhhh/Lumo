from pathlib import Path
import runpy
import unittest

latest_sync = runpy.run_path(str(Path(__file__).resolve().parents[1] / "ops-check.py"))["latest_sync"]


class OpsTest(unittest.TestCase):
    def test_sync_and_dry_run(self):
        lines = [
            "2026-12-15 01:00:00  === 开始（模式 sync）===",
            "2026-12-15 01:00:01  === 完成 ===",
            "2026-12-16 01:00:00  === 开始（模式 dry-run）===",
            "2026-12-16 01:00:01  === 完成（dry-run）===",
        ]
        stamp = latest_sync(lines[:2])[0]
        self.assertIsNotNone(stamp)
        self.assertEqual(latest_sync(lines)[0], stamp)
        self.assertEqual(latest_sync(lines + ["=== 开始（模式 sync）===", "失败：挂载失败"])[:2],
                         (stamp, "failed"))

    def test_warning_and_new_format(self):
        lines = ["=== 开始（模式 sync）===", "超出安全阈值", "2026-12-15 01:00:01  === 完成（sync）==="]
        self.assertEqual(latest_sync(lines)[1:], ("done", True))
        self.assertEqual(latest_sync(lines + [lines[0], lines[2]])[1:], ("done", False))
