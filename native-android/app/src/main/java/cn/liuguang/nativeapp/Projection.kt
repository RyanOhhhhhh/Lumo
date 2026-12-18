package cn.liuguang.nativeapp

import kotlin.math.*

internal data class Pin(val entry: Entry, val x: Double, val y: Double)

// Match frontend/src/geo.ts for the GCJ-02 basemap only. Never change saved WGS84 coordinates.
internal fun Entry.pin(): Pin? {
    if (photos.isEmpty()) return null
    val lat = story.lat ?: return null
    val lon = story.lng ?: return null
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    val (x,y) = Point(lat, lon).project()
    return Pin(this, x, y)
}

internal fun Point.project(): Pair<Double, Double> {
    var lat = this.lat
    var lon = lng
    if (lon in 72.004..137.8347 && lat in 0.8293..55.8271) {
        val x = lon - 105
        val y = lat - 35
        val wave = 20 * (sin(6*x*PI) + sin(2*x*PI))
        val dy = -100 + 2*x + 3*y + .2*y*y + .1*x*y + .2*sqrt(abs(x)) +
            (wave + 20*sin(y*PI) + 40*sin(y*PI/3) + 160*sin(y*PI/12) + 320*sin(y*PI/30))*2/3
        val dx = 300 + x + 2*y + .1*x*x + .1*x*y + .1*sqrt(abs(x)) +
            (wave + 20*sin(x*PI) + 40*sin(x*PI/3) + 150*sin(x*PI/12) + 300*sin(x*PI/30))*2/3
        val r = lat*PI/180
        val e = .006693421622965943
        val m = 1 - e*sin(r)*sin(r)
        lat += dy*180*m*sqrt(m)/(6378245*(1-e)*PI)
        lon += dx*180*sqrt(m)/(6378245*cos(r)*PI)
    }
    val angle = lat.coerceIn(-85.05112878,85.05112878)*PI/180
    return (lon+180)/360 to (1-asinh(tan(angle))/PI)/2
}

internal fun unproject(x: Double, y: Double): Point {
    fun latitude(v: Double) = atan(sinh(PI * (1 - 2*v))) * 180 / PI
    val target = Point(latitude(y), x*360-180)
    var guess = target
    repeat(6) {
        val (gx, gy) = guess.project()
        guess = Point((guess.lat + target.lat - latitude(gy)).coerceIn(-90.0,90.0),
            (guess.lng + (x-gx)*360).coerceIn(-180.0,180.0))
    }
    return guess
}
