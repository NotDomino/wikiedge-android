package com.dom.wikiedge

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.dom.wikiedge.history.ChatHistoryRepository
import com.dom.wikiedge.llm.AssistantPersonality
import com.dom.wikiedge.llm.LlmManager
import com.dom.wikiedge.llm.ModelFileImporter
import com.dom.wikiedge.llm.buildSystemPrompt
import com.dom.wikiedge.storage.LibraryScanner
import com.dom.wikiedge.storage.StorageDiscovery
import com.dom.wikiedge.storage.VaultPreferences
import com.dom.wikiedge.ui.chat.ChatViewModel
import com.dom.wikiedge.ui.history.HistoryViewModel
import com.dom.wikiedge.ui.vault.VaultViewModel
import com.dom.wikiedge.update.AppUpdateManager
import com.dom.wikiedge.zim.ToolEvent
import com.dom.wikiedge.zim.ToolEventListener
import com.dom.wikiedge.zim.WikiToolSet
import com.dom.wikiedge.zim.ZimFileImporter
import com.dom.wikiedge.zim.ZimRepository
import java.io.File
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Simple manual dependency injection container scoped to [WikiEdgeApplication].
 *
 * Holds the process-wide [ZimRepository], [WikiToolSet] (wired to [toolEvents]),
 * [LlmManager], [ModelFileImporter], and [StorageDiscovery].
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    private val _toolEvents = MutableSharedFlow<ToolEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val toolEvents: SharedFlow<ToolEvent> = _toolEvents.asSharedFlow()

    // Thread-safety: LiteRT-LM executes tools (and therefore calls this listener) on its native
    // JNI callback thread. We never touch UI state here: tryEmit on a MutableSharedFlow with a
    // non-suspending buffer is thread-safe and never blocks the native thread; ChatViewModel
    // collects the flow in viewModelScope (Dispatchers.Main) and applies all UI mutations there.
    val toolEventListener: ToolEventListener = ToolEventListener { event ->
        _toolEvents.tryEmit(event)
    }

    val zimRepository: ZimRepository = ZimRepository()

    val wikiToolSet: WikiToolSet = WikiToolSet(
        repository = zimRepository,
        listener = toolEventListener,
    )

    val vaultPreferences: VaultPreferences = VaultPreferences(appContext)

    val llmManager: LlmManager = LlmManager(
        context = appContext,
        wikiToolSetProvider = { wikiToolSet },
        systemPromptProvider = {
            buildSystemPrompt(
                personality = AssistantPersonality.fromId(vaultPreferences.getAssistantPersonalityId()),
                customNote = vaultPreferences.getAssistantCustomNote(),
            )
        },
    )

    val modelFileImporter: ModelFileImporter = ModelFileImporter(appContext)

    val zimFileImporter: ZimFileImporter = ZimFileImporter(appContext)

    val libraryScanner: LibraryScanner = LibraryScanner(
        context = appContext,
        modelFileImporter = modelFileImporter,
    )

    val storageDiscovery: StorageDiscovery = StorageDiscovery(
        context = appContext,
        preferences = vaultPreferences,
        scanner = libraryScanner,
    )

    val chatHistoryRepository: ChatHistoryRepository = ChatHistoryRepository(
        storageFile = File(appContext.filesDir, ChatHistoryRepository.DEFAULT_FILE_NAME),
    )

    val appUpdateManager: AppUpdateManager = AppUpdateManager(appContext)

    val chatViewModelFactory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(ChatViewModel::class.java.isAssignableFrom(modelClass)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return ChatViewModel(
                llmManager = llmManager,
                zimRepository = zimRepository,
                toolEvents = toolEvents,
                historyRepository = chatHistoryRepository,
                vaultPreferences = vaultPreferences,
            ) as T
        }
    }

    val historyViewModelFactory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(HistoryViewModel::class.java.isAssignableFrom(modelClass)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return HistoryViewModel(
                repository = chatHistoryRepository,
            ) as T
        }
    }

    val vaultViewModelFactory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(VaultViewModel::class.java.isAssignableFrom(modelClass)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return VaultViewModel(
                appContext = appContext,
                zimRepository = zimRepository,
                llmManager = llmManager,
                modelFileImporter = modelFileImporter,
                zimFileImporter = zimFileImporter,
                storageDiscovery = storageDiscovery,
                appUpdateManager = appUpdateManager,
            ) as T
        }
    }
}
