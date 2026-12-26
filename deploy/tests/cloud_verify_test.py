import hashlib
from pathlib import Path
import sys
import unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from cloud_verify import verify_chunks, checked_url, IntegrityError


class VerificationTest(unittest.TestCase):
    def test_corruption(self):
        item = dict(bytes=6,sha256=hashlib.sha256(b"abcdef").hexdigest())
        verify_chunks(item,[b"ab",b"cdef"])
        for body in (b"abcdeg",b"abcde",b"abcdefg",b""):
            with self.assertRaises(IntegrityError):
                verify_chunks(item,[body])

    def test_hosts(self):
        self.assertEqual(checked_url("http://pan.baidu.com/a"),"https://pan.baidu.com/a")
        for url in ("https://pan.baidu.com.invalid/a","https://user@pan.baidu.com/a",
                    "https://127.0.0.1/","file:///tmp/file"):
            with self.assertRaises(ValueError):
                checked_url(url)


if __name__=="__main__":
    unittest.main()
