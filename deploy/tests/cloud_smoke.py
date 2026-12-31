"""Offline fixture test: python cloud_smoke.py AGE AGE-KEYGEN (age 1.4)."""
import sqlite3
import subprocess
import sys
import tempfile
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from cloud_backup import seal, verify

age, keygen = sys.argv[1:]
with tempfile.TemporaryDirectory() as tmp:
    home = Path(tmp).resolve()
    key, pub = home/"key", home/"recipient"
    subprocess.run([keygen,"-pq=false","-o",key],check=True,stderr=subprocess.DEVNULL)
    subprocess.run([keygen,"-y","-o",pub,key],check=True)
    media = home/"media"
    media.mkdir()
    for k in ("orig.jpg","display.jpg","thumb.jpg","avatar.png"):
        (media/k).write_bytes(b"fixture-only")
    (home/".env").write_text("not-for-upload")
    db = sqlite3.connect(home/"liuguang.db")
    db.executescript("""
      pragma journal_mode=wal;
      create table users(avatar_key text);
      insert into users values('avatar.png');
      create table media(original_key text,display_key text,thumb_key text,byte_size integer);
      insert into media values('orig.jpg','display.jpg','thumb.jpg',12);
      create table entries(secret text);
      insert into entries values('fixture-only');
      create table reports(id);create table report_runs(id);create table site_policy(id);create table album_members(id);
    """)
    from cloud_backup import inventory
    assert "letter_vaults" not in inventory(db)[1]
    db.execute("create table letter_vaults(user_id integer primary key,revision text,archive text)")
    db.execute("insert into letter_vaults values(1,'rev','fixture-ciphertext')")
    db.commit()
    assert inventory(db)[1]["letter_vaults"] == 1
    db.execute("create table unexpected(id)")
    try:
        inventory(db)
    except ValueError:
        pass
    else:
        raise AssertionError("unknown tables must require review")
    db.execute("drop table unexpected")
    out = home/"out"
    from cloud_delta import build, sync
    from cloud_restore import read, restore
    delta = home/"delta"
    def capture():
        return build(home,delta,pub,age,home)
    first = capture()
    assert len(first["objects"])==2 and first==capture()
    sent = []
    def fail(path,item):
        if sent:
            raise OSError()
        sent.append(path)
    try:
        sync(delta,first,fail)
    except OSError:
        pass
    sync(delta,capture(),lambda p,i:sent.append(p))
    assert len(set(sent))==len(sent)==3
    db.execute("update entries set secret='changed'")
    db.commit()
    second = capture()
    assert len(second["objects"])==3
    db.execute("delete from media")
    db.commit()
    third = capture()
    assert len(third["history"])==3
    old = read(age,key,sent[-1])
    from cloud_pack import plan
    import shutil
    remote = home/"remote"
    remote.mkdir()
    for pack_info in plan(delta,third):
        shutil.copy(delta/pack_info["file"],remote)
    shutil.copy(sent[-1],remote)
    assert restore(age,key,read(age,key,remote/sent[-1].name),home/"packed")["media"]==1
    assert restore(age,key,old,home/"old")["media"]==1
    assert (home/"old/media/orig.jpg").read_bytes()==b"fixture-only"
    sync(delta,third,lambda p,i:sent.append(p))
    assert len(third["history"])==1
    assert restore(age,key,read(age,key,sent[-1]),home/"new")["media"]==0
    db.execute("insert into media values('orig.jpg','display.jpg','thumb.jpg',12)")
    db.execute("update entries set secret='fixture-only'")
    db.commit()
    print("PASS delta, retry, retention, old and new restore")
    import cloud_whole as w
    whole = home/"whole"
    def run_whole():
        return w.build(home,whole,pub,age,home,budget=2048)
    v = run_whole()
    assert v==run_whole()
    v["verified_originals"] = v.pop("candidate_originals")
    from cloud_backup import atomic
    atomic(whole/"index.json",v)
    (media/"orig.jpg").write_bytes(b"altered-data")
    try:
        run_whole()
    except ValueError as e:
        assert "digest mismatch" in str(e)
    else:
        raise AssertionError("same-length corruption accepted")
    (media/"orig.jpg").write_bytes(b"fixture-only")
    snap = read(age,key,whole/v["history"][-1]["file"])
    from cloud_restore import preflight, scan
    from unittest.mock import patch
    preflight(snap,home)
    with patch("cloud_restore.shutil.disk_usage") as usage:
        usage.return_value.free = 0
        try:
            preflight(snap,home)
            raise AssertionError("full disk accepted")
        except OSError as exc:
            assert "MiB" in str(exc)
    missing = {part[0] for parts in snap["objects"].values() for part in parts}
    try:
        preflight(dict(snap,_source=str(home/"not-downloaded")),home)
        raise AssertionError("missing packages accepted")
    except FileNotFoundError as exc:
        assert all(name in str(exc) for name in missing)
    (whole/"damaged.snapshot.age").write_bytes(b"broken")
    versions, failed = scan(age,key,whole)
    assert failed == 1 and versions[0]["time"] == snap["time"]
    assert restore(age,key,snap,home/"whole-out")["media"]==1
    media_ids = snap["objects"][snap["files"]["media/orig.jpg"]]
    assert len(media_ids)==1 and len(snap["objects"][snap["files"]["db/liuguang.db"]])>1
    db.execute("update entries set secret='test2'")
    db.commit()
    v2 = run_whole()
    assert v2["objects"][snap["files"]["media/orig.jpg"]]==media_ids
    db.execute("update entries set secret='fixture-only'")
    db.commit()
    print("PASS whole archive, split database, media reuse")
    pack,counts = seal(home,pub,age,out,home)
    decrypted = subprocess.run([age,"-d","-i",key,pack],stdout=subprocess.PIPE,check=True)
    import io
    assert verify(io.BytesIO(decrypted.stdout)) == (counts,4)
    db.close()
    (media/"orig.jpg").unlink()
    try:
        seal(home,pub,age,out,home)
        raise AssertionError("missing original accepted")
    except FileNotFoundError:
        pass
    assert list(out.iterdir()) == [pack]
    pack.write_bytes(pack.read_bytes()[:-3])
    assert subprocess.run([age,"-d","-i",key,pack],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode != 0
    print("PASS: WAL snapshot, encrypted roundtrip, allowlist, missing file, damaged ciphertext")
