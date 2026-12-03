package tw.luitl.noveltranslator.translation

import tw.luitl.noveltranslator.network.InvalidServerUrlException
import tw.luitl.noveltranslator.network.TranslationApiException

enum class FailureKind {
    UNREACHABLE,
    UNAUTHORIZED,
    PROVIDER_NOT_READY,
    RATE_LIMITED,
    TIMEOUT,
    MISCONFIGURED,
    REJECTED,
    INTERNAL,
}

enum class FailureAction { RETRY, OPEN_SETTINGS }

data class TranslationFailure(
    val kind: FailureKind,
    val title: String,
    val hint: String,
    val detail: String,
    val action: FailureAction,
) {
    val isTransient: Boolean
        get() = kind == FailureKind.UNREACHABLE ||
            kind == FailureKind.PROVIDER_NOT_READY ||
            kind == FailureKind.RATE_LIMITED ||
            kind == FailureKind.TIMEOUT
}

private val CONFIGURATION_ERROR_CODES = setOf(
    "provider_credential_missing",
    "cloud_provider_credential_rejected",
    "credential_encryption_not_configured",
    "credential_encryption_key_invalid",
    "credential_decryption_failed",
    "cloud_gateway_token_not_configured",
    "provider_credential_invalid",
    "provider_credential_unsupported",
    "openai_compatible_not_found",
)

fun classifyTranslationFailure(
    error: Throwable,
    provider: TranslationProvider,
): TranslationFailure {
    if (error is TranslationApiException && error.apiErrorCode == "local_model_missing") {
        return TranslationFailure(
            FailureKind.MISCONFIGURED, "請先下載本地模型",
            "請在翻譯設定中下載並選擇本地模型。", error.message.orEmpty(), FailureAction.OPEN_SETTINGS,
        )
    }
    val kind = failureKindOf(error)
    val name = provider.displayName
    val isDirect = provider == TranslationProvider.OPENAI_COMPATIBLE
    val title: String
    val hint: String
    when (kind) {
        FailureKind.UNREACHABLE -> if (isDirect) {
            title = "連不到 API"
            hint = "請確認手機網路正常，且 API Base URL 正確。"
        } else {
            title = "連不到翻譯主機"
            hint = "請確認手機的 Tailscale 已連線，且翻譯主機與翻譯 API 都已啟動。"
        }
        FailureKind.UNAUTHORIZED -> if (isDirect) {
            title = "API 金鑰不正確"
            hint = "請在翻譯設定中重新輸入 API 金鑰。"
        } else {
            title = "伺服器 Token 不正確"
            hint = "請在翻譯設定中重新輸入與伺服器相同的 Token。"
        }
        FailureKind.PROVIDER_NOT_READY -> {
            title = "${name}尚未就緒"
            hint = "服務可能正在啟動或暫時忙碌，稍後再試一次。"
        }
        FailureKind.RATE_LIMITED -> {
            title = "${name}已達用量上限"
            hint = "已達服務商的速率或額度上限，稍後會自動重試；也可以改用其他模型。"
        }
        FailureKind.TIMEOUT -> {
            title = "${name}翻譯逾時"
            hint = "這一批內容花太久沒有回應，可以重試或改用較快的模型。"
        }
        FailureKind.MISCONFIGURED -> if (error is TranslationApiException &&
            error.apiErrorCode == "openai_compatible_not_found"
        ) {
            title = "找不到 API 端點"
            hint = "請確認 API Base URL 是 OpenAI 相容 API 的位址，例如 https://example.com/v1。"
        } else {
            title = "翻譯設定需要調整"
            hint = "請檢查翻譯設定中的伺服器網址、API 金鑰與模型。"
        }
        FailureKind.REJECTED -> {
            title = "翻譯服務回覆異常"
            hint = "這一批內容沒有翻譯成功，重試通常可以解決。"
        }
        FailureKind.INTERNAL -> {
            title = "發生未預期的錯誤"
            hint = "請重試；若持續發生，請查看詳細資訊。"
        }
    }
    val action = when (kind) {
        FailureKind.UNAUTHORIZED, FailureKind.MISCONFIGURED -> FailureAction.OPEN_SETTINGS
        else -> FailureAction.RETRY
    }
    val detail = error.message?.trim()?.takeIf(String::isNotEmpty)
        ?: "操作失敗（${error::class.simpleName ?: "未知錯誤"}）"
    return TranslationFailure(kind, title, hint, detail, action)
}

private fun failureKindOf(error: Throwable): FailureKind {
    if (error is InvalidServerUrlException) return FailureKind.MISCONFIGURED
    if (error !is TranslationApiException) return FailureKind.INTERNAL
    return when {
        error.isConnectionFailure -> FailureKind.UNREACHABLE
        error.httpStatusCode == 502 && error.apiErrorCode == null -> FailureKind.UNREACHABLE
        error.httpStatusCode == 401 -> FailureKind.UNAUTHORIZED
        error.apiErrorCode in CONFIGURATION_ERROR_CODES -> FailureKind.MISCONFIGURED
        error.httpStatusCode == 409 || error.httpStatusCode == 422 -> FailureKind.MISCONFIGURED
        error.httpStatusCode == 429 || error.apiErrorCode == "cloud_provider_rate_limited" ->
            FailureKind.RATE_LIMITED
        error.httpStatusCode == 504 -> FailureKind.TIMEOUT
        error.httpStatusCode == 503 -> FailureKind.PROVIDER_NOT_READY
        else -> FailureKind.REJECTED
    }
}

/** Failure card for segments that failed while the rest of their batch was translated. */
fun partialTranslationFailure(failedSegments: List<FailedSegment>): TranslationFailure? {
    if (failedSegments.isEmpty()) return null
    val paragraphCount = failedSegments.sumOf { it.paragraphIds.size }
    val detail = failedSegments
        .groupBy { it.code }
        .entries
        .joinToString("\n") { (code, segments) ->
            "$code（${segments.size} 段）：${segments.first().message.take(240)}"
        }
    return TranslationFailure(
        kind = FailureKind.REJECTED,
        title = "$paragraphCount 段翻譯失敗",
        hint = "其他段落已翻譯完成；按重試或點頁面上的「翻譯失敗」標記，只會重新翻譯失敗的段落。",
        detail = detail,
        action = FailureAction.RETRY,
    )
}

/** Short settings-sheet wording for server errors; local validation messages pass through. */
fun settingsErrorMessage(
    error: Throwable,
    provider: TranslationProvider,
    fallback: String,
): String {
    if (error is TranslationApiException || error is InvalidServerUrlException) {
        val failure = classifyTranslationFailure(error, provider)
        return "${failure.title}：${failure.hint}"
    }
    return error.message?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
}
