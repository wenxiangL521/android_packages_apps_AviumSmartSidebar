/*
 * Copyright (C) 2026 The AviumUI Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.avium.smartsidebar.util

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.UserInfo
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import org.avium.smartsidebar.R
import org.avium.smartsidebar.SmartSidebarConfig
import java.util.Locale

/**
 * Shared application / multi-profile repository used by both the side panel and the app picker.
 *
 * <p>Panel resolution rules:
 * <ul>
 *   <li>The configured list wins when it is not empty, in the configured order.</li>
 *   <li>Otherwise: recent packages first (pushed by SystemUI), then the rest alphabetically.</li>
 *   <li>The package currently in the foreground is hidden, as are blacklisted packages and the
 *       sidebar app itself.</li>
 * </ul>
 */
object SidebarApps {

    private const val TAG = "SmartSidebar"

    /** Maximum number of entries displayed in the default auto-populated side panel. */
    const val MAX_ENTRIES = 15

    /** Maximum number of user-pinned resident apps in the side panel (matches OpenHarmony). */
    const val MAX_RESIDENT_APPS = 15

    /** Maximum number of recent apps shown at the top of the side panel. */
    const val MAX_SIDEBAR_RECENTS = 3

    /** Maximum number of recent apps shown at the top of the All Apps library. */
    const val MAX_LIBRARY_RECENTS = 8

    data class SidebarSections(
        val recents: List<App>,
        val residents: List<App>,
        val savedEntries: List<String>
    )

    data class LibrarySections(
        val recents: List<App>,
        val allApps: List<App>
    )

    private data class CachedInstalledApp(
        val key: String,
        val component: ComponentName,
        val packageName: String,
        val label: CharSequence,
        val decoratedLabel: CharSequence,
        val icon: Drawable,
        val userHandle: UserHandle
    ) {
        val userId: Int get() = userHandle.getIdentifier()
        private fun freshIcon(): Drawable = icon.constantState?.newDrawable()?.mutate() ?: icon
        fun toSidebarApp(): App = App(component, packageName, label, freshIcon(), userHandle)
        fun toLibraryApp(): App = App(component, packageName, decoratedLabel, freshIcon(), userHandle)
    }

    private val cacheLock = Any()
    private var cachedUserId: Int = -1
    private var cachedLocaleTag: String = ""
    private var cachedUiMode: Int = -1
    private var cachedByKey: LinkedHashMap<String, CachedInstalledApp>? = null

    /** Clears the in-memory installed-apps and icon cache (call on package changes). */
    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedByKey = null
            cachedUserId = -1
        }
    }

    private fun getCachedInstalled(
        context: Context,
        userId: Int
    ): LinkedHashMap<String, CachedInstalledApp> {
        val localeTag = Locale.getDefault().toLanguageTag()
        val uiMode = context.resources.configuration.uiMode
        synchronized(cacheLock) {
            val existing = cachedByKey
            if (existing != null &&
                cachedUserId == userId &&
                cachedLocaleTag == localeTag &&
                cachedUiMode == uiMode
            ) {
                return existing
            }
        }

        val raw = loadAllInstalled(context, userId)
        val userInfoCache = HashMap<Int, UserInfo?>()
        val built = LinkedHashMap<String, CachedInstalledApp>(raw.size)
        for ((key, info) in raw) {
            val icon = try {
                info.getBadgedIcon(0)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to resolve icon for ${info.componentName}", e)
                continue
            }
            built[key] = CachedInstalledApp(
                key = key,
                component = info.componentName,
                packageName = info.applicationInfo.packageName,
                label = info.label,
                decoratedLabel = decoratedLabel(context, info, userId, userInfoCache),
                icon = icon,
                userHandle = info.user
            )
        }

        synchronized(cacheLock) {
            cachedByKey = built
            cachedUserId = userId
            cachedLocaleTag = localeTag
            cachedUiMode = uiMode
        }
        return built
    }

    data class App(
        val component: ComponentName,
        val packageName: String,
        val label: CharSequence,
        val icon: Drawable,
        /** Profile the app lives in: clone profiles have their own user. */
        val userHandle: UserHandle
    ) {
        val userId: Int get() = userHandle.getIdentifier()
    }

    fun entryKey(userId: Int, packageName: String): String = "$userId/$packageName"

    /**
     * Loads all launchable applications across the current user and its enabled profiles, keyed by
     * {@link #entryKey(int, String)}. Excludes the sidebar app itself and non-cloned system apps
     * inside a clone profile.
     */
    fun loadAllInstalled(
        context: Context,
        userId: Int
    ): LinkedHashMap<String, LauncherActivityInfo> {
        val byKey = LinkedHashMap<String, LauncherActivityInfo>()
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return byKey
        val userManager = context.getSystemService(UserManager::class.java)
        val userInfoCache = HashMap<Int, UserInfo?>()
        val ownPackage = context.packageName
        val user = UserHandle.of(userId)

        for (profile in profiles(userManager, user)) {
            val profileId = profile.getIdentifier()
            val cloneProfile = getUserInfo(userManager, profileId, userInfoCache)?.isCloneProfile
                ?: false
            try {
                for (info in launcherApps.getActivityList(null, profile)) {
                    val packageName = info.applicationInfo.packageName
                    if (packageName == ownPackage) continue
                    // A clone profile also holds every system app, but only user-installed or
                    // allowlisted apps are actually cloned (mirrors Settings AppUtils).
                    if (cloneProfile && !isCloneable(context, info)) continue
                    byKey.putIfAbsent(entryKey(profileId, packageName), info)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to list activities for user $profileId", e)
            }
        }
        return byKey
    }

    fun load(
        context: Context,
        userId: Int,
        foregroundPackage: String?,
        recentPackages: List<String>
    ): List<App> {
        val byKey = loadAllInstalled(context, userId)
        if (byKey.isEmpty()) {
            return emptyList()
        }

        val blacklist = SmartSidebarConfig.getBlacklist(context.contentResolver, userId).toSet()
        val configured = SmartSidebarConfig.getApps(context.contentResolver, userId)

        val ordered = ArrayList<LauncherActivityInfo>()
        if (configured.isNotEmpty()) {
            for (entry in configured) {
                val packageName = SmartSidebarConfig.appEntryComponent(entry).substringBefore('/')
                val entryUser = SmartSidebarConfig.appEntryUserId(entry)
                val info = if (entryUser < 0) {
                    byKey[entryKey(userId, packageName)]
                } else {
                    byKey[entryKey(entryUser, packageName)] ?: byKey[entryKey(userId, packageName)]
                }
                info?.let { ordered.add(it) }
            }
        } else {
            for (packageName in recentPackages) {
                byKey[entryKey(userId, packageName)]?.let { ordered.add(it) }
            }
            byKey.values
                .filter { info ->
                    ordered.none {
                        it.applicationInfo.packageName == info.applicationInfo.packageName &&
                            it.user == info.user
                    }
                }
                .sortedBy { it.label.toString().lowercase() }
                .forEach { ordered.add(it) }
        }

        val filtered = ordered.asSequence()
            .filter { info ->
                val packageName = info.applicationInfo.packageName
                !(packageName == foregroundPackage && info.user.getIdentifier() == userId) &&
                    packageName !in blacklist
            }
            .distinctBy { entryKey(it.user.getIdentifier(), it.applicationInfo.packageName) }

        val limited = if (configured.isNotEmpty()) filtered else filtered.take(MAX_ENTRIES)
        return limited
            .mapNotNull { info -> toApp(info) }
            .toList()
    }

    /**
     * Loads the sidebar resident apps (user-configured list up to [MAX_RESIDENT_APPS], or default
     * auto-populated apps when no custom list has been saved). Recent apps remain in the expanded
     * app library via [loadLibrarySections].
     */
    fun loadSidebarSections(
        context: Context,
        userId: Int,
        foregroundPackage: String?,
        recentPackages: List<String>
    ): SidebarSections {
        val byKey = getCachedInstalled(context, userId)
        val savedEntries = SmartSidebarConfig.getApps(context.contentResolver, userId)
        if (byKey.isEmpty()) {
            return SidebarSections(emptyList(), emptyList(), savedEntries)
        }

        val blacklist = SmartSidebarConfig.getBlacklist(context.contentResolver, userId).toSet()
        fun isEligible(item: CachedInstalledApp): Boolean {
            return !(item.packageName == foregroundPackage && item.userId == userId) &&
                item.packageName !in blacklist
        }

        val residentItems = ArrayList<CachedInstalledApp>()
        val residentKeys = HashSet<String>()
        if (savedEntries.isNotEmpty()) {
            for (entry in savedEntries) {
                val pkg = SmartSidebarConfig.appEntryComponent(entry).substringBefore('/')
                val entryUser = SmartSidebarConfig.appEntryUserId(entry)
                val item = if (entryUser < 0) {
                    byKey[entryKey(userId, pkg)]
                } else {
                    byKey[entryKey(entryUser, pkg)] ?: byKey[entryKey(userId, pkg)]
                }
                if (item != null && isEligible(item) && residentKeys.add(item.key)) {
                    residentItems.add(item)
                }
            }
        } else {
            for (pkg in recentPackages) {
                val item = byKey[entryKey(userId, pkg)] ?: continue
                if (isEligible(item) && residentItems.size < MAX_ENTRIES && residentKeys.add(item.key)) {
                    residentItems.add(item)
                }
            }
            byKey.values.asSequence()
                .filter { item -> isEligible(item) && item.key !in residentKeys }
                .sortedBy { it.label.toString().lowercase() }
                .take((MAX_ENTRIES - residentItems.size).coerceAtLeast(0))
                .forEach { item ->
                    if (residentKeys.add(item.key)) {
                        residentItems.add(item)
                    }
                }
        }

        val residents = residentItems.take(MAX_RESIDENT_APPS).map { it.toSidebarApp() }
        return SidebarSections(emptyList(), residents, savedEntries)
    }

    /**
     * Loads all launchable apps eligible for the expanded app library, plus up to
     * [MAX_LIBRARY_RECENTS] recent apps, excluding the sidebar app itself, blacklisted packages,
     * and the foreground app of the current user.
     */
    fun loadLibrarySections(
        context: Context,
        userId: Int,
        foregroundPackage: String?,
        recentPackages: List<String>
    ): LibrarySections {
        val byKey = getCachedInstalled(context, userId)
        if (byKey.isEmpty()) {
            return LibrarySections(emptyList(), emptyList())
        }
        val blacklist = SmartSidebarConfig.getBlacklist(context.contentResolver, userId).toSet()

        fun isEligible(item: CachedInstalledApp): Boolean {
            return !(item.packageName == foregroundPackage && item.userId == userId) &&
                item.packageName !in blacklist
        }

        val recents = ArrayList<App>()
        val seenRecent = HashSet<String>()
        for (pkg in recentPackages) {
            if (recents.size >= MAX_LIBRARY_RECENTS) break
            val item = byKey[entryKey(userId, pkg)] ?: continue
            if (isEligible(item) && seenRecent.add(item.key)) {
                recents.add(item.toLibraryApp())
            }
        }

        val allApps = byKey.values.asSequence()
            .filter { isEligible(it) }
            .map { it.toLibraryApp() }
            .sortedBy { it.label.toString().lowercase() }
            .toList()

        return LibrarySections(recents, allApps)
    }

    /** Cloned or secondary profile applications get a suffix so they can be told apart. */
    fun decoratedLabel(
        context: Context,
        info: LauncherActivityInfo,
        currentUserId: Int,
        userInfoCache: MutableMap<Int, UserInfo?> = HashMap()
    ): CharSequence {
        val entryUserId = info.user.getIdentifier()
        if (entryUserId == currentUserId) return info.label
        val userManager = context.getSystemService(UserManager::class.java)
        val userInfo = getUserInfo(userManager, entryUserId, userInfoCache)
        val marker = if (userInfo != null && userInfo.isCloneProfile) {
            context.getString(R.string.profile_clone)
        } else {
            userInfo?.name ?: entryUserId.toString()
        }
        return "${info.label} · $marker"
    }

    private fun getUserInfo(
        userManager: UserManager?,
        userId: Int,
        cache: MutableMap<Int, UserInfo?>
    ): UserInfo? {
        if (cache.containsKey(userId)) return cache[userId]
        val info = try {
            userManager?.getUserInfo(userId)
        } catch (e: Exception) {
            null
        }
        cache[userId] = info
        return info
    }

    /**
     * Mirrors the rule Settings uses for its cloned apps page: a system app is only cloneable when
     * it is listed in config_cloneableApps, everything else that a user installed is.
     */
    private fun isCloneable(context: Context, info: LauncherActivityInfo): Boolean {
        val appInfo = info.applicationInfo ?: return true
        if (!appInfo.isSystemApp && !appInfo.isResourceOverlay) {
            return true
        }
        return try {
            context.resources.getStringArray(com.android.internal.R.array.cloneable_apps)
                ?.contains(appInfo.packageName) == true
        } catch (e: Exception) {
            false
        }
    }

    /** Enabled profiles, always including the current user. */
    private fun profiles(userManager: UserManager?, current: UserHandle): List<UserHandle> {
        val result = ArrayList<UserHandle>()
        result.add(current)
        try {
            userManager?.getEnabledProfiles()?.forEach { profile ->
                if (profile.getIdentifier() != current.getIdentifier()) {
                    result.add(profile)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to list profiles", e)
        }
        return result
    }

    private fun toApp(info: LauncherActivityInfo, label: CharSequence = info.label): App? {
        return try {
            App(
                component = info.componentName,
                packageName = info.applicationInfo.packageName,
                label = label,
                icon = info.getBadgedIcon(0),
                userHandle = info.user
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to resolve icon for ${info.componentName}", e)
            null
        }
    }
}
