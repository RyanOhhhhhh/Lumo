package cn.liuguang.nativeapp

// Budget one square ARGB preview at roughly one eighth of the app heap.
internal fun previewEdge(heapBytes: Long): Int =
    kotlin.math.sqrt(heapBytes.toDouble() / 32).toInt().coerceIn(1024, 4096)
