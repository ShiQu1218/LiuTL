package tw.luitl.noveltranslator.translation

/** Translation backends exposed by the translation settings screen. */
enum class TranslationProvider(
    val defaultModel: String,
    val builtInModels: List<String>,
    val supportsModelCatalog: Boolean = true,
) {
    ON_DEVICE(
        defaultModel = "",
        builtInModels = emptyList(),
        supportsModelCatalog = false,
    ),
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
    OPENROUTER(
        defaultModel = "openrouter/auto",
        builtInModels = emptyList(),
        supportsModelCatalog = false,
    ),
    CHATGPT_WEB(
        defaultModel = "chatgpt-web",
        builtInModels = listOf("chatgpt-web"),
    ),
    /** Any OpenAI-compatible endpoint called directly from the phone, bypassing the LiuTL server. */
    OPENAI_COMPATIBLE(
        defaultModel = "default",
        builtInModels = listOf("default"),
    ),
    ;

    val usesCloudProvider: Boolean
        get() = this == GEMINI || this == OPENAI || this == GROK || this == OPENROUTER

    val usesGatewayProvider: Boolean
        get() = this != LOCAL_SERVER && this != ON_DEVICE

    val wireName: String
        get() = name.lowercase()

    val displayName: String
        get() = when (this) {
            ON_DEVICE -> "手機本地模型"
            LOCAL_SERVER -> "本機翻譯伺服器"
            GEMINI -> "Gemini"
            OPENAI -> "OpenAI"
            GROK -> "xAI Grok"
            OPENROUTER -> "OpenRouter"
            CHATGPT_WEB -> "ChatGPT Web"
            OPENAI_COMPATIBLE -> "OpenAI 相容 API"
        }

    companion object {
        fun fromStored(value: String?): TranslationProvider = entries
            .firstOrNull { it.name == value?.trim()?.uppercase() }
            ?: if (value == null) ON_DEVICE else LOCAL_SERVER
    }
}

private val CLOUD_MODEL_ID_PATTERN = Regex("^[A-Za-z0-9~][A-Za-z0-9._~:/-]{0,255}$")

/** Validates a manually entered cloud model identifier before it reaches the gateway. */
internal fun TranslationProvider.acceptsModelName(modelId: String): Boolean {
    val id = modelId.trim().lowercase()
    if (id.isEmpty() || id.length > 256) return false
    return when (this) {
        TranslationProvider.ON_DEVICE -> false
        TranslationProvider.LOCAL_SERVER -> true
        TranslationProvider.GEMINI ->
            CLOUD_MODEL_ID_PATTERN.matches(id) && id.startsWith("gemini-")
        TranslationProvider.OPENAI -> CLOUD_MODEL_ID_PATTERN.matches(id) && (
            id.startsWith("gpt-") ||
                id.startsWith("chatgpt-") ||
                (id.length > 1 && id[0] == 'o' && id[1].isDigit())
            )
        TranslationProvider.GROK ->
            CLOUD_MODEL_ID_PATTERN.matches(id) && id.startsWith("grok-")
        TranslationProvider.OPENROUTER ->
            CLOUD_MODEL_ID_PATTERN.matches(id) && '/' in id
        TranslationProvider.CHATGPT_WEB -> id == "chatgpt-web"
        TranslationProvider.OPENAI_COMPATIBLE -> CLOUD_MODEL_ID_PATTERN.matches(id)
    }
}
