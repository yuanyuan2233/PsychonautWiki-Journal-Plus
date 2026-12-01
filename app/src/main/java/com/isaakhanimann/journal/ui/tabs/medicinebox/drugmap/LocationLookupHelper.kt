package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import com.isaakhanimann.journal.data.map.CoordinateCrs
import com.isaakhanimann.journal.data.map.GeoCoordinate
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

sealed interface CoarseLocationResult {
    data class Success(val coordinate: GeoCoordinate) : CoarseLocationResult
    data object PermissionDenied : CoarseLocationResult
    data object HardwareOrProviderUnavailable : CoarseLocationResult
    data class Failed(val reason: String) : CoarseLocationResult
}

/**
 * 原生 LocationManager 单次粗略定位速查工具（不引入闭源定位 SDK）。
 * 正确处理无定位权限、无定位硬件或所有定位提供器关闭的降级场景。
 */
object LocationLookupHelper {

    fun hasCoarseLocationPermission(context: Context): Boolean {
        val coarseGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return coarseGranted || fineGranted
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchSingleCoarseLocation(
        context: Context,
        timeoutMillis: Long = 5_000L
    ): CoarseLocationResult {
        if (!hasCoarseLocationPermission(context)) {
            return CoarseLocationResult.PermissionDenied
        }

        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return CoarseLocationResult.HardwareOrProviderUnavailable

        val candidateProviders = listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
            LocationManager.GPS_PROVIDER
        )

        val enabledProviders = candidateProviders.filter { provider ->
            runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)
        }
        if (enabledProviders.isEmpty()) {
            return CoarseLocationResult.HardwareOrProviderUnavailable
        }

        // 先尝试快速读取最近一次已知粗略位置
        val lastKnown = enabledProviders
            .mapNotNull { provider ->
                runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
            }
            .maxByOrNull { it.time }
        if (lastKnown != null) {
            return CoarseLocationResult.Success(
                GeoCoordinate(
                    latitude = lastKnown.latitude,
                    longitude = lastKnown.longitude,
                    crs = CoordinateCrs.WGS84
                )
            )
        }

        val activeProvider = enabledProviders.first()
        val fetched = withTimeoutOrNull(timeoutMillis) {
            requestSingleLocationUpdate(context, locationManager, activeProvider)
        } ?: return CoarseLocationResult.Failed("定位超时，已保持当前地图视野")

        return CoarseLocationResult.Success(
            GeoCoordinate(
                latitude = fetched.latitude,
                longitude = fetched.longitude,
                crs = CoordinateCrs.WGS84
            )
        )
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun requestSingleLocationUpdate(
        context: Context,
        locationManager: LocationManager,
        provider: String
    ): Location? = suspendCancellableCoroutine { continuation ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val cancellationSignal = CancellationSignal()
            continuation.invokeOnCancellation { cancellationSignal.cancel() }
            runCatching {
                locationManager.getCurrentLocation(
                    provider,
                    cancellationSignal,
                    ContextCompat.getMainExecutor(context)
                ) { location ->
                    if (continuation.isActive) {
                        continuation.resume(location)
                    }
                }
            }.onFailure {
                if (continuation.isActive) continuation.resume(null)
            }
        } else {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (continuation.isActive) {
                        locationManager.removeUpdates(this)
                        continuation.resume(location)
                    }
                }
            }
            continuation.invokeOnCancellation {
                runCatching { locationManager.removeUpdates(listener) }
            }
            runCatching {
                locationManager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            }.onFailure {
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }
}
