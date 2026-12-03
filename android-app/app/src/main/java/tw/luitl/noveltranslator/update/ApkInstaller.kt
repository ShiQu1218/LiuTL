package tw.luitl.noveltranslator.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

sealed class InstallLaunchResult {
    data object Launched : InstallLaunchResult()
    data class PermissionRequired(val settingsIntent: Intent) : InstallLaunchResult()
}

interface ApkInstallLauncher {
    fun canRequestPackageInstalls(): Boolean
    fun createInstallIntent(apkFile: File): Intent
    fun createUnknownAppSourcesIntent(): Intent
    fun launchInstall(apkFile: File): InstallLaunchResult
}

class AndroidApkPackageVerifier(
    private val context: Context,
) : ApkPackageVerifier {
    override fun readArchivePackageName(apkFile: File): String? {
        val packageManager = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
        }
        return info?.packageName
    }
}

class AndroidApkInstallLauncher(
    private val context: Context,
) : ApkInstallLauncher {
    private val appContext = context.applicationContext

    override fun canRequestPackageInstalls(): Boolean =
        appContext.packageManager.canRequestPackageInstalls()

    override fun createUnknownAppSourcesIntent(): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        )

    override fun createInstallIntent(apkFile: File): Intent {
        val contentUri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.files",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    override fun launchInstall(apkFile: File): InstallLaunchResult {
        if (!canRequestPackageInstalls()) {
            return InstallLaunchResult.PermissionRequired(createUnknownAppSourcesIntent())
        }
        appContext.startActivity(createInstallIntent(apkFile))
        return InstallLaunchResult.Launched
    }

    private companion object {
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
