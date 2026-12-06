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

import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.UserHandle
import android.util.Log
import android.widget.Toast
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.widget.MainSwitchPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.android.settingslib.widget.SliderPreference
import org.avium.smartsidebar.util.AppLauncher

/**
 * Settings of the smart sidebar.
 *
 * <p>Uses SettingsLib's {@link CollapsingToolbarBaseActivity} and
 * {@link SettingsBasePreferenceFragment} so the page matches System Settings and FeatureSettings
 * (Material 3 Expressive collapsing header, dynamic colours and grouped cards).
 *
 * <p>The master switch lives in Flyme-FreeForm; everything else is configured here and stored per
 * user in {@link SmartSidebarConfig}.
 */
class SidebarSettingsActivity : CollapsingToolbarBaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.settings_title)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(
                    com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                    SidebarSettingsFragment()
                )
                .commit()
        }
    }

    class SidebarSettingsFragment : SettingsBasePreferenceFragment() {

        private val userId: Int = UserHandle.myUserId()
        private var syncing = false

        private var masterSwitch: MainSwitchPreference? = null
        private var sidePref: ListPreference? = null
        private var triggerDistancePref: SliderPreference? = null
        private var holdDelayPref: SliderPreference? = null
        private var landscapePref: SwitchPreferenceCompat? = null
        private var animationsPref: SwitchPreferenceCompat? = null

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.sidebar_settings, rootKey)

            masterSwitch = findPreference<MainSwitchPreference>(KEY_MASTER_SWITCH)?.apply {
                addOnSwitchChangeListener { _, isChecked ->
                    if (syncing) return@addOnSwitchChangeListener
                    try {
                        SmartSidebarConfig.setEnabled(isChecked)
                    } catch (e: Exception) {
                        Log.w(TAG, "Unable to set smart sidebar master switch", e)
                    }
                    updateDependentEnabled(isChecked)
                }
            }

            sidePref = findPreference<ListPreference>(KEY_SIDE)?.apply {
                setOnPreferenceChangeListener { _, newValue ->
                    val side = (newValue as? String)?.toIntOrNull()
                        ?: SmartSidebarConfig.DEFAULT_SIDE
                    SmartSidebarConfig.setSide(requireContext().contentResolver, userId, side)
                    true
                }
            }

            triggerDistancePref = findPreference<SliderPreference>(KEY_TRIGGER_DISTANCE)?.apply {
                min = SmartSidebarConfig.MIN_TRIGGER_DISTANCE_DP
                max = SmartSidebarConfig.MAX_TRIGGER_DISTANCE_DP
                setShowSliderValue(true)
                setTickVisible(false)
                updatesContinuously = true
                setHapticFeedbackMode(SliderPreference.HAPTIC_FEEDBACK_MODE_ON_ENDS)
                setOnPreferenceChangeListener { _, newValue ->
                    SmartSidebarConfig.setTriggerDistanceDp(
                        requireContext().contentResolver, userId, newValue as Int
                    )
                    true
                }
            }

            holdDelayPref = findPreference<SliderPreference>(KEY_HOLD_DELAY)?.apply {
                min = SmartSidebarConfig.MIN_HOLD_DELAY_MS
                max = SmartSidebarConfig.MAX_HOLD_DELAY_MS
                setShowSliderValue(true)
                setTickVisible(false)
                updatesContinuously = true
                setHapticFeedbackMode(SliderPreference.HAPTIC_FEEDBACK_MODE_ON_ENDS)
                setOnPreferenceChangeListener { _, newValue ->
                    SmartSidebarConfig.setHoldDelayMs(
                        requireContext().contentResolver, userId, newValue as Int
                    )
                    true
                }
            }

            landscapePref = findPreference<SwitchPreferenceCompat>(KEY_LANDSCAPE)?.apply {
                setOnPreferenceChangeListener { _, newValue ->
                    SmartSidebarConfig.setLandscapeEnabled(
                        requireContext().contentResolver, userId, newValue as Boolean
                    )
                    true
                }
            }

            animationsPref = findPreference<SwitchPreferenceCompat>(KEY_ANIMATIONS)?.apply {
                setOnPreferenceChangeListener { _, newValue ->
                    SmartSidebarConfig.setAnimationsEnabled(
                        requireContext().contentResolver, userId, newValue as Boolean
                    )
                    true
                }
            }

            findPreference<Preference>(KEY_MANAGE_APPS)?.setOnPreferenceClickListener {
                startActivity(AppPickerActivity.intentFor(requireContext(), false))
                true
            }

            findPreference<Preference>(KEY_BLACKLIST)?.setOnPreferenceClickListener {
                startActivity(AppPickerActivity.intentFor(requireContext(), true))
                true
            }

            findPreference<Preference>(KEY_TEST_MINI_WINDOW)?.setOnPreferenceClickListener {
                testMiniWindow()
                true
            }

            syncPreferences()
        }

        override fun onResume() {
            super.onResume()
            syncPreferences()
        }

        private fun syncPreferences() {
            val cr = requireContext().contentResolver
            val enabled = SmartSidebarConfig.isEnabled()
            syncing = true
            try {
                masterSwitch?.isChecked = enabled
            } finally {
                syncing = false
            }
            updateDependentEnabled(enabled)

            sidePref?.value = SmartSidebarConfig.getSide(cr, userId).toString()

            val triggerDp = SmartSidebarConfig.getTriggerDistanceDp(cr, userId)
            triggerDistancePref?.value = triggerDp.coerceIn(
                SmartSidebarConfig.MIN_TRIGGER_DISTANCE_DP,
                SmartSidebarConfig.MAX_TRIGGER_DISTANCE_DP
            )

            val holdMs = SmartSidebarConfig.getHoldDelayMs(cr, userId)
            holdDelayPref?.value = holdMs.coerceIn(
                SmartSidebarConfig.MIN_HOLD_DELAY_MS,
                SmartSidebarConfig.MAX_HOLD_DELAY_MS
            )

            landscapePref?.isChecked = SmartSidebarConfig.isLandscapeEnabled(cr, userId)
            animationsPref?.isChecked = SmartSidebarConfig.isAnimationsEnabled(cr, userId)
        }

        private fun updateDependentEnabled(enabled: Boolean) {
            sidePref?.isEnabled = enabled
            triggerDistancePref?.isEnabled = enabled
            holdDelayPref?.isEnabled = enabled
            landscapePref?.isEnabled = enabled
            animationsPref?.isEnabled = enabled
        }

        private fun testMiniWindow() {
            val context = requireContext()
            val launcherApps = context.getSystemService(LauncherApps::class.java)
            val info = try {
                launcherApps.getActivityList("com.android.settings", UserHandle.of(userId))
                    .firstOrNull()
            } catch (e: Exception) {
                null
            }
            if (info == null || !AppLauncher.launchFloating(
                    context, info.componentName, null, userId
                )
            ) {
                Toast.makeText(context, R.string.launch_failed, Toast.LENGTH_SHORT).show()
            }
        }

        companion object {
            private const val TAG = "SidebarSettings"
            private const val KEY_MASTER_SWITCH = "master_switch"
            private const val KEY_SIDE = "side"
            private const val KEY_TRIGGER_DISTANCE = "trigger_distance"
            private const val KEY_HOLD_DELAY = "hold_delay"
            private const val KEY_LANDSCAPE = "landscape"
            private const val KEY_ANIMATIONS = "animations"
            private const val KEY_MANAGE_APPS = "manage_apps"
            private const val KEY_BLACKLIST = "blacklist"
            private const val KEY_TEST_MINI_WINDOW = "test_mini_window"
        }
    }
}
