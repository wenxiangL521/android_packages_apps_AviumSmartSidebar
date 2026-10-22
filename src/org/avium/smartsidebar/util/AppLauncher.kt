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

import android.app.ActivityOptions
import android.app.WindowConfiguration
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Rect
import android.os.UserHandle
import android.util.Log

/**
 * Launch helpers.
 *
 * <p>Mini windows are launched with
 * {@link WindowConfiguration#WINDOWING_MODE_MINI_WINDOW_EXT} (102), which the window manager
 * already implements (PopUpWindowController). No bounds are required: the window manager picks a
 * sensible size and position when none are given.
 */
object AppLauncher {

    private const val TAG = "SmartSidebar"

    /** Same broadcast that WM Shell's BubbleExt listens to. */
    private const val ACTION_LAUNCH_BUBBLE = "org.avium.LAUNCH_BUBBLE"

    fun launchFloating(
        context: Context,
        component: ComponentName,
        bounds: Rect?,
        userId: Int
    ): Boolean {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        if (launcherApps == null) {
            Log.e(TAG, "LauncherApps unavailable")
            return false
        }
        val options = ActivityOptions.makeBasic()
        options.setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_MINI_WINDOW_EXT)
        options.setPendingIntentBackgroundActivityStartMode(
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        )
        if (bounds != null) {
            options.setLaunchBounds(bounds)
        }
        return start(context, launcherApps, component, userId, options.toBundle())
    }

    /**
     * Asks WM Shell to show the application as a bubble. The receiver is protected by the
     * com.android.systemui.permission.LAUNCH_BUBBLE signature permission.
     */
    fun launchBubble(context: Context, packageName: String, userId: Int): Boolean {
        return try {
            val intent = Intent(ACTION_LAUNCH_BUBBLE).apply {
                putExtra("package_name", packageName)
                putExtra(Intent.EXTRA_USER_HANDLE, userId)
                setPackage("com.android.systemui")
                addFlags(Intent.FLAG_RECEIVER_INCLUDE_BACKGROUND)
            }
            context.sendBroadcast(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to request bubble for $packageName", e)
            false
        }
    }

    fun launchFullscreen(context: Context, component: ComponentName, userId: Int): Boolean {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return false
        val options = ActivityOptions.makeBasic()
        options.setPendingIntentBackgroundActivityStartMode(
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        )
        return start(context, launcherApps, component, userId, options.toBundle())
    }

    private fun start(
        context: Context,
        launcherApps: LauncherApps,
        component: ComponentName,
        userId: Int,
        bundle: android.os.Bundle
    ): Boolean {
        return try {
            launcherApps.startMainActivity(component, UserHandle.of(userId), null, bundle)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch $component for user $userId", e)
            false
        }
    }
}
