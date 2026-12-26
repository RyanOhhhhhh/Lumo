"""Recover downloaded encrypted snapshots into a new offline folder."""
import json
import re
import os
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
    def choose():
        folder = filedialog.askdirectory()
        if not folder:
            return
        versions.clear()
        box.delete(0,"end")
        failures = 0
        for path in Path(folder).glob("*.snapshot.age"):
            try:
                versions.append(read(age,key,path))
            except Exception:
                failures += 1
        versions.sort(key=lambda v:v["time"],reverse=True)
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
        q = Queue()
        def job():
            try:
                with tempfile.TemporaryDirectory(dir=folder) as tmp:
                    dest = Path(tmp)/"data"
                    restore(age,key,item,dest)
                    result = "验证成功"
                    if folder:
                        target = Path(folder)/("留光恢复-"+os.urandom(5).hex())
                        dest.rename(target)
                        result = "已恢复到 "+str(target)
                    q.put(result)
            except Exception as e:
                q.put("恢复失败，请检查密钥、文件和磁盘空间 "+type(e).__name__)
        def poll():
            if q.empty():
                root.after(150,poll)
            else:
                for b in buttons:
                    b.config(state="normal")
                root.protocol("WM_DELETE_WINDOW",root.destroy)
                status.set("操作结束")
                messagebox.showinfo("留光",q.get())
        for b in buttons:
            b.config(state="disabled")
        root.protocol("WM_DELETE_WINDOW",lambda:None)
        status.set("正在本地解密并校验，请稍候…")
        Thread(target=job).start()
        poll()

    buttons = []
    for title,cmd in [("选择目录",choose),("验证备份",lambda:start(True)),("恢复到新目录",lambda:start(False))]:
        b = tk.Button(root,text=title,command=cmd)
        b.pack(side="left",padx=18,pady=18)
        buttons.append(b)
    root.mainloop()


if __name__=="__main__":
    gui()
