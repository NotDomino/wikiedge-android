package com.dom.wikiedge.ui.vault

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dom.wikiedge.llm.AssistantPersonality

/**
 * Bottom sheet allowing the user to pick a built-in personality preset or switch to
 * [AssistantPersonality.CUSTOM] to override the personality section of the system prompt directly
 * (while keeping WikiEdge's local-search, citation, and safety rules intact).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonalityPickerSheet(
    currentPersonality: AssistantPersonality,
    currentCustomNote: String,
    onSelect: (personality: AssistantPersonality, customNote: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme
    var selected by rememberSaveable { mutableStateOf(currentPersonality) }
    var customText by rememberSaveable { mutableStateOf(currentCustomNote) }

    val canApply = selected != AssistantPersonality.CUSTOM || customText.isNotBlank()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
        contentColor = colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Assistant Personality",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Pick a style or write your own custom personality. Core local wiki search and citation rules stay active.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (preset in AssistantPersonality.entries) {
                    val isSelected = preset == selected
                    val isCustom = preset == AssistantPersonality.CUSTOM
                    Surface(
                        color = if (isSelected) {
                            colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            colorScheme.surfaceVariant.copy(alpha = 0.4f)
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) {
                                colorScheme.primary
                            } else {
                                colorScheme.outline.copy(alpha = 0.35f)
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selected = preset },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = when {
                                    isSelected -> Icons.Rounded.CheckCircle
                                    isCustom -> Icons.Rounded.Edit
                                    else -> Icons.Rounded.RadioButtonUnchecked
                                },
                                contentDescription = null,
                                tint = if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = preset.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = preset.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = selected == AssistantPersonality.CUSTOM,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                OutlinedTextField(
                    value = customText,
                    onValueChange = { updated ->
                        if (updated.length <= AssistantPersonality.MAX_CUSTOM_NOTE_CHARS) {
                            customText = updated
                        }
                    },
                    label = { Text("Custom personality") },
                    placeholder = {
                        Text("e.g. Dry British field medic, always use metric units, keep answers super brief.")
                    },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = {
                        Text(
                            text = "Replaces the built-in personality (${customText.length}/${AssistantPersonality.MAX_CUSTOM_NOTE_CHARS})",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selected == AssistantPersonality.CUSTOM && customText.isNotEmpty()) {
                    TextButton(onClick = { customText = "" }) {
                        Text("Clear")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
                Button(
                    enabled = canApply,
                    onClick = {
                        onSelect(selected, customText.trim())
                        onDismiss()
                    },
                ) {
                    Text("Apply")
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}
