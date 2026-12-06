package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.MediaOutputType
import com.example.download.MediaStoreSaver
import com.example.download.StreamQualityOption
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.DarkSurfaceElevated
import com.example.ui.theme.MintSection
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletBright

data class QualityPickerUiState(
    val isVisible: Boolean = false,
    val isLoading: Boolean = false,
    val title: String = "",
    val sourceUrl: String = "",
    val outputType: MediaOutputType = MediaOutputType.VIDEO,
    val refererUrl: String? = null,
    val userAgent: String? = null,
    val options: List<StreamQualityOption> = emptyList(),
    val selectedIndex: Int = 0
)

@Composable
fun QualityPickerDialog(
    state: QualityPickerUiState,
    onSelectOption: (Int) -> Unit,
    onConfirmOption: (StreamQualityOption) -> Unit,
    onDismiss: () -> Unit
) {
    if (!state.isVisible) return
    val strings = LocalAppStrings.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DarkSurface,
        title = {
            Column {
                Text(
                    text = strings.selectQuality,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (state.title.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = state.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        text = {
            if (state.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = MintSection,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = strings.checkingQualities,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(state.options) { idx, option ->
                        val isSelected = idx == state.selectedIndex
                        val primaryColor = if (isSelected) MintSection else MaterialTheme.colorScheme.onSurface
                        val secondaryColor = if (isSelected) MintSection else TextSecondary

                        val baseDesc = when {
                            option.audioBitrateKbps > 0 -> strings.describeAudioBitrate(option.audioBitrateKbps)
                            option.height > 0 -> strings.describeHeight(option.height)
                            state.outputType == MediaOutputType.AUDIO -> strings.formatAudioMp3
                            else -> strings.qualityOriginal
                        }

                        val extraMeta = buildList {
                            if (option.bandwidthBps > 0) {
                                val mbps = option.bandwidthBps / 1_000_000.0
                                if (mbps >= 1.0) {
                                    add(String.format("%.1f Mbps", mbps))
                                } else {
                                    add("${option.bandwidthBps / 1000} kbps")
                                }
                            }
                            if (option.contentLengthBytes > 0) {
                                add(MediaStoreSaver.formatFileSize(option.contentLengthBytes))
                            }
                        }.joinToString(" • ")

                        val subtitleText = if (extraMeta.isNotEmpty()) "$baseDesc • $extraMeta" else baseDesc

                        Surface(
                            color = if (isSelected) MintSection.copy(alpha = 0.12f) else DarkSurfaceElevated,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectOption(idx)
                                    onConfirmOption(option)
                                }
                                .testTag("quality_option_$idx")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val compactSize = MediaStoreSaver.formatCompactFileSize(option.contentLengthBytes)
                                    val displayTitle = if (compactSize.isNotEmpty()) {
                                        "${option.titleLabel}-$compactSize"
                                    } else {
                                        option.titleLabel
                                    }
                                    Text(
                                        text = displayTitle,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = primaryColor
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = subtitleText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = secondaryColor
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = MintSection,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.Download,
                                        contentDescription = null,
                                        tint = TextMuted,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val selected = state.options.getOrNull(state.selectedIndex)
            if (!state.isLoading && selected != null) {
                TextButton(
                    onClick = { onConfirmOption(selected) },
                    modifier = Modifier.testTag("quality_confirm_button")
                ) {
                    Text(strings.downloadNow, color = VioletBright, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancel, color = TextSecondary)
            }
        }
    )
}
