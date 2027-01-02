package cn.liuguang.nativeapp

import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.*

internal data class Frame(val x: Double, val y: Double, val zoom: Double) {
    val world = 256 * 2.0.pow(zoom)
}

internal fun MapCamera.frame() = Frame(x,y,zoom)

// Draw directly from the camera. Limit network and marker work without waiting for finger-up.
@Composable
internal fun mapViewport(camera: MapCamera): State<Frame> = produceState(remember(camera) { camera.frame() }, camera) {
    snapshotFlow { camera.frame() }.conflate().collect { latest ->
        value = latest
        if (latest.zoom > 0) delay(100)
    }
}

internal fun groups(pins: List<Pin>, frame: Frame, width: Double, height: Double): List<List<Pin>> {
    val cells = mutableMapOf<Pair<Int,Int>, MutableList<Pin>>()
    for (pin in pins) {
        val x = (pin.x-frame.x)*frame.world
        val y = (pin.y-frame.y)*frame.world
        if (abs(x) > width/2+50 || abs(y) > height/2+50) continue
        // World-anchored buckets keep the same neighbours while panning.
        val col = floor(pin.x*frame.world/56).toInt()
        val row = floor(pin.y*frame.world/56).toInt()
        var match: MutableList<Pin>? = null
        search@ for (i in col-1..col+1) for (j in row-1..row+1) {
            val near = cells[i to j] ?: continue
            if (abs(near.first().x-pin.x)*frame.world < 56 && abs(near.first().y-pin.y)*frame.world < 56) {
                match = near
                break@search
            }
        }
        if (match == null) cells[col to row] = mutableListOf(pin) else match.add(pin)
    }
    return cells.values.toList()
}

internal data class Tile(val x: Int, val y: Int, val z: Int) {
    val count = 1 shl z
    val url get() = "https://webrd0${1+(x+y)%4}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=$x&y=$y&z=$z"
}

internal fun tileLevel(zoom: Double, density: Float) =
    (zoom + log2(density.toDouble())).roundToInt().coerceIn(1,18)

internal fun stableTileLevel(zoom:Double,density:Float,previous:Int):Int {
    val requested=zoom+log2(density.toDouble())
    // Switch up before labels stretch too far, but require a wider reversal to switch back.
    return if(requested-previous in -0.75..0.42) previous
        else (requested+0.10).roundToInt().coerceIn(1,18)
}

internal fun Frame.tiles(w: Double, h: Double, density: Float,z:Int=tileLevel(zoom,density)): List<Tile> {
    val count = 1 shl z
    fun range(center: Double, size: Double): IntRange {
        val radius = size/2/world
        return max(0, floor((center-radius)*count).toInt())..min(count-1, floor((center+radius)*count).toInt())
    }
    return buildList {
        for (i in range(x,w)) for (j in range(y,h)) add(Tile(i,j,z))
    }.sortedBy { abs(it.x+.5-x*count)+abs(it.y+.5-y*count) }
}

// Only the draw pass tracks continuous gestures. Keep the previous tiles until replacements arrive.
@Composable
internal fun MapTiles(camera: MapCamera, frame: Frame, w: Double, h: Double, density: Float,
                      reader: JournalReader, retry:Int, failed: (Boolean) -> Unit) {
    val context = LocalContext.current
    val cache = remember(reader) { LruCache<Tile, ImageBitmap>(72) }
    val images = remember(reader) { mutableStateMapOf<Tile, ImageBitmap>() }
    val limit = remember { Semaphore(5) }
    val previous=remember(reader,density) { intArrayOf(tileLevel(frame.zoom,density)) }
    val level=stableTileLevel(frame.zoom,density,previous[0])
    SideEffect { previous[0]=level }
    val tiles = remember(frame,w,h,density,level) { frame.tiles(w,h,density,level) }
    val viewport by rememberUpdatedState(frame)
    val onFailure by rememberUpdatedState(failed)
    // A pan often changes only one row. Keep overlapping requests and cancel those off screen.
    for (tile in tiles) key(tile) {
        LaunchedEffect(reader, tile, retry) {
            if (tile in images) return@LaunchedEffect
            val hit = cache.get(tile)
            if (hit != null) {
                images[tile] = hit
                return@LaunchedEffect
            }
            val request = ImageRequest.Builder(context).data(tile.url).size(256,256)
                .allowHardware(false).build()
            var attempts=0
            while (true) {
                val drawable = limit.withPermit { reader.images.execute(request).drawable }
                ensureActive()
                val bitmap = (drawable as? BitmapDrawable)?.bitmap
                if (bitmap != null) {
                    bitmap.prepareToDraw()
                    val image = bitmap.asImageBitmap()
                    cache.put(tile,image)
                    images[tile] = image
                    break
                }
                if(++attempts<=2) {
                    delay(if(attempts==1) 900L else 2400L)
                } else {
                    onFailure(true)
                    val atFailure = viewport
                    snapshotFlow { viewport }.first { it != atFailure }
                    attempts=0
                }
            }
        }
    }
    LaunchedEffect(tiles, reader) {
        val wanted = tiles.toSet()
        val stale = images.keys.filterNot { it in wanted }
        stale.drop(80).forEach { images.remove(it) }
        snapshotFlow { wanted.all { it in images } }.first { it }
        stale.forEach { images.remove(it) }
        onFailure(false)
    }
    Canvas(Modifier.fillMaxSize()) {
        val world = camera.world*density
        val cx = camera.x
        val cy = camera.y
        val target = level
        fun drawLevel(current: Boolean) {
            images.forEach { (tile, image) ->
                if ((tile.z == target) != current) return@forEach
                val edge = world/tile.count
                val x = (tile.x.toDouble()/tile.count-cx)*world+size.width/2
                val y = (tile.y.toDouble()/tile.count-cy)*world+size.height/2
                if (x+edge <= 0 || y+edge <= 0 || x >= size.width || y >= size.height) return@forEach
                val left = x.roundToInt()
                val top = y.roundToInt()
                val width = (x+edge).roundToInt()-left
                val height = (y+edge).roundToInt()-top
                if (width > 0 && height > 0) drawImage(image, dstOffset = IntOffset(left,top),
                    dstSize = IntSize(width,height), filterQuality = FilterQuality.Low)
            }
        }
        drawLevel(false)
        drawLevel(true)
    }
}
