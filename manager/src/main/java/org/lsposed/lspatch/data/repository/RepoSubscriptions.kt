package org.lsposed.lspatch.data.repository

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent store for Xposed module repository favorites, version subscriptions,
 * and per-app new-module subscriptions (adapted from XPatch's repo subscription model).
 */
class RepoSubscriptions private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _favorites = MutableStateFlow(loadSet(KEY_FAVORITES))
    val favorites: StateFlow<Set<String>> = _favorites.asStateFlow()

    private val _versionSubscriptions = MutableStateFlow(loadSet(KEY_VERSION_SUBS))
    val versionSubscriptions: StateFlow<Set<String>> = _versionSubscriptions.asStateFlow()

    private val _appSubscriptions = MutableStateFlow(loadSet(KEY_APP_SUBS))
    val appSubscriptions: StateFlow<Set<String>> = _appSubscriptions.asStateFlow()

    private fun loadSet(key: String): Set<String> =
        prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()

    private fun saveSet(key: String, values: Set<String>) {
        prefs.edit().putStringSet(key, HashSet(values)).apply()
    }

    fun isFavorite(pkg: String): Boolean = _favorites.value.contains(pkg)

    fun toggleFavorite(pkg: String): Boolean {
        val next = _favorites.value.toMutableSet()
        val added = if (next.contains(pkg)) {
            next.remove(pkg)
            false
        } else {
            next.add(pkg)
            true
        }
        _favorites.value = next
        saveSet(KEY_FAVORITES, next)
        return added
    }

    fun isVersionSubscribed(pkg: String): Boolean = _versionSubscriptions.value.contains(pkg)

    fun toggleVersionSubscription(pkg: String): Boolean {
        val next = _versionSubscriptions.value.toMutableSet()
        val added = if (next.contains(pkg)) {
            next.remove(pkg)
            false
        } else {
            next.add(pkg)
            true
        }
        _versionSubscriptions.value = next
        saveSet(KEY_VERSION_SUBS, next)
        return added
    }

    fun isAppSubscribed(targetPkg: String): Boolean = _appSubscriptions.value.contains(targetPkg)

    fun toggleAppSubscription(targetPkg: String): Boolean {
        val next = _appSubscriptions.value.toMutableSet()
        val added = if (next.contains(targetPkg)) {
            next.remove(targetPkg)
            false
        } else {
            next.add(targetPkg)
            true
        }
        _appSubscriptions.value = next
        saveSet(KEY_APP_SUBS, next)
        return added
    }

    fun markVersionSeen(pkg: String, versionName: String) {
        prefs.edit().putString(KEY_LAST_VER_PREFIX + pkg, versionName).apply()
    }

    fun hasUnseenVersion(pkg: String, latestVersionName: String?): Boolean {
        if (latestVersionName.isNullOrBlank()) return false
        if (!isVersionSubscribed(pkg)) return false
        val seen = prefs.getString(KEY_LAST_VER_PREFIX + pkg, null)
        return seen != null && seen != latestVersionName
    }

    companion object {
        private const val PREFS_NAME = "lspatch_repo_subscriptions"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_VERSION_SUBS = "version_subs"
        private const val KEY_APP_SUBS = "app_subs"
        private const val KEY_LAST_VER_PREFIX = "last_ver_"

        @Volatile
        private var instance: RepoSubscriptions? = null

        fun getInstance(context: Context): RepoSubscriptions =
            instance ?: synchronized(this) {
                instance ?: RepoSubscriptions(context).also { instance = it }
            }
    }
}
