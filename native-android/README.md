# 留光 · 原生 Android

独立试用版 0.2.0，适用于 Android 8 及以上。与旧应用使用不同包名和独立沙盒，可同时安装。工程复用仓库已固定版本的 Gradle 启动器，不调用 Capacitor 或打包网页。

## 第二期

- 登录后进入「时光」，按记录发生时的时区分组。可折叠年份和月份，点记录进入详情，点照片全屏翻看、缩放和按需查看原图。个人概览和退出在「我的」。新增或编辑记录仍使用原版。
- 每次通过账号验证后先读 Room，再按游标获取完整的可见记录快照。分页失败或总数不一致时保留上次完整结果，收到详情 404 时立即移除该条。数据库按服务和账号隔离，位于应用私有的 noBackupFilesDir，退出后保留账号缓存。记录与缩略图使用系统应用沙盒保护，未额外加密数据库。
- 缩略图由前台任务分批补齐。大图用 Coil 在内存解码，原图仅点击时才请求，显示时按屏幕与内存限制采样。临时签名链接不入库。冷启动或从后台恢复仍需在线验证，尚未开放完全离线访问。
- 独立分发 `liuguang-native-0.2.0-debug.apk`，校验文件及签名后再原子更新 `/srv/lumo/lumo-data/apk/native-version.txt`。网页登录页的 `/download-native` 自动读取版本。保留历史包，不运行旧版上传脚本，不改 `liuguang-latest.apk`，不触发服务端版本标签。

## 第一期

- Kotlin、Jetpack Compose 与 Material 3。图标沿用项目的日出书页，主题跟随系统明暗模式。
- 访问 `https://n100.tiantianyaoheshui.cn:8443/api`。OkHttp 对该域名追加家庭局域网候选地址，保留域名、证书验证与请求超时，不跟随跳转。
- `/health` 只反映服务可达性。用用户名或邮箱登录，`/auth/me` 验证成功后读取 `/settings/stats`。概览数字沿用设置页口径，包含隐藏记录，不含已删除记录。
- 密码仅供当次请求使用。会话凭证经 Android Keystore 的 AES-GCM 密钥加密，写入不参与备份的目录。重新进入前台会重新验证。断网保留凭证并锁定私人页面，401、403 或退出时清除凭证。

## 在仓库根目录构建

Windows 中文路径下，Gradle 测试进程读取类路径可能失败。通过 `lumoBuildDir` 把本工程输出放在独立英文路径。不要将它指向有其他数据的目录。

```powershell
$env:TEMP='D:\留光\.tmp'
$env:TMP=$env:TEMP
$env:JAVA_HOME='D:\AndroidDev\jdk21'
$env:ANDROID_HOME='D:\AndroidDev\sdk'
$env:GRADLE_USER_HOME='D:\AndroidDev\gradle-home'
$out='D:/AndroidDev/gradle-home/lumo-native-app'
.\android\gradlew.bat -p native-android "-PlumoBuildDir=$out" testDebugUnitTest lintDebug assembleDebug
# 仅连接专用测试模拟器时执行，使用模拟数据，不填写生产账号
.\android\gradlew.bat -p native-android "-PlumoBuildDir=$out" connectedDebugAndroidTest
```

APK 在 `$out/outputs/apk/debug/app-debug.apk`。正式分发前需确定长期发布签名和迁移策略。

## 后续本地存储与同步设计

1. 通过 `/auth/me` 验证后，以服务地址和用户 ID 隔离 Room 数据库、缩略图目录与同步任务。换号时关闭上一个库并取消旧任务，展示前再次核对归属。
2. 时间轴读取 Room 的可见记录。分页拉取文字、拍摄时间和时区偏移、WGS84 坐标及媒体 ID。完整保存文字与缩略图，原图按需获取，不持久化有时效的签名 URL。隐藏和删除要在本地同步移除，首版没有增量接口时使用完整分页核对，仅在遍历成功后清理过期数据。
3. 写入阶段在同一事务保存本地记录与待上传任务。未上传原件存放在应用私有目录，收到服务端确认后才释放。WorkManager 按账号串行重试，沿用创建记录的 request_key 去重。增量、冲突处理和媒体补传需单独验证。
4. 离线访问私人页面前需单独设计本机身份解锁与凭证失效策略。
