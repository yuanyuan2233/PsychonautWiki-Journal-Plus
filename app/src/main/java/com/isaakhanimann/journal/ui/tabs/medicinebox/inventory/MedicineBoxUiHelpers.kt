package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

object MedicineBoxDateFormatter {

    fun formatEpochDay(epochDay: Long): String {
        val date = LocalDate.ofEpochDay(epochDay)
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)
    }

    fun formatEpochMillisDate(epochMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val date = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)
    }

    fun formatEpochMillisDateTime(epochMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(zoned)
    }
}

fun localizedFormulationName(formulation: ClinicalFormulationDto): String {
    return if (SubstanceLocalizationHelper.isChinese()) {
        formulation.genericNameZh.ifBlank { formulation.genericNameEn.orEmpty() }
    } else {
        formulation.genericNameEn?.takeIf { it.isNotBlank() } ?: formulation.genericNameZh
    }
}

@Composable
fun releaseMechanismLabel(releaseMechanism: ReleaseMechanism): String = when (releaseMechanism) {
    ReleaseMechanism.IR -> stringResource(R.string.medicine_box_release_ir)
    ReleaseMechanism.ER -> stringResource(R.string.medicine_box_release_er)
    ReleaseMechanism.CR -> stringResource(R.string.medicine_box_release_cr)
    ReleaseMechanism.EC -> stringResource(R.string.medicine_box_release_ec)
    ReleaseMechanism.ODT -> stringResource(R.string.medicine_box_release_odt)
    ReleaseMechanism.DEPOT -> stringResource(R.string.medicine_box_release_depot)
    ReleaseMechanism.OTHER -> stringResource(R.string.medicine_box_release_other)
}

@Composable
fun formatMassSummaryLabel(summary: MassTotalsSummary): String {
    val formatted = summary.formatValue()
    return if (summary.hasPartialMissing) {
        stringResource(R.string.medicine_box_known_mass_prefix, formatted)
    } else {
        formatted
    }
}

@Composable
fun formatQtyAndMassLine(
    qty: Double,
    qtyUnit: String,
    massSummary: MassTotalsSummary?
): String {
    val qtyText = MedicineBoxMassFormatter.formatQuantity(qty)
    return if (massSummary != null) {
        stringResource(
            R.string.medicine_box_qty_with_mass,
            qtyText,
            qtyUnit,
            formatMassSummaryLabel(massSummary)
        )
    } else {
        stringResource(R.string.medicine_box_qty_only, qtyText, qtyUnit)
    }
}

@Composable
fun alertLevelLabel(level: ReplenishmentAlertLevel, isSnoozed: Boolean): String {
    if (isSnoozed) return stringResource(R.string.medicine_box_status_snoozed)
    return when (level) {
        ReplenishmentAlertLevel.EMPTY -> stringResource(R.string.medicine_box_status_empty)
        ReplenishmentAlertLevel.LOW_URGENT -> stringResource(R.string.medicine_box_status_low_urgent)
        ReplenishmentAlertLevel.LOW_SOON -> stringResource(R.string.medicine_box_status_low_soon)
        ReplenishmentAlertLevel.OK -> stringResource(R.string.medicine_box_status_ok)
    }
}

@Composable
fun alertLevelColors(level: ReplenishmentAlertLevel, isSnoozed: Boolean): Pair<Color, Color> {
    if (isSnoozed) {
        return MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    return when (level) {
        ReplenishmentAlertLevel.EMPTY,
        ReplenishmentAlertLevel.LOW_URGENT ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        ReplenishmentAlertLevel.LOW_SOON ->
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        ReplenishmentAlertLevel.OK ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    }
}

@Composable
fun expiryStatusColors(status: BatchExpiryStatus): Pair<Color, Color> = when (status) {
    BatchExpiryStatus.EXPIRED ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    BatchExpiryStatus.EXPIRING_SOON ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    BatchExpiryStatus.NORMAL ->
        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    BatchExpiryStatus.UNKNOWN ->
        MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
fun expiryStatusShortLabel(status: BatchExpiryStatus, daysUntilExpiry: Long?): String = when (status) {
    BatchExpiryStatus.EXPIRED -> stringResource(R.string.medicine_box_expiry_expired)
    BatchExpiryStatus.EXPIRING_SOON -> {
        val days = (daysUntilExpiry ?: 0L).coerceAtLeast(0L)
        if (days == 0L) {
            stringResource(R.string.medicine_box_expiry_today)
        } else {
            stringResource(R.string.medicine_box_expiry_soon_days, days.toInt())
        }
    }
    BatchExpiryStatus.NORMAL -> {
        val days = daysUntilExpiry
        if (days != null) {
            stringResource(R.string.medicine_box_expiry_soon_days, days.toInt())
        } else {
            stringResource(R.string.medicine_box_expiry_unknown)
        }
    }
    BatchExpiryStatus.UNKNOWN -> stringResource(R.string.medicine_box_expiry_unknown)
}

@Composable
fun txTypeLabel(txType: InventoryTxType): String = when (txType) {
    InventoryTxType.PURCHASE -> stringResource(R.string.medicine_box_tx_purchase)
    InventoryTxType.CONSUME -> stringResource(R.string.medicine_box_tx_consume)
    InventoryTxType.ADJUST -> stringResource(R.string.medicine_box_tx_adjust)
    InventoryTxType.DISCARD -> stringResource(R.string.medicine_box_tx_discard)
    InventoryTxType.REVERT -> stringResource(R.string.medicine_box_tx_revert)
}

@Composable
fun inboundValidationErrorText(error: InboundValidationError): String = when (error) {
    InboundValidationError.EMPTY_DRUG_NAME -> stringResource(R.string.medicine_box_err_empty_drug_name)
    InboundValidationError.INVALID_QUANTITY -> stringResource(R.string.medicine_box_err_invalid_qty)
    InboundValidationError.EMPTY_QTY_UNIT -> stringResource(R.string.medicine_box_err_empty_unit)
    InboundValidationError.INVALID_STRENGTH -> stringResource(R.string.medicine_box_err_invalid_strength)
    InboundValidationError.EMPTY_STRENGTH_UNIT -> stringResource(R.string.medicine_box_err_empty_strength_unit)
    InboundValidationError.INVALID_EXPIRY_DATE -> stringResource(R.string.medicine_box_err_invalid_expiry)
}

@Composable
fun policyValidationErrorText(error: PolicyValidationError): String = when (error) {
    PolicyValidationError.EMPTY_TARGET_KEY -> stringResource(R.string.medicine_box_err_policy_target_key)
    PolicyValidationError.INVALID_TARGET_QTY -> stringResource(R.string.medicine_box_err_policy_target_qty)
    PolicyValidationError.INVALID_LOW_PERCENT -> stringResource(R.string.medicine_box_err_policy_low_percent)
    PolicyValidationError.INVALID_LOW_DAYS -> stringResource(R.string.medicine_box_err_policy_low_days)
    PolicyValidationError.INVALID_LOOKBACK_DAYS -> stringResource(R.string.medicine_box_err_policy_lookback_days)
    PolicyValidationError.INVALID_LOW_ABS_QTY -> stringResource(R.string.medicine_box_err_policy_low_abs_qty)
    PolicyValidationError.INVALID_EXPIRY_WARN_DAYS -> stringResource(R.string.medicine_box_err_policy_expiry_warn)
}
