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

    /** Maximum number of entries displayed in the side panel at once. */
    const val MAX_ENTRIES = 12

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

        return ordered.asSequence()
            .filter { info ->
                val packageName = info.applicationInfo.packageName
                !(packageName == foregroundPackage && info.user.getIdentifier() == userId) &&
                    packageName !in blacklist
            }
            .distinctBy { entryKey(it.user.getIdentifier(), it.applicationInfo.packageName) }
            .take(MAX_ENTRIES)
            .mapNotNull { info -> toApp(info) }
            .toList()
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

    private fun toApp(info: LauncherActivityInfo): App? {
        return try {
            App(
                component = info.componentName,
                packageName = info.applicationInfo.packageName,
                label = info.label,
                icon = info.getBadgedIcon(0),
                userHandle = info.user
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to resolve icon for ${info.componentName}", e)
            null
        }
    }
}
