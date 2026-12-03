package tw.luitl.noveltranslator.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import tw.luitl.noveltranslator.settings.isLoopbackHttpHost
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

const val DEFAULT_GITHUB_API_BASE_URL = "https://api.github.com/"
const val DEFAULT_UPDATE_REPO_OWNER = "ShiQu1218"
const val DEFAULT_UPDATE_REPO_NAME = "LiuTL"
const val GITHUB_API_VERSION = "2022-11-28"
const val APK_UPDATES_CACHE_SUBDIR = "updates"

private const val MAX_REDIRECTS = 5
private const val MAX_SHA256_BYTES = 16L * 1024L
private const val MAX_APK_BYTES = 250L * 1024L * 1024L
private const val STREAM_BUFFER_SIZE = 16 * 1024
private val SHA256_HEX_PATTERN = Regex("^[0-9a-fA-F]{64}$")

data class ReleaseAsset(
    val id: Long,
    val name: String,
    val apiUrl: String,
    val browserDownloadUrl: String,
    val size: Long,
)

data class UpdateRelease(
    val tagName: String,
    val version: SemanticVersion,
    val name: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkAsset: ReleaseAsset,
    val sha256Asset: ReleaseAsset,
)

enum class UpdateErrorKind {
    PRIVATE_REPO_OR_UNAUTHENTICATED,
    INVALID_TOKEN,
    NETWORK,
    INVALID_RELEASE,
    INTEGRITY_FAILURE,
    PACKAGE_MISMATCH,
    IO,
}

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: UpdateRelease) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String, val latestTag: String?) : UpdateCheckResult()
    data class Error(val message: String, val kind: UpdateErrorKind) : UpdateCheckResult()
}

data class DownloadProgress(
    val bytesRead: Long,
    val totalBytes: Long,
)

class UpdateException(
    val kind: UpdateErrorKind,
    override val message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/** Reads the Android package name from a downloaded APK archive. */
fun interface ApkPackageVerifier {
    fun readArchivePackageName(apkFile: File): String?
}

interface AppUpdateClient {
    suspend fun checkLatestRelease(
        currentVersionName: String,
        currentVersionCode: Int,
        githubToken: String = "",
    ): UpdateCheckResult

    suspend fun downloadAndVerifyApk(
        release: UpdateRelease,
        cacheDir: File,
        expectedPackageName: String,
        githubToken: String = "",
        onProgress: (DownloadProgress) -> Unit = {},
    ): File
}

class GitHubReleaseUpdateClient(
    httpClient: OkHttpClient,
    private val apkPackageVerifier: ApkPackageVerifier,
    private val apiBaseUrl: HttpUrl = DEFAULT_GITHUB_API_BASE_URL.toHttpUrl(),
    private val owner: String = DEFAULT_UPDATE_REPO_OWNER,
    private val repo: String = DEFAULT_UPDATE_REPO_NAME,
    internal val allowLoopbackHttpForTest: Boolean = false,
) : AppUpdateClient {
    private val noRedirectClient: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
    }

    override suspend fun checkLatestRelease(
        currentVersionName: String,
        currentVersionCode: Int,
        githubToken: String,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val token = githubToken.trim()
        val url = apiBaseUrl.newBuilder()
            .addPathSegment("repos")
            .addPathSegment(owner)
            .addPathSegment(repo)
            .addPathSegment("releases")
            .addPathSegment("latest")
            .build()

        val response = try {
            executeWithSafeRedirects(
                initialUrl = url,
                acceptHeader = "application/vnd.github+json",
                githubToken = token,
            )
        } catch (error: UpdateException) {
            return@withContext UpdateCheckResult.Error(error.message, error.kind)
        } catch (error: IOException) {
            return@withContext UpdateCheckResult.Error(
                message = "無法連線至 GitHub 檢查更新：${error.message ?: "網路錯誤"}",
                kind = UpdateErrorKind.NETWORK,
            )
        }

        response.use { res ->
            if (!res.isSuccessful) {
                return@withContext mapHttpCheckError(res.code, hasToken = token.isNotEmpty())
            }
            val body = res.body?.string().orEmpty()
            val releaseDto = runCatching {
                json.decodeFromString<GitHubReleaseDto>(body)
            }.getOrElse {
                return@withContext UpdateCheckResult.Error(
                    message = "無法解析 GitHub Release 回應內容。",
                    kind = UpdateErrorKind.INVALID_RELEASE,
                )
            }

            if (releaseDto.draft || releaseDto.prerelease) {
                return@withContext UpdateCheckResult.UpToDate(
                    currentVersion = currentVersionName,
                    latestTag = null,
                )
            }

            val parsedVersion = SemanticVersion.parse(releaseDto.tagName)
                ?: return@withContext UpdateCheckResult.Error(
                    message = "Release 版本標籤格式不正確：${releaseDto.tagName}",
                    kind = UpdateErrorKind.INVALID_RELEASE,
                )

            if (!parsedVersion.isNewerThan(currentVersionName, currentVersionCode)) {
                return@withContext UpdateCheckResult.UpToDate(
                    currentVersion = currentVersionName,
                    latestTag = releaseDto.tagName,
                )
            }

            val assets = releaseDto.assets.map { asset ->
                ReleaseAsset(
                    id = asset.id,
                    name = asset.name,
                    apiUrl = asset.url,
                    browserDownloadUrl = asset.browserDownloadUrl,
                    size = asset.size,
                )
            }

            val apkAsset = selectSignedApkAsset(releaseDto.tagName, assets)
                ?: return@withContext UpdateCheckResult.Error(
                    message = "版本 ${releaseDto.tagName} 缺少已簽署的 APK 檔案，已中止更新。",
                    kind = UpdateErrorKind.INVALID_RELEASE,
                )

            val sha256Asset = assets.firstOrNull { it.name == "${apkAsset.name}.sha256" }
                ?: return@withContext UpdateCheckResult.Error(
                    message = "版本 ${releaseDto.tagName} 缺少 SHA-256 校驗檔（${apkAsset.name}.sha256），已中止更新。",
                    kind = UpdateErrorKind.INVALID_RELEASE,
                )

            UpdateCheckResult.UpdateAvailable(
                UpdateRelease(
                    tagName = releaseDto.tagName,
                    version = parsedVersion,
                    name = releaseDto.name?.takeIf(String::isNotBlank) ?: releaseDto.tagName,
                    releaseNotes = releaseDto.body.orEmpty().trim(),
                    htmlUrl = releaseDto.htmlUrl.orEmpty(),
                    apkAsset = apkAsset,
                    sha256Asset = sha256Asset,
                ),
            )
        }
    }

    override suspend fun downloadAndVerifyApk(
        release: UpdateRelease,
        cacheDir: File,
        expectedPackageName: String,
        githubToken: String,
        onProgress: (DownloadProgress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val token = githubToken.trim()
        val updatesDir = File(cacheDir, APK_UPDATES_CACHE_SUBDIR)
        prepareUpdatesDirectory(updatesDir)

        val safeApkName = sanitizeApkFileName(release.apkAsset.name)
            ?: throw UpdateException(
                UpdateErrorKind.INVALID_RELEASE,
                "無效的 APK 檔案名稱：${release.apkAsset.name}",
            )

        val expectedSha256 = downloadAndParseSha256(
            sha256Asset = release.sha256Asset,
            expectedApkName = release.apkAsset.name,
            githubToken = token,
        )

        val apkFile = File(updatesDir, safeApkName)
        try {
            val actualSha256 = downloadAssetToFile(
                asset = release.apkAsset,
                targetFile = apkFile,
                githubToken = token,
                onProgress = onProgress,
            )

            if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                apkFile.delete()
                throw UpdateException(
                    UpdateErrorKind.INTEGRITY_FAILURE,
                    "APK 的 SHA-256 校驗失敗，已刪除檔案並取消安裝。",
                )
            }

            val actualPackageName = apkPackageVerifier.readArchivePackageName(apkFile)
            if (actualPackageName != expectedPackageName) {
                apkFile.delete()
                throw UpdateException(
                    UpdateErrorKind.PACKAGE_MISMATCH,
                    "下載的 APK 套件名稱不符（預期 $expectedPackageName，實際 ${actualPackageName ?: "無法讀取"}），已刪除檔案。",
                )
            }

            apkFile
        } catch (error: Throwable) {
            if (apkFile.exists()) {
                apkFile.delete()
            }
            throw error
        }
    }

    private fun prepareUpdatesDirectory(updatesDir: File) {
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            throw UpdateException(UpdateErrorKind.IO, "無法建立更新快取目錄。")
        }
        updatesDir.listFiles()?.forEach { existing ->
            if (existing.isFile) {
                existing.delete()
            }
        }
    }

    private suspend fun downloadAndParseSha256(
        sha256Asset: ReleaseAsset,
        expectedApkName: String,
        githubToken: String,
    ): String {
        val url = selectAssetDownloadUrl(sha256Asset, hasToken = githubToken.isNotEmpty())
        val response = executeWithSafeRedirects(
            initialUrl = url,
            acceptHeader = "application/octet-stream",
            githubToken = githubToken,
        )
        response.use { res ->
            if (!res.isSuccessful) {
                throw mapHttpDownloadException(res.code, hasToken = githubToken.isNotEmpty())
            }
            val body = res.body ?: throw UpdateException(
                UpdateErrorKind.INTEGRITY_FAILURE,
                "SHA-256 校驗檔內容為空。",
            )
            val contentLength = body.contentLength()
            if (contentLength > MAX_SHA256_BYTES) {
                throw UpdateException(UpdateErrorKind.INTEGRITY_FAILURE, "SHA-256 校驗檔大小異常。")
            }
            val text = body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(2048)
                var total = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    total += read
                    if (total > MAX_SHA256_BYTES) {
                        throw UpdateException(UpdateErrorKind.INTEGRITY_FAILURE, "SHA-256 校驗檔大小異常。")
                    }
                    out.write(buffer, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
            return parseSha256File(text, expectedApkName)
                ?: throw UpdateException(
                    UpdateErrorKind.INTEGRITY_FAILURE,
                    "SHA-256 校驗檔格式不正確或檔名不符。",
                )
        }
    }

    private suspend fun downloadAssetToFile(
        asset: ReleaseAsset,
        targetFile: File,
        githubToken: String,
        onProgress: (DownloadProgress) -> Unit,
    ): String {
        val url = selectAssetDownloadUrl(asset, hasToken = githubToken.isNotEmpty())
        val response = executeWithSafeRedirects(
            initialUrl = url,
            acceptHeader = "application/octet-stream",
            githubToken = githubToken,
        )
        response.use { res ->
            if (!res.isSuccessful) {
                throw mapHttpDownloadException(res.code, hasToken = githubToken.isNotEmpty())
            }
            val body = res.body ?: throw UpdateException(
                UpdateErrorKind.NETWORK,
                "APK 下載回應內容為空。",
            )
            val contentLength = body.contentLength().takeIf { it > 0L } ?: asset.size
            if (contentLength > MAX_APK_BYTES) {
                throw UpdateException(UpdateErrorKind.IO, "APK 檔案大小超出安全上限。")
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var bytesRead = 0L
            onProgress(DownloadProgress(bytesRead = 0L, totalBytes = contentLength))

            body.byteStream().use { input ->
                targetFile.outputStream().use { output ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        bytesRead += read
                        if (bytesRead > MAX_APK_BYTES) {
                            throw UpdateException(UpdateErrorKind.IO, "APK 檔案大小超出安全上限。")
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        onProgress(DownloadProgress(bytesRead = bytesRead, totalBytes = contentLength))
                    }
                    output.flush()
                }
            }

            return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        }
    }

    private fun selectAssetDownloadUrl(asset: ReleaseAsset, hasToken: Boolean): HttpUrl {
        val rawUrl = if (hasToken) {
            // Private GitHub Releases require downloading via the API asset URL with
            // Accept: application/octet-stream; browser_download_url returns 404.
            asset.apiUrl
        } else {
            asset.browserDownloadUrl.ifBlank { asset.apiUrl }
        }
        return rawUrl.toHttpUrlOrNull()
            ?: throw UpdateException(UpdateErrorKind.INVALID_RELEASE, "無效的資產下載網址。")
    }

    /**
     * Executes a GET request with manual redirect handling so that:
     * 1. Every hop is verified to use HTTPS (except loopback in unit tests).
     * 2. `Authorization` is ONLY attached when talking to [apiBaseUrl] (same host and port)
     *    and is NEVER forwarded to redirected storage hosts such as `objects.githubusercontent.com`.
     */
    private fun executeWithSafeRedirects(
        initialUrl: HttpUrl,
        acceptHeader: String,
        githubToken: String,
    ): Response {
        var currentUrl = initialUrl
        for (redirectCount in 0..MAX_REDIRECTS) {
            requireAllowedScheme(currentUrl)
            val isApiOrigin = currentUrl.host.equals(apiBaseUrl.host, ignoreCase = true) &&
                currentUrl.port == apiBaseUrl.port

            val requestBuilder = Request.Builder()
                .url(currentUrl)
                .get()
                .header("Accept", acceptHeader)

            if (isApiOrigin) {
                requestBuilder.header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                if (githubToken.isNotEmpty()) {
                    requestBuilder.header("Authorization", "Bearer $githubToken")
                }
            }

            val response = noRedirectClient.newCall(requestBuilder.build()).execute()
            if (response.code in REDIRECT_CODES) {
                val location = response.header("Location")
                response.close()
                if (location.isNullOrBlank()) {
                    throw UpdateException(UpdateErrorKind.NETWORK, "下載重導向缺少目標網址。")
                }
                val nextUrl = currentUrl.resolve(location)
                    ?: throw UpdateException(UpdateErrorKind.NETWORK, "無法解析下載重導向網址。")
                requireAllowedScheme(nextUrl)
                currentUrl = nextUrl
                continue
            }
            return response
        }
        throw UpdateException(UpdateErrorKind.NETWORK, "下載重導向次數過多。")
    }

    private fun requireAllowedScheme(url: HttpUrl) {
        if (url.isHttps) return
        if (allowLoopbackHttpForTest && isLoopbackHttpHost(url.host)) return
        throw UpdateException(
            UpdateErrorKind.NETWORK,
            "已拒絕不安全的非 HTTPS 下載連線。",
        )
    }

    private fun mapHttpCheckError(code: Int, hasToken: Boolean): UpdateCheckResult.Error = when {
        !hasToken && (code == 401 || code == 404) -> UpdateCheckResult.Error(
            message = "無法存取更新資訊（HTTP $code）。若此儲存庫目前為私人儲存庫，請在設定中填入僅具「Contents: Read-only」權限的 GitHub Token。",
            kind = UpdateErrorKind.PRIVATE_REPO_OR_UNAUTHENTICATED,
        )
        !hasToken && code == 403 -> UpdateCheckResult.Error(
            message = "GitHub API 拒絕存取或已達速率上限（HTTP 403）。若為私人儲存庫或需提高限額，可在設定中填入唯讀 GitHub Token。",
            kind = UpdateErrorKind.PRIVATE_REPO_OR_UNAUTHENTICATED,
        )
        hasToken && (code == 401 || code == 403) -> UpdateCheckResult.Error(
            message = "GitHub Token 無效或權限不足（HTTP $code），請確認 Token 未過期且具備「Contents: Read-only」權限。",
            kind = UpdateErrorKind.INVALID_TOKEN,
        )
        hasToken && code == 404 -> UpdateCheckResult.Error(
            message = "找不到可用的 Release（HTTP 404），請確認儲存庫已有正式發布且 Token 具「Contents: Read-only」權限。",
            kind = UpdateErrorKind.INVALID_RELEASE,
        )
        else -> UpdateCheckResult.Error(
            message = "檢查更新失敗（HTTP $code）。",
            kind = UpdateErrorKind.NETWORK,
        )
    }

    private fun mapHttpDownloadException(code: Int, hasToken: Boolean): UpdateException = when {
        !hasToken && (code == 401 || code == 404) -> UpdateException(
            UpdateErrorKind.PRIVATE_REPO_OR_UNAUTHENTICATED,
            "無法下載更新檔案（HTTP $code）。若為私人儲存庫，請在設定中填入唯讀 GitHub Token。",
        )
        hasToken && (code == 401 || code == 403) -> UpdateException(
            UpdateErrorKind.INVALID_TOKEN,
            "GitHub Token 無效或權限不足（HTTP $code），無法下載更新檔案。",
        )
        else -> UpdateException(
            UpdateErrorKind.NETWORK,
            "下載更新檔案失敗（HTTP $code）。",
        )
    }

    companion object {
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        internal fun selectSignedApkAsset(
            tagName: String,
            assets: List<ReleaseAsset>,
        ): ReleaseAsset? {
            val signedApks = assets.filter { asset ->
                asset.name.endsWith(".apk", ignoreCase = true) &&
                    !asset.name.endsWith("-unsigned.apk", ignoreCase = true)
            }
            val preferredName = "LiuTL-$tagName.apk"
            return signedApks.firstOrNull { it.name == preferredName }
                ?: signedApks.firstOrNull()
        }

        internal fun parseSha256File(content: String, expectedApkName: String): String? {
            val firstLine = content.lineSequence()
                .map(String::trim)
                .firstOrNull(String::isNotEmpty)
                ?: return null
            val parts = firstLine.split(Regex("\\s+"), limit = 2)
            val hash = parts[0]
            if (!SHA256_HEX_PATTERN.matches(hash)) return null
            if (parts.size == 2) {
                val listedName = parts[1].trim().removePrefix("*")
                if (listedName.isNotEmpty() && listedName != expectedApkName) {
                    return null
                }
            }
            return hash.lowercase()
        }

        internal fun sanitizeApkFileName(rawName: String): String? {
            val trimmed = rawName.trim()
            if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..")) {
                return null
            }
            if (!trimmed.endsWith(".apk", ignoreCase = true) ||
                trimmed.endsWith("-unsigned.apk", ignoreCase = true)
            ) {
                return null
            }
            return trimmed
        }
    }
}

@Serializable
private data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String? = null,
    val assets: List<GitHubReleaseAssetDto> = emptyList(),
)

@Serializable
private data class GitHubReleaseAssetDto(
    val id: Long,
    val name: String,
    val url: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = -1L,
)
