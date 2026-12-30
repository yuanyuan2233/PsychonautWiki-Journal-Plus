package com.isaakhanimann.journal.ui.tabs.medicinebox.prescription

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.ocr.OfflineOcrFrameInput
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.localizedFormulationName
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.releaseMechanismLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PrescriptionInboundScreen(
    sourcePrescriptionUid: String?,
    onNavigateBack: () -> Unit,
    viewModel: PrescriptionInboundViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(sourcePrescriptionUid) {
        viewModel.initFromSourcePrescription(sourcePrescriptionUid)
    }

    LaunchedEffect(uiState.submittedSuccessfully) {
        if (uiState.submittedSuccessfully) {
            onNavigateBack()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (uiState.isRefillMode) {
                                R.string.prescription_refill_title
                            } else {
                                R.string.prescription_inbound_title
                            }
                        )
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.medicine_box_action_back)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::toggleFavorite) {
                        Icon(
                            imageVector = if (uiState.isFavorite) {
                                Icons.Filled.Star
                            } else {
                                Icons.Outlined.StarBorder
                            },
                            contentDescription = stringResource(R.string.prescription_favorite_toggle),
                            tint = if (uiState.isFavorite) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    uiState.error?.let { uiError ->
                        val resolvedErrorText = when {
                            uiError.useUnnamedArgFallback ->
                                stringResource(uiError.messageRes, stringResource(R.string.prescription_unnamed_drug))
                            uiError.arg != null ->
                                stringResource(uiError.messageRes, uiError.arg)
                            else ->
                                stringResource(uiError.messageRes)
                        }
                        Text(
                            text = resolvedErrorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    val validCount = uiState.selectedValidItemsCount
                    Button(
                        onClick = viewModel::submitBatchInbound,
                        enabled = validCount > 0 && !uiState.isSubmitting && !uiState.isRecognizing,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (uiState.isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(stringResource(R.string.prescription_submit_batch, validCount))
                    }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (uiState.isRefillMode) {
                item(key = "refill_banner") {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.prescription_refill_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            } else {
                item(key = "camera_capture") {
                    PrescriptionCameraCaptureCard(
                        pages = uiState.pages,
                        isRecognizing = uiState.isRecognizing,
                        isOcrModelReady = uiState.isOcrModelReady,
                        onPageCaptured = viewModel::onPageCaptured,
                        onPagesCaptured = viewModel::onPagesCaptured,
                        onRemovePage = viewModel::removePage,
                        onReparseAll = viewModel::reparseAllPages
                    )
                }
            }

            uiState.duplicateWarningLabel?.let { label ->
                item(key = "duplicate_warning") {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                text = stringResource(R.string.prescription_duplicate_warning, label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }

            if (uiState.hasAttemptedRecognize && uiState.items.isEmpty() && !uiState.isRecognizing) {
                item(key = "no_items_hint") {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.prescription_no_items_recognized),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            item(key = "prescription_meta") {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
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
                            Text(
                                text = stringResource(R.string.prescription_meta_section),
                                style = MaterialTheme.typography.titleSmall
                            )
                            FilterChip(
                                selected = uiState.isFavorite,
                                onClick = viewModel::toggleFavorite,
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (uiState.isFavorite) {
                                            Icons.Filled.Star
                                        } else {
                                            Icons.Outlined.StarBorder
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text(stringResource(R.string.prescription_favorite_toggle)) }
                            )
                        }
                        OutlinedTextField(
                            value = uiState.titleInput,
                            onValueChange = viewModel::updateTitle,
                            label = { Text(stringResource(R.string.prescription_field_title)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = uiState.hospitalNameInput,
                                onValueChange = viewModel::updateHospitalName,
                                label = { Text(stringResource(R.string.prescription_field_hospital)) },
                                singleLine = true,
                                modifier = Modifier.weight(1.2f)
                            )
                            OutlinedTextField(
                                value = uiState.dateInput,
                                onValueChange = viewModel::updateDateInput,
                                label = { Text(stringResource(R.string.prescription_field_date)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = uiState.noteInput,
                            onValueChange = viewModel::updateNoteInput,
                            label = { Text(stringResource(R.string.prescription_field_note)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            item(key = "items_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.prescription_items_section, uiState.items.count { it.isSelected }),
                        style = MaterialTheme.typography.titleMedium
                    )
                    TextButton(onClick = viewModel::addManualItem) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.prescription_add_manual_item))
                    }
                }
            }

            items(
                items = uiState.items,
                key = { it.localId }
            ) { item ->
                PrescriptionDraftItemCard(
                    item = item,
                    onToggleSelect = { viewModel.toggleItemSelected(item.localId) },
                    onRemove = { viewModel.removeItem(item.localId) },
                    onDrugNameChange = { viewModel.updateItemDrugName(item.localId, it) },
                    onSelectCandidate = { viewModel.selectItemCandidate(item.localId, it) },
                    onQtyChange = { viewModel.updateItemQuantity(item.localId, it) },
                    onQtyUnitChange = { viewModel.updateItemQtyUnit(item.localId, it) },
                    onStrengthChange = { viewModel.updateItemStrength(item.localId, it) },
                    onStrengthUnitChange = { viewModel.updateItemStrengthUnit(item.localId, it) },
                    onSigChange = { viewModel.updateItemSigText(item.localId, it) },
                    onDailyQtyChange = { viewModel.updateItemDailyQty(item.localId, it) },
                    onToggleCreateRoutine = { viewModel.toggleItemCreateRoutine(item.localId) }
                )
            }
        }
    }
}

@Composable
private fun PrescriptionCameraCaptureCard(
    pages: List<CapturedPrescriptionPage>,
    isRecognizing: Boolean,
    isOcrModelReady: Boolean,
    onPageCaptured: (OfflineOcrFrameInput) -> Unit,
    onPagesCaptured: (List<OfflineOcrFrameInput>) -> Unit,
    onRemovePage: (String) -> Unit,
    onReparseAll: () -> Unit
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
    var camera by remember { mutableStateOf<Camera?>(null) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var boundUseCases by remember { mutableStateOf<List<UseCase>>(emptyList()) }
    val isDisposed = remember { AtomicBoolean(false) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var isTorchEnabled by remember { mutableStateOf(false) }
    var selectedZoom by remember { mutableFloatStateOf(1.0f) }
    var cameraBindError by remember { mutableStateOf<String?>(null) }
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }

    val coroutineScope = rememberCoroutineScope()
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            coroutineScope.launch(Dispatchers.IO) {
                val frames = ArrayList<OfflineOcrFrameInput>(uris.size)
                var skippedOversizedCount = 0
                for (uri in uris) {
                    var exceeded = false
                    val bytes = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            readRxStreamBytesWithLimit(stream, MAX_RX_GALLERY_IMAGE_BYTES).also {
                                if (it == null) exceeded = true
                            }
                        }
                    }.getOrNull()
                    if (bytes != null && bytes.isNotEmpty()) {
                        val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                        val exifRotation = readRxExifRotationDegrees(bytes)
                        frames += OfflineOcrFrameInput(
                            imageBytes = bytes,
                            mimeType = mime,
                            rotationDegrees = exifRotation
                        )
                    } else if (exceeded) {
                        skippedOversizedCount++
                    }
                }
                withContext(Dispatchers.Main) {
                    if (frames.isNotEmpty()) {
                        cameraBindError = if (skippedOversizedCount > 0) "> 20 MB ($skippedOversizedCount)" else null
                        onPagesCaptured(frames)
                    } else if (skippedOversizedCount > 0) {
                        cameraBindError = "> 20 MB ($skippedOversizedCount)"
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

    fun triggerShutter() {
        val capture = imageCapture ?: return
        capture.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val frame = extractRxOcrFrame(image)
                    image.close()
                    if (frame != null) {
                        ContextCompat.getMainExecutor(context).execute {
                            onPageCaptured(frame)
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

    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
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
                            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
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
                                    imageVector = if (isTorchEnabled) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff,
                                    contentDescription = stringResource(R.string.medicine_box_camera_torch_toggle),
                                    tint = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }

                        Surface(
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.84f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.prescription_camera_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (isRecognizing) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                text = stringResource(R.string.prescription_recognizing),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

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
                if (pages.isNotEmpty()) {
                    TextButton(
                        onClick = onReparseAll,
                        enabled = !isRecognizing
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.prescription_reparse))
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = ::triggerShutter,
                    enabled = hasCameraHardware && hasCameraPermission && imageCapture != null && !isRecognizing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CameraAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.prescription_capture_page), maxLines = 1)
                }

                OutlinedButton(
                    onClick = { galleryLauncher.launch("image/*") },
                    enabled = !isRecognizing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.prescription_pick_gallery), maxLines = 1)
                }
            }

            if (!cameraBindError.isNullOrBlank()) {
                Text(
                    text = cameraBindError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (pages.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.prescription_pages_count, pages.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(
                        items = pages,
                        key = { _, p -> p.pageId }
                    ) { idx, page ->
                        val previewBitmap = remember(page.pageId) {
                            decodeThumbnailBitmap(page.frame.imageBytes, maxSidePx = 220)
                        }
                        Box(
                            modifier = Modifier
                                .size(width = 76.dp, height = 96.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        ) {
                            if (previewBitmap != null) {
                                Image(
                                    bitmap = previewBitmap.asImageBitmap(),
                                    contentDescription = stringResource(R.string.prescription_page_label, idx + 1),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(4.dp)
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                            IconButton(
                                onClick = { onRemovePage(page.pageId) },
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(24.dp)
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                    shape = RoundedCornerShape(999.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.medicine_box_action_clear),
                                        modifier = Modifier
                                            .padding(2.dp)
                                            .size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrescriptionDraftItemCard(
    item: PrescriptionDraftItemUi,
    onToggleSelect: () -> Unit,
    onRemove: () -> Unit,
    onDrugNameChange: (String) -> Unit,
    onSelectCandidate: (com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.FormulationCandidate) -> Unit,
    onQtyChange: (String) -> Unit,
    onQtyUnitChange: (String) -> Unit,
    onStrengthChange: (String) -> Unit,
    onStrengthUnitChange: (String) -> Unit,
    onSigChange: (String) -> Unit,
    onDailyQtyChange: (String) -> Unit,
    onToggleCreateRoutine: () -> Unit
) {
    val totalMassText = item.formattedTotalMass()
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Checkbox(
                        checked = item.isSelected,
                        onCheckedChange = { onToggleSelect() }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        val qtyPreview = item.quantityInput.ifBlank { "?" }
                        val summaryLine = if (totalMassText != null) {
                            stringResource(
                                R.string.prescription_total_qty_and_mass,
                                qtyPreview,
                                item.qtyUnitInput,
                                totalMassText
                            )
                        } else {
                            stringResource(R.string.prescription_total_qty_only, qtyPreview, item.qtyUnitInput)
                        }
                        Text(
                            text = item.drugNameInput.ifBlank { stringResource(R.string.prescription_unnamed_drug) },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = summaryLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.medicine_box_action_clear)
                    )
                }
            }

            val resolvedPackHint = when (val hint = item.packConversionHint) {
                is PackConversionHint.Exact ->
                    stringResource(R.string.prescription_pack_hint_exact, hint.perBox, hint.unit, hint.boxes)
                is PackConversionHint.Inferred ->
                    stringResource(R.string.prescription_pack_hint_inferred, hint.boxes, hint.perBox, hint.unit)
                null -> null
            }
            if (item.needsReview) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = resolvedPackHint
                            ?: stringResource(R.string.prescription_needs_review_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            } else if (!resolvedPackHint.isNullOrBlank()) {
                Text(
                    text = resolvedPackHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OutlinedTextField(
                value = item.drugNameInput,
                onValueChange = onDrugNameChange,
                label = { Text(stringResource(R.string.medicine_box_field_drug_name_cn)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (item.l2Candidates.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item.l2Candidates.forEach { candidate ->
                        val selected = item.selectedFormulation?.formulationId == candidate.formulation.formulationId
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectCandidate(candidate) },
                            leadingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            label = {
                                Text(
                                    text = "${localizedFormulationName(candidate.formulation)} · ${
                                        releaseMechanismLabel(candidate.formulation.releaseMechanism)
                                    }",
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = item.quantityInput,
                    onValueChange = onQtyChange,
                    label = { Text(stringResource(R.string.medicine_box_field_quantity)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = item.qtyUnitInput,
                    onValueChange = onQtyUnitChange,
                    label = { Text(stringResource(R.string.medicine_box_field_qty_unit)) },
                    singleLine = true,
                    modifier = Modifier.weight(0.8f)
                )
                OutlinedTextField(
                    value = item.strengthPerUnitInput,
                    onValueChange = onStrengthChange,
                    label = { Text(stringResource(R.string.medicine_box_field_strength)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = item.strengthUnitInput,
                    onValueChange = onStrengthUnitChange,
                    label = { Text(stringResource(R.string.medicine_box_field_strength_unit)) },
                    singleLine = true,
                    modifier = Modifier.weight(0.8f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = item.sigTextInput,
                    onValueChange = onSigChange,
                    label = { Text(stringResource(R.string.prescription_sig_label)) },
                    singleLine = true,
                    modifier = Modifier.weight(1.4f)
                )
                OutlinedTextField(
                    value = item.dailyQtyInput,
                    onValueChange = onDailyQtyChange,
                    label = { Text(stringResource(R.string.prescription_daily_rate_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f)
                )
            }

            if (item.hasExistingRoutine) {
                Text(
                    text = stringResource(R.string.prescription_existing_routine_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.prescription_create_routine_toggle),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = item.createRoutineSchedule,
                    onCheckedChange = { onToggleCreateRoutine() }
                )
            }
        }
    }
}

private const val MAX_RX_GALLERY_IMAGE_BYTES = 20 * 1024 * 1024

private fun readRxExifRotationDegrees(bytes: ByteArray): Int = runCatching {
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

private fun readRxStreamBytesWithLimit(input: InputStream, maxBytes: Int): ByteArray? {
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

private fun decodeThumbnailBitmap(bytes: ByteArray, maxSidePx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    while (longest / sample > maxSidePx) {
        sample *= 2
    }
    return BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample }
    )
}

private fun extractRxOcrFrame(image: ImageProxy): OfflineOcrFrameInput? {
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
