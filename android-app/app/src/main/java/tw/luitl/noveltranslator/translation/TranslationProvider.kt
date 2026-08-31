package tw.luitl.noveltranslator.translation

/** Translation backends exposed by the translation settings screen. */
enum class TranslationProvider(
    val defaultModel: String,
    val builtInModels: List<String>,
) {
    LOCAL_SERVER(
        defaultModel = DEFAULT_TRANSLATION_MODEL,
        builtInModels = listOf(DEFAULT_TRANSLATION_MODEL),
    ),
    GEMINI(
        defaultModel = "gemini-3.7-flash",
        builtInModels = listOf(
            "gemini-3.7-flash",
            "gemini-3.6-flash",
            "gemini-3.5-flash",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3.1-pro-preview",
            "gemini-3-flash-preview",
            "gemini-2.5-pro",
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
        ),
    ),
    OPENAI(
        defaultModel = "gpt-5.6-luna",
        builtInModels = listOf(
            "gpt-5.6-sol",
            "gpt-5.6-terra",
            "gpt-5.6-luna",
            "gpt-5.6",
            "gpt-5.5",
            "gpt-5.5-pro",
            "gpt-5.4",
            "gpt-5.4-pro",
            "gpt-5.4-mini",
            "gpt-5.4-nano",
            "gpt-5.2",
            "gpt-5.2-pro",
            "gpt-5.1",
            "gpt-5",
            "gpt-5-pro",
            "gpt-5-mini",
            "gpt-5-nano",
            "gpt-4.1",
            "gpt-4.1-mini",
            "gpt-4o",
            "gpt-4o-mini",
        ),
    ),
    GROK(
        defaultModel = "grok-4.6",
        builtInModels = listOf(
            "grok-4.6",
            "grok-4.5",
            "grok-4.3",
            "grok-4.20-0309-reasoning",
            "grok-4.20-0309-non-reasoning",
            "grok-4.20-multi-agent-0309",
        ),
    ),
    CHATGPT_WEB(
        defaultModel = "chatgpt-web",
        builtInModels = listOf("chatgpt-web"),
    ),
    ;

    val usesCloudProvider: Boolean
        get() = this == GEMINI || this == OPENAI || this == GROK

    val usesGatewayProvider: Boolean
        get() = this != LOCAL_SERVER

    val wireName: String
        get() = name.lowercase()

    companion object {
        fun fromStored(value: String?): TranslationProvider = entries
            .firstOrNull { it.name == value?.trim()?.uppercase() }
            ?: LOCAL_SERVER
    }
}

internal fun TranslationProvider.acceptsDiscoveredModel(modelId: String): Boolean {
    val id = modelId.trim().lowercase()
    if (id.isEmpty() || id.length > 256) return false
    return when (this) {
        TranslationProvider.LOCAL_SERVER -> true
        TranslationProvider.GEMINI -> id.startsWith("gemini-") && listOf(
            "audio",
            "embedding",
            "image",
            "live",
            "omni",
            "robotics",
            "transcribe",
            "tts",
        ).none(id::contains)
        TranslationProvider.OPENAI -> id.startsWith("gpt-") && listOf(
            "audio",
            "chat",
            "codex",
            "cyber",
            "image",
            "realtime",
            "search",
            "transcribe",
            "tts",
        ).none(id::contains)
        TranslationProvider.GROK -> id.startsWith("grok-") && listOf(
            "audio",
            "image",
            "imagine",
            "video",
            "voice",
        ).none(id::contains)
        TranslationProvider.CHATGPT_WEB -> id == "chatgpt-web"
    }
}
