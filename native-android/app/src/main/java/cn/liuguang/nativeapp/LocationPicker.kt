package cn.liuguang.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.log2

@Composable
internal fun LocationPicker(reader: JournalReader, initial: Point?, close: () -> Unit, pick: (Point) -> Unit) {
    val camera = remember {
        MapCamera().apply {
            val center = (initial ?: Point(35.0, 105.0)).project()
            x = center.first
            y = center.second
            zoom = if (initial == null) 3.0 else 15.0
        }
    }
    var touched by remember { mutableStateOf(initial != null) }
    var frame by remember { mutableStateOf(camera.frame()) }
    LaunchedEffect(camera) {
        snapshotFlow { camera.frame() }.collectLatest { delay(90); frame = it }
    }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(close) { Text("取消") }
                    Text("地图选点", Modifier.weight(1f))
                    Button({ pick(unproject(camera.x, camera.y)) }, enabled = touched) { Text("使用此位置") }
                }
                Text("点按或拖动地图，将十字对准地点", Modifier.padding(10.dp))
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds().testTag("pick-map")) {
                    val w = maxWidth.value.toDouble()
                    val h = maxHeight.value.toDouble()
                    val density = LocalDensity.current.density
                    var failed by remember(frame) { mutableStateOf(false) }
                    Box(Modifier.fillMaxSize().pointerInput(camera,w,h) {
                        detectTapGestures { tap ->
                            camera.x = (camera.x + (tap.x/density - w/2)/camera.world).coerceIn(0.0,1.0)
                            camera.y = (camera.y + (tap.y/density - h/2)/camera.world).coerceIn(0.0,1.0)
                            touched = true
                        }
                    }.pointerInput(camera,w,h) {
                        detectTransformGestures { center, pan, scale, _ ->
                            val old = camera.world
                            camera.zoom = (camera.zoom + log2(scale.toDouble())).coerceIn(1.0,18.0)
                            val factor = 1/old - 1/camera.world
                            camera.x = (camera.x + (center.x/density-w/2)*factor - pan.x/density/camera.world).coerceIn(0.0,1.0)
                            camera.y = (camera.y + (center.y/density-h/2)*factor - pan.y/density/camera.world).coerceIn(0.0,1.0)
                            touched = true
                        }
                    }) { MapTiles(camera, frame, w, h, density, reader) { failed = true } }
                    val ink = MaterialTheme.colorScheme.primary
                    Canvas(Modifier.size(34.dp).align(Alignment.Center)) {
                        for ((color, width) in listOf(androidx.compose.ui.graphics.Color.White to 5.dp, ink to 2.dp)) {
                            val dx = androidx.compose.ui.geometry.Offset(size.width/2, 0f)
                            val dy = androidx.compose.ui.geometry.Offset(0f, size.height/2)
                            drawLine(color, center-dx, center+dx, width.toPx())
                            drawLine(color, center-dy, center+dy, width.toPx())
                        }
                    }
                    if (failed) Surface { Text("部分底图加载失败，请核对后再选点") }
                    Surface(Modifier.align(Alignment.BottomCenter).padding(10.dp), shape = MaterialTheme.shapes.large) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ camera.zoom = (camera.zoom-1).coerceAtLeast(1.0) }) { Text("−") }
                            Text("© 高德地图")
                            TextButton({ camera.zoom = (camera.zoom+1).coerceAtMost(18.0) }) { Text("＋") }
                        }
                    }
                }
                val point = unproject(camera.x,camera.y)
                Text("WGS84  %.5f, %.5f".format(java.util.Locale.ROOT, point.lat, point.lng), Modifier.padding(14.dp))
            }
        }
    }
}
