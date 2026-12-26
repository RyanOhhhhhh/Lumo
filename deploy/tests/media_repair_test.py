"""Run with backend Python. Uses temporary photos and tar files only."""
import hashlib
import io
from pathlib import Path
import sys
import tempfile
import tarfile
import unittest
from PIL import Image

repo = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(repo/"backend"),str(repo/"deploy")]
from media_worker import fix
from media_repair import verified_sources, wait_for_mount


class RepairTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name).resolve()
        (self.root/"1").mkdir()
        self.keys = ["1/"+c*32+".jpg" for c in "abc"]
        self.orig,self.large,self.thumb = [self.root/k for k in self.keys]
        buf = io.BytesIO()
        Image.new("RGB",(1200,800),"blue").save(buf,"JPEG")
        self.body = buf.getvalue()+b"motion-video-tail"
        self.digest = hashlib.sha256(self.body).hexdigest()
        self.row = (1,1,*self.keys,len(self.body))
        self.orig.write_bytes(self.body)

    def repair(self,apply=True,current=lambda: True,source=None):
        return fix(self.root,self.row,self.digest,apply,current,480,2560,source)

    def test_rebuild_and_repeat(self):
        self.thumb.write_bytes(b"not a jpeg")
        self.assertEqual(self.repair(False),(0,0,1))
        self.assertFalse(self.large.exists())
        self.assertEqual(self.repair(),(0,2,0))
        self.assertEqual(self.repair(),(0,0,0))
        self.assertEqual(self.orig.read_bytes(),self.body)
        with Image.open(self.thumb) as img:
            self.assertEqual(img.size,(480,320))

    def test_no_clobber_and_changed_source(self):
        self.orig.write_bytes(self.body[:-1]+b"x")
        self.assertEqual(self.repair(),(0,0,1))
        with self.assertRaises(ValueError):
            self.repair(source=self.body)
        self.assertTrue(self.orig.read_bytes().endswith(b"x"))
        self.orig.write_bytes(self.body)
        with self.assertRaises(ValueError):
            self.repair(current=lambda:False)
        self.assertFalse(self.large.exists())

    def test_snapshot_and_mounted_source(self):
        key = self.keys[0]
        want = {key:(len(self.body),self.digest)}
        archive = self.root/"backup.tar.gz"
        with tarfile.open(archive,"w:gz") as tar:
            tar.add(self.orig,"./media/"+key)
        self.orig.unlink()
        with self.assertRaises(ValueError):
            self.repair(source=b"x"*len(self.body))
        self.assertFalse(self.orig.exists())
        self.assertEqual(list(verified_sources(want,[archive])),[(key,self.body)])
        self.assertEqual(self.repair(source=self.body),(1,2,0))
        self.assertEqual(list(verified_sources(want,[],self.root)),[(key,self.body)])
        self.assertEqual(list(verified_sources({key:(len(self.body),"invalid")},[archive])),[])

    def test_mount_window(self):
        from unittest.mock import Mock
        mount = Mock()
        mount.is_mount.side_effect = [False,True]
        self.assertTrue(wait_for_mount(mount,2,sleep=lambda _:None))
        mount.is_mount.side_effect = [False]
        self.assertFalse(wait_for_mount(mount,0))

    def test_bad_reference(self):
        self.row = (1,1,self.keys[0],"../escape.jpg",self.keys[2],len(self.body))
        with self.assertRaises(ValueError):
            self.repair()


if __name__=="__main__":
    unittest.main()
