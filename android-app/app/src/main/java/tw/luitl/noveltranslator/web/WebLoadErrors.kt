package tw.luitl.noveltranslator.web

internal fun describeWebLoadError(description: String?): String {
    val text = description?.trim().orEmpty()
    if (text.isEmpty()) return "網頁載入失敗"
    return when (val code = text.removePrefix("net::")) {
        "ERR_NAME_NOT_RESOLVED" -> "找不到這個網站，請確認網址是否正確"
        "ERR_INTERNET_DISCONNECTED", "ERR_ADDRESS_UNREACHABLE" -> "目前沒有網路連線"
        "ERR_CONNECTION_TIMED_OUT", "ERR_TIMED_OUT" -> "網站回應逾時"
        "ERR_CONNECTION_REFUSED" -> "網站拒絕連線"
        "ERR_CONNECTION_RESET" -> "與網站的連線中斷"
        else -> if (code.startsWith("ERR_SSL_") || code.startsWith("ERR_CERT_")) {
            "網站的安全連線有問題"
        } else {
            "網頁載入失敗：$text"
        }
    }
}
