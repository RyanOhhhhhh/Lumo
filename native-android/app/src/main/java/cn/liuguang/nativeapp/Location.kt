package cn.liuguang.nativeapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal fun Context.granted(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

@Suppress("MissingPermission")
internal suspend fun Context.currentPoint(): Point? {
    val precise = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    if (!precise && !granted(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
    val manager = getSystemService(LocationManager::class.java) ?: return null
    val providers = listOfNotNull(
        if (precise) LocationManager.GPS_PROVIDER else null,
        LocationManager.NETWORK_PROVIDER
    ).filter { manager.isProviderEnabled(it) }
    if (providers.isEmpty()) return null
    return withTimeoutOrNull(15000) {
        suspendCancellableCoroutine { cont ->
            val signals = providers.map { android.os.CancellationSignal() }
            cont.invokeOnCancellation { signals.forEach { it.cancel() } }
            var pending = providers.size
            providers.forEachIndexed { i, provider ->
                LocationManagerCompat.getCurrentLocation(manager, provider, signals[i],
                    ContextCompat.getMainExecutor(this@currentPoint)) { location ->
                    pending--
                    if (cont.isActive && (location != null || pending == 0)) {
                        signals.forEach { it.cancel() }
                        cont.resume(location?.let { Point(it.latitude, it.longitude) })
                    }
                }
            }
        }
    }
}
