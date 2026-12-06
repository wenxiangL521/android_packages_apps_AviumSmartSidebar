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

package org.avium.smartsidebar

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.UserHandle
import org.avium.appselector.AppSelectionBehavior
import org.avium.appselector.AppSelectorConfig
import org.avium.appselector.AppSelectorRepository
import org.avium.appselector.AppSelectorStyle
import org.avium.appselector.BaseAppSelectorActivity
import org.avium.smartsidebar.util.SidebarApps

/**
 * Material 3 Expressive Compose app selector for both:
 * - Pinned sidebar apps (multi-select with reorder + Main/Clone/Private profile tabs)
 * - Floating window blacklist (package-level multi-select)
 */
class AppPickerActivity : BaseAppSelectorActivity() {

    private val userId: Int = UserHandle.myUserId()

    private val blacklistMode: Boolean
        get() = intent.getBooleanExtra(EXTRA_BLACKLIST, false)

    // Preserves exact component/activity#userId entries when round-tripping through selector keys.
    private val keyToExistingEntry = HashMap<String, String>()

    override fun provideSelectorConfig(): AppSelectorConfig = if (blacklistMode) {
        AppSelectorConfig(
            title = getString(R.string.blacklist_title),
            style = AppSelectorStyle.FULLSCREEN,
            behavior = AppSelectionBehavior.MultiSelect(
                maxCount = null,
                allowReorder = false,
                matchByPackageName = true,
            ),
            showPackageName = true,
            selectedBadgeFormatter = { count, _ ->
                if (count > 0) getString(R.string.blacklist_count_badge, count) else null
            },
        )
    } else {
        AppSelectorConfig(
            title = getString(R.string.manage_apps_title),
            style = AppSelectorStyle.FULLSCREEN,
            behavior = AppSelectionBehavior.MultiSelect(
                maxCount = SidebarApps.MAX_RESIDENT_APPS,
                allowReorder = true,
                matchByPackageName = false,
            ),
            showPackageName = true,
            limitExceededMessage = { max -> getString(R.string.sidebar_limit_reached, max) },
            selectedBadgeFormatter = { count, max ->
                if (max != null) getString(R.string.selected_count_badge, count, max) else null
            },
        )
    }

    override fun loadInitialSelection(): List<String> {
        val cr = contentResolver
        if (blacklistMode) {
            return SmartSidebarConfig.getBlacklist(cr, userId)
        }
        keyToExistingEntry.clear()
        val entries = SmartSidebarConfig.getApps(cr, userId)
        val keys = ArrayList<String>(entries.size)
        for (entry in entries) {
            val compStr = SmartSidebarConfig.appEntryComponent(entry)
            val comp = ComponentName.unflattenFromString(compStr)
            val pkg = comp?.packageName ?: compStr.substringBefore('/')
            if (pkg.isBlank()) continue
            val rawUid = SmartSidebarConfig.appEntryUserId(entry)
            val entryUser = UserHandle.of(if (rawUid >= 0) rawUid else userId)
            val selectorKey = AppSelectorRepository.key(this, pkg, entryUser)
            if (!keyToExistingEntry.containsKey(selectorKey)) {
                keyToExistingEntry[selectorKey] = entry
                keys.add(selectorKey)
            }
        }
        return keys
    }

    override fun onSelectionChanged(selectedKeys: List<String>) {
        val cr = contentResolver
        if (blacklistMode) {
            val packages = selectedKeys.map { it.substringAfter(':') }.distinct()
            SmartSidebarConfig.setBlacklist(cr, userId, packages)
            return
        }
        val launcherApps = getSystemService(LauncherApps::class.java)
        val entries = ArrayList<String>(selectedKeys.size)
        for (key in selectedKeys) {
            val cached = keyToExistingEntry[key]
            if (cached != null) {
                entries.add(cached)
                continue
            }
            val pkg = key.substringAfter(':')
            val targetUser = AppSelectorRepository.resolveUser(this, key) ?: UserHandle.of(userId)
            val activityInfo = try {
                launcherApps.getActivityList(pkg, targetUser).firstOrNull()
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalStateException) {
                null
            }
            if (activityInfo != null) {
                val entry = SmartSidebarConfig.makeAppEntry(
                    activityInfo.componentName.flattenToString(),
                    targetUser.identifier,
                )
                keyToExistingEntry[key] = entry
                entries.add(entry)
            }
        }
        SmartSidebarConfig.setApps(cr, userId, entries)
    }

    companion object {
        private const val EXTRA_BLACKLIST = "blacklist"

        fun intentFor(context: Context, blacklist: Boolean): Intent {
            return Intent(context, AppPickerActivity::class.java).apply {
                putExtra(EXTRA_BLACKLIST, blacklist)
            }
        }
    }
}
