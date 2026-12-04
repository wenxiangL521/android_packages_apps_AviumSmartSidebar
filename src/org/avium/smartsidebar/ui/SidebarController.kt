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

package org.avium.smartsidebar.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import org.avium.smartsidebar.AppPickerActivity
import org.avium.smartsidebar.ISmartSidebarHost
import org.avium.smartsidebar.R
import org.avium.smartsidebar.SmartSidebarConfig
import org.avium.smartsidebar.SmartSidebarContract
import org.avium.smartsidebar.util.AppLauncher
import org.avium.smartsidebar.util.SidebarApps
import java.io.PrintWriter
import java.util.concurrent.Executors

/**
 * Owns the overlay window of the panel and translates SystemUI requests into UI actions.
 *
 * <p>All methods are called on the main thread of the sidebar process.
 */
class SidebarController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sidebar-worker").apply { isDaemon = true }
    }

    private val displayContext: Context by lazy {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        context.createDisplayContext(display).createWindowContext(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null
        )
    }

    private val windowManager: WindowManager by lazy {
        displayContext.getSystemService(WindowManager::class.java)
    }

    private var host: ISmartSidebarHost? = null
    private var hostDeathRecipient: IBinder.DeathRecipient? = null

    private var panel: SidebarPanelView? = null
    private var panelLeft = true
    private var showGeneration = 0

    private var allowed = false
    private var foregroundPackage: String? = null
    private var recentPackages: List<String> = emptyList()
    private var userId = UserHandle.USER_SYSTEM

    private var lastOpenUptime = 0L

    // ------------------------------------------------------------------------------------
    // Binder entry points
    // ------------------------------------------------------------------------------------

    fun attachHost(newHost: ISmartSidebarHost?) {
        if (host === newHost) return
        detachHostLocked()
        host = newHost
        if (newHost != null) {
            try {
                val recipient = IBinder.DeathRecipient {
                    mainHandler.post {
                        Log.w(TAG, "Host died, dropping overlays")
                        detachHostLocked()
                        collapse()
                    }
                }
                newHost.asBinder().linkToDeath(recipient, 0)
                hostDeathRecipient = recipient
            } catch (e: Exception) {
                Log.w(TAG, "Unable to link to host death", e)
            }
        }
        if (DEBUG) Log.d(TAG, "attachHost: ${newHost != null}")
    }

    fun updateEnvironment(
        allowed: Boolean,
        foregroundPackage: String?,
        recentPackages: List<String>,
        userId: Int
    ) {
        val userChanged = this.userId != userId
        this.allowed = allowed
        this.foregroundPackage = foregroundPackage
        this.recentPackages = recentPackages
        this.userId = userId

        if (DEBUG) {
            Log.d(TAG, "updateEnvironment: allowed=$allowed fg=$foregroundPackage user=$userId")
        }
        if (userChanged || !allowed) {
            collapse()
        }
    }

    fun openFromGesture(left: Boolean, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastOpenUptime < OPEN_DEBOUNCE_MS) {
            if (DEBUG) Log.d(TAG, "openFromGesture: ignored, debounced")
            return
        }
        val resolver = context.contentResolver
        if (left && !SmartSidebarConfig.allowsLeftEdge(resolver, userId)) return
        if (!left && !SmartSidebarConfig.allowsRightEdge(resolver, userId)) return

        lastOpenUptime = now
        show(left)
    }

    fun launchApplication(component: ComponentName?, bounds: Rect?, mode: Int, userId: Int) {
        if (component == null) {
            reportError(SmartSidebarContract.ERROR_APP_NOT_FOUND, "null component")
            return
        }
        when (mode) {
            SmartSidebarContract.MODE_FLOATING ->
                launchFloating(component, bounds, this.userId, userId)

            SmartSidebarContract.MODE_FULLSCREEN ->
                if (!AppLauncher.launchFullscreen(context, component, userId)) {
                    reportError(SmartSidebarContract.ERROR_LAUNCH_FAILED, "fullscreen $component")
                }

            SmartSidebarContract.MODE_SPLIT_LEFT,
            SmartSidebarContract.MODE_SPLIT_RIGHT -> requestSplit(
                component,
                if (mode == SmartSidebarContract.MODE_SPLIT_LEFT) {
                    SmartSidebarContract.SPLIT_SIDE_LEFT
                } else {
                    SmartSidebarContract.SPLIT_SIDE_RIGHT
                },
                userId
            )

            else -> Log.w(TAG, "Unknown launch mode $mode")
        }
    }

    fun collapse() {
        // Bump generation so any in-flight background load is discarded instead of popping up
        // after a collapse/lock/user-switch request.
        showGeneration++
        val view = panel ?: return
        panel = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to remove panel", e)
        }
        notifyHost { it.onPanelHidden() }
        if (DEBUG) Log.d(TAG, "panel collapsed")
    }

    fun shutdown() {
        collapse()
        detachHostLocked()
    }

    /** Called when [org.avium.smartsidebar.SidebarService] is destroyed. */
    fun destroy() {
        shutdown()
        worker.shutdownNow()
    }

    // ------------------------------------------------------------------------------------
    // Panel
    // ------------------------------------------------------------------------------------

    private fun show(left: Boolean) {
        collapse()
        val generation = ++showGeneration
        panelLeft = left
        val foreground = foregroundPackage
        val recents = recentPackages
        val currentUser = userId

        worker.execute {
            val apps = SidebarApps.load(context, currentUser, foreground, recents)
            mainHandler.post {
                if (generation != showGeneration) {
                    return@post
                }
                attachPanel(left, apps)
            }
        }
    }

    private fun attachPanel(left: Boolean, apps: List<SidebarApps.App>) {
        val view = SidebarPanelView(displayContext, left)
        view.bind(apps)
        view.onAppClicked = { app ->
            collapse()
            launchFloating(app.component, null, userId, app.userId)
        }
        view.onEditClicked = {
            collapse()
            openAppPicker()
        }
        view.onDismissRequested = { collapse() }
        view.onSplitDrop = { app, zone ->
            collapse()
            val side = if (zone == SidebarPanelView.SplitZone.TOP_OR_LEFT) {
                SmartSidebarContract.SPLIT_SIDE_LEFT
            } else {
                SmartSidebarContract.SPLIT_SIDE_RIGHT
            }
            requestSplit(app.component, side, app.userId)
        }

        val params = buildLayoutParams()
        try {
            windowManager.addView(view, params)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to add panel", e)
            reportError(SmartSidebarContract.ERROR_LAUNCH_FAILED, "addView failed: ${e.message}")
            return
        }
        panel = view
        view.markShown(SmartSidebarConfig.isAnimationsEnabled(context.contentResolver, userId))
        notifyHost { it.onPanelShown(left) }
        if (DEBUG) Log.d(TAG, "panel shown left=$left apps=${apps.size}")
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams
            .LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        params.setTitle("SmartSidebarPanel")
        params.x = 0
        params.setFitInsetsTypes(0)
        // SystemUI windows (the notification shade) ask for non-system overlays to be hidden via
        // HIDE_NON_SYSTEM_OVERLAY_WINDOWS. A system application overlay is exempt, which is what a
        // system side panel needs.
        params.setSystemApplicationOverlay(true)
        return params
    }

    // ------------------------------------------------------------------------------------
    // Launching
    // ------------------------------------------------------------------------------------

    private fun openAppPicker() {
        try {
            context.startActivity(AppPickerActivity.intentFor(context, false))
        } catch (e: Exception) {
            Log.w(TAG, "Unable to open app picker", e)
        }
    }

    /** Debug entry point: opens the panel regardless of the environment checks. */
    fun forceOpen(left: Boolean) {
        lastOpenUptime = SystemClock.uptimeMillis()
        show(left)
    }

    /** Debug entry point: launches a package as a mini window by package name. */
    fun debugLaunch(packageName: String) {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val info = try {
            launcherApps?.getActivityList(packageName, UserHandle.of(userId))?.firstOrNull()
        } catch (e: Exception) {
            null
        }
        if (info == null) {
            Log.w(TAG, "debugLaunch: no launchable activity for $packageName")
            return
        }
        launchFloating(info.componentName, null, userId)
    }

    fun dump(out: PrintWriter) {
        out.println("SidebarController:")
        out.println("  allowed=$allowed")
        out.println("  boundHost=${host != null}")
        out.println("  panelVisible=${panel != null}")
        out.println("  panelLeft=$panelLeft")
        out.println("  foreground=$foregroundPackage")
        out.println("  recents=$recentPackages")
        out.println("  userId=$userId")
        out.println("  showGeneration=$showGeneration")
        out.println("  lastOpenUptime=$lastOpenUptime")
    }

    private fun launchFloating(
        component: ComponentName,
        bounds: Rect?,
        userId: Int,
        targetUser: Int = userId
    ) {
        when (SmartSidebarConfig.getLaunchMode(context.contentResolver, userId)) {
            SmartSidebarConfig.LAUNCH_BUBBLE ->
                if (AppLauncher.launchBubble(context, component.packageName, targetUser)) {
                    return
                }
            SmartSidebarConfig.LAUNCH_FULLSCREEN ->
                if (AppLauncher.launchFullscreen(context, component, targetUser)) {
                    return
                }
            else -> Unit
        }
        if (!AppLauncher.launchFloating(context, component, bounds, targetUser)) {
            reportError(SmartSidebarContract.ERROR_LAUNCH_FAILED, "floating $component")
            toast(context.getString(R.string.launch_failed))
        }
    }

    private fun requestSplit(component: ComponentName, side: Int, targetUserId: Int) {
        val currentHost = host
        if (currentHost == null) {
            reportError(SmartSidebarContract.ERROR_SPLIT_UNSUPPORTED, "no host")
            toast(context.getString(R.string.split_unsupported))
            return
        }
        worker.execute {
            try {
                currentHost.onRequestSplit(component, side, targetUserId)
            } catch (e: Exception) {
                Log.w(TAG, "onRequestSplit failed", e)
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------

    private fun notifyHost(action: (ISmartSidebarHost) -> Unit) {
        val currentHost = host ?: return
        worker.execute {
            try {
                action(currentHost)
            } catch (e: Exception) {
                Log.w(TAG, "Host callback failed", e)
            }
        }
    }

    private fun reportError(code: Int, message: String) {
        Log.w(TAG, "error $code: $message")
        notifyHost { it.onError(code, message) }
    }

    private fun toast(message: String) {
        try {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to toast", e)
        }
    }

    private fun detachHostLocked() {
        val currentHost = host ?: return
        host = null
        hostDeathRecipient?.let { recipient ->
            try {
                currentHost.asBinder().unlinkToDeath(recipient, 0)
            } catch (e: Exception) {
                Log.w(TAG, "unlinkToDeath failed", e)
            }
        }
        hostDeathRecipient = null
    }

    companion object {
        private const val TAG = "SmartSidebar"
        private val DEBUG = Log.isLoggable(TAG, Log.DEBUG)
        private const val OPEN_DEBOUNCE_MS = 500L
    }
}
