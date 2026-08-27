package tw.luitl.noveltranslator.web

import androidx.annotation.MainThread
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature

const val PRIVATE_PROFILE_PREFIX = "novel-private-"

object PrivateBrowsingProfile {
    fun isSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    @MainThread
    fun prepare(profileName: String): Boolean {
        if (!isSupported() || !profileName.startsWith(PRIVATE_PROFILE_PREFIX)) return false
        return runCatching {
            ProfileStore.getInstance().getOrCreateProfile(profileName)
            true
        }.getOrDefault(false)
    }

    @MainThread
    fun clearStaleProfiles() {
        if (!isSupported()) return
        runCatching {
            val store = ProfileStore.getInstance()
            store.allProfileNames
                .filter { it.startsWith(PRIVATE_PROFILE_PREFIX) }
                .forEach(store::deleteProfile)
        }
    }

    @MainThread
    fun clearProfile(profileName: String, onComplete: () -> Unit = {}) {
        if (!isSupported() || !profileName.startsWith(PRIVATE_PROFILE_PREFIX)) {
            onComplete()
            return
        }
        val store = runCatching { ProfileStore.getInstance() }.getOrNull()
        val profile = runCatching { store?.getProfile(profileName) }.getOrNull()
        if (store == null || profile == null) {
            onComplete()
            return
        }

        fun deleteProfile() {
            runCatching { store.deleteProfile(profileName) }
            onComplete()
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            runCatching {
                WebStorageCompat.deleteBrowsingData(profile.webStorage, ::deleteProfile)
            }.onFailure {
                deleteProfile()
            }
        } else {
            runCatching {
                profile.cookieManager.removeAllCookies {
                    runCatching { profile.webStorage.deleteAllData() }
                    runCatching { profile.geolocationPermissions.clearAll() }
                    deleteProfile()
                }
            }.onFailure {
                deleteProfile()
            }
        }
    }
}
