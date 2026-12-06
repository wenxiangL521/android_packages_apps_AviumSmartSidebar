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
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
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
    private var panelParams: WindowManager.LayoutParams? = null
    private var lastAppliedBlurPx = 0
    private var panelLeft = true
    private var showGeneration = 0
    private var currentResidentApps: List<SidebarApps.App> = emptyList()
    private var configuredEntries: MutableList<String> = ArrayList()

    private var allowed = false
    private var foregroundPackage: String? = null
    private var recentPackages: List<String> = emptyList()
    private var userId = UserHandle.USER_SYSTEM

    private var lastOpenUptime = 0L

    private val launcherApps: LauncherApps? by lazy {
        context.getSystemService(LauncherApps::class.java)
    }

    private val packageCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) =
            SidebarApps.invalidateCache()

        override fun onPackageAdded(packageName: String, user: UserHandle) =
            SidebarApps.invalidateCache()

        override fun onPackageChanged(packageName: String, user: UserHandle) =
            SidebarApps.invalidateCache()

        override fun onPackagesAvailable(
            packageNames: Array<out String>,
            user: UserHandle,
            replacing: Boolean
        ) = SidebarApps.invalidateCache()

        override fun onPackagesUnavailable(
            packageNames: Array<out String>,
            user: UserHandle,
            replacing: Boolean
        ) = SidebarApps.invalidateCache()
    }

    init {
        try {
            launcherApps?.registerCallback(packageCallback, mainHandler)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register LauncherApps callback", e)
        }
    }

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
        show(left, y)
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
        panelParams = null
        lastAppliedBlurPx = 0
        currentResidentApps = emptyList()
        configuredEntries.clear()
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
        try {
            launcherApps?.unregisterCallback(packageCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to unregister LauncherApps callback", e)
        }
        SidebarApps.invalidateCache()
        shutdown()
        worker.shutdownNow()
    }

    // ------------------------------------------------------------------------------------
    // Panel
    // ------------------------------------------------------------------------------------

    private fun show(left: Boolean, anchorY: Float) {
        collapse()
        val generation = ++showGeneration
        panelLeft = left
        val foreground = foregroundPackage
        val recents = recentPackages
        val currentUser = userId

        worker.execute {
            val sections = SidebarApps.loadSidebarSections(context, currentUser, foreground, recents)
            mainHandler.post {
                if (generation != showGeneration) {
                    return@post
                }
                configuredEntries = sections.savedEntries.toMutableList()
                currentResidentApps = sections.residents
                attachPanel(left, anchorY, sections.residents)
            }
        }
    }

    private fun attachPanel(
        left: Boolean,
        anchorY: Float,
        residents: List<SidebarApps.App>
    ) {
        val themedContext = ContextThemeWrapper(displayContext, R.style.Theme_AviumSidebar_Panel)
        val view = SidebarPanelView(themedContext, left, anchorY)
        view.bindResidents(residents)
        view.onAppClicked = { app ->
            collapse()
            launchFloating(app.component, null, userId, app.userId)
        }
        view.onDismissRequested = { collapseAnimated() }
        view.onSplitDrop = { app, zone ->
            collapse()
            val side = if (zone == SidebarPanelView.SplitZone.TOP_OR_LEFT) {
                SmartSidebarContract.SPLIT_SIDE_LEFT
            } else {
                SmartSidebarContract.SPLIT_SIDE_RIGHT
            }
            requestSplit(app.component, side, app.userId)
        }
        view.onLibraryOpened = {
            setPanelFocusable(focusable = true)
            loadLibraryAsync(view)
        }
        view.onLibraryClosed = {
            setPanelFocusable(focusable = false)
            setWindowBlurProgress(0f)
        }
        view.onWindowBlurProgress = { progress ->
            setWindowBlurProgress(progress)
        }
        view.onAddResidentApp = { app ->
            addResidentApp(view, app)
        }
        view.onRemoveResidentApp = { app ->
            removeResidentApp(view, app)
        }
        view.onReorderResidentApps = { reordered ->
            reorderResidentApps(reordered)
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
        panelParams = params
        view.markShown(SmartSidebarConfig.isAnimationsEnabled(context.contentResolver, userId))
        notifyHost { it.onPanelShown(left) }
        if (DEBUG) Log.d(TAG, "panel shown left=$left residents=${residents.size}")
    }

    private fun loadLibraryAsync(view: SidebarPanelView) {
        val generation = showGeneration
        val foreground = foregroundPackage
        val recents = recentPackages
        val currentUser = userId
        worker.execute {
            val sections = SidebarApps.loadLibrarySections(context, currentUser, foreground, recents)
            mainHandler.post {
                if (generation != showGeneration || panel !== view) {
                    return@post
                }
                view.bindLibrary(sections.recents, sections.allApps)
            }
        }
    }

    private fun ensureConfiguredSnapshot() {
        if (configuredEntries.isEmpty() && currentResidentApps.isNotEmpty()) {
            for (existing in currentResidentApps) {
                configuredEntries.add(
                    SmartSidebarConfig.makeAppEntry(
                        existing.component.flattenToString(),
                        existing.userId
                    )
                )
            }
        }
    }

    private fun entryKeyOf(raw: String, fallbackUserId: Int): String {
        val pkg = SmartSidebarConfig.appEntryComponent(raw).substringBefore('/')
        val entryUser = SmartSidebarConfig.appEntryUserId(raw).let {
            if (it < 0) fallbackUserId else it
        }
        return SidebarApps.entryKey(entryUser, pkg)
    }

    private fun collapseAnimated() {
        val view = panel ?: return
        val animate = SmartSidebarConfig.isAnimationsEnabled(context.contentResolver, userId)
        view.animateDismiss(animate) {
            if (panel === view) {
                collapse()
            }
        }
    }

    private fun addResidentApp(view: SidebarPanelView, app: SidebarApps.App) {
        val currentUser = userId
        val targetKey = SidebarApps.entryKey(app.userId, app.packageName)
        ensureConfiguredSnapshot()

        if (configuredEntries.any { entryKeyOf(it, currentUser) == targetKey }) {
            return
        }
        if (currentResidentApps.size >= SidebarApps.MAX_RESIDENT_APPS) {
            toast(
                context.getString(
                    R.string.sidebar_limit_reached,
                    SidebarApps.MAX_RESIDENT_APPS
                )
            )
            return
        }
        configuredEntries.add(
            SmartSidebarConfig.makeAppEntry(app.component.flattenToString(), app.userId)
        )
        currentResidentApps = currentResidentApps + app
        view.updateResidentApps(currentResidentApps, scrollToBottom = true)
        persistConfiguredEntries(currentUser)
    }

    private fun removeResidentApp(view: SidebarPanelView, app: SidebarApps.App) {
        val currentUser = userId
        val targetKey = SidebarApps.entryKey(app.userId, app.packageName)
        ensureConfiguredSnapshot()

        configuredEntries.removeAll { entryKeyOf(it, currentUser) == targetKey }
        currentResidentApps = currentResidentApps.filterNot {
            SidebarApps.entryKey(it.userId, it.packageName) == targetKey
        }
        view.updateResidentApps(currentResidentApps, scrollToBottom = false)
        persistConfiguredEntries(currentUser)
    }

    private fun reorderResidentApps(reordered: List<SidebarApps.App>) {
        val currentUser = userId
        ensureConfiguredSnapshot()
        currentResidentApps = reordered

        val visibleKeys = reordered.mapTo(HashSet()) {
            SidebarApps.entryKey(it.userId, it.packageName)
        }
        // Preserve any saved entries temporarily hidden (e.g. foreground app) while updating the
        // order of all visible resident entries.
        val preservedHidden = configuredEntries.filter { entryKeyOf(it, currentUser) !in visibleKeys }
        configuredEntries = ArrayList<String>(reordered.size + preservedHidden.size).apply {
            for (app in reordered) {
                add(SmartSidebarConfig.makeAppEntry(app.component.flattenToString(), app.userId))
            }
            addAll(preservedHidden)
        }
        persistConfiguredEntries(currentUser)
    }

    private fun persistConfiguredEntries(targetUser: Int) {
        val snapshot = ArrayList(configuredEntries)
        worker.execute {
            SmartSidebarConfig.setApps(context.contentResolver, targetUser, snapshot)
        }
    }

    private fun setPanelFocusable(focusable: Boolean) {
        val view = panel ?: return
        val params = panelParams ?: return
        val newFlags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (newFlags == params.flags) return
        params.flags = newFlags
        params.softInputMode = if (focusable) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to update panel focusability", e)
        }
    }

    /**
     * Smoothly ramps AOSP native SurfaceFlinger window blur (`FLAG_BLUR_BEHIND` +
     * `blurBehindRadius`) in sync with the library open/close animation.
     */
    private fun setWindowBlurProgress(progress: Float) {
        val view = panel ?: return
        val params = panelParams ?: return
        val clamped = progress.coerceIn(0f, 1f)
        val maxBlurPx = (EXPANDED_WINDOW_BLUR_RADIUS_DP * context.resources.displayMetrics.density).toInt()
        val targetPx = (maxBlurPx * clamped).toInt()
        // Quantize intermediate frames to avoid flooding WindowManager IPC while still hitting exact endpoints.
        if (targetPx != 0 && targetPx != maxBlurPx && kotlin.math.abs(targetPx - lastAppliedBlurPx) < 4) {
            return
        }
        if (targetPx == lastAppliedBlurPx) return
        lastAppliedBlurPx = targetPx

        params.flags = if (targetPx > 0) {
            params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
        }
        try {
            params.setBlurBehindRadius(targetPx)
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to set window blur radius", e)
        }
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to update panel window blur", e)
        }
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

    /** Debug entry point: opens the panel regardless of the environment checks. */
    fun forceOpen(left: Boolean) {
        lastOpenUptime = SystemClock.uptimeMillis()
        show(left, -1f)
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
        if (SmartSidebarConfig.isBlacklisted(
                context.contentResolver, userId, component.packageName
            )
        ) {
            reportError(
                SmartSidebarContract.ERROR_NOT_ALLOWED,
                "blacklisted ${component.packageName}"
            )
            toast(context.getString(R.string.launch_blacklisted))
            return
        }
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
        private const val EXPANDED_WINDOW_BLUR_RADIUS_DP = 48
    }
}
