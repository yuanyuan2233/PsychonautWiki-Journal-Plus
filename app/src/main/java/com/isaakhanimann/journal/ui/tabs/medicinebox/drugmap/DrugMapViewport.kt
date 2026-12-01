package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isaakhanimann.journal.data.map.CloudMapStyleConfig
import com.isaakhanimann.journal.data.map.GeoCoordinate
import com.isaakhanimann.journal.data.map.MapCameraBounds
import com.isaakhanimann.journal.data.map.PharmacyPoiDto
import com.isaakhanimann.journal.data.map.cloud.DefaultCloudMapStyleProvider
import com.isaakhanimann.journal.data.map.local.ShanghaiExampleDataset
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * 隔离封装 MapLibre 地图视图：
 * - 随 Compose 生命周期安全托管 MapView。
 * - 支持深浅色样式切换与药房 POI Marker 渲染。
 * - 当纯离线模式开启时，硬阻断一切在线 styleUrl 与联网请求，改用内置零瓦片合法兜底 Style JSON。
 */
@Composable
fun DrugMapViewport(
    styleConfig: CloudMapStyleConfig,
    isPureOfflineEnabled: Boolean,
    pharmacies: List<PharmacyPoiDto>,
    cameraBounds: MapCameraBounds?,
    focusCoordinate: GeoCoordinate?,
    onSelectPharmacy: (PharmacyPoiDto) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSelect by rememberUpdatedState(onSelectPharmacy)
    val latestPharmacies by rememberUpdatedState(pharmacies)

    val mapView = remember {
        ensureMapLibreInitialized(context)
        MapView(context).apply {
            onCreate(Bundle())
        }
    }

    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var markerPharmacyIndex by remember { mutableStateOf<Map<Long, PharmacyPoiDto>>(emptyMap()) }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { map ->
            mapLibreMap = map
            map.cameraPosition = CameraPosition.Builder()
                .target(
                    LatLng(
                        ShanghaiExampleDataset.SHANGHAI_CENTER_LAT,
                        ShanghaiExampleDataset.SHANGHAI_CENTER_LNG
                    )
                )
                .zoom(ShanghaiExampleDataset.SHANGHAI_DEFAULT_ZOOM)
                .build()
            map.setOnMarkerClickListener { marker: Marker ->
                val matched = markerPharmacyIndex[marker.id]
                    ?: latestPharmacies.firstOrNull { it.nameZh == marker.title }
                if (matched != null) {
                    latestOnSelect(matched)
                    true
                } else {
                    false
                }
            }
        }
    }

    // 响应纯离线开关与深浅色样式切换
    LaunchedEffect(mapLibreMap, styleConfig, isPureOfflineEnabled) {
        val map = mapLibreMap ?: return@LaunchedEffect
        MapLibre.setConnected(!isPureOfflineEnabled)
        val allowedUrl = DefaultCloudMapStyleProvider.resolveAllowedStyleUrl(
            isPureOfflineEnabled = isPureOfflineEnabled,
            configuredStyleUrl = styleConfig.styleUrl
        )
        val fallbackJson = styleConfig.styleJsonFallback
            ?: DefaultCloudMapStyleProvider.FALLBACK_LIGHT_STYLE_JSON
        val styleBuilder = if (allowedUrl != null) {
            Style.Builder().fromUrl(allowedUrl)
        } else {
            Style.Builder().fromJson(fallbackJson)
        }
        map.setStyle(styleBuilder)
    }

    // 渲染药房 Marker
    LaunchedEffect(mapLibreMap, pharmacies) {
        val map = mapLibreMap ?: return@LaunchedEffect
        map.clear()
        val indexMap = HashMap<Long, PharmacyPoiDto>(pharmacies.size)
        for (poi in pharmacies) {
            val marker = map.addMarker(
                MarkerOptions()
                    .position(LatLng(poi.coordinate.latitude, poi.coordinate.longitude))
                    .title(poi.nameZh)
                    .snippet(poi.addressZh)
            )
            indexMap[marker.id] = poi
        }
        markerPharmacyIndex = indexMap
    }

    // 更新视野聚焦
    LaunchedEffect(mapLibreMap, focusCoordinate, cameraBounds, pharmacies) {
        val map = mapLibreMap ?: return@LaunchedEffect
        when {
            focusCoordinate != null -> {
                map.animateCamera(
                    CameraUpdateFactory.newLatLngZoom(
                        LatLng(focusCoordinate.latitude, focusCoordinate.longitude),
                        13.0
                    )
                )
            }
            pharmacies.size >= 2 -> {
                val boundsBuilder = LatLngBounds.Builder()
                pharmacies.forEach {
                    boundsBuilder.include(LatLng(it.coordinate.latitude, it.coordinate.longitude))
                }
                runCatching {
                    map.animateCamera(CameraUpdateFactory.newLatLngBounds(boundsBuilder.build(), 96))
                }
            }
            cameraBounds != null -> {
                val bounds = LatLngBounds.Builder()
                    .include(LatLng(cameraBounds.northLatitude, cameraBounds.eastLongitude))
                    .include(LatLng(cameraBounds.southLatitude, cameraBounds.westLongitude))
                    .build()
                runCatching {
                    map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, 64))
                }
            }
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier
    )
}

private fun ensureMapLibreInitialized(context: Context) {
    if (!MapLibre.hasInstance()) {
        MapLibre.getInstance(context.applicationContext)
    }
}
