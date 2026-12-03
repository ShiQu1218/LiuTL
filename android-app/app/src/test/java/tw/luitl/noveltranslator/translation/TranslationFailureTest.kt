package tw.luitl.noveltranslator.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.network.InvalidServerUrlException
import tw.luitl.noveltranslator.network.TranslationApiException

class TranslationFailureTest {
    @Test
    fun `missing local model directs user to settings`() {
        val failure = classifyTranslationFailure(
            TranslationApiException("Missing model", apiErrorCode = "local_model_missing"),
            TranslationProvider.ON_DEVICE,
        )
        assertEquals("請先下載本地模型", failure.title)
        assertEquals(FailureAction.OPEN_SETTINGS, failure.action)
        assertEquals(FailureKind.MISCONFIGURED, failure.kind)
    }

    @Test
    fun `partial batch failure counts failed paragraphs and offers retry`() {
        val failure = partialTranslationFailure(
            listOf(
                FailedSegment(listOf("p1", "p4"), "invalid_cloud_provider_response", "bad output"),
                FailedSegment(listOf("p2"), "cloud_retry_budget_exhausted", "limit"),
            ),
        )

        requireNotNull(failure)
        assertEquals("3 段翻譯失敗", failure.title)
        assertEquals(FailureAction.RETRY, failure.action)
        assertEquals(FailureKind.REJECTED, failure.kind)
        assertTrue(failure.detail.contains("invalid_cloud_provider_response"))
        assertTrue(failure.detail.contains("cloud_retry_budget_exhausted"))
        // The card can be dismissed; the page marks stay as the way back to a retry.
        assertTrue(failure.hint.contains("頁面上的「翻譯失敗」標記"))
    }

    @Test
    fun `no failed segments means no partial failure`() {
        assertEquals(null, partialTranslationFailure(emptyList()))
    }

    private fun api(status: Int?, code: String? = null, connection: Boolean = false) =
        TranslationApiException(
            "原始訊息",
            httpStatusCode = status,
            apiErrorCode = code,
            isConnectionFailure = connection,
        )

    private fun assertClassified(
        error: Throwable,
        kind: FailureKind,
        action: FailureAction,
        transient: Boolean,
        provider: TranslationProvider = TranslationProvider.LOCAL_SERVER,
    ) {
        val failure = classifyTranslationFailure(error, provider)
        assertEquals(kind, failure.kind)
        assertEquals(action, failure.action)
        assertEquals(transient, failure.isTransient)
    }

    @Test
    fun `connection failure is unreachable`() {
        assertClassified(api(null, connection = true), FailureKind.UNREACHABLE, FailureAction.RETRY, true)
    }

    @Test
    fun `invalid server url opens settings`() {
        assertClassified(
            InvalidServerUrlException("x"),
            FailureKind.MISCONFIGURED,
            FailureAction.OPEN_SETTINGS,
            false,
        )
    }

    @Test
    fun `401 is unauthorized`() {
        assertClassified(api(401, "unauthorized"), FailureKind.UNAUTHORIZED, FailureAction.OPEN_SETTINGS, false)
    }

    @Test
    fun `configuration error code overrides 503`() {
        assertClassified(
            api(503, "credential_encryption_not_configured"),
            FailureKind.MISCONFIGURED,
            FailureAction.OPEN_SETTINGS,
            false,
        )
    }

    @Test
    fun `rejected credential overrides 502`() {
        assertClassified(
            api(502, "cloud_provider_credential_rejected"),
            FailureKind.MISCONFIGURED,
            FailureAction.OPEN_SETTINGS,
            false,
        )
    }

    @Test
    fun `409 and 422 are misconfigured`() {
        assertClassified(
            api(409, "provider_credential_missing"),
            FailureKind.MISCONFIGURED,
            FailureAction.OPEN_SETTINGS,
            false,
        )
        assertClassified(
            api(422, "cloud_model_unsupported"),
            FailureKind.MISCONFIGURED,
            FailureAction.OPEN_SETTINGS,
            false,
        )
    }

    @Test
    fun `504 is timeout`() {
        assertClassified(api(504, "lm_studio_timeout"), FailureKind.TIMEOUT, FailureAction.RETRY, true)
    }

    @Test
    fun `503 is provider not ready`() {
        assertClassified(
            api(503, "lm_studio_not_ready"),
            FailureKind.PROVIDER_NOT_READY,
            FailureAction.RETRY,
            true,
        )
    }

    @Test
    fun `429 is rate limited`() {
        listOf(
            api(429, "cloud_provider_rate_limited"),
            api(429),
            api(503, "cloud_provider_rate_limited"),
        ).forEach { error ->
            assertClassified(error, FailureKind.RATE_LIMITED, FailureAction.RETRY, true)
        }
    }

    @Test
    fun `rate limit title names the provider`() {
        assertEquals(
            "Gemini已達用量上限",
            classifyTranslationFailure(api(429, "cloud_provider_rate_limited"), TranslationProvider.GEMINI).title,
        )
    }

    @Test
    fun `status without error code is still classified`() {
        assertClassified(api(503), FailureKind.PROVIDER_NOT_READY, FailureAction.RETRY, true)
        assertClassified(api(502), FailureKind.UNREACHABLE, FailureAction.RETRY, true)
    }

    @Test
    fun `502 with an error code stays rejected`() {
        assertClassified(api(502, "invalid_lm_studio_response"), FailureKind.REJECTED, FailureAction.RETRY, false)
        assertClassified(
            api(502, "cloud_provider_credential_rejected"),
            FailureKind.MISCONFIGURED,
            FailureAction.OPEN_SETTINGS,
            false,
        )
    }

    @Test
    fun `413 and 502 and local validation are rejected`() {
        assertClassified(api(413, "batch_too_large"), FailureKind.REJECTED, FailureAction.RETRY, false)
        assertClassified(api(502, "invalid_lm_studio_response"), FailureKind.REJECTED, FailureAction.RETRY, false)
        assertClassified(api(null), FailureKind.REJECTED, FailureAction.RETRY, false)
    }

    @Test
    fun `unknown exception is internal`() {
        assertClassified(IllegalStateException("boom"), FailureKind.INTERNAL, FailureAction.RETRY, false)
    }

    @Test
    fun `detail keeps original message`() {
        val failure = classifyTranslationFailure(
            api(503, "lm_studio_not_ready"),
            TranslationProvider.LOCAL_SERVER,
        )

        assertEquals("原始訊息", failure.detail)
    }

    @Test
    fun `blank message falls back to exception type`() {
        assertEquals(
            "操作失敗（NullPointerException）",
            classifyTranslationFailure(NullPointerException(), TranslationProvider.LOCAL_SERVER).detail,
        )
        assertEquals(
            "操作失敗（IllegalStateException）",
            classifyTranslationFailure(IllegalStateException("   "), TranslationProvider.LOCAL_SERVER).detail,
        )
    }

    @Test
    fun `provider name appears in title`() {
        assertTrue(classifyTranslationFailure(api(503), TranslationProvider.GEMINI).title.contains("Gemini"))
        assertTrue(
            classifyTranslationFailure(api(504), TranslationProvider.CHATGPT_WEB).title.contains("ChatGPT Web"),
        )
        assertTrue(
            classifyTranslationFailure(api(503), TranslationProvider.LOCAL_SERVER).title.contains("本機翻譯伺服器"),
        )
    }

    @Test
    fun `title and hint are never blank`() {
        val errors = listOf(
            api(null, connection = true),
            InvalidServerUrlException("x"),
            api(401, "unauthorized"),
            api(503, "credential_encryption_not_configured"),
            api(502, "cloud_provider_credential_rejected"),
            api(409, "provider_credential_missing"),
            api(422, "cloud_model_unsupported"),
            api(504, "lm_studio_timeout"),
            api(429, "cloud_provider_rate_limited"),
            api(503, "lm_studio_not_ready"),
            api(503),
            api(502),
            api(413, "batch_too_large"),
            api(502, "invalid_lm_studio_response"),
            api(null),
            IllegalStateException("boom"),
        )
        TranslationProvider.entries.forEach { provider ->
            errors.forEach { error ->
                val failure = classifyTranslationFailure(error, provider)
                assertTrue(failure.title.isNotBlank() && failure.hint.isNotBlank())
                assertTrue(failure.title.length <= 20)
            }
        }
    }

    @Test
    fun `settings message shortens connection failures`() {
        assertEquals(
            "連不到翻譯主機：請確認手機的 Tailscale 已連線，且翻譯主機與翻譯 API 都已啟動。",
            settingsErrorMessage(
                TranslationApiException("很長的技術訊息", isConnectionFailure = true),
                TranslationProvider.LOCAL_SERVER,
                "讀取模型清單失敗",
            ),
        )
    }

    @Test
    fun `settings message names the provider`() {
        val message = settingsErrorMessage(
            TranslationApiException("x", httpStatusCode = 503),
            TranslationProvider.GEMINI,
            "設定儲存失敗",
        )
        assertTrue(message, message.startsWith("Gemini尚未就緒："))
    }

    @Test
    fun `settings message shortens invalid url`() {
        val message = settingsErrorMessage(
            InvalidServerUrlException("x"),
            TranslationProvider.LOCAL_SERVER,
            "設定儲存失敗",
        )
        assertTrue(message, message.startsWith("翻譯設定需要調整："))
    }

    @Test
    fun `settings message keeps local validation text`() {
        assertEquals(
            "請輸入 gemini API 金鑰",
            settingsErrorMessage(
                IllegalArgumentException("  請輸入 gemini API 金鑰  "),
                TranslationProvider.GEMINI,
                "設定儲存失敗",
            ),
        )
    }

    @Test
    fun `settings message falls back when message is blank`() {
        assertEquals(
            "設定儲存失敗",
            settingsErrorMessage(IllegalStateException("   "), TranslationProvider.GEMINI, "設定儲存失敗"),
        )
        assertEquals(
            "設定儲存失敗",
            settingsErrorMessage(NullPointerException(), TranslationProvider.GEMINI, "設定儲存失敗"),
        )
    }
}
