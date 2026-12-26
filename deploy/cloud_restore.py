"""Recover downloaded encrypted snapshots into a new offline folder."""
import json
import re
import os
import shutil
import sqlite3
import subprocess
import tempfile
from contextlib import closing
from pathlib import Path
from cloud_delta import sha
from cloud_backup import inventory


def decrypt(age,key,path):
    return subprocess.run([age,"-d","-i",key,path],stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE,check=True).stdout


def restore(age,key,manifest,dest):
    if manifest.get("format")==3:
        from cloud_unpack import restore as unpack_whole
        return unpack_whole(age,key,manifest,dest)
    files = manifest["files"]
    dest.mkdir(mode=0o700)
    def unpack(name):
        digest,filename = files[name]
        if not re.fullmatch(r"[a-f0-9]{32}\.age",filename):
            raise ValueError("非法对象名")
        target = dest/name
        if not target.resolve().is_relative_to(dest.resolve()):
            raise ValueError("非法路径")
        target.parent.mkdir(exist_ok=True,parents=True)
        with tempfile.TemporaryDirectory(dir=dest) as tmp, target.open("xb") as f:
            source = dest_source/filename
            if filename in packed:
                source = Path(tmp)/filename
                extract(packed,filename,source)
            subprocess.run([age,"-d","-i",key,source],stdout=f,
                           stderr=subprocess.PIPE,check=True)
        if sha(target)!=digest:
            raise ValueError("内容校验失败")
        return target

    dest_source = Path(manifest["_source"])
    from cloud_pack import catalog, extract
    packed = catalog(dest_source)
    db = unpack("db/liuguang.db")
    with closing(sqlite3.connect(db)) as conn:
        refs,counts = inventory(conn)
    if counts!=manifest["counts"] or len(files)!=len(refs)+1:
        raise ValueError("数据库与清单不匹配")
    for k,size in refs.items():
        actual = unpack("media/"+k).stat().st_size
        if not actual or size is not None and size!=actual:
            raise ValueError("媒体长度错误")
    return counts


def read(age,key,path):
    item = json.loads(decrypt(age,key,path))
    item["_source"] = str(path.parent)
    return item


def preflight(item, folder):
    """Check v3 inputs without decrypting media or creating plaintext."""
    if item.get("format") != 3:
        return
    source = Path(item["_source"])
    objects = item["objects"]
    sizes = {}
    bundles = set()
    for digest, parts in objects.items():
        if not parts or not re.fullmatch("[a-f0-9]{64}", digest):
            raise ValueError("invalid object")
        sizes[digest] = 0
        for name, _, length, _ in parts:
            if not re.fullmatch(r"[a-f0-9]{32}\.age", name) or type(length) is not int or length < 0:
                raise ValueError("invalid part")
            bundles.add(name)
            sizes[digest] += length
    missing = []
    largest = 0
    for name in sorted(bundles):
        path = source / name
        if not path.is_file() or not path.stat().st_size:
            missing.append(name)
        else:
            largest = max(largest, path.stat().st_size)
    if missing:
        raise FileNotFoundError("以下数据包缺失或为空，请从网盘补下载到同一目录。\n" + "\n".join(missing))
    # All unique parts coexist with either one TAR or the restored files.
    output = sum(sizes[h] for h in item["files"].values())
    need = sum(sizes.values()) + max(output, largest)
    free = shutil.disk_usage(folder).free
    if free < need:
        raise OSError(f"目标盘空间不足，预计需要 {need/2**20:.1f} MiB，当前可用 {free/2**20:.1f} MiB。")


def scan(age, key, folder):
    versions = []
    failures = 0
    for path in Path(folder).glob("*.snapshot.age"):
        try:
            item = read(age, key, path)
            if not isinstance(item["time"], str) or not isinstance(item["counts"]["entries"], int):
                raise ValueError("invalid snapshot")
            versions.append(item)
        except Exception:
            failures += 1
    versions.sort(key=lambda v: v["time"], reverse=True)
    return versions, failures


def gui():
    import tkinter as tk
    from tkinter import filedialog, messagebox
    from threading import Thread
    from queue import Queue
    root = tk.Tk()
    root.title("留光  ·  离线恢复")
    home = Path(os.environ["LOCALAPPDATA"])/"Liuguang/Recovery"
    age,key = home/"age.exe",home/"liuguang-recovery.txt"
    versions = []
    status = tk.StringVar(value="请选择从网盘下载的完整备份目录")
    tk.Label(root,textvariable=status,pady=16).pack()
    box = tk.Listbox(root,width=68,height=12,exportselection=False)
    box.pack(padx=20)
    def background(task, done, message):
        q = Queue()
        def job():
            try:
                q.put((True, task()))
            except (OSError, subprocess.CalledProcessError) as exc:
                q.put((False, str(exc) if isinstance(exc, OSError) and exc.errno is None
                       else "请检查文件、密钥和磁盘空间。"))
            except Exception:
                q.put((False, "备份校验失败，请检查下载的文件是否完整。"))

        def poll():
            if q.empty():
                root.after(150, poll)
                return
            ok, result = q.get()
            for b in buttons:
                b.config(state="normal")
            box.config(state="normal")
            root.protocol("WM_DELETE_WINDOW", root.destroy)
            status.set("操作完成" if ok else "操作失败")
            if ok:
                done(result)
            else:
                dialog = tk.Toplevel(root)
                dialog.title("留光 · 检查结果")
                detail = tk.Text(dialog, width=64, height=14, wrap="word")
                detail.insert("1.0", result)
                detail.config(state="disabled")
                detail.pack(padx=12, pady=12)
                def copy():
                    root.clipboard_clear()
                    root.clipboard_append(result)
                tk.Button(dialog, text="复制检查结果", command=copy).pack(pady=8)

        for b in buttons:
            b.config(state="disabled")
        box.config(state="disabled")
        root.protocol("WM_DELETE_WINDOW", lambda: None)
        status.set(message)
        Thread(target=job).start()
        poll()

    def choose():
        folder = filedialog.askdirectory()
        if not folder:
            return
        versions.clear()
        box.delete(0,"end")
        background(lambda: scan(age, key, folder), show_versions, "正在读取本地备份清单…")

    def show_versions(result):
        items, failures = result
        versions.extend(items)
        for v in versions:
            box.insert("end",v["time"][:19]+"    "+str(v["counts"]["entries"])+" 条记录")
        status.set(f"可选 {len(versions)} 个版本，无法读取 {failures} 个")
        if versions:
            box.selection_set(0)

    def start(check):
        if not box.curselection():
            return
        item = versions[box.curselection()[0]]
        folder = None if check else filedialog.askdirectory(title="选择安全的本地位置，将新建恢复目录")
        if not check and not folder:
            return
        def job():
            preflight(item, folder or tempfile.gettempdir())
            with tempfile.TemporaryDirectory(dir=folder) as tmp:
                dest = Path(tmp)/"data"
                restore(age,key,item,dest)
                if folder:
                    target = Path(folder)/("留光恢复-"+os.urandom(5).hex())
                    dest.rename(target)
                    return "已恢复到 "+str(target)
                return "验证成功"
        background(job, lambda result: messagebox.showinfo("留光", result), "正在检查文件和空间并校验备份…")

    buttons = []
    for title,cmd in [("选择目录",choose),("验证备份",lambda:start(True)),("恢复到新目录",lambda:start(False))]:
        b = tk.Button(root,text=title,command=cmd)
        b.pack(side="left",padx=18,pady=18)
        buttons.append(b)
    root.mainloop()


if __name__=="__main__":
    gui()
