# 留光整站加密备份

## 首次授权

1. 先将 Windows 的 %LOCALAPPDATA%\Liuguang\Recovery 完整复制到加密的离线介质，断开介质保管。liuguang-recovery.txt 是无口令私钥。勿发到聊天、上传云盘、放到 N100 或提交 Git。泄露后应换密钥，旧备份仍需旧私钥。
2. 在 [百度网盘开放平台](https://pan.baidu.com/union) 创建用于个人备份的应用，开通网盘文件上传权限，确认支持 OAuth 授权码和 oob 回调。记录应用专属目录名、AppKey 和 SecretKey。如果平台只接受网址回调，请暂停，不要把授权码交给第三方网站。
3. Windows 连接家庭网络，双击同目录的百度网盘授权.cmd。需要 Python 3.11+ 和已验证主机指纹的 OpenSSH。可用 LUMO_CLOUD_HOST 和 LUMO_CLOUD_IDENTITY 指定 SSH 目标与密钥路径。按提示输入目录名和应用信息，在百度页面确认账号、应用和授权范围，将一次性授权码粘贴回终端。授权后立即上传最新密文。若授权失效，重新运行。
4. 核对网盘 /apps/应用目录名/ 下的随机文件名与大小。首次建议下载到独立目录，用下面的 verify 校验。仅在下载后验证成功才能确认云端可恢复。

## 增量备份与恢复

### 当前格式 · 整包加密

请从网盘下载所有 .age 文件到同一目录，再运行留光恢复.cmd。以 .snapshot.age 结尾的是加密清单，其余随机名 .age 为数据库包或媒体包。清单记录文件摘要和位置，请与数据包一起保留。恢复工具选中时间点后，每个所需数据包只解密一次，自动还原并逐项验证。恢复时请预留至少两倍原始数据量加 64 MB 的安全临时空间。

N100 的 cloud_delta.py 调用 cloud_whole.py，使用 whole/index.json。数据库独立打包，媒体按摘要复用。先写临时 TAR 到 /dev/shm，再用 age 公钥整包加密。成品上限 64,000,000 字节，为 TAR 和加密开销预留空间。整组放不下时先封存之前的组。单个超大文件才分片。待合并原件已删除时停止合并该批，保留对应的独立包。历史快照继续引用各自的包，旧包不会自动从网盘删除。定期检查本地和云端容量。Windows 恢复需一并保留 cloud_unpack.py。

### 旧版 ZIP 兼容恢复

2026-12-26 起使用 cloud_pack.py。下载时保留所有 .pack.zip、.snapshot.age 和旧版 .age，放在同一文件夹，ZIP 不用手动解压。每个 ZIP 只存放 age 密文，外部可见随机名和大小。恢复工具自动查找包内对象并校验解密后的摘要。旧版散文件仍可单独放在另一目录恢复。

每个容器最多 64,000,000 字节，包含 ZIP 头和目录。新一批会先按完整密文边界分组。若下一组放不下，先封存此前待合并组，新组另存。恰好装满立即封存。只有单个密文连空包也装不下才切片，恢复必须集齐该密文全部分片。独立快照 .snapshot.age 不计入容器大小。

delta/index.json 记录包和封存状态，retired 记录已替换的包。已上传的旧文件不会自动从网盘删除。首次迁移和合并时会临时或长期占用额外空间，不能按时间直接删除旧文件。

首次授权上传全部对象和加密清单。之后以 SHA-256 判断内容变化，媒体逐文件去重，数据库发生改变才上传新的完整 SQLite 快照。每个版本都包含完整引用，先确认对象再发布清单。云端可见对象大小、时间、清单类型和复用情况。隐私记录、回收站和账号密码哈希随业务库备份。网盘凭据、部署配置和证书不入包。

从网盘将整个应用目录中的 .age 文件原名下载到同一文件夹，包括 .snapshot.age 文件。不要只下载最近一天的文件。双击本目录的留光恢复.cmd，选择下载目录和版本，先验证再恢复。工具从 Windows 的 Recovery 目录读取私钥和 age.exe。验证会在临时目录短暂写出明文，请使用受保护的磁盘。恢复会新建目录，包含 db/liuguang.db 和 media/。请在隔离环境验证后再安排停服切换，另行配置部署密钥。工具不会覆盖生产数据。

旧单包仍可在 PowerShell 里单独解密到安全目录。

```powershell
$r = "$env:LOCALAPPDATA\Liuguang\Recovery"
$f = Read-Host '输入旧版完整包路径'
& "$r\age.exe" -d -i "$r\liuguang-recovery.txt" -o backup.tar.gz "$f"
```

## N100

### 每周网盘回读

北京时间每周日 06:30（UTC 的周六 22:30）执行 python3 -Bu cloud_verify.py。读取 whole/index.json 中所有保留的快照与包，按文件名、长度和 SHA-256 逐个核对网盘下载内容，每次下载流量约为当前保留数据总量。流式读取，不保存下载文件和临时链接。ops/verify.json 只发布计数、时间及失败标志。校验失败时保留本地及云端副本，检查授权、网络、任务日志，再运行校验。此检查不能替代 Windows 私钥恢复演练。

### 照片检查和修复

在 ~/.local/share/lumo-cloud 中以 lumo 运行 python3 -B media_repair.py 只读检查。media_worker.py 通过 Docker Compose 在现有 API 容器中以应用用户执行，使用应用的图片解码和缩放参数。检查数据库完整性、文件引用、原图长度和已确认的摘要，以及原图、展示图、缩略图能否解码。头像仅做基础文件检查。

启用写回需指定 --apply。缺失的原图只按已确认 SHA-256 和长度补回，已有原图始终不覆盖。损坏或缺失的展示图和缩略图从可用原图重建。写入前复查数据库引用和路径状态。原图缺失超过 10 个有摘要的候选时中止。原图本身损坏或找不到可信副本时，保留现场供人工核对。禁止直接解压整份站点快照覆盖生产目录。

本地源为 /srv/lumo/lumo-data/backups 的部署快照。--nas-photos 可指定已挂载的绝对照片目录。--wait-nas 1200 在本机快照不完整时最多等待 20 分钟，尝试从现有 NAS 任务短暂挂载的 /mnt/lumo-nas/留光/照片 读取，不主动挂载或保存口令。挂载窗口太短时可能错过，需查看巡检结果。

修复模式把汇总写入 ops/audit.json 和任务日志。recovered 为补回原图数，rebuilt 为重建派生图数，errors 为执行异常数。显示和缩略图检查针对解码错误，不能识别所有外观异常。首次建立原图摘要基线应先核对现有备份。已验证原图内容发生改变会阻止下一次云同步，核实后再处理，勿直接删除备份索引。

宿主机还需 cloud_whole.py 和 cloud_health.py。cloud_delta.py 成功或失败写入 /srv/lumo/lumo-data/ops/cloud.json，成功时间对应最近一次核实云端清单和大小，不代表逐字节解密验证。size 仅统计当前保留快照引用的密文。北京时间每天 00:55 运行 python3 -B media_repair.py --apply --wait-nas 1200，取代原每周只读任务。N100 当前使用 UTC，对应 cron 为 55 16 * * *。结果写入 ops/audit.json，不移除未引用照片。

whole 下已确认上传且不再被保留快照引用的本地密文，登记满七天并复核摘要后才回收。云端默认只统计。仅在获得授权后为每周 cloud_verify.py 添加 --prune。完整回读成功后，仅处理连续登记过期满 30 天的密文，逐件核对摘要，复查目录后先清快照再清数据包。目录异常则停止。部署时同步 cloud_space.py。API 通过原有只读挂载读取汇总。管理员打开巡检页面时可见异常，未配置手机后台推送。

lumo 的 ~/.local/share/lumo-cloud 放 cloud_backup.py、cloud_baidu.py、cloud_delta.py 和 bin/usr/bin/age。依赖 Python 3.11+、requests、cron。~/.config/lumo-cloud 放 recipient.txt、recipient.sha256 和 baidu.json。目录权限 700，配置 600。delta/index.json 为本地去重索引，禁止上传。丢失索引后将重建基线，旧版本仍可由网盘恢复。

北京时间 03:00 和 05:00 执行同一增量检查，未授权时等待。手动重试及查看错误如下。

```sh
cd ~/.local/share/lumo-cloud
tail -n 20 daily.log
journalctl -t lumo-backup -n 10
python3 -Bu cloud_delta.py
```

失败写 FAILED 并通知在线终端。每次检查本地密文摘要和远端文件名、长度，补传缺件。单对象上限 4 GiB。云端完整性最终需下载解密验证。确认上传后本地缓存按 30 天、12 周、12 月、历年各周期最新版本保留，只回收不再引用的对象。没有变化不创建新版本。云端仅累积清理候选 delta/cleanup-plan.json，不自动删除。NAS 独立运行。
