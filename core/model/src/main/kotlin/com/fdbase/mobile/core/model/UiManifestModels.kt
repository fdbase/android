package com.fdbase.mobile.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class MobileFallbackMode {
    @SerialName("hide")
    HIDE,

    @SerialName("summary_card")
    SUMMARY_CARD,
}

@Serializable
data class MobileFallbackPolicy(
    val mode: MobileFallbackMode = MobileFallbackMode.HIDE,
    @SerialName("title_zh")
    val titleZh: String? = null,
    @SerialName("title_en")
    val titleEn: String? = null,
    @SerialName("hint_zh")
    val hintZh: String? = null,
    @SerialName("hint_en")
    val hintEn: String? = null,
    @SerialName("action_label_zh")
    val actionLabelZh: String? = null,
    @SerialName("action_label_en")
    val actionLabelEn: String? = null,
)

@Serializable
data class UiManifestSlotMeta(
    val platforms: List<String> = emptyList(),
    @SerialName("mobile_fallback")
    val mobileFallback: MobileFallbackPolicy? = null,
    @SerialName("tone_ir")
    val toneIr: ToneIrDocument? = null,
)

@Serializable
data class UiManifestSlot(
    val id: String,
    val slot: String,
    val extension: String,
    val title: String,
    @SerialName("title_zh")
    val titleZh: String? = null,
    val icon: String? = null,
    val path: String? = null,
    @SerialName("uri_pattern")
    val uriPattern: String? = null,
    val order: Int = 0,
    @SerialName("render_tier")
    val renderTier: String = "l1_block",
    @SerialName("entry_url")
    val entryUrl: String? = null,
    val meta: UiManifestSlotMeta? = null,
)

@Serializable
data class UiManifest(
    val slots: List<UiManifestSlot> = emptyList(),
    @SerialName("allowed_entry_origins")
    val allowedEntryOrigins: List<String> = emptyList(),
)
