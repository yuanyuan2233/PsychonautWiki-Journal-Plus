package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.ExifInterface
import android.net.Uri
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.isaakhanimann.journal.data.ocr.DrugBoxFaceRole
import com.isaakhanimann.journal.data.ocr.OfflineOcrFrameInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 16:10 拍药盒离线 OCR 取景卡片（高画质 + 点击对焦 + 变焦 + 原文行一键点选 + 清空重拍）：
 * - 支持拍摄「主信息面 (PRIMARY_INFO_FACE)」与「补拍效期面 (EXPIRY_LOT_FACE)」；
 * - 使用 CAPTURE_MODE_MAXIMIZE_QUALITY 提升药盒小字与侧面喷码清晰度；
 * - 支持展示 OCR 识别原文芯片（点击任一行直接填入药名并重查 L2）与一键清空重拍。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CameraOcrCaptureCard(
    activeFaceRole: DrugBoxFaceRole,
    isRecognizing: Boolean,
    isOcrModelReady: Boolean,
    statusMessage: String?,
    recognizedLines: List<String> = emptyList(),
    onSelectFaceRole: (DrugBoxFaceRole) -> Unit,
    onFrameCaptured: (faceRole: DrugBoxFaceRole, frame: OfflineOcrFrameInput) -> Unit,
    onSelectRawLineAsDrugName: (String) -> Unit = {},
    onResetCapture: () -> Unit = {},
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

    val coroutineScope = rememberCoroutineScope()
    var pendingGalleryFaceRole by remember { mutableStateOf(activeFaceRole) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var boundUseCases by remember { mutableStateOf<List<UseCase>>(emptyList()) }
    val isDisposed = remember { AtomicBoolean(false) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var isTorchEnabled by remember { mutableStateOf(false) }
    var selectedZoom by remember { mutableFloatStateOf(1.0f) }
    var cameraBindError by remember { mutableStateOf<String?>(null) }
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val targetRole = pendingGalleryFaceRole
            coroutineScope.launch(Dispatchers.IO) {
                var exceededLimit = false
                val bytes = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        readStreamBytesWithLimit(stream, MAX_GALLERY_IMAGE_BYTES).also {
                            if (it == null) exceededLimit = true
                        }
                    }
                }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) {
                    val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                    val exifRotation = readGalleryExifRotationDegrees(bytes)
                    withContext(Dispatchers.Main) {
                        cameraBindError = null
                        onFrameCaptured(
                            targetRole,
                            OfflineOcrFrameInput(
                                imageBytes = bytes,
                                mimeType = mime,
                                rotationDegrees = exifRotation
                            )
                        )
                    }
                } else if (exceededLimit) {
                    withContext(Dispatchers.Main) {
                        cameraBindError = "> 20 MB"
                    }
                }
            }
        }
    }

    fun applyZoom(cam: Camera?, targetRatio: Float) {
        val zoomState = cam?.cameraInfo?.zoomState?.value ?: return
        val clamped = targetRatio.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
        runCatching { cam.cameraControl.setZoomRatio(clamped) }
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed.set(true)
            runCatching { camera?.cameraControl?.enableTorch(false) }
            // 仅解绑本组件持有的 UseCase，严禁调用进程级 unbindAll() 误杀转场期间新页面的相机
            val ownUseCases = boundUseCases
            if (ownUseCases.isNotEmpty()) {
                runCatching { cameraProvider?.unbind(*ownUseCases.toTypedArray()) }
            }
            boundUseCases = emptyList()
            camera = null
            imageCapture = null
            cameraProvider = null
            captureExecutor.shutdown()
        }
    }

    fun triggerShutter(role: DrugBoxFaceRole) {
        onSelectFaceRole(role)
        val capture = imageCapture ?: return
        capture.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val frame = extractOcrFrame(image)
                    image.close()
                    if (frame != null) {
                        ContextCompat.getMainExecutor(context).execute {
                            onFrameCaptured(role, frame)
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    ContextCompat.getMainExecutor(context).execute {
                        cameraBindError = exception.localizedMessage
                    }
                }
            }
        )
    }

    OutlinedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!isOcrModelReady) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.medicine_box_ocr_model_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }

            // 16:10 相机预览取景窗（支持点击屏幕对焦）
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
                                            val capture = ImageCapture.Builder()
                                                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                                                .setJpegQuality(95)
                                                .build()
                                            provider.unbindAll()
                                            val bound = provider.bindToLifecycle(
                                                lifecycleOwner,
                                                CameraSelector.DEFAULT_BACK_CAMERA,
                                                preview,
                                                capture
                                            )
                                            boundUseCases = listOf(preview, capture)
                                            camera = bound
                                            imageCapture = capture
                                            cameraBindError = null
                                            applyZoom(bound, selectedZoom)
                                        }.onFailure { err ->
                                            cameraBindError = err.localizedMessage
                                        }
                                    },
                                    ContextCompat.getMainExecutor(viewCtx)
                                )
                                previewView
                            }
                        )

                        if (camera?.cameraInfo?.hasFlashUnit() == true) {
                            IconButton(
                                onClick = {
                                    val next = !isTorchEnabled
                                    isTorchEnabled = next
                                    camera?.cameraControl?.enableTorch(next)
                                },
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (isTorchEnabled) {
                                        Icons.Outlined.FlashlightOn
                                    } else {
                                        Icons.Outlined.FlashlightOff
                                    },
                                    contentDescription = stringResource(R.string.medicine_box_camera_torch_toggle),
                                    tint = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }

                        Surface(
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(8.dp)
                        ) {
                            Text(
                                text = if (activeFaceRole == DrugBoxFaceRole.PRIMARY_INFO_FACE) {
                                    stringResource(R.string.medicine_box_ocr_face_primary_hint)
                                } else {
                                    stringResource(R.string.medicine_box_ocr_face_expiry_hint)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (isRecognizing) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                text = stringResource(R.string.medicine_box_ocr_recognizing),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

            // 变焦快捷切换（拍小字/国产效期喷码建议 1.5x~2x，避免贴太近失焦）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1.0f to "1x", 1.5f to "1.5x", 2.0f to "2x").forEach { (ratio, label) ->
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
                if (recognizedLines.isNotEmpty() || statusMessage != null) {
                    TextButton(
                        onClick = onResetCapture,
                        enabled = !isRecognizing
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.medicine_box_ocr_reset_capture))
                    }
                }
            }

            // 操作按钮：拍摄主面 / 补拍效期面
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { triggerShutter(DrugBoxFaceRole.PRIMARY_INFO_FACE) },
                    enabled = hasCameraHardware && hasCameraPermission && imageCapture != null && !isRecognizing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CameraAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.medicine_box_ocr_capture_primary),
                        maxLines = 1
                    )
                }

                FilledTonalButton(
                    onClick = { triggerShutter(DrugBoxFaceRole.EXPIRY_LOT_FACE) },
                    enabled = hasCameraHardware && hasCameraPermission && imageCapture != null && !isRecognizing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Event,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.medicine_box_ocr_capture_expiry),
                        maxLines = 1
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        pendingGalleryFaceRole = activeFaceRole
                        galleryLauncher.launch("image/*")
                    },
                    enabled = !isRecognizing
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.medicine_box_ocr_pick_gallery))
                }

                val infoText = statusMessage ?: cameraBindError
                if (!infoText.isNullOrBlank()) {
                    Text(
                        text = infoText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // 识别原文行芯片：点击任意一行可直接填入药品名称并重查药理库
            if (recognizedLines.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.medicine_box_ocr_raw_lines_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        recognizedLines.take(12).forEach { line ->
                            AssistChip(
                                onClick = { onSelectRawLineAsDrugName(line) },
                                label = {
                                    Text(
                                        text = line.take(28),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_GALLERY_IMAGE_BYTES = 20 * 1024 * 1024

private fun readGalleryExifRotationDegrees(bytes: ByteArray): Int = runCatching {
    when (
        ExifInterface(java.io.ByteArrayInputStream(bytes)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    ) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }
}.getOrDefault(0)

private fun readStreamBytesWithLimit(input: InputStream, maxBytes: Int): ByteArray? {
    val buffer = ByteArray(16 * 1024)
    val out = ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

private fun extractOcrFrame(image: ImageProxy): OfflineOcrFrameInput? {
    val rotation = image.imageInfo.rotationDegrees
    if (image.format == ImageFormat.JPEG && image.planes.isNotEmpty()) {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return OfflineOcrFrameInput(
            imageBytes = bytes,
            mimeType = "image/jpeg",
            rotationDegrees = rotation
        )
    }
    return runCatching {
        val bitmap = image.toBitmap()
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        OfflineOcrFrameInput(
            imageBytes = out.toByteArray(),
            mimeType = "image/jpeg",
            rotationDegrees = rotation
        )
    }.getOrNull()
}
