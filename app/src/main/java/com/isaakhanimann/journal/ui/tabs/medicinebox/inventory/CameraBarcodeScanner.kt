package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Rect
import android.util.Size
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isaakhanimann.journal.R
import zxingcpp.BarcodeReader
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 基于 CameraX 高清 ImageAnalysis (1080p) + io.github.zxing-cpp:android 的全制式/曲面优化扫码组件：
 * - 覆盖中国 20 位流转码 (CODE_128)、69 码 (EAN_13)、欧美/加拿大橙色药瓶高频制式
 *   (CODE_39 / CODE_93 / UPC_A / UPC_E / EAN_8 / ITF / CODABAR / PDF_417 / DATA_BAR / GS1 DataMatrix)；
 * - 针对曲面瓶优化：1080p 解析流 + minLineCount=1 + LOCAL_AVERAGE + tryDownscale + 中心条带二次裁剪 +
 *   点击画面对焦 + 1x / 1.8x / 2.5x 光学/数码变焦（退远并开 1.8x~2.5x 可大幅减轻圆柱瓶曲面畸变）。
 */
@Composable
fun CameraBarcodeScannerSection(
    isPaused: Boolean,
    onResumeScan: () -> Unit,
    onCodeScanned: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasCameraHardware = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    val latestPaused by rememberUpdatedState(isPaused)
    val latestOnScanned by rememberUpdatedState(onCodeScanned)

    var camera by remember { mutableStateOf<Camera?>(null) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val isDisposed = remember { AtomicBoolean(false) }
    var isTorchEnabled by remember { mutableStateOf(false) }
    var selectedZoom by remember { mutableFloatStateOf(1.8f) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val frameCounter = remember { AtomicInteger(0) }

    val barcodeReader = remember {
        BarcodeReader(
            BarcodeReader.Options(
                formats = setOf(
                    BarcodeReader.Format.DATA_MATRIX,
                    BarcodeReader.Format.CODE_128,
                    BarcodeReader.Format.CODE_39,
                    BarcodeReader.Format.CODE_93,
                    BarcodeReader.Format.EAN_13,
                    BarcodeReader.Format.EAN_8,
                    BarcodeReader.Format.UPC_A,
                    BarcodeReader.Format.UPC_E,
                    BarcodeReader.Format.ITF,
                    BarcodeReader.Format.CODABAR,
                    BarcodeReader.Format.PDF_417,
                    BarcodeReader.Format.DATA_BAR,
                    BarcodeReader.Format.DATA_BAR_EXPANDED,
                    BarcodeReader.Format.DATA_BAR_LIMITED,
                    BarcodeReader.Format.QR_CODE
                ),
                tryHarder = true,
                tryRotate = true,
                tryInvert = true,
                tryDownscale = true,
                isPure = false,
                binarizer = BarcodeReader.Binarizer.LOCAL_AVERAGE,
                minLineCount = 1,
                maxNumberOfSymbols = 1,
                textMode = BarcodeReader.TextMode.HRI
            )
        )
    }

    fun applyZoom(cam: Camera?, targetRatio: Float) {
        val zoomState = cam?.cameraInfo?.zoomState?.value ?: return
        val clamped = targetRatio.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
        runCatching { cam.cameraControl.setZoomRatio(clamped) }
    }

    var boundUseCases by remember { mutableStateOf<List<UseCase>>(emptyList()) }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed.set(true)
            runCatching { camera?.cameraControl?.enableTorch(false) }
            // 仅解绑本组件持有的 UseCase，防止转场结束时误杀新页面相机
            val ownUseCases = boundUseCases
            if (ownUseCases.isNotEmpty()) {
                runCatching { cameraProvider?.unbind(*ownUseCases.toTypedArray()) }
            }
            boundUseCases = emptyList()
            camera = null
            cameraProvider = null
            analysisExecutor.shutdown()
        }
    }

    OutlinedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.QrCodeScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.medicine_box_barcode_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                }

                if (camera?.cameraInfo?.hasFlashUnit() == true) {
                    IconButton(
                        onClick = {
                            val next = !isTorchEnabled
                            isTorchEnabled = next
                            camera?.cameraControl?.enableTorch(next)
                        }
                    ) {
                        Icon(
                            imageVector = if (isTorchEnabled) {
                                Icons.Outlined.FlashlightOn
                            } else {
                                Icons.Outlined.FlashlightOff
                            },
                            contentDescription = stringResource(R.string.medicine_box_camera_torch_toggle)
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.medicine_box_barcode_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // 曲面药瓶推荐变焦快捷切换（退远 15~20cm 并开启 1.8x/2.5x 可大幅减轻圆柱畸变）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(1.0f to "1x", 1.8f to "1.8x", 2.5f to "2.5x").forEach { (ratio, label) ->
                    FilterChip(
                        selected = kotlin.math.abs(selectedZoom - ratio) < 0.05f,
                        onClick = {
                            selectedZoom = ratio
                            applyZoom(camera, ratio)
                        },
                        label = { Text(label) }
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                when {
                    !hasCameraHardware -> {
                        Text(
                            text = stringResource(R.string.medicine_box_camera_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                    !hasCameraPermission -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.medicine_box_camera_permission_needed),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }
                            ) {
                                Text(stringResource(R.string.medicine_box_camera_grant_permission))
                            }
                        }
                    }
                    else -> {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { viewCtx ->
                                val previewView = PreviewView(viewCtx).apply {
                                    scaleType = PreviewView.ScaleType.FILL_CENTER
                                }
                                previewView.setOnTouchListener { v, event ->
                                    if (event.action == MotionEvent.ACTION_UP) {
                                        val cam = camera
                                        if (cam != null) {
                                            val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                                            val action = FocusMeteringAction.Builder(
                                                point,
                                                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                            ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                                            runCatching { cam.cameraControl.startFocusAndMetering(action) }
                                        }
                                        v.performClick()
                                    }
                                    true
                                }
                                val providerFuture = ProcessCameraProvider.getInstance(viewCtx)
                                providerFuture.addListener(
                                    {
                                        if (isDisposed.get() ||
                                            !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                                        ) {
                                            return@addListener
                                        }
                                        runCatching {
                                            val provider = providerFuture.get()
                                            if (isDisposed.get()) {
                                                return@addListener
                                            }
                                            cameraProvider = provider
                                            val preview = Preview.Builder().build().also {
                                                it.surfaceProvider = previewView.surfaceProvider
                                            }
                                            val resolutionSelector = ResolutionSelector.Builder()
                                                .setResolutionStrategy(
                                                    ResolutionStrategy(
                                                        Size(1920, 1080),
                                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                                    )
                                                )
                                                .build()
                                            val analysis = ImageAnalysis.Builder()
                                                .setResolutionSelector(resolutionSelector)
                                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                                .build()
                                                .also { useCase ->
                                                    useCase.setAnalyzer(analysisExecutor) { proxy ->
                                                        analyzeFrameWithZxingCpp(
                                                            imageProxy = proxy,
                                                            reader = barcodeReader,
                                                            frameIndex = frameCounter.incrementAndGet(),
                                                            isPaused = { latestPaused },
                                                            onDecoded = { decoded ->
                                                                ContextCompat.getMainExecutor(viewCtx).execute {
                                                                    latestOnScanned(decoded)
                                                                }
                                                            }
                                                        )
                                                    }
                                                }
                                            provider.unbindAll()
                                            val bound = provider.bindToLifecycle(
                                                lifecycleOwner,
                                                CameraSelector.DEFAULT_BACK_CAMERA,
                                                preview,
                                                analysis
                                            )
                                            boundUseCases = listOf(preview, analysis)
                                            camera = bound
                                            applyZoom(bound, selectedZoom)
                                            // 绑定后主动触发一次中心自动对焦
                                            previewView.post {
                                                val center = previewView.meteringPointFactory.createPoint(
                                                    previewView.width / 2f,
                                                    previewView.height / 2f
                                                )
                                                val af = FocusMeteringAction.Builder(
                                                    center,
                                                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                                ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                                                runCatching { bound.cameraControl.startFocusAndMetering(af) }
                                            }
                                        }
                                    },
                                    ContextCompat.getMainExecutor(viewCtx)
                                )
                                previewView
                            }
                        )

                        // 中央扫描瞄准框（引导把曲面条码对准画面中心最平区域）
                        if (!isPaused) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.76f)
                                    .height(72.dp)
                                    .border(
                                        width = 1.5.dp,
                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                            )
                        }

                        if (isPaused) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(16.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.medicine_box_barcode_paused),
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    FilledTonalButton(onClick = onResumeScan) {
                                        Icon(
                                            imageVector = Icons.Outlined.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.medicine_box_barcode_resume))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun analyzeFrameWithZxingCpp(
    imageProxy: ImageProxy,
    reader: BarcodeReader,
    frameIndex: Int,
    isPaused: () -> Boolean,
    onDecoded: (String) -> Unit
) {
    try {
        if (isPaused()) return
        // 第一通：原生 Y 平面整帧高速解码
        val results = runCatching { reader.read(imageProxy) }.getOrNull().orEmpty()
        val first = results.firstOrNull { !it.text.isNullOrBlank() }
        if (first != null) {
            val text = first.text?.trim().orEmpty()
            if (text.isNotEmpty()) {
                onDecoded(text)
                return
            }
        }

        // 第二通（每 3 帧一次）：针对曲面药瓶，裁切中心 64% 区域去除瓶身两侧强畸变反光干扰后再解码
        if (frameIndex % 3 == 0) {
            val bitmap = runCatching { imageProxy.toBitmap() }.getOrNull() ?: return
            try {
                val cropW = (bitmap.width * 0.64f).toInt().coerceAtLeast(64)
                val cropH = (bitmap.height * 0.64f).toInt().coerceAtLeast(64)
                val left = ((bitmap.width - cropW) / 2).coerceAtLeast(0)
                val top = ((bitmap.height - cropH) / 2).coerceAtLeast(0)
                val roi = Rect(left, top, left + cropW, top + cropH)
                val cropResults = runCatching {
                    reader.read(bitmap, roi, imageProxy.imageInfo.rotationDegrees)
                }.getOrNull().orEmpty()
                val cropHit = cropResults.firstOrNull { !it.text.isNullOrBlank() }?.text?.trim().orEmpty()
                if (cropHit.isNotEmpty()) {
                    onDecoded(cropHit)
                }
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    } finally {
        imageProxy.close()
    }
}
