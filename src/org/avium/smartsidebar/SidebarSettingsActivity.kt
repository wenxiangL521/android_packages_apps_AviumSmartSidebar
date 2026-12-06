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

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.avium.smartsidebar.ui.settings.SidebarSettingsScreen
import org.avium.smartsidebar.ui.settings.SidebarSettingsTheme

/**
 * Material 3 Expressive Compose settings screen for Smart Multi-Window,
 * matching AviumSystemUIEX, FeatureSettings, AviumUseful, and AviumPermission.
 */
class SidebarSettingsActivity : ComponentActivity() {

    private var refreshTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SidebarSettingsTheme {
                SidebarSettingsScreen(
                    refreshTick = refreshTick,
                    onBack = { finish() },
                    onOpenManageApps = {
                        startActivity(AppPickerActivity.intentFor(this, blacklist = false))
                    },
                    onOpenBlacklist = {
                        startActivity(AppPickerActivity.intentFor(this, blacklist = true))
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshTick++
    }
}
