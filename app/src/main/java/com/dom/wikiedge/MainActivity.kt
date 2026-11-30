package com.dom.wikiedge

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.dom.wikiedge.theme.WikiEdgeTheme
import com.dom.wikiedge.ui.WikiEdgeApp
import com.dom.wikiedge.ui.chat.ChatViewModel
import com.dom.wikiedge.ui.history.HistoryViewModel
import com.dom.wikiedge.ui.vault.VaultViewModel

class MainActivity : ComponentActivity() {

    private val appContainer: AppContainer
        get() = (application as WikiEdgeApplication).container

    private val chatViewModel: ChatViewModel by viewModels {
        appContainer.chatViewModelFactory
    }

    private val historyViewModel: HistoryViewModel by viewModels {
        appContainer.historyViewModelFactory
    }

    private val vaultViewModel: VaultViewModel by viewModels {
        appContainer.vaultViewModelFactory
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // WikiEdge renders a dark top bar and background, so keep status/nav bar icons light even
        // when the system OS is set to Light Mode.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
        setContent {
            WikiEdgeTheme {
                WikiEdgeApp(
                    chatViewModel = chatViewModel,
                    historyViewModel = historyViewModel,
                    vaultViewModel = vaultViewModel,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> extractStreamUri(intent)
                ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> null
        }
        if (uri != null) {
            vaultViewModel.onIncomingExternalFile(uri)
        }
    }

    private fun extractStreamUri(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
}
