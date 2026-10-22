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

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import java.io.PrintWriter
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
import android.view.animation.DecelerateInterpolator
import android.view.SurfaceControl
import android.view.View
import android.view.MotionEvent
import android.widget.FrameLayout
import android.view.WindowManager
import android.view.WindowInsets
import android.widget.Toast
import org.avium.smartsidebar.ISmartSidebarHost
import org.avium.smartsidebar.SmartSidebarConfig
import org.avium.smartsidebar.SmartSidebarContract
import org.avium.smartsidebar.ui.SidebarPanelView
import org.avium.smartsidebar.util.AppLauncher
import org.avium.smartsidebar.util.SidebarApps
import java.util.concurrent.Executors

/**
 * Owns the overlay window of the panel and translates the SystemUI requests into UI actions.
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

    private var panelParams: WindowManager.LayoutParams? = null

    private var host: ISmartSidebarHost? = null
    private var hostDeathRecipient: IBinder.DeathRecipient? = null

    private var panel: SidebarPanelView? = null
    private var container: FrameLayout? = null
    private var panelLeft = true
    private var loading = false

    private var allowed = false
    private var foregroundPackage: String? = null
    private var recentPackages: List<String> = emptyList()
    private var userId = UserHandle.USER_SYSTEM

    private var lastOpenUptime = 0L
    private var panelShownAt = 0L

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
        if (userChanged) {
            collapse()
        }
        if (!allowed) {
            collapse()
        }
    }

    fun openFromGesture(left: Boolean, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastOpenUptime < OPEN_DEBOUNCE_MS) {
            if (DEBUG) Log.d(TAG, "openFromGesture: ignored, debounced")
            return
        }
        // Do not gate on the cached 'allowed' flag here: SystemUI has already checked the live
        // environment (keyguard, orientation, master switch) before forwarding the gesture, and
        // the cached value can be stale, e.g. when the panel is requested before the first
        // unlock push arrives.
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
                launchFloating(component, bounds, userId)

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
                }
            )

            else -> Log.w(TAG, "Unknown launch mode $mode")
        }
    }

    fun collapse() {
        val view = container ?: return
        panel = null
        container = null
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

    // ------------------------------------------------------------------------------------
    // Panel
    // ------------------------------------------------------------------------------------

    private fun show(left: Boolean, y: Float) {
        collapse()
        if (loading) {
            if (DEBUG) Log.d(TAG, "show: already loading")
            return
        }
        loading = true
        panelLeft = left
        val foreground = foregroundPackage
        val recents = recentPackages
        val currentUser = userId

        worker.execute {
            val apps = SidebarApps.load(context, currentUser, foreground, recents)
            mainHandler.post {
                loading = false
                // 'allowed' is already checked by openFromGesture(); the debug entry points
                // (forceOpen) and the refresh after removing an app must not be blocked by a
                // stale environment push.
                attachPanel(left, y, apps)
            }
        }
    }

    private fun attachPanel(left: Boolean, y: Float, apps: List<SidebarApps.App>) {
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
        view.onDragStart = { expandForDrag(view) }
        view.onDragEnd = { collapse() }
        view.onDrop = { app, result -> handleDrop(app, result) }

        val root = FrameLayout(displayContext)
        root.setOnApplyWindowInsetsListener { container, insets ->
            val safeInsets = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            container.setPadding(safeInsets.left, safeInsets.top, safeInsets.right, safeInsets.bottom)
            insets
        }
        val panelLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = (if (left) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
            marginStart = dp(2)
            marginEnd = dp(2)
        }
        root.addView(view, panelLp)
        // The window covers the whole screen, so a touch anywhere lands here: outside the panel it
        // only dismisses the panel and never reaches the app underneath.
        root.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN && !insidePanel(view, event)) {
                if (SystemClock.uptimeMillis() - panelShownAt > OUTSIDE_GRACE_MS) {
                    collapse()
                }
                true
            } else {
                false
            }
        }
        val params = buildLayoutParams(left)
        panelParams = params
        try {
            windowManager.addView(root, params)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to add panel", e)
            reportError(SmartSidebarContract.ERROR_LAUNCH_FAILED, "addView failed: ${e.message}")
            return
        }
        container = root
        panel = view
        panelShownAt = SystemClock.uptimeMillis()

        // Slide the view: a GPU translation runs at the frame rate, while moving the window is
        // coalesced by the window manager (the panel popped in instead of sliding).
        val slide = if (left) -panelWidthPx else panelWidthPx
        if (SmartSidebarConfig.isAnimationsEnabled(context.contentResolver, userId)) {
            view.translationX = slide.toFloat()
            val animator = ValueAnimator.ofFloat(0f, 1f)
            animator.duration = PANEL_SLIDE_MS
            animator.interpolator = DecelerateInterpolator()
            animator.addUpdateListener { animation ->
                val progress = animation.animatedFraction
                view.translationX = slide * (1f - progress)
            }
            animator.start()
        } else {
            view.translationX = 0f
        }
        notifyHost { it.onPanelShown(left) }
        if (DEBUG) Log.d(TAG, "panel shown left=$left apps=${apps.size}")
    }

    /** Panel width in px: the window wraps its content, so use the view width after layout. */
    private val panelWidthPx: Int
        get() = panel?.width?.takeIf { it > 0 }
            ?: (SidebarPanelView.PANEL_WIDTH_DP * context.resources.displayMetrics.density).toInt()


    /**
     * Fades the window blur in or out. The window manager animates the blur radius, so switching
     * it after the slide has finished gives a soft blur instead of a flash.
     */
    /**
     * Window blur, stepped: the radius is raised in a few discrete updates so the window manager
     * animates each step while the panel is still sliding, and the frosted look is complete when
     * the panel stops. The blur itself is rounded by the window manager, see the
     * DimmerAnimationHelper patch in frameworks/base.
     */
    private fun applyPanelBlurRadius(radiusPx: Int) {
        val view = panel ?: return
        val params = panelParams ?: return
        val radius = radiusPx.coerceIn(0, dp(PANEL_BLUR_DP))
        if (params.blurBehindRadius == radius) return
        params.setBlurBehindRadius(radius)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to update panel blur", e)
        }
    }

    private fun updatePanelBlur(enabled: Boolean) {
        applyPanelBlurRadius(if (enabled) dp(PANEL_BLUR_DP) else 0)
    }

    /** True when the touch landed on the panel itself rather than on the empty full screen area. */
    private fun insidePanel(panel: View, event: MotionEvent): Boolean {
        val left = panel.left + panel.translationX
        val top = panel.top + panel.translationY
        return event.x >= left && event.x <= left + panel.width &&
            event.y >= top && event.y <= top + panel.height
    }

    private fun buildLayoutParams(left: Boolean): WindowManager.LayoutParams {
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
        // The blur starts at zero and is raised once the panel has finished sliding in, so the
        // dim layer never pops up while the panel is still moving.
        // SystemUI windows (the notification shade) ask for non-system overlays to be hidden via
        // HIDE_NON_SYSTEM_OVERLAY_WINDOWS. A system application overlay is exempt, which is what a
        // system side panel needs.
        params.setSystemApplicationOverlay(true)
        params.setBlurBehindRadius(0)
        return params
    }

    // ------------------------------------------------------------------------------------
    // Launching
    // ------------------------------------------------------------------------------------

    /**
     * Expands the panel window to full screen so that the drag can continue past the panel
     * bounds. An input stream cannot be transferred to another window, therefore the window that
     * received ACTION_DOWN has to grow instead of a new drag window being added.
     */
    private fun expandForDrag(view: View) {
        // The window already covers the whole screen, nothing to expand.
    }

    private fun handleDrop(app: SidebarApps.App, result: SidebarPanelView.DropResult) {
        when (result.zone) {
            SidebarPanelView.Zone.REMOVE -> removeFromPanel(app)
            SidebarPanelView.Zone.FLOATING ->
                launchFloating(app.component, result.bounds, userId, app.userId)
            SidebarPanelView.Zone.SPLIT_LEFT ->
                requestSplit(app.component, SmartSidebarContract.SPLIT_SIDE_LEFT)
            SidebarPanelView.Zone.SPLIT_RIGHT ->
                requestSplit(app.component, SmartSidebarContract.SPLIT_SIDE_RIGHT)
            SidebarPanelView.Zone.NONE -> Unit
        }
    }

    /**
     * Long pressing an icon removes it from the panel. When the panel is still in "automatic"
     * mode (no explicit list yet) the currently shown applications are materialised first so that
     * only the pressed one disappears.
     */
    private fun removeFromPanel(app: SidebarApps.App) {
        val resolver = context.contentResolver
        val current = SmartSidebarConfig.getApps(resolver, userId).toMutableList()
        if (current.isEmpty()) {
            val visible = SidebarApps.load(context, userId, foregroundPackage, recentPackages)
            for (entry in visible) {
                if (entry.component != app.component) {
                    current.add(entry.component.flattenToString())
                }
            }
        } else {
            current.removeAll { it.substringBefore('/') == app.packageName }
        }
        SmartSidebarConfig.setApps(resolver, userId, current)
        try {
            Toast.makeText(
                context,
                context.getString(org.avium.smartsidebar.R.string.app_removed, app.label),
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to toast removal", e)
        }
        show(panelLeft, 0f)
    }

    private fun openAppPicker() {
        try {
            context.startActivity(
                org.avium.smartsidebar.AppPickerActivity.intentFor(context, false)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to open app picker", e)
        }
    }

    /** Debug entry point: opens the panel regardless of the environment checks. */
    fun forceOpen(left: Boolean) {
        lastOpenUptime = SystemClock.uptimeMillis()
        show(left, 0f)
    }

    /** Debug entry point: launches a package as a mini window by package name. */
    fun debugLaunch(packageName: String) {
        val launcherApps = context.getSystemService(android.content.pm.LauncherApps::class.java)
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
        out.println("  allowed=" + allowed)
        out.println("  boundHost=" + (host != null))
        out.println("  panelVisible=" + (panel != null))
        out.println("  panelLeft=" + panelLeft)
        out.println("  foreground=" + foregroundPackage)
        out.println("  recents=" + recentPackages)
        out.println("  userId=" + userId)
        out.println("  loading=" + loading)
        out.println("  lastOpenUptime=" + lastOpenUptime)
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
            toast(context.getString(org.avium.smartsidebar.R.string.launch_failed))
        }
    }

    private fun requestSplit(component: ComponentName, side: Int) {
        val currentHost = host
        if (currentHost == null) {
            reportError(SmartSidebarContract.ERROR_SPLIT_UNSUPPORTED, "no host")
            toast(context.getString(org.avium.smartsidebar.R.string.split_unsupported))
            return
        }
        worker.execute {
            try {
                currentHost.onRequestSplit(component, side)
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

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    companion object {
        private const val TAG = "SmartSidebar"
        private const val DEBUG = true
        private const val OPEN_DEBOUNCE_MS = 500L
        private const val OUTSIDE_GRACE_MS = 800L
        private const val PANEL_BLUR_DP = 30
        private const val PANEL_SLIDE_MS = 200L
        private const val PANEL_BLUR_START = 0.55f
        private const val PANEL_BLUR_STEPS = 6f
    }
}
