"""Standalone N100 task. Only a verified age envelope may enter the cloud outbox."""
import hashlib
import json
import os
import shutil
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path.home() / ".local/share/lumo-cloud"
CONFIG = Path.home() / ".config/lumo-cloud"
STATE = Path("/srv/lumo/lumo-data/state")
AGE = ROOT / "bin/usr/bin/age"


def atomic(path, body):
    tmp = path.with_suffix(".new")
    with tmp.open("w", encoding="utf8") as f:
        json.dump(body, f)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def inventory(db):
    if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)] or db.execute("PRAGMA foreign_key_check").fetchone():
        raise ValueError("database integrity")
    expected = {"users", "entries", "media", "album_members", "reports", "report_runs", "site_policy"}
    tables = {t for t, in db.execute("select name from sqlite_master where type='table'") if not t.startswith("sqlite_")}
    # Legacy snapshots predate the optional encrypted future-letter vault.
    if "letter_vaults" in tables:
        expected.add("letter_vaults")
    if tables != expected:
        raise ValueError("review changed database schema")
    refs = {}
    for orig, display, thumb, size in db.execute("select original_key,display_key,thumb_key,byte_size from media"):
        refs[orig] = size
        refs[display] = refs[thumb] = None
    for key, in db.execute("select avatar_key from users where avatar_key is not null"):
        refs[key] = None
    for name in refs:
        if not name or "\\" in name or ":" in name or any(not p or p.startswith(".") for p in name.split("/")):
            raise ValueError("unsafe media reference")
    counts = {t: db.execute("select count(*) from " + t).fetchone()[0] for t in sorted(expected)}
    return refs, counts


def snapshot(state, dst):
    with closing(sqlite3.connect((state/"liuguang.db").resolve().as_uri()+"?mode=ro", uri=True)) as src:
        with closing(sqlite3.connect(dst)) as db:
            src.backup(db)
            db.execute("PRAGMA journal_mode=DELETE")
            return inventory(db)


def write_pack(state, db, refs, pipe):
    media = (state/"media").resolve()
    with tarfile.open(fileobj=pipe, mode="w|gz", compresslevel=1) as tar:
        for name, path, size in [("db/liuguang.db", db, None)] + [
            ("media/"+key, media/key, refs[key]) for key in sorted(refs)
        ]:
            if path.resolve() != path or not path.is_file():
                raise ValueError("missing or unsafe file")
            stat = path.stat()
            if not stat.st_size or size is not None and size != stat.st_size:
                raise ValueError("bad media length")
            info = tarfile.TarInfo(name)
            info.size, info.mode = stat.st_size, 0o600
            with path.open("rb") as stream:
                tar.addfile(info, stream)
            if stat.st_mtime_ns != path.stat().st_mtime_ns:
                raise ValueError("file changed during backup")


def seal(state, recipient, age, out, scratch):
    out.mkdir(parents=True, exist_ok=True, mode=0o700)
    with tempfile.TemporaryDirectory(dir=scratch) as tmp:
        db = Path(tmp).resolve()/"snapshot.db"
        refs, counts = snapshot(state, db)
        if shutil.disk_usage(out).free < 2**30 + sum((state/"media"/k).stat().st_size for k in refs):
            raise OSError("low disk space")
        final = out/(os.urandom(16).hex()+".age")
        part = final.with_suffix(".partial")
        try:
            with part.open("xb") as dest:
                with subprocess.Popen([str(age), "-R", str(recipient)], stdin=subprocess.PIPE, stdout=dest) as proc:
                    with proc.stdin:
                        write_pack(state, db, refs, proc.stdin)
                    if proc.wait():
                        raise RuntimeError("age failed")
                dest.flush()
                os.fsync(dest.fileno())
            os.replace(part, final)
        finally:
            part.unlink(missing_ok=True)
        return final, counts


def verify(stream):
    # No extraction. Compare the decrypted SQLite snapshot against every archive member.
    with tarfile.open(fileobj=stream, mode="r|gz") as archive:
        db = archive.next()
        if not db or db.name != "db/liuguang.db" or not db.isfile():
            raise ValueError("missing database")
        with closing(sqlite3.connect(":memory:")) as con:
            con.deserialize(archive.extractfile(db).read())
            refs, counts = inventory(con)
        files = len(refs)
        while (member := archive.next()) is not None:
            if not member.isfile() or not member.name.startswith("media/"):
                raise ValueError("unexpected file")
            size = refs.pop(member.name[6:])
            if not member.size or size is not None and size != member.size:
                raise ValueError("incorrect media length")
            source = archive.extractfile(member)
            while source.read(1024*1024):
                pass
        if refs:
            raise ValueError("missing media")
    while stream.read(1024*1024):
        pass
    return counts, files


def main():
    os.umask(0o077)
    if sys.argv[1:2] == ["verify"] and len(sys.argv) == 5:
        with subprocess.Popen([sys.argv[2], "-d", "-i", sys.argv[3], sys.argv[4]], stdout=subprocess.PIPE) as p:
            with p.stdout:
                result = verify(p.stdout)
            if p.wait():
                raise ValueError("decryption failed")
        print("verified", result)
        return
    import fcntl
    with (ROOT/"lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        manifest = ROOT/"latest.json"
        previous = json.loads(manifest.read_text()) if manifest.exists() else {}
        if sys.argv[1:] == ["daily"] and not (CONFIG/"baidu.json").exists():
            print("pending Baidu authorization")
            return
        if sys.argv[1:] == ["upload"]:
            if not previous:
                raise RuntimeError("no backup")
            meta = previous
        else:
            if sys.argv[1:] not in ([], ["daily"]):
                raise ValueError("invalid arguments")
            recipient = CONFIG/"recipient.txt"
            if hashlib.sha256(recipient.read_bytes()).hexdigest() != (CONFIG/"recipient.sha256").read_text().strip():
                raise ValueError("recipient changed")
            path, counts = seal(STATE,recipient,AGE,ROOT/"out","/dev/shm")
            with path.open("rb") as f:
                digest = hashlib.file_digest(f, "sha256").hexdigest()
            meta = dict(file=path.name,sha256=digest,bytes=path.stat().st_size,
                        created=datetime.now(timezone.utc).isoformat(),uploaded=False)
            atomic(manifest,meta)
            print("backup ready",counts,meta)
        if not (CONFIG/"baidu.json").exists():
            print("pending Baidu authorization")
            return
        if not meta["uploaded"]:
            from cloud_baidu import upload
            upload(CONFIG/"baidu.json", ROOT/"out"/meta["file"], meta)
            meta["uploaded"] = True
            atomic(manifest,meta)
            print("upload verified")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print("backup failed:", type(exc).__name__, file=sys.stderr)
        sys.exit(1)
