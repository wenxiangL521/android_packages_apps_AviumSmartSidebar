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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log

/**
 * Debug-only entry point so that the panel can be opened without performing the edge gesture.
 *
 * <p>This exists because the panel is normally only reachable through SystemUI; on a device
 * without a working gesture hook (or while bringing the feature up) it is useful to be able to
 * check the UI, the mini window launch and the split request in isolation.
 *
 * <p>Only root, shell and system may use it:
 * <pre>
 * adb shell am broadcast -a org.avium.smartsidebar.DEBUG_OPEN --ez left true
 * adb shell am broadcast -a org.avium.smartsidebar.DEBUG_LAUNCH --es package com.android.settings
 * </pre>
 */
class DebugReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val uid = sentFromUid
        val privileged = uid == Process.ROOT_UID || uid == Process.SHELL_UID ||
            uid == Process.SYSTEM_UID
        // 'adb shell am broadcast' reports -1 as the sending uid. Opening/closing the panel is
        // harmless in that case (it is the same thing the gesture does), but launching an
        // arbitrary package as a window stays restricted to privileged senders.
        val anonymous = uid == -1
        when (intent.action) {
            ACTION_LAUNCH -> if (!privileged) {
                Log.w(TAG, "DebugReceiver: refusing launch from uid $uid")
                return
            }
            else -> if (!privileged && !anonymous) {
                Log.w(TAG, "DebugReceiver: refusing request from uid $uid")
                return
            }
        }
        when (intent.action) {
            ACTION_OPEN -> {
                val left = intent.getBooleanExtra(EXTRA_LEFT, true)
                Log.i(TAG, "DebugReceiver: force open panel, left=$left")
                val controller = SidebarService.getController()
                if (controller != null) {
                    controller.forceOpen(left)
                } else {
                    // SystemUI has not bound us yet (for example right after boot): start the
                    // service ourselves and retry once it is up.
                    Log.i(TAG, "DebugReceiver: service not running, starting it")
                    try {
                        context.startService(Intent(context, SidebarService::class.java))
                    } catch (e: Exception) {
                        Log.w(TAG, "DebugReceiver: unable to start service", e)
                    }
                    Handler(Looper.getMainLooper()).postDelayed({
                        SidebarService.getController()?.forceOpen(left)
                            ?: Log.w(TAG, "DebugReceiver: service still not up")
                    }, 600)
                }
            }

            ACTION_COLLAPSE -> {
                Log.i(TAG, "DebugReceiver: collapse")
                SidebarService.getController()?.collapse()
            }

            ACTION_LAUNCH -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: return
                Log.i(TAG, "DebugReceiver: launch $pkg as mini window")
                SidebarService.getController()?.debugLaunch(pkg)
            }

            else -> Log.w(TAG, "DebugReceiver: unknown action ${intent.action}")
        }
    }

    companion object {
        private const val TAG = "SmartSidebar"

        const val ACTION_OPEN = "org.avium.smartsidebar.DEBUG_OPEN"
        const val ACTION_COLLAPSE = "org.avium.smartsidebar.DEBUG_COLLAPSE"
        const val ACTION_LAUNCH = "org.avium.smartsidebar.DEBUG_LAUNCH"

        const val EXTRA_LEFT = "left"
        const val EXTRA_PACKAGE = "package"
    }
}
