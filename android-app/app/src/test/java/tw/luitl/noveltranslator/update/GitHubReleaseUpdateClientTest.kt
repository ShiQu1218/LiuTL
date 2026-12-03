package tw.luitl.noveltranslator.update

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest

class GitHubReleaseUpdateClientTest {
    @get:Rule val temporary = TemporaryFolder()

    private lateinit var apiServer: MockWebServer
    private lateinit var cdnServer: MockWebServer
    private val httpClient = OkHttpClient()

    @Before
    fun setUp() {
        val loopback = InetAddress.getByName("127.0.0.1")
        apiServer = MockWebServer().apply { start(loopback, 0) }
        cdnServer = MockWebServer().apply { start(loopback, 0) }
    }

    @After
    fun tearDown() {
        apiServer.shutdown()
        cdnServer.shutdown()
    }

    private fun MockWebServer.loopbackUrl(path: String): HttpUrl =
        "http://127.0.0.1:$port$path".toHttpUrl()

    private fun client(
        packageName: String? = "tw.luitl.noveltranslator",
        allowLoopbackHttp: Boolean = true,
    ): GitHubReleaseUpdateClient = GitHubReleaseUpdateClient(
        httpClient = httpClient,
        apkPackageVerifier = ApkPackageVerifier { packageName },
        apiBaseUrl = apiServer.loopbackUrl("/"),
        allowLoopbackHttpForTest = allowLoopbackHttp,
    )

    @Test
    fun `semantic version parses valid tags and rejects malformed ones`() {
        assertEquals(SemanticVersion(0, 2, 6), SemanticVersion.parse("v0.2.6"))
        assertEquals(SemanticVersion(0, 2, 6), SemanticVersion.parse("V0.2.6"))
        assertEquals(SemanticVersion(1, 10, 3), SemanticVersion.parse("1.10.3"))
        assertNull(SemanticVersion.parse("v0.2"))
        assertNull(SemanticVersion.parse("v0.2.6-rc1"))
        assertNull(SemanticVersion.parse("release-0.2.6"))
        assertNull(SemanticVersion.parse(""))

        assertTrue(SemanticVersion(0, 2, 6).isNewerThan("0.2.5", 205))
        assertFalse(SemanticVersion(0, 2, 5).isNewerThan("0.2.5", 205))
        assertFalse(SemanticVersion(0, 2, 4).isNewerThan("0.2.5", 205))
    }

    @Test
    fun `draft and prerelease releases are ignored`() = runBlocking {
        apiServer.enqueue(
            MockResponse().setBody(
                releaseJson(tagName = "v0.3.0", draft = true, prerelease = false),
            ),
        )
        val draftResult = client().checkLatestRelease("0.2.5", 205)
        assertTrue(draftResult is UpdateCheckResult.UpToDate)

        apiServer.enqueue(
            MockResponse().setBody(
                releaseJson(tagName = "v0.3.0", draft = false, prerelease = true),
            ),
        )
        val preResult = client().checkLatestRelease("0.2.5", 205)
        assertTrue(preResult is UpdateCheckResult.UpToDate)
    }

    @Test
    fun `equal or older version reports up to date and malformed tag reports invalid release`() = runBlocking {
        apiServer.enqueue(MockResponse().setBody(releaseJson(tagName = "v0.2.5")))
        val equal = client().checkLatestRelease("0.2.5", 205)
        assertTrue(equal is UpdateCheckResult.UpToDate)

        apiServer.enqueue(MockResponse().setBody(releaseJson(tagName = "v0.2.4")))
        val older = client().checkLatestRelease("0.2.5", 205)
        assertTrue(older is UpdateCheckResult.UpToDate)

        apiServer.enqueue(MockResponse().setBody(releaseJson(tagName = "v0.2.6-beta.1")))
        val malformed = client().checkLatestRelease("0.2.5", 205)
        assertTrue(malformed is UpdateCheckResult.Error)
        assertEquals(UpdateErrorKind.INVALID_RELEASE, (malformed as UpdateCheckResult.Error).kind)
    }

    @Test
    fun `public unauthenticated check and download verifies sha256 and cleans stale apks`() = runBlocking {
        val apkBytes = "fake-signed-apk-payload-0.2.6".toByteArray()
        val sha256 = sha256Hex(apkBytes).uppercase()
        val apkBrowserUrl = cdnServer.loopbackUrl("/releases/download/v0.2.6/LiuTL-v0.2.6.apk").toString()
        val shaBrowserUrl = cdnServer.loopbackUrl("/releases/download/v0.2.6/LiuTL-v0.2.6.apk.sha256").toString()

        apiServer.enqueue(
            MockResponse().setBody(
                releaseJson(
                    tagName = "v0.2.6",
                    body = "Bug fixes and improvements",
                    apkApiUrl = apiServer.loopbackUrl("/repos/ShiQu1218/LiuTL/releases/assets/101").toString(),
                    apkBrowserUrl = apkBrowserUrl,
                    shaApiUrl = apiServer.loopbackUrl("/repos/ShiQu1218/LiuTL/releases/assets/102").toString(),
                    shaBrowserUrl = shaBrowserUrl,
                    apkSize = apkBytes.size.toLong(),
                ),
            ),
        )

        val updateClient = client()
        val checkResult = updateClient.checkLatestRelease("0.2.5", 205, githubToken = "")
        assertTrue(checkResult is UpdateCheckResult.UpdateAvailable)
        val release = (checkResult as UpdateCheckResult.UpdateAvailable).release
        assertEquals("v0.2.6", release.tagName)
        assertEquals("Bug fixes and improvements", release.releaseNotes)

        val checkRequest = apiServer.takeRequest()
        assertEquals("/repos/ShiQu1218/LiuTL/releases/latest", checkRequest.path)
        assertEquals("application/vnd.github+json", checkRequest.getHeader("Accept"))
        assertEquals(GITHUB_API_VERSION, checkRequest.getHeader("X-GitHub-Api-Version"))
        assertNull(checkRequest.getHeader("Authorization"))

        // Pre-populate a stale APK in cacheDir/updates/ to verify cleanup.
        val cacheDir = temporary.newFolder("cache")
        val staleFile = File(File(cacheDir, APK_UPDATES_CACHE_SUBDIR).apply { mkdirs() }, "LiuTL-v0.2.4.apk")
        staleFile.writeText("old")

        cdnServer.enqueue(MockResponse().setBody("$sha256  LiuTL-v0.2.6.apk\n"))
        cdnServer.enqueue(MockResponse().setBody(Buffer().write(apkBytes)))

        val progressUpdates = mutableListOf<DownloadProgress>()
        val downloaded = updateClient.downloadAndVerifyApk(
            release = release,
            cacheDir = cacheDir,
            expectedPackageName = "tw.luitl.noveltranslator",
            githubToken = "",
            onProgress = { progressUpdates += it },
        )

        assertTrue(downloaded.exists())
        assertEquals("LiuTL-v0.2.6.apk", downloaded.name)
        assertFalse(staleFile.exists())
        assertTrue(progressUpdates.isNotEmpty())
        assertEquals(apkBytes.size.toLong(), progressUpdates.last().bytesRead)

        val shaReq = cdnServer.takeRequest()
        assertEquals("/releases/download/v0.2.6/LiuTL-v0.2.6.apk.sha256", shaReq.path)
        assertNull(shaReq.getHeader("Authorization"))
        val apkReq = cdnServer.takeRequest()
        assertEquals("/releases/download/v0.2.6/LiuTL-v0.2.6.apk", apkReq.path)
        assertNull(apkReq.getHeader("Authorization"))
    }

    @Test
    fun `private authenticated download uses api asset url and strips authorization on 302 redirect`() = runBlocking {
        val token = "github_pat_readonly_test_token"
        val apkBytes = "private-release-signed-apk-bytes".toByteArray()
        val sha256 = sha256Hex(apkBytes)
        val apkApiUrl = apiServer.loopbackUrl("/repos/ShiQu1218/LiuTL/releases/assets/201").toString()
        val shaApiUrl = apiServer.loopbackUrl("/repos/ShiQu1218/LiuTL/releases/assets/202").toString()
        val apkRedirectUrl = cdnServer.loopbackUrl("/signed-blob/LiuTL-v0.2.6.apk?sig=abc").toString()
        val shaRedirectUrl = cdnServer.loopbackUrl("/signed-blob/LiuTL-v0.2.6.apk.sha256?sig=def").toString()

        apiServer.enqueue(
            MockResponse().setBody(
                releaseJson(
                    tagName = "v0.2.6",
                    apkApiUrl = apkApiUrl,
                    apkBrowserUrl = "https://github.com/ShiQu1218/LiuTL/releases/download/v0.2.6/LiuTL-v0.2.6.apk",
                    shaApiUrl = shaApiUrl,
                    shaBrowserUrl = "https://github.com/ShiQu1218/LiuTL/releases/download/v0.2.6/LiuTL-v0.2.6.apk.sha256",
                    apkSize = apkBytes.size.toLong(),
                ),
            ),
        )
        // Authenticated asset API requests return 302 redirects to the separate CDN host/port.
        apiServer.enqueue(MockResponse().setResponseCode(302).addHeader("Location", shaRedirectUrl))
        apiServer.enqueue(MockResponse().setResponseCode(302).addHeader("Location", apkRedirectUrl))

        cdnServer.enqueue(MockResponse().setBody("$sha256  LiuTL-v0.2.6.apk\n"))
        cdnServer.enqueue(MockResponse().setBody(Buffer().write(apkBytes)))

        val updateClient = client()
        val checkResult = updateClient.checkLatestRelease("0.2.5", 205, githubToken = token)
        assertTrue(checkResult is UpdateCheckResult.UpdateAvailable)
        val release = (checkResult as UpdateCheckResult.UpdateAvailable).release

        val downloaded = updateClient.downloadAndVerifyApk(
            release = release,
            cacheDir = temporary.newFolder("private-cache"),
            expectedPackageName = "tw.luitl.noveltranslator",
            githubToken = token,
        )
        assertTrue(downloaded.exists())

        val latestReq = apiServer.takeRequest()
        assertEquals("Bearer $token", latestReq.getHeader("Authorization"))

        val shaApiReq = apiServer.takeRequest()
        assertEquals("/repos/ShiQu1218/LiuTL/releases/assets/202", shaApiReq.path)
        assertEquals("application/octet-stream", shaApiReq.getHeader("Accept"))
        assertEquals("Bearer $token", shaApiReq.getHeader("Authorization"))

        val apkApiReq = apiServer.takeRequest()
        assertEquals("/repos/ShiQu1218/LiuTL/releases/assets/201", apkApiReq.path)
        assertEquals("application/octet-stream", apkApiReq.getHeader("Accept"))
        assertEquals("Bearer $token", apkApiReq.getHeader("Authorization"))

        // Critical security check: redirected requests to the second host must NOT carry Authorization.
        val shaCdnReq = cdnServer.takeRequest()
        assertNull(shaCdnReq.getHeader("Authorization"))
        val apkCdnReq = cdnServer.takeRequest()
        assertNull(apkCdnReq.getHeader("Authorization"))
    }

    @Test
    fun `missing sha256 asset and unsigned apk only fail closed`() = runBlocking {
        // Unsigned APK only
        apiServer.enqueue(
            MockResponse().setBody(
                """
                {
                  "tag_name": "v0.2.6",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {
                      "id": 1,
                      "name": "LiuTL-v0.2.6-unsigned.apk",
                      "url": "${apiServer.loopbackUrl("/assets/1")}",
                      "browser_download_url": "${cdnServer.loopbackUrl("/LiuTL-v0.2.6-unsigned.apk")}",
                      "size": 100
                    },
                    {
                      "id": 2,
                      "name": "LiuTL-v0.2.6-unsigned.apk.sha256",
                      "url": "${apiServer.loopbackUrl("/assets/2")}",
                      "browser_download_url": "${cdnServer.loopbackUrl("/LiuTL-v0.2.6-unsigned.apk.sha256")}",
                      "size": 90
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )
        val unsignedResult = client().checkLatestRelease("0.2.5", 205)
        assertTrue(unsignedResult is UpdateCheckResult.Error)
        assertEquals(UpdateErrorKind.INVALID_RELEASE, (unsignedResult as UpdateCheckResult.Error).kind)

        // Signed APK without matching .sha256
        apiServer.enqueue(
            MockResponse().setBody(
                """
                {
                  "tag_name": "v0.2.6",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {
                      "id": 1,
                      "name": "LiuTL-v0.2.6.apk",
                      "url": "${apiServer.loopbackUrl("/assets/1")}",
                      "browser_download_url": "${cdnServer.loopbackUrl("/LiuTL-v0.2.6.apk")}",
                      "size": 100
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )
        val missingShaResult = client().checkLatestRelease("0.2.5", 205)
        assertTrue(missingShaResult is UpdateCheckResult.Error)
        assertEquals(UpdateErrorKind.INVALID_RELEASE, (missingShaResult as UpdateCheckResult.Error).kind)
    }

    @Test
    fun `malformed sha256 and sha256 mismatch fail closed and delete apk`() = runBlocking {
        val release = sampleRelease()
        val cacheDir = temporary.newFolder("integrity-cache")

        // Malformed .sha256
        cdnServer.enqueue(MockResponse().setBody("not-a-valid-sha256  LiuTL-v0.2.6.apk\n"))
        try {
            client().downloadAndVerifyApk(release, cacheDir, "tw.luitl.noveltranslator")
            fail("Expected UpdateException for malformed sha256")
        } catch (error: UpdateException) {
            assertEquals(UpdateErrorKind.INTEGRITY_FAILURE, error.kind)
        }
        assertTrue(File(cacheDir, APK_UPDATES_CACHE_SUBDIR).listFiles().orEmpty().isEmpty())

        // SHA-256 mismatch
        val wrongHash = "0".repeat(64)
        cdnServer.enqueue(MockResponse().setBody("$wrongHash  LiuTL-v0.2.6.apk\n"))
        cdnServer.enqueue(MockResponse().setBody(Buffer().write("tampered-apk".toByteArray())))
        try {
            client().downloadAndVerifyApk(release, cacheDir, "tw.luitl.noveltranslator")
            fail("Expected UpdateException for sha256 mismatch")
        } catch (error: UpdateException) {
            assertEquals(UpdateErrorKind.INTEGRITY_FAILURE, error.kind)
        }
        assertTrue(File(cacheDir, APK_UPDATES_CACHE_SUBDIR).listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `package name mismatch fails closed and deletes apk`() = runBlocking {
        val apkBytes = "valid-sha-wrong-package".toByteArray()
        val sha256 = sha256Hex(apkBytes)
        val release = sampleRelease()
        val cacheDir = temporary.newFolder("pkg-cache")

        cdnServer.enqueue(MockResponse().setBody("$sha256  LiuTL-v0.2.6.apk\n"))
        cdnServer.enqueue(MockResponse().setBody(Buffer().write(apkBytes)))

        try {
            client(packageName = "com.evil.other").downloadAndVerifyApk(
                release = release,
                cacheDir = cacheDir,
                expectedPackageName = "tw.luitl.noveltranslator",
            )
            fail("Expected UpdateException for package mismatch")
        } catch (error: UpdateException) {
            assertEquals(UpdateErrorKind.PACKAGE_MISMATCH, error.kind)
        }
        assertTrue(File(cacheDir, APK_UPDATES_CACHE_SUBDIR).listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `404 and 401 without token surface private repo guidance and 401 with token surfaces invalid token`() = runBlocking {
        apiServer.enqueue(MockResponse().setResponseCode(404))
        val notFoundNoToken = client().checkLatestRelease("0.2.5", 205, githubToken = "")
        assertTrue(notFoundNoToken is UpdateCheckResult.Error)
        notFoundNoToken as UpdateCheckResult.Error
        assertEquals(UpdateErrorKind.PRIVATE_REPO_OR_UNAUTHENTICATED, notFoundNoToken.kind)
        assertTrue(notFoundNoToken.message.contains("Contents: Read-only"))

        apiServer.enqueue(MockResponse().setResponseCode(401))
        val unauthNoToken = client().checkLatestRelease("0.2.5", 205, githubToken = "")
        assertTrue(unauthNoToken is UpdateCheckResult.Error)
        assertEquals(
            UpdateErrorKind.PRIVATE_REPO_OR_UNAUTHENTICATED,
            (unauthNoToken as UpdateCheckResult.Error).kind,
        )

        apiServer.enqueue(MockResponse().setResponseCode(401))
        val badToken = client().checkLatestRelease("0.2.5", 205, githubToken = "ghp_invalid")
        assertTrue(badToken is UpdateCheckResult.Error)
        assertEquals(UpdateErrorKind.INVALID_TOKEN, (badToken as UpdateCheckResult.Error).kind)
    }

    @Test
    fun `rejects non-https download when loopback override is disabled`() = runBlocking {
        val release = sampleRelease()
        val cacheDir = temporary.newFolder("https-cache")
        val strictClient = client(allowLoopbackHttp = false)

        try {
            strictClient.downloadAndVerifyApk(release, cacheDir, "tw.luitl.noveltranslator")
            fail("Expected non-HTTPS URL to be rejected")
        } catch (error: UpdateException) {
            assertEquals(UpdateErrorKind.NETWORK, error.kind)
            assertNotNull(error.message)
        }
    }

    private fun sampleRelease(): UpdateRelease = UpdateRelease(
        tagName = "v0.2.6",
        version = SemanticVersion(0, 2, 6),
        name = "LiuTL v0.2.6",
        releaseNotes = "Notes",
        htmlUrl = "https://github.com/ShiQu1218/LiuTL/releases/tag/v0.2.6",
        apkAsset = ReleaseAsset(
            id = 1,
            name = "LiuTL-v0.2.6.apk",
            apiUrl = apiServer.loopbackUrl("/repos/ShiQu1218/LiuTL/releases/assets/1").toString(),
            browserDownloadUrl = cdnServer.loopbackUrl("/LiuTL-v0.2.6.apk").toString(),
            size = 128L,
        ),
        sha256Asset = ReleaseAsset(
            id = 2,
            name = "LiuTL-v0.2.6.apk.sha256",
            apiUrl = apiServer.loopbackUrl("/repos/ShiQu1218/LiuTL/releases/assets/2").toString(),
            browserDownloadUrl = cdnServer.loopbackUrl("/LiuTL-v0.2.6.apk.sha256").toString(),
            size = 90L,
        ),
    )

    private fun releaseJson(
        tagName: String,
        body: String = "Release notes",
        draft: Boolean = false,
        prerelease: Boolean = false,
        apkApiUrl: String = apiServer.loopbackUrl("/repos/ShiQu1218/LiuTL/releases/assets/1").toString(),
        apkBrowserUrl: String = cdnServer.loopbackUrl("/LiuTL-$tagName.apk").toString(),
        shaApiUrl: String = apiServer.loopbackUrl("/repos/ShiQu1218/LiuTL/releases/assets/2").toString(),
        shaBrowserUrl: String = cdnServer.loopbackUrl("/LiuTL-$tagName.apk.sha256").toString(),
        apkSize: Long = 1024L,
    ): String = """
        {
          "tag_name": "$tagName",
          "name": "LiuTL $tagName",
          "body": "$body",
          "draft": $draft,
          "prerelease": $prerelease,
          "html_url": "https://github.com/ShiQu1218/LiuTL/releases/tag/$tagName",
          "assets": [
            {
              "id": 1,
              "name": "LiuTL-$tagName.apk",
              "url": "$apkApiUrl",
              "browser_download_url": "$apkBrowserUrl",
              "size": $apkSize
            },
            {
              "id": 2,
              "name": "LiuTL-$tagName.apk.sha256",
              "url": "$shaApiUrl",
              "browser_download_url": "$shaBrowserUrl",
              "size": 90
            }
          ]
        }
    """.trimIndent()

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
