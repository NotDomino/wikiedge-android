package com.dom.wikiedge.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Opens the per-app "All files access" screen (`package:com.dom.wikiedge`), falling back to the
 * global list if that activity isn't available. Returns an error message, or null on success.
 */
fun openAllFilesAccessSettings(context: Context): String? {
    val perApp = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    )
    return try {
        context.startActivity(perApp)
        null
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            null
        } catch (t: Throwable) {
            "Could not open All-files access settings: ${t.message ?: t.javaClass.simpleName}. " +
                "Open Settings > Apps > WikiEdge > All files access."
        }
    } catch (t: Throwable) {
        "Could not open settings: ${t.message ?: t.javaClass.simpleName}"
    }
}

/** Explains why WikiEdge needs All-files access; one primary button + "Not now". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllFilesAccessSheet(
    onGrant: () -> Unit,
    onNotNow: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onNotNow,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "Allow automatic download detection",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = "AI models (.litertlm) and offline knowledge banks (.zim) download directly in your browser. " +
                    "Granting \"All files access\" lets WikiEdge find new downloads automatically and open multi-GB files in place without copying them twice.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "• Your chats and libraries never leave your phone. WikiEdge stays offline unless you manually check for app updates.\n" +
                    "• It only reads files in Download, Kiwix, Documents, Models, and USB/SD storage.\n" +
                    "• If you prefer not to grant this, you can still pick files manually and let WikiEdge copy smaller archives into app storage.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "On the next screen, switch on \"Allow access to manage all files\", then press back.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onGrant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Grant All-files access")
            }
            TextButton(
                onClick = onNotNow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Not now")
            }
            Spacer(modifier = Modifier.size(8.dp))
        }
    }
}
