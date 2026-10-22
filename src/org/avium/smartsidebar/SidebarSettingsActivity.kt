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

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.UserHandle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.avium.smartsidebar.util.AppLauncher

/**
 * Settings of the smart sidebar.
 *
 * <p>The master switch lives in the System UI settings (AviumSystemUIEX); everything else is
 * configured here and stored per user in {@link SmartSidebarConfig}.
 */
class SidebarSettingsActivity : Activity() {

    private val userId: Int = UserHandle.myUserId()
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.settings_title)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply { addView(content) }
        setContentView(scroll)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        buildUi()
    }

    private fun buildUi() {
        content.removeAllViews()
        if (!SmartSidebarConfig.isEnabled()) {
            content.addView(hint(getString(R.string.master_switch_off)))
        }

        content.addView(sectionHeader(getString(R.string.section_panel)))

        content.addView(row(
            title = getString(R.string.side_title),
            summary = sideLabel(SmartSidebarConfig.getSide(contentResolver, userId))
        ) { showSideDialog() })

        content.addView(slider(
            title = getString(R.string.trigger_distance_title),
            summary = getString(R.string.trigger_distance_summary),
            min = SmartSidebarConfig.MIN_TRIGGER_DISTANCE_DP,
            max = SmartSidebarConfig.MAX_TRIGGER_DISTANCE_DP,
            value = SmartSidebarConfig.getTriggerDistanceDp(contentResolver, userId),
            formatter = { getString(R.string.value_dp, it) }
        ) { SmartSidebarConfig.setTriggerDistanceDp(contentResolver, userId, it) })

        content.addView(slider(
            title = getString(R.string.hold_delay_title),
            summary = getString(R.string.hold_delay_summary),
            min = SmartSidebarConfig.MIN_HOLD_DELAY_MS,
            max = SmartSidebarConfig.MAX_HOLD_DELAY_MS,
            value = SmartSidebarConfig.getHoldDelayMs(contentResolver, userId),
            formatter = { getString(R.string.value_ms, it) }
        ) { SmartSidebarConfig.setHoldDelayMs(contentResolver, userId, it) })

        content.addView(slider(
            title = getString(R.string.window_width_title),
            summary = getString(R.string.window_width_summary),
            min = SmartSidebarConfig.MIN_WINDOW_WIDTH_PERMILLE,
            max = SmartSidebarConfig.MAX_WINDOW_WIDTH_PERMILLE,
            value = SmartSidebarConfig.getWindowWidthPermille(contentResolver, userId),
            formatter = { getString(R.string.value_percent, it / 10) }
        ) { SmartSidebarConfig.setWindowWidthPermille(contentResolver, userId, it) })

        content.addView(toggle(
            title = getString(R.string.landscape_title),
            summary = getString(R.string.landscape_summary),
            checked = SmartSidebarConfig.isLandscapeEnabled(contentResolver, userId)
        ) { SmartSidebarConfig.setLandscapeEnabled(contentResolver, userId, it) })

        content.addView(toggle(
            title = getString(R.string.animations_title),
            summary = getString(R.string.animations_summary),
            checked = SmartSidebarConfig.isAnimationsEnabled(contentResolver, userId)
        ) { SmartSidebarConfig.setAnimationsEnabled(contentResolver, userId, it) })

        content.addView(toggle(
            title = getString(R.string.game_mode_title),
            summary = getString(R.string.game_mode_summary),
            checked = SmartSidebarConfig.isGameModeEnabled(contentResolver, userId)
        ) { SmartSidebarConfig.setGameModeEnabled(contentResolver, userId, it) })

        content.addView(sectionHeader(getString(R.string.section_manage)))
        content.addView(row(
            title = getString(R.string.manage_apps_title),
            summary = getString(R.string.manage_apps_summary)
        ) {
            startActivity(AppPickerActivity.intentFor(this, false))
        })
        content.addView(row(
            title = getString(R.string.blacklist_title),
            summary = getString(R.string.blacklist_summary)
        ) {
            startActivity(AppPickerActivity.intentFor(this, true))
        })

        content.addView(sectionHeader(getString(R.string.section_debug)))
        content.addView(row(
            title = getString(R.string.test_mini_window_title),
            summary = getString(R.string.test_mini_window_summary)
        ) { testMiniWindow() })
    }

    private fun showSideDialog() {
        val options = arrayOf(
            getString(R.string.side_left),
            getString(R.string.side_right),
            getString(R.string.side_both)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.side_title)
            .setSingleChoiceItems(
                options,
                SmartSidebarConfig.getSide(contentResolver, userId)
            ) { dialog, which ->
                SmartSidebarConfig.setSide(contentResolver, userId, which)
                dialog.dismiss()
                buildUi()
            }
            .show()
    }

    private fun testMiniWindow() {
        val launcherApps = getSystemService(LauncherApps::class.java)
        val settingsPackage = "com.android.settings"
        val info = try {
            launcherApps.getActivityList(settingsPackage, UserHandle.of(userId)).firstOrNull()
        } catch (e: Exception) {
            null
        }
        if (info == null) {
            Toast.makeText(this, R.string.launch_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (!AppLauncher.launchFloating(this, info.componentName, null, userId)) {
            Toast.makeText(this, R.string.launch_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------------------------
    // Small view builders
    // ------------------------------------------------------------------------------------

    private fun sectionHeader(text: String): TextView {
        return TextView(this).apply {
            setText(text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.GRAY)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(18), 0, dp(6))
        }
    }

    private fun hint(text: String): TextView {
        return TextView(this).apply {
            setText(text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.GRAY)
            setPadding(0, dp(6), 0, dp(6))
        }
    }

    private fun row(title: String, summary: String, onClick: () -> Unit): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(0, dp(12), 0, dp(12))
        }
        container.addView(titleView(title))
        container.addView(summaryView(summary))
        container.setOnClickListener { onClick() }
        return container
    }

    private fun toggle(
        title: String,
        summary: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(titleView(title))
        texts.addView(summaryView(summary))
        container.addView(texts)

        val switch = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, value -> onChange(value) }
        }
        container.addView(switch)
        return container
    }

    private fun slider(
        title: String,
        summary: String,
        min: Int,
        max: Int,
        value: Int,
        formatter: (Int) -> String,
        onChange: (Int) -> Unit
    ): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        container.addView(titleView(title))
        container.addView(summaryView(summary))

        val valueView = TextView(this).apply {
            setText(formatter(value))
            setPadding(0, dp(4), 0, 0)
        }
        val seekBar = SeekBar(this).apply {
            this.min = min
            this.max = max
            progress = value
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    valueView.text = formatter(progress)
                    if (fromUser) {
                        onChange(progress)
                    }
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit

                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        container.addView(valueView)
        container.addView(seekBar)
        return container
    }

    private fun titleView(text: String): TextView {
        return TextView(this).apply {
            setText(text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
    }

    private fun summaryView(text: String): TextView {
        return TextView(this).apply {
            setText(text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.GRAY)
            setPadding(0, dp(2), 0, dp(2))
        }
    }

    private fun sideLabel(side: Int): String {
        return when (side) {
            SmartSidebarConfig.SIDE_LEFT -> getString(R.string.side_left)
            SmartSidebarConfig.SIDE_RIGHT -> getString(R.string.side_right)
            else -> getString(R.string.side_both)
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
