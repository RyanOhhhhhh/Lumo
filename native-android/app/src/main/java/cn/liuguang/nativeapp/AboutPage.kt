package cn.liuguang.nativeapp

import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.io.File

private val history = listOf(
    "0.70.0" to "新增茶棕配色和正文字体选择，桌面月历与回忆小组件跟随主题色。",
    "0.69.0" to "新建与修改支持专注书写、撤销重做、字数与段落统计，正文行距可调。",
    "0.68.0" to "足迹地图优化拖动聚合与底图清晰度，失败瓦片可点按重试，附近记录显示完整年月日。",
    "0.67.0" to "照片墙新增吸顶月份、折叠预览和日期标记。多选可补选同条照片，紧凑排列按账号记住。",
    "0.66.0" to "时光首页保留三个常用入口，时光中心分组展示全部工具。时间轴新增月份封面、照片数和同日标记。",
    "0.65.0" to "时光新增放映机、人物与宠物分类、语音记录与离线转写，均在本机处理。",
    "0.64.0" to "年度统计新增年度回忆报告，逐月翻阅精选，按需显示日期、地点和心情后分享统计长图。",
    "0.63.0" to "未来信可开启加密同步，换机用同一账号和同步密码恢复，多台设备自动合并信件。",
    "0.62.0" to "时光新增未来信，支持指定日期、随信照片、到期提醒和加密换机备份。",
    "0.61.0" to "常去地点支持过去与现在，选择附近不同日期的照片，左右滑动对比。",
    "0.60.0" to "地图和旅行路线支持足迹时光回放，可暂停、拖动进度和切换倍速，手动移动地图时自动暂停。",
    "0.59.0" to "时光新增旅行成册，支持预览、调整照片、拆分合并、路线回看和跨年照片故事。",
    "0.58.0" to "我的 → 存储与导出可开启照片故事同步。新旧设备分别开启，冲突可比较和合并。",
    "0.57.0" to "大图和照片故事可为单张照片写描述、添加带日期的补记，文字仅存本机，支持导出。",
    "0.56.0" to "时光新增人生大事记。选取已有记录，按年份和标签回看重要时刻。",
    "0.55.0" to "地图可开启足迹迷雾，按年月查看点亮的省市、首次记录的城市、记录天数和最远地点。",
    "0.54.0" to "编辑时可按拍摄日期和地点整理照片，逐张调整、检查重复后分成多份本机草稿。",
    "0.53.0" to "桌面回忆支持拍照、换一张。新增时光日历，可单独授权标记记录日。盲盒加入拆信动画。",
    "0.52.0" to "回忆盲盒可按心情、地点、照片和文字抽取。首页增加百日和千日回忆，桌面小组件支持记一笔。",
    "0.51.0" to "地图移动时持续加载并复用相邻区域的底图。",
    "0.50.0" to "大图和照片故事先显示本机缩略图。实况缓存可按账号调整上限，损坏片段联网重新读取。支持扩展长度的实况视频头。",
    "0.49.0" to "管理员可以查看网盘备份占用、历史文件和可清理空间。",
    "0.48.0" to "管理员可在数据与备份中开启异常通知，查看每周密文回读校验和照片修复结果。",
    "0.47.0" to "刷新时优先获取变动记录和照片。长时间离线或缓存不完整时自动重新核对。",
    "0.46.0" to "我的页面新增管理员数据与备份，可查看 NAS、百度网盘、媒体巡检和异常提示。",
    "0.45.0" to "回忆长图可跨页挑选，按点选顺序排列。日期可隐藏，预览后可直接保存 PNG。",
    "0.44.0" to "照片故事可自动轮播，回顾页可将当前内容制作成卡片或最多六页的回忆长图。",
    "0.43.0" to "照片故事新增按月目录和只看收藏，点照片可放大，退出大图后回到刚看的那张。",
    "0.42.0" to "年度回忆每月精选一条，月度回顾可逐条翻阅，照片故事可左右滑动查看。",
    "0.41.0" to "足迹可按天查看行程和起终点，从常去地点定位到地图，聚合点显示照片总数。",
    "0.40.0" to "时间轴、照片墙和记录详情可直接长按实况照片，按住循环预览，松手回到静态图。",
    "0.39.0" to "点击实况标记原位播放，大图可开声音。照片信息增加快门、等效焦距和可选显示的拍摄坐标。",
    "0.38.0" to "自建相册随账号同步，支持选择封面、重命名和删除。原有本机相册自动迁移。",
    "0.37.0" to "照片墙可批量收藏、加入本机相册，按记录标签自动归类，可叠加收藏与实况筛选。",
    "0.36.0" to "整理页可组合搜索正文、地点和标签，返回保留浏览位置，已有标签一点就能复用。",
    "0.35.0" to "在时光里置顶、收藏整条记录，按标签筛选，也能多选批量整理。",
    "0.34.0" to "搜索新增关键词高亮、快捷日期和地点心情组合筛选，可按需开启本机搜索历史。",
    "0.33.0" to "发布页可长按拖动照片排序，快捷选择心情。开启草稿保存后可在本机草稿箱切换多份记录。",
    "0.32.0" to "外观新增手动明暗和暮紫、玫瑰主题，更新回忆卡、时间轴多图布局和页面切换动效。",
    "0.31.0" to "日历可跳到相邻记录日、查看历年这天。随机回看一轮内不重复，足迹回顾可以按日浏览或切到地图。",
    "0.30.0" to "单张和批量分享默认生成省流静态图，可选高清静态图或保留实况的原图。静态图移除拍摄信息和实况声音。",
    "0.29.0" to "照片收藏通过 N100 同账号同步。照片墙在线多选，按顺序批量保存和分享原图。",
    "0.28.0" to "大图可收藏，照片墙可筛选本机收藏和已识别的实况照片，支持快速跳到指定年月。",
    "0.27.0" to "照片墙点开直接看大图，左右滑动跨记录浏览。查看照片信息，按需读取拍摄时间、设备和镜头参数。",
    "0.26.0" to "长按实况照片静音预览，松开停止。照片墙支持按月收起、全部展开和紧凑排列。",
    "0.25.0" to "集中查看本机修改，提交前自动暂存。记录有变化时逐项核对，上传中断可批量重试。",
    "0.24.0" to "按顺序采用第一张带定位的照片，支持增量同步。离线修改可先存本机，联网核对后提交。",
    "0.23.0" to "存储与导出新增实况识别，可选开启详情自动识别或批量检查历史照片，支持暂停后继续。",
    "0.22.0" to "实况角标和离线回看、缓存清理、离线照片翻页与缩放、上次同步时间和失败重试。",
    "0.21.1" to "修复部分实况选中后无法添加的问题，保留相机目录已识别的配对，兼容包含厂商附加数据的照片。",
    "0.21.0" to "连接相机文件夹后，普通照片和实况在同一网格里选择。同名 JPG 和 MP4 只显示一张，点一次即可添加。",
    "0.20.1" to "短暂切换应用不再反复解锁，离开满 10 分钟或退出后重新验证。可从文件选择器混选照片和实况。",
    "0.20.0" to "普通照片和实况一起选。同名 JPG 和 MP4 自动配对，草稿可试听，照片大图可查实况。",
    "0.19.2" to "隐私锁恢复「验证并解锁」文字按钮，保留年度统计月份倒序。",
    "0.19.1" to "年度统计按月份从晚到早排列，隐私锁换用圆形指纹按钮。",
    "0.19.0" to "启动时先进入时间轴，个人统计在后台更新。优化照片加载和大图内存占用，弱网下自动重试失败的记录分页，保留上次完整同步的内容。",
    "0.18.0" to "首页回忆卡片、照片日历、年度热力图、页面和拖动动效，减少本机刷新写入。",
    "0.17.0" to "时光日历、那年今日、年度统计、桌面回忆、每日提醒和总结长图。",
    "0.16.0" to "地图选点、足迹年月和省市统计、隐私锁、从其他应用分享照片及桌面快捷记录。",
    "0.15.0" to "存储统计、清理缩略图、导出个人记录、照片拖动排序、检查更新和安装。",
    "0.14.0" to "沉浸看图、保存和分享原图、外观与阅读、组合搜索。",
    "0.13.0" to "时间轴与照片墙下拉刷新，新增列表和看图动效。",
    "0.12.0" to "草稿大图预览、首图选择和缩放优化。",
    "0.11.0" to "五栏导航、时间轴、照片墙与个人中心改版。",
    "0.10.0" to "修改昵称、头像和密码。",
    "0.9.0" to "管理照片、调整顺序与封面。",
    "0.8.0" to "删除记录和管理员回收站。",
    "0.7.0" to "隐藏及恢复记录。",
    "0.6.0" to "年份折叠、搜索、生活总结与记录偏好。",
    "0.1 — 0.5.2" to "账号、时间轴、记录发布、离线同步、照片墙、足迹与年月分组。"
)

@Composable
internal fun AboutPage(back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updater = remember { NativeUpdate() }
    var remote by remember { mutableStateOf<String?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableStateOf("") }
    var historyOpen by remember { mutableStateOf(false) }
    var permission by remember { mutableStateOf(false) }
    fun runTask(label: String, task: suspend () -> Unit) {
        busy = true
        progress = 0f
        message = label
        scope.launch {
            try { task() }
            catch (e: CancellationException) { throw e }
            catch (_: IllegalArgumentException) { apk = null; message = "版本或安装包校验未通过，已停止安装。" }
            catch (_: Exception) { message = "操作未完成，请检查连接、存储空间和系统安装设置。" }
            finally { busy = false }
        }
    }
    if (permission) AlertDialog(onDismissRequest = { permission = false },
        title = { Text("允许留光安装更新？") },
        text = { Text("系统需要你允许此来源安装应用。开启后返回这里，再点「安装更新」。也可以取消并继续使用当前版本。") },
        dismissButton = { TextButton({ permission = false }) { Text("取消") } },
        confirmButton = { TextButton({
            permission = false
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    ("package:" + context.packageName).toUri()))
            } catch (_: Exception) { message = "请在系统设置中查看安装权限。" }
        }) { Text("打开系统设置") } })
    ToolPage("关于留光与更新", back, busy) {
        ToolCard {
            Text("留光 · 原生 Android", style = MaterialTheme.typography.titleLarge)
            Text("当前版本  ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.primary)
            if (message.isNotEmpty()) Text(message)
            if (busy) {
                if (progress > 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val target = remote
            val verified = apk
            if (target != null && newer(target)) {
                Button({
                    if (verified == null) runTask("正在下载并校验 $target…") {
                        apk = updater.download(context, target) { progress = it }
                        message = "已核对包名、签名和版本，安装时请按系统提示确认。"
                    } else if (!context.packageManager.canRequestPackageInstalls()) permission = true
                    else runTask("正在复核安装包…") {
                        withContext(Dispatchers.IO) { verifyUpdate(context, verified, target) }
                        context.startActivity(installer(context, verified))
                        message = "已打开系统安装界面。"
                    }
                }, enabled = !busy) { Text(if (verified == null) "下载 $target" else "安装更新") }
            }
            OutlinedButton({ runTask("正在检查更新…") {
                val latest = updater.latest()
                if (remote != latest) apk = null
                remote = latest
                message = if (newer(latest)) "发现新版本 $latest" else "当前已是最新版本"
            } }, enabled = !busy) { Text("检查更新") }
        }
        ToolCard {
            Text("更新日志", style = MaterialTheme.typography.titleMedium)
            for ((version, note) in if (historyOpen) history else history.take(3)) {
                Text(version, color = MaterialTheme.colorScheme.primary)
                Text(note)
            }
            TextButton({ historyOpen = !historyOpen }) { Text(if (historyOpen) "收起往期" else "查看往期版本") }
        }
    }
}
