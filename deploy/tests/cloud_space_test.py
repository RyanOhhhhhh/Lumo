import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import cloud_space as space
import cloud_whole as whole


class SpaceTest(unittest.TestCase):
    def test_cache(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)/"photo"
            p.write_bytes(b"old")
            paths = {"media/photo":p,"db":p}
            data = {"objects":{}}
            first = whole.media_hashes(paths,data,1)
            data["objects"][first["media/photo"]] = []
            with patch.object(whole,"sha",wraps=whole.sha) as digest:
                whole.media_hashes(paths,data,2)
                self.assertEqual(digest.call_count,1)
                whole.media_hashes(paths,data,1+7*86400)
                self.assertEqual(digest.call_count,3)
                p.write_bytes(b"changed")
                self.assertNotEqual(first["media/photo"],whole.media_hashes(paths,data,2+7*86400)["media/photo"])

    def test_cleanup(self):
        pack,old = [c*32+".age" for c in "ab"]
        snap,expired = [c*32+".snapshot.age" for c in "cd"]
        def item(name):
            return dict(file=name,bytes=2,sha256="a"*64,sent=True)
        data = dict(history=[dict(item(snap),refs=[pack])],packs={pack:item(pack)})
        sizes = dict.fromkeys([pack,old,snap,expired],2)
        space.track(data,[dict(item(expired),refs=[old,pack]),item(old)],sizes,1)
        now = 1+space.GRACE
        self.assertFalse(space.plan(data,sizes,now-1)[1])
        self.assertTrue(space.plan(data,dict(sizes,unknown=2),now)[0]["blocked"])
        self.assertTrue(space.plan(data,{**sizes,pack:3},now)[0]["blocked"])
        data["cloud_retired"][expired]["at"] = 2
        self.assertFalse(space.plan(data,sizes,now)[1])
        auth = dict(app="test",token="fake")
        rows = {k:dict(path="/apps/test/"+k,size=2,fs_id=i) for i,k in enumerate(sizes)}
        remote = rows.copy()
        def delete(api,params,body):
            path, = json.loads(body["filelist"])
            del rows[path.split("/")[-1]]
            return dict(info=[dict(errno=0)])
        with patch.object(space,"call",side_effect=delete) as call:
            with self.assertRaises(ValueError):
                space.prune(data,remote,auth,now+1,Mock(side_effect=ValueError),lambda _:rows)
            call.assert_not_called()
            self.assertEqual(space.prune(data,remote,auth,now+1,Mock(),lambda _:rows),2)
            self.assertIn(expired,call.call_args_list[0].args[2]["filelist"])
            self.assertEqual(set(rows),{snap,pack})


if __name__=="__main__":
    unittest.main()
