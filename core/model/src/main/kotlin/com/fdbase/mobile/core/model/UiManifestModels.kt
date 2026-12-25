package com.fdbase.mobile.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

@Serializable
enum class MobileFallbackMode {
    @SerialName("hide")
    HIDE,

    @SerialName("summary_card")
    SUMMARY_CARD,
}

@Serializable(with = MobileFallbackPolicySerializer::class)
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

/**
 * Decodes `mobile_fallback` in both canonical structured object form
 * (`{"mode":"summary_card","title_zh":...}`) and shorthand string form
 * (`"summary_card"` / `"hide"`), matching `SlotDegrader.swift`.
 */
object MobileFallbackPolicySerializer : KSerializer<MobileFallbackPolicy> {
    @Serializable
    private data class PolicySurrogate(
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

    override val descriptor: SerialDescriptor = PolicySurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: MobileFallbackPolicy) {
        PolicySurrogate.serializer().serialize(
            encoder,
            PolicySurrogate(
                mode = value.mode,
                titleZh = value.titleZh,
                titleEn = value.titleEn,
                hintZh = value.hintZh,
                hintEn = value.hintEn,
                actionLabelZh = value.actionLabelZh,
                actionLabelEn = value.actionLabelEn,
            ),
        )
    }

    override fun deserialize(decoder: Decoder): MobileFallbackPolicy {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            if (element is JsonPrimitive && element.isString) {
                val mode = when (element.content.trim().lowercase()) {
                    "summary_card" -> MobileFallbackMode.SUMMARY_CARD
                    else -> MobileFallbackMode.HIDE
                }
                return MobileFallbackPolicy(mode = mode)
            }
            val parsed = decoder.json.decodeFromJsonElement(PolicySurrogate.serializer(), element)
            return MobileFallbackPolicy(
                mode = parsed.mode,
                titleZh = parsed.titleZh,
                titleEn = parsed.titleEn,
                hintZh = parsed.hintZh,
                hintEn = parsed.hintEn,
                actionLabelZh = parsed.actionLabelZh,
                actionLabelEn = parsed.actionLabelEn,
            )
        }
        val parsed = PolicySurrogate.serializer().deserialize(decoder)
        return MobileFallbackPolicy(
            mode = parsed.mode,
            titleZh = parsed.titleZh,
            titleEn = parsed.titleEn,
            hintZh = parsed.hintZh,
            hintEn = parsed.hintEn,
            actionLabelZh = parsed.actionLabelZh,
            actionLabelEn = parsed.actionLabelEn,
        )
    }
}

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
