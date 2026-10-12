package tw.luitl.noveltranslator.web

import org.junit.Assert.assertEquals
import org.junit.Test

class WebLoadErrorsTest {
    @Test
    fun `known errors map to plain chinese`() {
        val expected = mapOf(
            "net::ERR_NAME_NOT_RESOLVED" to "找不到這個網站，請確認網址是否正確",
            "net::ERR_INTERNET_DISCONNECTED" to "目前沒有網路連線",
            "net::ERR_ADDRESS_UNREACHABLE" to "目前沒有網路連線",
            "net::ERR_CONNECTION_TIMED_OUT" to "網站回應逾時",
            "net::ERR_TIMED_OUT" to "網站回應逾時",
            "net::ERR_CONNECTION_REFUSED" to "網站拒絕連線",
            "net::ERR_CONNECTION_RESET" to "與網站的連線中斷",
            "net::ERR_SSL_PROTOCOL_ERROR" to "網站的安全連線有問題",
            "net::ERR_CERT_DATE_INVALID" to "網站的安全連線有問題",
        )

        expected.forEach { (input, message) ->
            assertEquals(input, message, describeWebLoadError(input))
        }
    }

    @Test
    fun `input is trimmed before matching`() {
        assertEquals("網站拒絕連線", describeWebLoadError("  net::ERR_CONNECTION_REFUSED \n"))
    }

    @Test
    fun `unknown errors keep the raw description`() {
        assertEquals(
            "網頁載入失敗：net::ERR_SOMETHING_NEW",
            describeWebLoadError("net::ERR_SOMETHING_NEW"),
        )
    }

    @Test
    fun `blank descriptions fall back to a generic message`() {
        assertEquals("網頁載入失敗", describeWebLoadError(null))
        assertEquals("網頁載入失敗", describeWebLoadError("   "))
    }
}
