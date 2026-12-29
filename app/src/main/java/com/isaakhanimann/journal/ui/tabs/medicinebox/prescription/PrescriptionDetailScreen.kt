package com.isaakhanimann.journal.ui.tabs.medicinebox.prescription

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxDateFormatter
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxMassFormatter
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PrescriptionDetailScreen(
    prescriptionUid: String,
    onNavigateBack: () -> Unit,
    onNavigateToRefill: (prescriptionUid: String) -> Unit,
    onNavigateToBatchDetail: (batchId: Long) -> Unit,
    viewModel: PrescriptionVaultViewModel = hiltViewModel()
) {
    val detailState by remember(prescriptionUid) {
        viewModel.observeDetail(prescriptionUid)
    }.collectAsState(initial = PrescriptionDetailUiState())

    val record = detailState.record
    var selectedPhotoIndex by remember { mutableIntStateOf(0) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(record?.title ?: stringResource(R.string.prescription_detail_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.medicine_box_action_back)
                        )
                    }
                },
                actions = {
                    if (record != null) {
                        IconButton(
                            onClick = { viewModel.toggleFavorite(record.uid, !record.isFavorite) }
                        ) {
                            Icon(
                                imageVector = if (record.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                contentDescription = stringResource(R.string.prescription_favorite_toggle),
                                tint = if (record.isFavorite) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        IconButton(onClick = { showEditDialog = true }) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = stringResource(R.string.prescription_detail_edit)
                            )
                        }
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = stringResource(R.string.prescription_detail_delete)
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (detailState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        if (record == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.prescription_detail_batch_missing),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            return@Scaffold
        }

        val safePhotoIndex = selectedPhotoIndex.coerceIn(0, (detailState.photoFiles.size - 1).coerceAtLeast(0))
        val activePhotoFile = detailState.photoFiles.getOrNull(safePhotoIndex)

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (activePhotoFile != null) {
                item(key = "photo_viewer") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.prescription_detail_photos_section),
                            style = MaterialTheme.typography.titleSmall
                        )
                        if (detailState.photoFiles.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                itemsIndexed(detailState.photoFiles) { index, _ ->
                                    FilterChip(
                                        selected = index == safePhotoIndex,
                                        onClick = { selectedPhotoIndex = index },
                                        label = { Text(stringResource(R.string.prescription_page_label, index + 1)) }
                                    )
                                }
                            }
                        }
                        ZoomableEncryptedPhoto(
                            fileName = activePhotoFile,
                            loadBitmap = { viewModel.loadDecryptedBitmap(it, maxSidePx = 1600) }
                        )
                    }
                }
            }

            item(key = "meta_card") {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(text = record.title, style = MaterialTheme.typography.titleMedium)
                        record.hospitalName?.takeIf { it.isNotBlank() }?.let { hosp ->
                            Text(
                                text = hosp,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        record.prescriptionDateEpochDay?.let { epoch ->
                            Text(
                                text = MedicineBoxDateFormatter.formatEpochDay(epoch),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        record.note?.takeIf { it.isNotBlank() }?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            item(key = "refill_action") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onNavigateToRefill(record.uid) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.prescription_detail_refill_action))
                    }
                }
            }

            if (detailState.items.isNotEmpty()) {
                item(key = "items_header") {
                    Text(
                        text = stringResource(R.string.prescription_detail_items_section),
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                itemsIndexed(
                    items = detailState.items,
                    key = { index, item -> "${index}_${item.drugName}_${item.formulationId.orEmpty()}" }
                ) { _, item ->
                    val qtyText = MedicineBoxMassFormatter.formatQuantity(item.totalQty)
                    val massText = if (item.strengthPerUnit != null && !item.strengthUnit.isNullOrBlank()) {
                        MedicineBoxMassFormatter.toBaseUnit(item.strengthPerUnit, item.strengthUnit)
                            ?.let { (base, dim) ->
                                MedicineBoxMassFormatter.formatBaseAmount(item.totalQty * base, dim)
                            }
                    } else null

                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = item.drugName,
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = if (massText != null) {
                                    stringResource(
                                        R.string.prescription_total_qty_and_mass,
                                        qtyText,
                                        item.qtyUnit,
                                        massText
                                    )
                                } else {
                                    stringResource(R.string.prescription_total_qty_only, qtyText, item.qtyUnit)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            item.sigText?.takeIf { it.isNotBlank() }?.let { sig ->
                                Text(
                                    text = sig,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (detailState.linkedBatches.isNotEmpty()) {
                item(key = "linked_batches") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.prescription_detail_batches_section),
                            style = MaterialTheme.typography.titleSmall
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            detailState.linkedBatches.forEach { batch ->
                                AssistChip(
                                    onClick = { onNavigateToBatchDetail(batch.id) },
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string.prescription_detail_batch_chip,
                                                batch.legacyName ?: batch.groupKey,
                                                MedicineBoxMassFormatter.formatQuantity(batch.currentQty),
                                                batch.qtyUnit
                                            )
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item(key = "delete_btn") {
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.prescription_detail_delete))
                }
            }
        }
    }

    if (showEditDialog && record != null) {
        var title by remember(record) { mutableStateOf(record.title) }
        var hospital by remember(record) { mutableStateOf(record.hospitalName.orEmpty()) }
        var dateText by remember(record) {
            mutableStateOf(
                record.prescriptionDateEpochDay?.let { LocalDate.ofEpochDay(it).toString() }.orEmpty()
            )
        }
        var note by remember(record) { mutableStateOf(record.note.orEmpty()) }
        var dateError by remember(record) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text(stringResource(R.string.prescription_detail_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text(stringResource(R.string.prescription_field_title)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = hospital,
                        onValueChange = { hospital = it },
                        label = { Text(stringResource(R.string.prescription_field_hospital)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = dateText,
                        onValueChange = {
                            dateText = it
                            dateError = false
                        },
                        label = { Text(stringResource(R.string.prescription_field_date)) },
                        isError = dateError,
                        supportingText = if (dateError) {
                            { Text(stringResource(R.string.prescription_err_invalid_date)) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        label = { Text(stringResource(R.string.prescription_field_note)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (viewModel.updateRecordMeta(record, title, hospital, dateText, note)) {
                            showEditDialog = false
                        } else {
                            dateError = true
                        }
                    }
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    if (showDeleteConfirm && record != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.prescription_detail_delete_confirm_title)) },
            text = { Text(stringResource(R.string.prescription_detail_delete_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.deletePrescription(record, onDeleted = onNavigateBack)
                    }
                ) {
                    Text(
                        text = stringResource(R.string.prescription_detail_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun ZoomableEncryptedPhoto(
    fileName: String,
    loadBitmap: suspend (String) -> Bitmap?
) {
    var bitmap by remember(fileName) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(fileName) {
        bitmap = loadBitmap(fileName)
    }
    var scale by remember(fileName) { mutableFloatStateOf(1f) }
    var offsetX by remember(fileName) { mutableFloatStateOf(0f) }
    var offsetY by remember(fileName) { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(3f / 4f)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(fileName) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                    scale = nextScale
                    if (nextScale > 1f) {
                        offsetX += pan.x
                        offsetY += pan.y
                    } else {
                        offsetX = 0f
                        offsetY = 0f
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = fileName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offsetX,
                        translationY = offsetY
                    )
            )
        } else {
            CircularProgressIndicator(modifier = Modifier.size(28.dp))
        }
    }
}
