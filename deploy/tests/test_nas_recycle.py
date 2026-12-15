"""只在临时目录运行生产脚本的回收部分，不挂载 NAS。"""

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "nas-sync.sh"
PROGRAM = SCRIPT.read_text(encoding="utf-8").split("<<'PY_RECYCLE'", 1)[1].split(
    "\n", 1
)[1].split("\nPY_RECYCLE", 1)[0]


class RecycleTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.photos = self.root / "照片"
        self.bin = self.root / "留光回收站"
        self.live = self.photo(1)
        self.listing = self.root / "list"
        self.listing.write_text(self.live.relative_to(self.photos).as_posix() + "\n")

    def photo(self, user):
        path = self.photos / str(user) / ("a" * 32 + ".jpg")
        path.parent.mkdir(parents=True)
        path.write_bytes(b"original")
        return path

    def sync(self, mode="sync", success=True):
        result = subprocess.run(
            [sys.executable, "-X", "utf8", "-c", PROGRAM, str(self.root), "照片",
             str(self.listing), mode, "20", "0.2", "0"],
            capture_output=True,
        )
        self.assertEqual(result.returncode == 0, success, result.stderr)

    def test_same_name_different_users_and_expiry(self):
        old = self.photo(2)
        os.utime(old, (1000000000, 1000000000))
        other = old.with_name("family.jpg")
        other.write_bytes(b"other")
        self.sync("dry-run")
        self.assertFalse(self.bin.exists())
        self.assertTrue(old.exists())
        self.sync()
        self.assertEqual(self.live.read_bytes(), b"original")
        self.assertEqual(other.read_bytes(), b"other")
        self.assertFalse(old.exists())
        batch, = self.bin.iterdir()
        key = old.relative_to(self.photos)
        self.sync()
        self.assertEqual((batch / key).read_bytes(), b"original")
        past = self.bin / (str(int(time.time()) - 31 * 86400) + "-" + "b" * 32)
        batch.rename(past)
        foreign = past / "2" / ("f" * 32 + ".jpg")
        foreign.write_bytes(b"foreign")
        self.sync("dry-run")
        self.assertTrue((past / key).exists())
        self.sync()
        self.assertFalse((past / key).exists())
        self.assertEqual(foreign.read_bytes(), b"foreign")

    def test_missing_photos_and_invalid_lists_stop_cleanup(self):
        old = self.photo(2)
        for listing in ("", "../other", "7/" + "f" * 32 + ".jpg"):
            self.listing.write_text(listing)
            self.sync(success=False)
            self.assertTrue(old.exists())
            self.assertFalse(self.bin.exists())

    def test_threshold(self):
        originals = [self.photo(n) for n in range(2, 23)]
        self.sync()
        self.assertTrue(all(path.exists() for path in originals))
        self.assertFalse(self.bin.exists())

    def test_restored_picture_is_kept_in_old_batch(self):
        picture = self.photo(2)
        self.sync()
        batch, = self.bin.iterdir()
        past = self.bin / (str(int(time.time()) - 31 * 86400) + "-" + "c" * 32)
        batch.rename(past)
        picture.write_bytes(b"restored")
        key = picture.relative_to(self.photos)
        self.listing.write_text(self.listing.read_text() + key.as_posix() + "\n")
        self.sync()
        self.assertEqual((past / key).read_bytes(), b"original")
        self.assertEqual(picture.read_bytes(), b"restored")

    @unittest.skipIf(os.name == "nt", "在 Linux CI 检查符号链接")
    def test_no_symlink_traversal(self):
        outside = self.root / "outside"
        outside.mkdir()
        file = outside / self.live.name
        file.write_bytes(b"other")
        (self.photos / "7").symlink_to(outside, target_is_directory=True)
        self.sync()
        self.assertTrue(file.exists())
        self.bin.symlink_to(outside, target_is_directory=True)
        self.sync(success=False)
        self.assertTrue(file.exists())
