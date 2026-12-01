package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/**
 * 药盒有效期快捷选择器：
 * - 年份切换 + 快捷年份胶囊 + 12 个月 4x3 网格；
 * - 选中年月默认落到该月最后一天（符合中国/欧美药盒仅印年月的惯例）；
 * - 提供可选“精确到日”输入框供印有具体日期的药盒微调。
 */
@Composable
fun ExpiryYearMonthPickerDialog(
    initialEpochDay: Long?,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onConfirm: (epochDay: Long) -> Unit
) {
    val today = remember { LocalDate.now() }
    val initialDate = remember(initialEpochDay) {
        initialEpochDay?.let { LocalDate.ofEpochDay(it) } ?: today.plusYears(1)
    }

    var selectedYear by remember(initialDate) { mutableIntStateOf(initialDate.year) }
    var selectedMonth by remember(initialDate) { mutableIntStateOf(initialDate.monthValue) }
    var exactDayText by remember(initialEpochDay) {
        mutableStateOf(
            if (initialEpochDay != null) {
                val ym = YearMonth.of(initialDate.year, initialDate.monthValue)
                if (initialDate.dayOfMonth == ym.lengthOfMonth()) "" else initialDate.dayOfMonth.toString()
            } else {
                ""
            }
        )
    }

    val selectedYm = remember(selectedYear, selectedMonth) {
        YearMonth.of(selectedYear.coerceIn(2000, 2100), selectedMonth.coerceIn(1, 12))
    }
    val parsedExactDay = exactDayText.trim().toIntOrNull()
    val isExactDayValid = exactDayText.isBlank() ||
        (parsedExactDay != null && parsedExactDay in 1..selectedYm.lengthOfMonth())
    val previewEpochDay = remember(selectedYear, selectedMonth, exactDayText) {
        val day = if (exactDayText.isBlank()) {
            selectedYm.lengthOfMonth()
        } else {
            parsedExactDay?.takeIf { it in 1..selectedYm.lengthOfMonth() } ?: selectedYm.lengthOfMonth()
        }
        selectedYm.atDay(day).toEpochDay()
    }
    val quickYears = remember(today) { (0..5).map { today.year + it } }
    val locale = Locale.getDefault()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.medicine_box_expiry_picker_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 年份切换栏
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = { if (selectedYear > 2000) selectedYear-- }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = null
                        )
                    }
                    Text(
                        text = "$selectedYear",
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center
                    )
                    IconButton(
                        onClick = { if (selectedYear < 2100) selectedYear++ }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null
                        )
                    }
                }

                // 快捷年份胶囊
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(quickYears) { year ->
                        FilterChip(
                            selected = selectedYear == year,
                            onClick = { selectedYear = year },
                            label = { Text("$year") }
                        )
                    }
                }

                // 12 个月 3 行 x 4 列网格
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (rowIndex in 0 until 3) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (colIndex in 0 until 4) {
                                val monthNumber = rowIndex * 4 + colIndex + 1
                                val monthLabel = Month.of(monthNumber)
                                    .getDisplayName(TextStyle.SHORT, locale)
                                FilterChip(
                                    selected = selectedMonth == monthNumber,
                                    onClick = { selectedMonth = monthNumber },
                                    label = {
                                        Text(
                                            text = monthLabel,
                                            maxLines = 1,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                // 可选精确到日输入
                OutlinedTextField(
                    value = exactDayText,
                    onValueChange = { input ->
                        exactDayText = input.filter { it.isDigit() }.take(2)
                    },
                    label = { Text(stringResource(R.string.medicine_box_expiry_picker_exact_day)) },
                    placeholder = { Text("${selectedYm.lengthOfMonth()}") },
                    singleLine = true,
                    isError = !isExactDayValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = stringResource(
                        R.string.medicine_box_expiry_picker_preview,
                        MedicineBoxDateFormatter.formatEpochDay(previewEpochDay)
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = isExactDayValid,
                onClick = { onConfirm(previewEpochDay) }
            ) {
                Text(stringResource(R.string.medicine_box_expiry_picker_confirm))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (initialEpochDay != null) {
                    TextButton(onClick = onClear) {
                        Text(stringResource(R.string.medicine_box_expiry_picker_clear))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.medicine_box_expiry_picker_cancel))
                }
            }
        }
    )
}
