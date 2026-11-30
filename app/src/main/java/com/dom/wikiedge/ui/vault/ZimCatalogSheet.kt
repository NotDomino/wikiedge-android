package com.dom.wikiedge.ui.vault

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dom.wikiedge.storage.ZimCatalog
import com.dom.wikiedge.storage.ZimCatalogShelf
import com.dom.wikiedge.ui.onboarding.OnboardingAdvisor

/**
 * Modal bottom sheet launched from Vault ("Get wikis") so users can browse and download any
 * offline `.zim` knowledge bank straight from their browser with zero Kiwix app required.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZimCatalogSheet(
    shelves: List<ZimCatalogShelf>,
    freeStorageBytes: Long,
    hasAllFilesAccess: Boolean,
    onDismiss: () -> Unit,
    onBrowseStarted: (String) -> Unit,
    onPickZimFile: () -> Unit,
    onGrantAllFiles: () -> Unit,
    onError: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = "Get Offline Knowledge Banks",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
                OnboardingAdvisor.formatFreeStorageLabel(freeStorageBytes)?.let { freeLabel ->
                    Surface(
                        color = colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = freeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            ZimCatalogContent(
                shelves = shelves,
                hasAllFilesAccess = hasAllFilesAccess,
                compactInitially = false,
                onBrowseStarted = { title ->
                    onBrowseStarted(title)
                    onDismiss()
                },
                onPickZimFile = {
                    onDismiss()
                    onPickZimFile()
                },
                onGrantAllFiles = {
                    onDismiss()
                    onGrantAllFiles()
                },
                onError = onError,
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/**
 * Reusable Knowledge Bank catalog content shared between Onboarding Step 3 and Vault's
 * [ZimCatalogSheet]. Encourages adding *any* `.zim` source directly via the phone's browser.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ZimCatalogContent(
    shelves: List<ZimCatalogShelf>,
    hasAllFilesAccess: Boolean,
    compactInitially: Boolean,
    onBrowseStarted: (String) -> Unit,
    onPickZimFile: () -> Unit,
    onGrantAllFiles: (() -> Unit)? = null,
    onError: (String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    var showAllShelves by rememberSaveable { mutableStateOf(!compactInitially) }

    val primaryShelves = if (compactInitially && !showAllShelves) {
        shelves.take(3)
    } else {
        shelves
    }
    val hasMoreShelves = compactInitially && shelves.size > 3

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Add any offline .zim source — Wikipedia, medical references, repair manuals, travel guides, coding Q&A, or books — and WikiEdge's AI automatically searches and cites across all of them.",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )

        // Plain-English tip about mini/nopic text-only files + zero Kiwix requirement
        Surface(
            color = colorScheme.primaryContainer.copy(alpha = 0.35f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(16.dp),
                )
                Text(
                    text = "Tip: Downloads open directly in your browser (no Kiwix app needed). Pick \"mini\" or \"nopic\" (text-only) files — they're 5–20× smaller and just as accurate for AI search.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurface,
                )
            }
        }

        if (!hasAllFilesAccess && onGrantAllFiles != null) {
            Surface(
                color = colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Tip: Allow All-files access so downloaded .zim files appear automatically, or use \"Pick .zim\" below after downloading.",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onGrantAllFiles,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("Allow", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        for (shelf in primaryShelves) {
            ZimShelfCard(
                shelf = shelf,
                onBrowse = {
                    openBrowserUrl(context, shelf.browseUrl)?.let(onError)
                        ?: onBrowseStarted(shelf.title)
                },
            )
        }

        if (hasMoreShelves) {
            TextButton(
                onClick = { showAllShelves = !showAllShelves },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = if (showAllShelves) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    if (showAllShelves) {
                        "Show fewer categories"
                    } else {
                        "More sources (iFixit, Travel, Coding Q&A, Books)"
                    },
                )
            }
        }

        // Action row: Browse full Kiwix Library + Pick existing local .zim
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    openBrowserUrl(context, ZimCatalog.KIWIX_LIBRARY_ALL_URL)?.let(onError)
                        ?: onBrowseStarted("Kiwix Library")
                },
            ) {
                Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Browse all .zim sources")
            }

            OutlinedButton(onClick = onPickZimFile) {
                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Pick existing .zim")
            }
        }

        HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.3f))

        // Subtle optional companion note for giant 10+ GB downloads
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Downloading a huge 10+ GB archive? The optional Kiwix app supports pause & resume — WikiEdge detects its downloads automatically.",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        openKiwixPlayStore(context)?.let(onError)
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("Kiwix on Play Store", style = MaterialTheme.typography.labelSmall)
                }
                TextButton(
                    onClick = {
                        openBrowserUrl(context, ZimCatalog.KIWIX_FDROID_URL)?.let(onError)
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("Kiwix on F-Droid", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZimShelfCard(
    shelf: ZimCatalogShelf,
    onBrowse: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.background,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (shelf.isQuickStarter) {
                colorScheme.secondary.copy(alpha = 0.65f)
            } else {
                colorScheme.outline.copy(alpha = 0.38f)
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = shelf.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        color = if (shelf.isQuickStarter) {
                            colorScheme.secondaryContainer
                        } else {
                            colorScheme.primaryContainer.copy(alpha = 0.75f)
                        },
                        contentColor = if (shelf.isQuickStarter) {
                            colorScheme.onSecondaryContainer
                        } else {
                            colorScheme.onPrimaryContainer
                        },
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = shelf.badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                    Surface(
                        color = colorScheme.surfaceVariant,
                        contentColor = colorScheme.onSurfaceVariant,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = shelf.typicalSize,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = shelf.description,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                )
                Text(
                    text = shelf.downloadTip,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.primary,
                )
            }

            FilledTonalButton(
                onClick = onBrowse,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Get", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private fun openBrowserUrl(context: Context, url: String): String? {
    return try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE),
        )
        null
    } catch (t: Throwable) {
        "No browser available to open $url: ${t.message ?: t.javaClass.simpleName}"
    }
}

private fun openKiwixPlayStore(context: Context): String? {
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ZimCatalog.KIWIX_PLAY_STORE_URI)))
        null
    } catch (_: Throwable) {
        openBrowserUrl(context, ZimCatalog.KIWIX_PLAY_STORE_WEB_URL)
    }
}
