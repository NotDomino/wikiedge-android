package com.dom.wikiedge.storage

import java.net.URLDecoder

/**
 * Classification of a file received via Android `ACTION_VIEW` or `ACTION_SEND`.
 */
enum class IncomingFileKind {
    ZIM,
    MODEL,
    UNSUPPORTED_MODEL,
    UNKNOWN,
}

/**
 * A curated public, Apache-2.0, zero-login `.litertlm` model entry offered in the Vault catalog.
 */
data class CatalogModel(
    val id: String,
    val name: String,
    val fileName: String,
    val sizeLabel: String,
    val sizeBytes: Long,
    val subtitle: String,
    val backendHint: String,
    val downloadUrl: String,
    val requiresTensorG5: Boolean = false,
    val recommended: Boolean = false,
)

/**
 * Pure-JVM curated catalog of verified Apache-2.0 Hugging Face `.litertlm` models that download
 * directly in the phone browser with zero login, keeping WikiEdge 100% offline.
 */
object ModelCatalog {

    val GEMMA_4_E2B_TPU_G5 = CatalogModel(
        id = "gemma-4-e2b-tpu-g5",
        name = "Gemma 4 E2B TPU (Tensor G5)",
        fileName = "gemma-4-E2B-it_Google_Tensor_G5.litertlm",
        sizeLabel = "3.21 GB",
        sizeBytes = 3_206_299_658L,
        subtitle = "Fastest on Pixel 10 · NPU accelerated · Tool calling",
        backendHint = "NPU",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it_Google_Tensor_G5.litertlm?download=true",
        requiresTensorG5 = true,
    )

    val GEMMA_4_E4B = CatalogModel(
        id = "gemma-4-e4b",
        name = "Gemma 4 E4B",
        fileName = "gemma-4-E4B-it.litertlm",
        sizeLabel = "3.66 GB",
        sizeBytes = 3_659_530_240L,
        subtitle = "Highest quality · GPU/CPU · 32K context · Tool calling",
        backendHint = "GPU / CPU",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm?download=true",
        requiresTensorG5 = false,
    )

    val GEMMA_4_E2B = CatalogModel(
        id = "gemma-4-e2b",
        name = "Gemma 4 E2B",
        fileName = "gemma-4-E2B-it.litertlm",
        sizeLabel = "2.59 GB",
        sizeBytes = 2_588_147_712L,
        subtitle = "Fast & lighter · GPU/CPU · 32K context · Tool calling",
        backendHint = "GPU / CPU",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm?download=true",
        requiresTensorG5 = false,
    )

    val QWEN_2_5_1_5B = CatalogModel(
        id = "qwen-2.5-1.5b",
        name = "Qwen 2.5 1.5B Instruct",
        fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
        sizeLabel = "1.60 GB",
        sizeBytes = 1_597_922_856L,
        subtitle = "Smallest download · GPU/CPU · 4K context",
        backendHint = "GPU / CPU",
        downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm?download=true",
        requiresTensorG5 = false,
    )

    val ALL_MODELS: List<CatalogModel> = listOf(
        GEMMA_4_E2B_TPU_G5,
        GEMMA_4_E4B,
        GEMMA_4_E2B,
        QWEN_2_5_1_5B,
    )

    /** Returns true when [socModel] (from `Build.SOC_MODEL`) identifies a Google Tensor G5 SoC. */
    fun isTensorG5(socModel: String?): Boolean =
        socModel?.contains("tensor g5", ignoreCase = true) == true

    /**
     * Returns the curated model list ordered and marked as recommended for the current device SoC.
     */
    fun forDevice(socModel: String?): List<CatalogModel> {
        return if (isTensorG5(socModel)) {
            listOf(
                GEMMA_4_E2B_TPU_G5.copy(recommended = true),
                GEMMA_4_E4B.copy(recommended = false),
                GEMMA_4_E2B.copy(recommended = false),
                QWEN_2_5_1_5B.copy(recommended = false),
            )
        } else {
            ALL_MODELS
                .filterNot { it.requiresTensorG5 }
                .map { model ->
                    model.copy(recommended = model.id == GEMMA_4_E4B.id)
                }
        }
    }

    /**
     * Classifies an incoming external file by its queried [displayName] and/or raw [uriString].
     */
    fun classifyIncomingFile(displayName: String?, uriString: String?): IncomingFileKind {
        val byName = classifyFileName(displayName)
        if (byName != IncomingFileKind.UNKNOWN) return byName

        val fromUri = extractFileNameFromUri(uriString)
        return classifyFileName(fromUri)
    }

    private fun classifyFileName(candidate: String?): IncomingFileKind {
        if (candidate.isNullOrBlank()) return IncomingFileKind.UNKNOWN
        return when {
            StorageFilterRules.isZimFileName(candidate) -> IncomingFileKind.ZIM
            StorageFilterRules.isModelFileName(candidate) -> IncomingFileKind.MODEL
            StorageFilterRules.isUnsupportedModelFileName(candidate) -> IncomingFileKind.UNSUPPORTED_MODEL
            else -> IncomingFileKind.UNKNOWN
        }
    }

    private fun extractFileNameFromUri(uriString: String?): String? {
        if (uriString.isNullOrBlank()) return null
        val withoutQuery = uriString.substringBefore('?').substringBefore('#')
        val decoded = runCatching {
            URLDecoder.decode(withoutQuery, Charsets.UTF_8.name())
        }.getOrDefault(withoutQuery)
        val afterSlash = decoded.substringAfterLast('/')
        val afterColon = afterSlash.substringAfterLast(':')
        return afterColon.trim().takeIf { it.isNotEmpty() }
    }
}
