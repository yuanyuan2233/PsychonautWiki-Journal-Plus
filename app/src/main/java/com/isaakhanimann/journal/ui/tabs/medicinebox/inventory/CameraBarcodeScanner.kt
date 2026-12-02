package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isaakhanimann.journal.R
import zxingcpp.BarcodeReader
import java.util.concurrent.Executors

/**
 * 基于 CameraX ImageAnalysis + io.github.zxing-cpp:android (BarcodeReader Y 平面直读) 的辅助扫码组件：
 * - 支持中国 20 位药品流转码 (CODE_128)、69 码 EAN_13、UPC_A、欧盟/国际 GS1 DataMatrix 与 QR_CODE；
 * - TextMode.HRI 输出 GS1 括号格式，并可无缝交由 TraceCodeResolver / DrugCodePreParser 解析。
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
    var isTorchEnabled by remember { mutableStateOf(false) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    val barcodeReader = remember {
        BarcodeReader(
            BarcodeReader.Options(
                formats = setOf(
                    BarcodeReader.Format.DATA_MATRIX,
                    BarcodeReader.Format.CODE_128,
                    BarcodeReader.Format.EAN_13,
                    BarcodeReader.Format.UPC_A,
                    BarcodeReader.Format.QR_CODE
                ),
                tryHarder = true,
                tryRotate = true,
                tryInvert = true,
                maxNumberOfSymbols = 1,
                textMode = BarcodeReader.TextMode.HRI
            )
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { camera?.cameraControl?.enableTorch(false) }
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
                                val providerFuture = ProcessCameraProvider.getInstance(viewCtx)
                                providerFuture.addListener(
                                    {
                                        runCatching {
                                            val provider = providerFuture.get()
                                            val preview = Preview.Builder().build().also {
                                                it.surfaceProvider = previewView.surfaceProvider
                                            }
                                            val analysis = ImageAnalysis.Builder()
                                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                                .build()
                                                .also { useCase ->
                                                    useCase.setAnalyzer(analysisExecutor) { proxy ->
                                                        analyzeFrameWithZxingCpp(
                                                            imageProxy = proxy,
                                                            reader = barcodeReader,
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
                                            camera = provider.bindToLifecycle(
                                                lifecycleOwner,
                                                CameraSelector.DEFAULT_BACK_CAMERA,
                                                preview,
                                                analysis
                                            )
                                        }
                                    },
                                    ContextCompat.getMainExecutor(viewCtx)
                                )
                                previewView
                            }
                        )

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
    isPaused: () -> Boolean,
    onDecoded: (String) -> Unit
) {
    try {
        if (isPaused()) return
        val results = runCatching { reader.read(imageProxy) }.getOrNull().orEmpty()
        val first = results.firstOrNull { !it.text.isNullOrBlank() } ?: return
        val text = first.text?.trim() ?: return
        if (text.isNotEmpty()) {
            onDecoded(text)
        }
    } finally {
        imageProxy.close()
    }
}
