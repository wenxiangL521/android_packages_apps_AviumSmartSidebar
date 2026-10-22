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
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import org.avium.smartsidebar.SmartSidebarConfig

/**
 * Resolves the list of applications shown in the panel.
 *
 * <p>Rules:
 * * The configured list wins when it is not empty, in the configured order.
 * * Otherwise: recent packages first (pushed by SystemUI), then the rest alphabetically.
 * * The package currently in the foreground is always hidden, as are blacklisted packages and
 *   the sidebar itself.
 */
object SidebarApps {

    private const val TAG = "SmartSidebar"
    private const val MAX_ENTRIES = 12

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

    fun load(
        context: Context,
        userId: Int,
        foregroundPackage: String?,
        recentPackages: List<String>
    ): List<App> {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return emptyList()
        val user = UserHandle.of(userId)

        // Every profile is listed, so that applications cloned into a separate profile show up
        // next to the ones of the current user.
        val byKey = LinkedHashMap<String, LauncherActivityInfo>()
        for (profile in profiles(context, user)) {
            val cloneProfile = isCloneProfile(context, profile)
            try {
                for (info in launcherApps.getActivityList(null, profile)) {
                    // A clone profile also holds every system app, but only user installed apps
                    // are actually cloned, see AppUtils#getCloneableAppList in Settings.
                    if (cloneProfile && !isCloneable(context, info)) {
                        continue
                    }
                    // First activity wins: it is the one LauncherApps reports as the main entry.
                    byKey.putIfAbsent(key(profile.getIdentifier(), info.applicationInfo.packageName),
                        info)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to list activities for user ${profile.getIdentifier()}", e)
            }
        }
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
                    byKey[key(userId, packageName)]
                } else {
                    byKey[key(entryUser, packageName)] ?: byKey[key(userId, packageName)]
                }
                info?.let { ordered.add(it) }
            }
        } else {
            for (packageName in recentPackages) {
                byKey[key(userId, packageName)]?.let { ordered.add(it) }
            }
            byKey.values
                .filter { info -> ordered.none {
                    it.applicationInfo.packageName == info.applicationInfo.packageName &&
                        it.user == info.user
                } }
                .sortedBy { it.label.toString().lowercase() }
                .forEach { ordered.add(it) }
        }

        val ownPackage = context.packageName
        return ordered.asSequence()
            .filter { info ->
                val packageName = info.applicationInfo.packageName
                packageName != ownPackage &&
                    !(packageName == foregroundPackage && info.user.getIdentifier() == userId) &&
                    packageName !in blacklist
            }
            .distinctBy { key(it.user.getIdentifier(), it.applicationInfo.packageName) }
            .take(MAX_ENTRIES)
            .mapNotNull { info -> toApp(context, info) }
            .toList()
    }

    private fun key(userId: Int, packageName: String): String = "$userId/$packageName"

    private fun isCloneProfile(context: Context, user: UserHandle): Boolean {
        return try {
            context.getSystemService(UserManager::class.java)
                ?.getUserInfo(user.getIdentifier())?.isCloneProfile ?: false
        } catch (e: Exception) {
            false
        }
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
    private fun profiles(context: Context, current: UserHandle): List<UserHandle> {
        val userManager = context.getSystemService(UserManager::class.java)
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

    private fun toApp(context: Context, info: LauncherActivityInfo): App? {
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

    /** Label of a user, used by the settings screen. */
    fun userLabel(context: Context, userId: Int): String {
        val um = context.getSystemService(UserManager::class.java)
        val user = um?.getUserInfo(userId)
        return user?.name ?: userId.toString()
    }
}
