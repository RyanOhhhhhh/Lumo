# 留光整站加密备份

## 首次授权

1. 先将 Windows 的 %LOCALAPPDATA%\Liuguang\Recovery 完整复制到加密的离线介质，断开介质保管。liuguang-recovery.txt 是无口令私钥。勿发到聊天、上传云盘、放到 N100 或提交 Git。泄露后应换密钥，旧备份仍需旧私钥。
2. 在 [百度网盘开放平台](https://pan.baidu.com/union) 创建用于个人备份的应用，开通网盘文件上传权限，确认支持 OAuth 授权码和 oob 回调。记录应用专属目录名、AppKey 和 SecretKey。如果平台只接受网址回调，请暂停，不要把授权码交给第三方网站。
3. Windows 连接家庭网络，双击同目录的百度网盘授权.cmd。需要 Python 3.11+ 和已验证主机指纹的 OpenSSH。可用 LUMO_CLOUD_HOST 和 LUMO_CLOUD_IDENTITY 指定 SSH 目标与密钥路径。按提示输入目录名和应用信息，在百度页面确认账号、应用和授权范围，将一次性授权码粘贴回终端。授权后立即上传最新密文。若授权失效，重新运行。
4. 核对网盘 /apps/应用目录名/ 下的随机文件名与大小。首次建议下载到独立目录，用下面的 verify 校验。仅在下载后验证成功才能确认云端可恢复。

## N100

lumo 用户的 ~/.local/share/lumo-cloud 下放 cloud_backup.py、cloud_baidu.py 和 bin/usr/bin/age，依赖 Python 3.11+、requests 和 cron。~/.config/lumo-cloud 保存 recipient.txt 公钥、recipient.sha256 纯十六进制摘要和授权生成的 baidu.json。目录权限 700，配置 600。重装时从离线副本核对公钥摘要并重新授权。

UTC 主机的 crontab 在 19:00 执行 daily，21:00 执行 upload。对应北京时间次日 03:00 和 05:00。未授权时等待。进入任务目录后可运行以下命令。

```sh
cd ~/.local/share/lumo-cloud
tail -n 20 daily.log
cat latest.json
python3 -Bu cloud_backup.py upload
```

upload 只重试最新包。latest.json 的 uploaded 表示接口确认文件路径、大小和文件 ID。连续失败时旧包仍在 out，新一天只跟踪最新包。每日全量，无自动删除，定期检查磁盘和云盘容量。单包上限 4 GiB，数据库表集合改变、媒体缺失或剩余空间不足时需检查任务。无独立告警。

SQLite 在线快照在 /dev/shm 创建。数据库包括所有账号的密码哈希、隐藏记录、回收站、总结等。仅加入数据库引用的原图、显示图、缩略图、头像等媒体。排除 .env、部署证书、SSH 私钥和网盘凭据。压缩流经过 age 加密后写入 out。云端可见密文大小和时间。NAS 独立运行。

## 离线校验与恢复

在 Windows PowerShell 中指定下载文件。第一条校验命令不写出明文，第二条解密命令仅限恢复时在受保护的离线目录执行。

```powershell
$r = "$env:LOCALAPPDATA\Liuguang\Recovery"
$f = Read-Host '输入 .age 文件完整路径'
python.exe -B D:\留光\deploy\cloud_backup.py verify "$r\age.exe" "$r\liuguang-recovery.txt" "$f"
if ($LASTEXITCODE -ne 0) { throw '校验失败' }
& "$r\age.exe" -d -i "$r\liuguang-recovery.txt" -o backup.tar.gz "$f"
```

解密结果含 db/liuguang.db 和 media/。先在隔离环境试恢复，另行配置部署密钥。避免覆盖正在运行的数据库。
