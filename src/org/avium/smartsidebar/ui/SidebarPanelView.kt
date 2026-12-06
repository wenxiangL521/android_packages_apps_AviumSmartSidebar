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

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.avium.smartsidebar.R
import org.avium.smartsidebar.util.SidebarApps
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full-screen overlay root modelled after OpenHarmony's SCBGestureDock and built strictly on
 * AOSP/AviumUI native blur APIs (`BackgroundBlurDrawable` for the collapsed pill and
 * `WindowManager.LayoutParams.FLAG_BLUR_BEHIND` for the expanded full-screen library).
 *
 * <p>Modes:
 * <ul>
 *   <li>[Mode.COLLAPSED]: floating frosted pill anchored to the trigger edge showing top recent
 *       apps (up to 3) + divider + pinned resident apps (scrolling viewport ~7.3 icons portrait /
 *       4.3 landscape) + fixed "All apps" button pinned at the bottom.</li>
 *   <li>[Mode.LIBRARY]: unified full-screen AOSP blurred overlay with the app library on one side
 *       (top-left back button, "All apps" title, search bar, "Recently used" + "All floating apps"
 *       in a 4/6-column grid), a crisp 1dp vertical divider, and the borderless sidebar docked on
 *       the edge with its bottom button switched to Edit. Tap launches floating window; long-press
 *       and drag launches split screen.</li>
 *   <li>[Mode.EDIT]: keeps the full-screen library open, switches the bottom button to Done (✓),
 *       dims the recent section, lets the user tap library apps to pin/unpin resident apps (up to
 *       15), tap resident apps to remove, or long-press resident icons to drag-and-reorder with
 *       smooth shove animations.</li>
 * </ul>
 */
class SidebarPanelView(
    context: Context,
    private val isLeft: Boolean,
    private val anchorY: Float = -1f
) : FrameLayout(context) {

    /** Target split half when dropping a dragged icon outside the panel. */
    enum class SplitZone { NONE, TOP_OR_LEFT, BOTTOM_OR_RIGHT }

    private enum class Mode { COLLAPSED, LIBRARY, EDIT }

    var onAppClicked: ((SidebarApps.App) -> Unit)? = null
    var onDismissRequested: (() -> Unit)? = null
    var onSplitDrop: ((SidebarApps.App, SplitZone) -> Unit)? = null
    var onLibraryOpened: (() -> Unit)? = null
    var onLibraryClosed: (() -> Unit)? = null
    var onWindowBlurProgress: ((Float) -> Unit)? = null
    var onAddResidentApp: ((SidebarApps.App) -> Unit)? = null
    var onRemoveResidentApp: ((SidebarApps.App) -> Unit)? = null
    var onReorderResidentApps: ((List<SidebarApps.App>) -> Unit)? = null

    private var mode: Mode = Mode.COLLAPSED
    private var dismissing = false
    private var libraryProgress = 0f
    private var columnBlurDrawable: Drawable? = null
    private val pillFallbackDrawable: GradientDrawable by lazy { pillFallbackBackground() }
    private var slideAnimator: ValueAnimator? = null
    private var dismissAnimator: ValueAnimator? = null
    private var libraryAnimator: ValueAnimator? = null
    private var shownAtUptime = 0L

    private var safeInsetLeft = 0
    private var safeInsetTop = 0
    private var safeInsetRight = 0
    private var safeInsetBottom = 0
    private var imeInsetBottom = 0

    private val residentApps: MutableList<SidebarApps.App> = ArrayList()
    private val residentKeys = HashSet<String>()

    private var libraryRecentApps: List<SidebarApps.App> = emptyList()
    private var libraryAllApps: List<SidebarApps.App> = emptyList()
    private var libraryLoaded = false
    private var searchQuery = ""

    // ------------------------------------------------------------------------------------
    // Full-screen expanded backdrop & layout (OpenHarmony SCBGestureDock style)
    // ------------------------------------------------------------------------------------

    private val fullscreenBackdrop = View(context).apply {
        setBackgroundColor(expandedBackdropColor())
        visibility = GONE
    }

    private val verticalDivider = View(context).apply {
        background = verticalDividerDrawable()
    }

    private val sidebarSpacer = View(context)

    private val backButton = FrameLayout(context).apply {
        val icon = ImageView(context).apply {
            setImageDrawable(backArrowIcon())
            contentDescription = context.getString(R.string.library_back_button)
        }
        addView(icon, LayoutParams(dp(20), dp(20), Gravity.CENTER))
        background = backCircleDrawable()
        isClickable = true
        setOnClickListener { handleBackNavigation() }
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            marginEnd = dp(12)
        }
    }

    private val libraryTitleView = TextView(context).apply {
        text = context.getString(R.string.all_apps_title)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(foregroundColor())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private lateinit var searchInput: EditText
    private lateinit var clearSearchButton: ImageView

    private val searchBox = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, dp(10), 0)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(if (isNightMode()) 0x26FFFFFF else 0x16000000)
        }
    }

    private val titleRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val headerContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val libraryLayoutManager = GridLayoutManager(context, LIBRARY_COLUMNS_PORTRAIT)
    private val libraryAdapter = LibraryAdapter()
    private val libraryRecycler = RecyclerView(context).apply {
        layoutManager = libraryLayoutManager
        adapter = libraryAdapter
        isVerticalScrollBarEnabled = false
        clipToPadding = true
        overScrollMode = View.OVER_SCROLL_ALWAYS
        setPadding(0, 0, 0, 0)
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    hideKeyboard()
                }
            }
        })
    }

    private val libraryLoading = ProgressBar(context).apply {
        isIndeterminate = true
        visibility = GONE
    }

    private val libraryEmpty = TextView(context).apply {
        text = context.getString(R.string.library_empty)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(secondaryForegroundColor())
        gravity = Gravity.CENTER
        visibility = GONE
    }

    private val libraryPane = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    private val expandedContainer = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        visibility = GONE
    }

    // ------------------------------------------------------------------------------------
    // Sidebar column (Pinned resident apps + Fixed bottom action button)
    // ------------------------------------------------------------------------------------

    private val residentContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private val iconScroll = MaxHeightScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(18))
        overScrollMode = View.OVER_SCROLL_ALWAYS
        isFillViewport = false
        addView(residentContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        layoutParams = LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
    }

    private val actionButtonIcon = ImageView(context)
    private val actionButton = FrameLayout(context).apply {
        addView(
            actionButtonIcon,
            LayoutParams(dp(ACTION_ICON_SIZE_DP), dp(ACTION_ICON_SIZE_DP), Gravity.CENTER)
        )
        background = RippleDrawable(ColorStateList.valueOf(rippleColor()), null, null)
        isClickable = true
        setOnClickListener { onActionButtonClicked() }
        layoutParams = LinearLayout.LayoutParams(dp(ITEM_SIZE_DP), dp(ITEM_SIZE_DP)).apply {
            topMargin = dp(ACTION_TOP_GAP_DP)
            gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(6), dp(10), dp(6), dp(10))
        background = pillFallbackBackground()
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                columnBlurDrawable = installBlurBackground(view)
                applyColumnChrome()
            }

            override fun onViewDetachedFromWindow(view: View) {
                columnBlurDrawable = null
            }
        })
        addView(iconScroll)
        addView(actionButton)
    }

    // ------------------------------------------------------------------------------------
    // Drag-to-split & Edit-mode drag-to-reorder state
    // ------------------------------------------------------------------------------------

    private val splitHighlight = View(context)
    private val dragPreview = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        elevation = dp(10).toFloat()
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val reorderStartSlop = maxOf(touchSlop, dp(14))
    private val shoveInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private val splitLongPressRunnable = Runnable { startSplitDrag() }
    private val reorderLongPressRunnable = Runnable {
        startReorderDrag(allowSplitTransition = mode != Mode.EDIT)
    }

    private var splitDragging = false
    private var dragFromLibrary = false
    private var splitDragApp: SidebarApps.App? = null
    private var activeSplitZone = SplitZone.NONE

    private var reordering = false
    private var reorderCanSplit = false
    private var reorderPendingIndex = -1
    private var reorderIndex = -1
    private var reorderStartIndex = -1
    private var reorderDraggedView: View? = null
    private var reorderDragApp: SidebarApps.App? = null
    private var reorderSettlingView: View? = null
    private var reorderAutoScrolling = false
    private var pendingShoveListener: ViewTreeObserver.OnPreDrawListener? = null
    private val reorderAutoScrollRunnable = object : Runnable {
        override fun run() {
            if (!reordering) {
                reorderAutoScrolling = false
                return
            }
            val rootLoc = IntArray(2)
            val scrollLoc = IntArray(2)
            getLocationInWindow(rootLoc)
            iconScroll.getLocationInWindow(scrollLoc)
            val winY = lastTouchY + rootLoc[1]
            val edgeZone = dp(44).toFloat()
            val topEdge = scrollLoc[1] + edgeZone
            val bottomEdge = scrollLoc[1] + iconScroll.height - edgeZone
            val maxSpeed = dp(9).toFloat()
            val delta = when {
                winY < topEdge && iconScroll.canScrollVertically(-1) -> {
                    val ratio = ((topEdge - winY) / edgeZone).coerceIn(0.15f, 1f)
                    -(maxSpeed * ratio).toInt().coerceAtLeast(1)
                }

                winY > bottomEdge && iconScroll.canScrollVertically(1) -> {
                    val ratio = ((winY - bottomEdge) / edgeZone).coerceIn(0.15f, 1f)
                    (maxSpeed * ratio).toInt().coerceAtLeast(1)
                }

                else -> 0
            }
            if (delta != 0) {
                iconScroll.scrollBy(0, delta)
                evaluateReorderSwap(lastTouchY)
            }
            postOnAnimation(this)
        }
    }

    private var edgeSwiping = false
    private var edgeSwipeStartedOnColumn = false

    init {
        isClickable = true
        setUpLibraryPane()
        setUpSplitLayer()

        addView(fullscreenBackdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val spacerLp = LinearLayout.LayoutParams(dp(SIDEBAR_WIDTH_DP), LayoutParams.MATCH_PARENT)
        val dividerLp = LinearLayout.LayoutParams(dp(1), LayoutParams.MATCH_PARENT)
        val libLp = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        if (isLeft) {
            expandedContainer.addView(sidebarSpacer, spacerLp)
            expandedContainer.addView(verticalDivider, dividerLp)
            expandedContainer.addView(libraryPane, libLp)
        } else {
            expandedContainer.addView(libraryPane, libLp)
            expandedContainer.addView(verticalDivider, dividerLp)
            expandedContainer.addView(sidebarSpacer, spacerLp)
        }
        addView(expandedContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        addView(splitHighlight, LayoutParams(0, 0, Gravity.TOP or Gravity.START))

        val columnLp = LayoutParams(dp(SIDEBAR_WIDTH_DP), LayoutParams.WRAP_CONTENT).apply {
            gravity = (if (isLeft) Gravity.START else Gravity.END) or Gravity.TOP
        }
        addView(column, columnLp)
        column.translationX = collapsedRestingTx()
        column.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop)) {
                post { updateColumnVerticalPosition() }
            }
        }

        dragPreview.visibility = GONE
        addView(dragPreview, LayoutParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP)))

        updateModeChrome()
        applyColumnChrome()

        setOnApplyWindowInsetsListener { _, insets ->
            val safe = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsets.Type.ime())
            safeInsetLeft = safe.left
            safeInsetTop = safe.top
            safeInsetRight = safe.right
            safeInsetBottom = safe.bottom
            imeInsetBottom = ime.bottom
            updateLayoutMetrics()
            insets
        }
    }

    // ------------------------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------------------------

    fun bindResidents(residents: List<SidebarApps.App>) {
        updateResidentApps(residents, scrollToBottom = false)
    }

    fun updateResidentApps(
        residents: List<SidebarApps.App>,
        scrollToBottom: Boolean
    ) {
        val prevCount = residentApps.size
        residentApps.clear()
        residentApps.addAll(residents)
        residentKeys.clear()
        for (app in residentApps) {
            residentKeys.add(SidebarApps.entryKey(app.userId, app.packageName))
        }
        rebuildSidebarIcons()
        if (scrollToBottom && residentApps.size > prevCount && residentContainer.childCount > 0) {
            val newest = residentContainer.getChildAt(residentContainer.childCount - 1)
            newest?.apply {
                scaleX = 0.4f
                scaleY = 0.4f
                alpha = 0f
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(ITEM_ADD_ANIM_MS)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
        if (libraryLoaded) {
            libraryAdapter.notifyDataSetChanged()
        }
        updateLayoutMetrics()
        if (scrollToBottom) {
            iconScroll.post { iconScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    fun bindLibrary(recents: List<SidebarApps.App>, allApps: List<SidebarApps.App>) {
        libraryRecentApps = recents
        libraryAllApps = allApps
        libraryLoaded = true
        libraryLoading.visibility = GONE
        refreshLibraryRows()
    }

    fun markShown(animate: Boolean) {
        shownAtUptime = SystemClock.uptimeMillis()
        dismissing = false
        slideAnimator?.cancel()
        dismissAnimator?.cancel()
        val restingTx = collapsedRestingTx()
        if (!animate) {
            column.translationX = restingTx
            column.alpha = 1f
            return
        }
        val widthPx = column.width.takeIf { it > 0 } ?: dp(SIDEBAR_WIDTH_DP)
        val offscreenTx = if (isLeft) -widthPx.toFloat() else widthPx.toFloat()
        column.translationX = offscreenTx
        column.alpha = 1f
        slideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SPRING_ANIM_MS
            interpolator = HarmonySpringInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                column.translationX = offscreenTx + (restingTx - offscreenTx) * v
            }
            start()
        }
    }

    /**
     * Smoothly glides the collapsed pill back off-screen (or fades out the expanded library)
     * before invoking [onEnd] so the controller can detach the overlay window.
     */
    fun animateDismiss(animate: Boolean, onEnd: () -> Unit) {
        if (dismissing) return
        dismissing = true
        hideKeyboard()
        removeCallbacks(splitLongPressRunnable)
        removeCallbacks(reorderLongPressRunnable)
        stopReorderAutoScroll()
        clearPendingShoveListener()
        finishPendingReorderSettle()
        slideAnimator?.cancel()
        libraryAnimator?.cancel()
        column.animate().cancel()

        if (!animate) {
            onEnd()
            return
        }

        if (mode == Mode.COLLAPSED) {
            val startTx = column.translationX
            val widthPx = (column.width.takeIf { it > 0 } ?: dp(SIDEBAR_WIDTH_DP)) + dp(8)
            val endTx = if (isLeft) -widthPx.toFloat() else widthPx.toFloat()
            dismissAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = DISMISS_ANIM_MS
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val f = anim.animatedFraction
                    column.translationX = startTx + (endTx - startTx) * f
                    column.alpha = 1f - 0.85f * f
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        onEnd()
                    }
                })
                start()
            }
        } else {
            val endTx = if (isLeft) -dp(24).toFloat() else dp(24).toFloat()
            val startBlur = libraryProgress
            dismissAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = EXPANDED_DISMISS_MS
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val f = anim.animatedFraction
                    val a = 1f - f
                    fullscreenBackdrop.alpha = a
                    expandedContainer.alpha = a
                    column.alpha = a
                    column.translationX = endTx * f
                    onWindowBlurProgress?.invoke(startBlur * a)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        onEnd()
                    }
                })
                start()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            updateLayoutMetrics()
        }
    }

    // ------------------------------------------------------------------------------------
    // Mode transitions (COLLAPSED <-> LIBRARY <-> EDIT)
    // ------------------------------------------------------------------------------------

    private fun onActionButtonClicked() {
        when (mode) {
            Mode.COLLAPSED -> enterLibraryMode()
            Mode.LIBRARY -> enterEditMode()
            Mode.EDIT -> exitEditMode()
        }
    }

    private fun enterLibraryMode() {
        if (mode != Mode.COLLAPSED) return
        mode = Mode.LIBRARY
        fullscreenBackdrop.visibility = VISIBLE
        expandedContainer.visibility = VISIBLE
        if (!libraryLoaded) {
            libraryLoading.visibility = VISIBLE
            libraryEmpty.visibility = GONE
        } else {
            refreshLibraryRows()
        }
        updateModeChrome()
        onLibraryOpened?.invoke()
        animateLibraryProgress(toExpanded = true)
    }

    private fun exitLibraryMode() {
        if (mode == Mode.COLLAPSED) return
        hideKeyboard()
        val wasEdit = mode == Mode.EDIT
        mode = Mode.COLLAPSED
        if (searchQuery.isNotEmpty()) {
            searchInput.setText("")
        }
        if (wasEdit) {
            rebuildSidebarIcons()
        }
        updateModeChrome()
        animateLibraryProgress(toExpanded = false)
    }

    private fun enterEditMode() {
        if (mode != Mode.LIBRARY) return
        mode = Mode.EDIT
        rebuildSidebarIcons()
        updateModeChrome()
        libraryAdapter.notifyDataSetChanged()
    }

    private fun exitEditMode() {
        if (mode != Mode.EDIT) return
        mode = Mode.LIBRARY
        rebuildSidebarIcons()
        updateModeChrome()
        libraryAdapter.notifyDataSetChanged()
    }

    private fun handleBackNavigation() {
        when (mode) {
            Mode.EDIT -> exitEditMode()
            Mode.LIBRARY -> exitLibraryMode()
            Mode.COLLAPSED -> onDismissRequested?.invoke()
        }
    }

    private fun updateModeChrome() {
        when (mode) {
            Mode.COLLAPSED -> {
                actionButtonIcon.setImageDrawable(allAppsIcon())
                actionButtonIcon.contentDescription = context.getString(R.string.all_apps_title)
            }

            Mode.LIBRARY -> {
                actionButtonIcon.setImageDrawable(editIcon())
                actionButtonIcon.contentDescription =
                    context.getString(R.string.library_edit_button)
            }

            Mode.EDIT -> {
                actionButtonIcon.setImageDrawable(doneIcon())
                actionButtonIcon.contentDescription =
                    context.getString(R.string.library_done_button)
            }
        }
    }

    private fun collapsedRestingTx(): Float {
        return if (isLeft) dp(COLLAPSED_EDGE_MARGIN_DP).toFloat() else -dp(COLLAPSED_EDGE_MARGIN_DP).toFloat()
    }

    /**
     * Switches the sidebar column between a floating frosted pill (progress=0) and a borderless
     * docked strip fused into the full-screen AOSP blur overlay (progress=1) with zero jumps.
     */
    private fun applyColumnChrome() {
        val pillAlpha = ((1f - libraryProgress) * 255f).toInt().coerceIn(0, 255)
        if (pillAlpha <= 2) {
            if (column.background != null) {
                column.background = null
            }
            column.elevation = 0f
        } else {
            val bg = columnBlurDrawable ?: pillFallbackDrawable
            if (column.background !== bg) {
                column.background = bg
            }
            bg.alpha = pillAlpha
            column.elevation = if (isNightMode()) 0f else dp(6) * (1f - libraryProgress)
        }
    }

    private fun applyLibraryVisualProgress(progress: Float) {
        libraryProgress = progress.coerceIn(0f, 1f)
        fullscreenBackdrop.alpha = libraryProgress
        expandedContainer.alpha = libraryProgress
        verticalDivider.alpha = libraryProgress
        val slideOffset = if (isLeft) -dp(32).toFloat() else dp(32).toFloat()
        libraryPane.translationX = slideOffset * (1f - libraryProgress)
        column.translationX = collapsedRestingTx() * (1f - libraryProgress)
        applyColumnChrome()
        onWindowBlurProgress?.invoke(libraryProgress)
    }

    private fun animateLibraryProgress(toExpanded: Boolean) {
        libraryAnimator?.cancel()
        slideAnimator?.cancel()
        column.animate().cancel()
        val start = libraryProgress
        val target = if (toExpanded) 1f else 0f
        val durationMs = if (toExpanded) LIBRARY_ENTER_MS else LIBRARY_EXIT_MS
        if (toExpanded) {
            fullscreenBackdrop.visibility = VISIBLE
            expandedContainer.visibility = VISIBLE
        }
        libraryAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = durationMs
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { anim ->
                applyLibraryVisualProgress(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    applyLibraryVisualProgress(target)
                    if (!toExpanded && mode == Mode.COLLAPSED) {
                        fullscreenBackdrop.visibility = GONE
                        expandedContainer.visibility = GONE
                        onLibraryClosed?.invoke()
                    }
                }
            })
            start()
        }
    }

    // ------------------------------------------------------------------------------------
    // Layout metrics & responsive sizing
    // ------------------------------------------------------------------------------------

    private fun updateLayoutMetrics() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val viewportHeight = if (height > 0) height else resources.displayMetrics.heightPixels
        val viewportWidth = if (width > 0) width else resources.displayMetrics.widthPixels
        val bottomInset = maxOf(safeInsetBottom, imeInsetBottom)
        val visualBottomGuard = maxOf(bottomInset, if (landscape) dp(12) else dp(28))

        // Keep column layout margins fixed at safeInset so expanding/collapsing animates purely via
        // GPU translationX (collapsedRestingTx <-> 0f) with zero layout jumps.
        val columnLp = column.layoutParams as LayoutParams
        if (columnLp.leftMargin != safeInsetLeft || columnLp.rightMargin != safeInsetRight || columnLp.bottomMargin != 0) {
            columnLp.leftMargin = safeInsetLeft
            columnLp.rightMargin = safeInsetRight
            columnLp.bottomMargin = 0
            column.layoutParams = columnLp
        }

        // Keep identical scrollable icon height in both collapsed and expanded modes so sidebar
        // icons stay rock-steady at the exact same Y coordinate during library open/close.
        val visibleItems = if (landscape) LANDSCAPE_VISIBLE_ITEMS else PORTRAIT_VISIBLE_ITEMS
        val stepPx = dp(ITEM_SIZE_DP + ITEM_GAP_DP)
        val desiredScrollHeight = (stepPx * visibleItems).toInt()
        val chromeHeight = column.paddingTop + column.paddingBottom +
            dp(ITEM_SIZE_DP + ACTION_TOP_GAP_DP)
        val availableScrollHeight = (viewportHeight - safeInsetTop - visualBottomGuard -
            chromeHeight - dp(24)).coerceAtLeast(dp(ITEM_SIZE_DP))
        iconScroll.maxHeightPx = min(desiredScrollHeight, availableScrollHeight)

        // Position column vertically around the gesture trigger Y, clamped inside safe insets
        column.measure(
            MeasureSpec.makeMeasureSpec(dp(SIDEBAR_WIDTH_DP), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(viewportHeight, MeasureSpec.AT_MOST)
        )
        updateColumnVerticalPosition()

        // Update full-screen library responsive padding (OpenHarmony: 5.5% <=400dp, 7% >400dp)
        val spacerWidth = dp(SIDEBAR_WIDTH_DP) + (if (isLeft) safeInsetLeft else safeInsetRight)
        val spacerLp = sidebarSpacer.layoutParams as LinearLayout.LayoutParams
        if (spacerLp.width != spacerWidth) {
            spacerLp.width = spacerWidth
            sidebarSpacer.layoutParams = spacerLp
        }

        val screenWidthDp = viewportWidth / resources.displayMetrics.density
        val allAppsWidthPx = (viewportWidth - spacerWidth).coerceAtLeast(dp(200))
        val padRate = if (screenWidthDp <= 400f) 0.055f else 0.07f
        val responsivePad = (allAppsWidthPx * padRate).toInt().coerceIn(dp(14), dp(48))
        val libPadLeft = if (isLeft) responsivePad else safeInsetLeft + responsivePad
        val libPadRight = if (isLeft) safeInsetRight + responsivePad else responsivePad
        libraryPane.setPadding(libPadLeft, safeInsetTop + dp(12), libPadRight, bottomInset)

        // Keep the vertical divider cleanly inside the status/nav safe area
        val divLp = verticalDivider.layoutParams as LinearLayout.LayoutParams
        val divTop = safeInsetTop + dp(16)
        val divBottom = visualBottomGuard + dp(16)
        if (divLp.topMargin != divTop || divLp.bottomMargin != divBottom) {
            divLp.topMargin = divTop
            divLp.bottomMargin = divBottom
            verticalDivider.layoutParams = divLp
        }

        // Responsive header: portrait stacks title over search; landscape places them side by side
        val sideBySide = landscape && (allAppsWidthPx - responsivePad * 2) >= dp(420)
        headerContainer.orientation = if (sideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val titleLp = titleRow.layoutParams as LinearLayout.LayoutParams
        val searchLp = searchBox.layoutParams as LinearLayout.LayoutParams
        if (sideBySide) {
            titleLp.width = 0
            titleLp.weight = 1f
            titleLp.bottomMargin = 0
            titleLp.marginEnd = dp(12)
            searchLp.width = dp(LANDSCAPE_SEARCH_WIDTH_DP)
            searchLp.weight = 0f
            searchLp.bottomMargin = 0
        } else {
            titleLp.width = LayoutParams.MATCH_PARENT
            titleLp.weight = 0f
            titleLp.bottomMargin = dp(10)
            titleLp.marginEnd = 0
            searchLp.width = LayoutParams.MATCH_PARENT
            searchLp.weight = 0f
            searchLp.bottomMargin = 0
        }
        titleRow.layoutParams = titleLp
        searchBox.layoutParams = searchLp

        val desiredSpan = if (landscape) LIBRARY_COLUMNS_LANDSCAPE else LIBRARY_COLUMNS_PORTRAIT
        if (libraryLayoutManager.spanCount != desiredSpan) {
            libraryLayoutManager.spanCount = desiredSpan
            libraryAdapter.notifyDataSetChanged()
        }
    }

    private fun updateColumnVerticalPosition() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val viewportHeight = if (height > 0) height else resources.displayMetrics.heightPixels
        val bottomInset = maxOf(safeInsetBottom, imeInsetBottom)
        val visualBottomGuard = maxOf(bottomInset, if (landscape) dp(12) else dp(28))
        val colHeight = column.measuredHeight.takeIf { it > 0 }
            ?: column.height.takeIf { it > 0 }
            ?: (iconScroll.maxHeightPx + column.paddingTop + column.paddingBottom +
                dp(ITEM_SIZE_DP + ACTION_TOP_GAP_DP))
        val minTop = safeInsetTop + dp(12)
        val maxTop = (viewportHeight - visualBottomGuard - colHeight - dp(12)).coerceAtLeast(minTop)
        val desiredTop = if (anchorY >= 0f) {
            (anchorY - colHeight / 2f).toInt().coerceIn(minTop, maxTop)
        } else {
            (minTop + maxTop) / 2
        }
        val lp = column.layoutParams as LayoutParams
        if (lp.topMargin != desiredTop) {
            lp.topMargin = desiredTop
            column.layoutParams = lp
        }
    }

    // ------------------------------------------------------------------------------------
    // Library pane setup & RecyclerView adapter
    // ------------------------------------------------------------------------------------

    private fun setUpLibraryPane() {
        libraryLayoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                return if (libraryAdapter.isHeader(position)) libraryLayoutManager.spanCount else 1
            }
        }

        titleRow.addView(backButton)
        titleRow.addView(
            libraryTitleView,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )

        val searchIcon = ImageView(context).apply {
            setImageDrawable(searchGlyphIcon())
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            }
        }

        clearSearchButton = ImageView(context).apply {
            setImageDrawable(clearGlyphIcon())
            visibility = GONE
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setOnClickListener { searchInput.setText("") }
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        }

        searchInput = EditText(context).apply {
            hint = context.getString(R.string.search_apps)
            setHintTextColor(secondaryForegroundColor())
            setTextColor(foregroundColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = null
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    searchQuery = s?.toString()?.trim()?.lowercase(Locale.getDefault()) ?: ""
                    clearSearchButton.visibility = if (searchQuery.isEmpty()) GONE else VISIBLE
                    if (libraryLoaded) {
                        refreshLibraryRows()
                    }
                }

                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

        searchBox.addView(searchIcon)
        searchBox.addView(searchInput)
        searchBox.addView(clearSearchButton)

        headerContainer.addView(
            titleRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        )
        headerContainer.addView(
            searchBox,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(40))
        )
        headerContainer.layoutParams = LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }

        val contentFrame = FadingEdgeFrameLayout(
            context,
            topFadePx = dp(18),
            bottomFadePx = dp(28),
            canScrollUp = { libraryRecycler.canScrollVertically(-1) },
            canScrollDown = { libraryRecycler.canScrollVertically(1) }
        ).apply {
            addView(libraryRecycler, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(libraryLoading, LayoutParams(dp(32), dp(32), Gravity.CENTER))
            addView(
                libraryEmpty,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        libraryRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                contentFrame.invalidate()
            }
        })

        libraryPane.addView(headerContainer)
        libraryPane.addView(contentFrame)
    }

    private sealed class LibraryRow {
        data class Header(val title: String) : LibraryRow()
        data class AppItem(val app: SidebarApps.App) : LibraryRow()
        data object BottomSpacer : LibraryRow()
    }

    private fun refreshLibraryRows() {
        val rows = ArrayList<LibraryRow>()
        if (searchQuery.isNotEmpty()) {
            val matches = libraryAllApps.filter {
                it.label.toString().lowercase(Locale.getDefault()).contains(searchQuery) ||
                    it.packageName.lowercase(Locale.getDefault()).contains(searchQuery)
            }
            if (matches.isNotEmpty()) {
                rows.add(LibraryRow.Header(context.getString(R.string.library_search_results)))
                for (app in matches) {
                    rows.add(LibraryRow.AppItem(app))
                }
            }
        } else {
            if (libraryRecentApps.isNotEmpty()) {
                rows.add(LibraryRow.Header(context.getString(R.string.library_recent_title)))
                for (app in libraryRecentApps) {
                    rows.add(LibraryRow.AppItem(app))
                }
            }
            if (libraryAllApps.isNotEmpty()) {
                rows.add(LibraryRow.Header(context.getString(R.string.library_section_title)))
                for (app in libraryAllApps) {
                    rows.add(LibraryRow.AppItem(app))
                }
            }
        }
        val hasContent = rows.isNotEmpty()
        if (hasContent) {
            rows.add(LibraryRow.BottomSpacer)
        }
        libraryAdapter.submit(rows)
        libraryEmpty.visibility = if (libraryLoaded && !hasContent) VISIBLE else GONE
    }

    private inner class LibraryAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var rows: List<LibraryRow> = emptyList()
        private val labelColor = foregroundColor()
        private val headerColor = secondaryForegroundColor()
        private val addBadgeDrawable = addBadgeIcon()

        fun submit(newRows: List<LibraryRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        fun isHeader(position: Int): Boolean {
            return when (rows.getOrNull(position)) {
                is LibraryRow.Header,
                LibraryRow.BottomSpacer -> true
                else -> false
            }
        }

        override fun getItemViewType(position: Int): Int {
            return when (rows[position]) {
                is LibraryRow.Header -> VIEW_TYPE_HEADER
                is LibraryRow.AppItem -> VIEW_TYPE_APP
                LibraryRow.BottomSpacer -> VIEW_TYPE_SPACER
            }
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == VIEW_TYPE_SPACER) {
                val spacer = View(context).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        dp(48)
                    )
                }
                return SpacerHolder(spacer)
            }
            if (viewType == VIEW_TYPE_HEADER) {
                val tv = TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(headerColor)
                    setPadding(dp(4), dp(12), dp(4), dp(6))
                    layoutParams = RecyclerView.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT
                    )
                }
                return HeaderHolder(tv)
            }

            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(2), dp(6), dp(2), dp(6))
                background = RippleDrawable(ColorStateList.valueOf(rippleColor()), null, null)
                isClickable = true
                layoutParams = RecyclerView.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                )
            }
            val iconBox = FrameLayout(context)
            val iconView = ImageView(context)
            iconBox.addView(
                iconView,
                LayoutParams(dp(LIBRARY_ICON_SIZE_DP), dp(LIBRARY_ICON_SIZE_DP), Gravity.CENTER)
            )
            val badge = ImageView(context).apply {
                setImageDrawable(addBadgeDrawable)
                visibility = GONE
            }
            iconBox.addView(badge, LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END))
            cell.addView(iconBox, LinearLayout.LayoutParams(dp(56), dp(56)))

            val labelView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(4), dp(2), 0)
                setTextColor(labelColor)
            }
            cell.addView(
                labelView,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
            return AppHolder(cell, iconView, badge, labelView)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                LibraryRow.BottomSpacer -> Unit
                is LibraryRow.Header -> (holder as HeaderHolder).title.text = row.title
                is LibraryRow.AppItem -> {
                    val app = row.app
                    val h = holder as AppHolder
                    val key = SidebarApps.entryKey(app.userId, app.packageName)
                    val pinned = key in residentKeys
                    h.icon.setImageDrawable(app.icon)
                    h.label.text = app.label
                    // OpenHarmony edit style: unpinned apps show a '+' badge at 100% opacity and
                    // add on tap; already-pinned apps hide '+' and dim to 60% with click blocked
                    // (removals happen exclusively via the red '−' badge in the sidebar).
                    h.badge.visibility = if (mode == Mode.EDIT && !pinned) VISIBLE else GONE
                    h.itemView.alpha = if (mode == Mode.EDIT && pinned) 0.60f else 1f
                    h.itemView.setTag(R.id.tag_library_app, app)
                    if (mode == Mode.EDIT && pinned) {
                        h.itemView.isClickable = false
                        h.itemView.setOnClickListener(null)
                    } else {
                        h.itemView.isClickable = true
                        h.itemView.setOnClickListener {
                            if (mode == Mode.EDIT) {
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                onAddResidentApp?.invoke(app)
                            } else {
                                hideKeyboard()
                                onAppClicked?.invoke(app)
                            }
                        }
                    }
                }
            }
        }
    }

    private class SpacerHolder(view: View) : RecyclerView.ViewHolder(view)
    private class HeaderHolder(val title: TextView) : RecyclerView.ViewHolder(title)
    private class AppHolder(
        root: View,
        val icon: ImageView,
        val badge: ImageView,
        val label: TextView
    ) : RecyclerView.ViewHolder(root)

    private fun hideKeyboard() {
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(windowToken, 0)
        searchInput.clearFocus()
    }

    // ------------------------------------------------------------------------------------
    // Sidebar icon builders (Resident apps)
    // ------------------------------------------------------------------------------------

    private fun rebuildSidebarIcons() {
        stopReorderAutoScroll()
        clearPendingShoveListener()
        finishPendingReorderSettle()
        residentContainer.removeAllViews()
        for (app in residentApps) {
            residentContainer.addView(buildSidebarIcon(app))
        }
    }

    private fun buildSidebarIcon(app: SidebarApps.App): FrameLayout {
        val container = FrameLayout(context)
        val image = ImageView(context).apply {
            setImageDrawable(app.icon)
            contentDescription = app.label
        }
        container.addView(
            image,
            LayoutParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP), Gravity.CENTER)
        )
        if (mode == Mode.EDIT) {
            val removeBadge = ImageView(context).apply {
                setImageDrawable(removeBadgeIcon())
            }
            container.addView(
                removeBadge,
                LayoutParams(dp(16), dp(16), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(2)
                    marginEnd = dp(2)
                }
            )
        }
        container.background = RippleDrawable(ColorStateList.valueOf(rippleColor()), null, null)
        container.isClickable = true
        container.tag = app
        container.setOnClickListener {
            if (mode == Mode.EDIT) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onRemoveResidentApp?.invoke(app)
            } else {
                hideKeyboard()
                onAppClicked?.invoke(app)
            }
        }
        container.layoutParams = LinearLayout.LayoutParams(
            dp(ITEM_SIZE_DP), dp(ITEM_SIZE_DP)
        ).apply { bottomMargin = dp(ITEM_GAP_DP) }
        return container
    }

    // ------------------------------------------------------------------------------------
    // Vertical drag-to-reorder (with OnPreDrawListener shove animation & hysteresis)
    // ------------------------------------------------------------------------------------

    private fun startReorderDrag(allowSplitTransition: Boolean) {
        if (reordering || splitDragging) return
        val hitIndex = reorderPendingIndex.takeIf { it in 0 until residentApps.size }
            ?: findResidentIndexAt(downX, downY)
        if (hitIndex < 0 || hitIndex >= residentApps.size) return
        if (!allowSplitTransition && residentApps.size < 2) return
        val child = residentContainer.getChildAt(hitIndex) ?: return
        val app = residentApps[hitIndex]

        finishPendingReorderSettle()
        reordering = true
        reorderCanSplit = allowSplitTransition
        reorderIndex = hitIndex
        reorderStartIndex = hitIndex
        reorderDraggedView = child
        reorderDragApp = app
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        cancelChildTouch()

        child.animate().cancel()
        child.translationY = 0f
        child.visibility = INVISIBLE

        val rootLoc = IntArray(2)
        val childLoc = IntArray(2)
        getLocationInWindow(rootLoc)
        child.getLocationInWindow(childLoc)
        val halfW = (if (dragPreview.width > 0) dragPreview.width else dp(ICON_SIZE_DP)) / 2f
        val halfH = (if (dragPreview.height > 0) dragPreview.height else dp(ICON_SIZE_DP)) / 2f
        val startX = (childLoc[0] - rootLoc[0]) + child.width / 2f - halfW
        val startY = (childLoc[1] - rootLoc[1]) + child.height / 2f - halfH

        dragPreview.animate().cancel()
        dragPreview.setImageDrawable(app.icon.constantState?.newDrawable()?.mutate() ?: app.icon)
        dragPreview.visibility = VISIBLE
        dragPreview.translationX = startX
        dragPreview.translationY = startY
        dragPreview.alpha = 1f
        dragPreview.scaleX = 1f
        dragPreview.scaleY = 1f
        dragPreview.animate()
            .scaleX(DRAG_LIFT_SCALE)
            .scaleY(DRAG_LIFT_SCALE)
            .alpha(0.96f)
            .setDuration(DRAG_LIFT_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()

        startReorderAutoScroll()
    }

    private fun updateReorderDrag(x: Float, y: Float) {
        lastTouchX = x
        lastTouchY = y
        val colCenterX = column.left + column.translationX + column.width / 2f

        if (reorderCanSplit && abs(x - colCenterX) > column.width * 0.5f + dp(SPLIT_ESCAPE_DP)) {
            transitionReorderToSplit(x, y)
            return
        }

        moveReorderPreview(x, y)
        evaluateReorderSwap(y)
    }

    private fun transitionReorderToSplit(x: Float, y: Float) {
        val app = reorderDragApp ?: return
        stopReorderAutoScroll()
        clearPendingShoveListener()

        // Revert any tentative vertical reorder before switching to split-screen drag so pulling
        // an icon diagonally out of the sidebar never scrambles the resident list.
        if (reorderIndex in 0 until residentApps.size &&
            reorderStartIndex in 0 until residentApps.size &&
            reorderIndex != reorderStartIndex
        ) {
            val movedApp = residentApps.removeAt(reorderIndex)
            residentApps.add(reorderStartIndex, movedApp)
            val movedView = residentContainer.getChildAt(reorderIndex)
            if (movedView != null) {
                residentContainer.removeViewAt(reorderIndex)
                residentContainer.addView(movedView, reorderStartIndex)
            }
        }
        reorderDraggedView?.visibility = VISIBLE
        reorderDraggedView = null
        reorderDragApp = null
        reordering = false
        reorderCanSplit = false
        reorderIndex = -1
        reorderStartIndex = -1

        splitDragging = true
        splitDragApp = app
        dragFromLibrary = false
        activeSplitZone = SplitZone.NONE
        hideKeyboard()

        column.animate().cancel()
        column.animate().alpha(0.25f).setDuration(140L).start()
        if (mode != Mode.COLLAPSED) {
            expandedContainer.animate().cancel()
            fullscreenBackdrop.animate().cancel()
            expandedContainer.animate().alpha(0.18f).setDuration(140L).start()
            fullscreenBackdrop.animate().alpha(0.22f).setDuration(140L).start()
        }
        dragPreview.animate().cancel()
        dragPreview.scaleX = 1.12f
        dragPreview.scaleY = 1.12f
        dragPreview.alpha = 0.94f
        moveSplitPreview(x, y)
        updateSplitState(x, y)
    }

    private fun evaluateReorderSwap(y: Float) {
        if (!reordering || residentApps.size < 2) return
        val rootLoc = IntArray(2)
        val resLoc = IntArray(2)
        getLocationInWindow(rootLoc)
        residentContainer.getLocationInWindow(resLoc)
        val localY = (y + rootLoc[1]) - resLoc[1]

        val targetIndex = findTargetResidentIndex(localY)
        if (targetIndex < 0 || targetIndex == reorderIndex || targetIndex >= residentApps.size) {
            return
        }

        val beforeTops = captureResidentVisualTops()
        val movedApp = residentApps.removeAt(reorderIndex)
        residentApps.add(targetIndex, movedApp)

        val movedView = residentContainer.getChildAt(reorderIndex)
        if (movedView != null) {
            residentContainer.removeViewAt(reorderIndex)
            residentContainer.addView(movedView, targetIndex)
        }
        reorderIndex = targetIndex
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        scheduleResidentShove(beforeTops)
    }

    private fun moveReorderPreview(x: Float, y: Float) {
        val colCenterX = column.left + column.translationX + column.width / 2f
        val dampedX = colCenterX + ((x - colCenterX) * 0.22f)
            .coerceIn(-dp(12).toFloat(), dp(12).toFloat())
        val halfW = (if (dragPreview.width > 0) dragPreview.width else dp(ICON_SIZE_DP)) / 2f
        val halfH = (if (dragPreview.height > 0) dragPreview.height else dp(ICON_SIZE_DP)) / 2f
        dragPreview.translationX = dampedX - halfW
        dragPreview.translationY = y - halfH
    }

    /** Captures each resident view's live visual Y (`top + translationY`) before reordering. */
    private fun captureResidentVisualTops(): Map<String, Float> {
        val result = HashMap<String, Float>(residentContainer.childCount)
        for (i in 0 until residentContainer.childCount) {
            val child = residentContainer.getChildAt(i) ?: continue
            val app = child.tag as? SidebarApps.App ?: continue
            result[SidebarApps.entryKey(app.userId, app.packageName)] =
                child.top + child.translationY
        }
        return result
    }

    /**
     * Runs the shove animation on the exact pre-draw pass immediately after `residentContainer`
     * finishes laying out its reordered children, eliminating both the `post()`-before-layout bug
     * and any single-frame jump.
     */
    private fun scheduleResidentShove(beforeTops: Map<String, Float>) {
        clearPendingShoveListener()
        val vto = residentContainer.viewTreeObserver
        if (!vto.isAlive) return
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                clearPendingShoveListener()
                for (i in 0 until residentContainer.childCount) {
                    val child = residentContainer.getChildAt(i) ?: continue
                    if (child === reorderDraggedView) continue
                    val app = child.tag as? SidebarApps.App ?: continue
                    val prevY = beforeTops[SidebarApps.entryKey(app.userId, app.packageName)]
                        ?: continue
                    val dy = prevY - child.top
                    if (abs(dy) < 0.5f) continue
                    child.animate().cancel()
                    child.translationY = dy
                    child.animate()
                        .translationY(0f)
                        .setDuration(SHOVE_ANIM_MS)
                        .setInterpolator(shoveInterpolator)
                        .start()
                }
                return true
            }
        }
        pendingShoveListener = listener
        vto.addOnPreDrawListener(listener)
    }

    private fun clearPendingShoveListener() {
        val listener = pendingShoveListener ?: return
        pendingShoveListener = null
        val vto = residentContainer.viewTreeObserver
        if (vto.isAlive) {
            vto.removeOnPreDrawListener(listener)
        }
    }

    private fun startReorderAutoScroll() {
        if (!reorderAutoScrolling) {
            reorderAutoScrolling = true
            postOnAnimation(reorderAutoScrollRunnable)
        }
    }

    private fun stopReorderAutoScroll() {
        if (reorderAutoScrolling) {
            reorderAutoScrolling = false
            removeCallbacks(reorderAutoScrollRunnable)
        }
    }

    private fun finishReorderDrag(commit: Boolean) {
        stopReorderAutoScroll()
        clearPendingShoveListener()

        if (!commit &&
            reorderIndex in 0 until residentApps.size &&
            reorderStartIndex in 0 until residentApps.size &&
            reorderIndex != reorderStartIndex
        ) {
            val movedApp = residentApps.removeAt(reorderIndex)
            residentApps.add(reorderStartIndex, movedApp)
            val movedView = residentContainer.getChildAt(reorderIndex)
            if (movedView != null) {
                residentContainer.removeViewAt(reorderIndex)
                residentContainer.addView(movedView, reorderStartIndex)
            }
        }

        val changed = commit && reorderIndex >= 0 && reorderIndex != reorderStartIndex
        val targetView = reorderDraggedView
        reorderDraggedView = null
        reorderDragApp = null
        reordering = false
        reorderCanSplit = false
        reorderIndex = -1
        reorderStartIndex = -1

        if (changed) {
            onReorderResidentApps?.invoke(ArrayList(residentApps))
        }

        if (targetView == null || !commit) {
            targetView?.visibility = VISIBLE
            dragPreview.animate().cancel()
            dragPreview.visibility = GONE
            dragPreview.scaleX = 1f
            dragPreview.scaleY = 1f
            dragPreview.alpha = 1f
            return
        }

        // Glide the lifted preview smoothly into the final slot's exact coordinates before revealing.
        reorderSettlingView = targetView
        val rootLoc = IntArray(2)
        val slotLoc = IntArray(2)
        getLocationInWindow(rootLoc)
        targetView.getLocationInWindow(slotLoc)
        val halfW = (if (dragPreview.width > 0) dragPreview.width else dp(ICON_SIZE_DP)) / 2f
        val halfH = (if (dragPreview.height > 0) dragPreview.height else dp(ICON_SIZE_DP)) / 2f
        val destX = (slotLoc[0] - rootLoc[0]) + targetView.width / 2f - halfW
        val destY = (slotLoc[1] - rootLoc[1]) + targetView.height / 2f - halfH

        dragPreview.animate().cancel()
        dragPreview.animate()
            .translationX(destX)
            .translationY(destY)
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(DRAG_SETTLE_MS)
            .setInterpolator(shoveInterpolator)
            .withEndAction {
                if (reorderSettlingView === targetView) {
                    finishPendingReorderSettle()
                }
            }
            .start()
    }

    private fun finishPendingReorderSettle() {
        val settling = reorderSettlingView ?: return
        reorderSettlingView = null
        settling.visibility = VISIBLE
        dragPreview.animate().cancel()
        dragPreview.visibility = GONE
        dragPreview.scaleX = 1f
        dragPreview.scaleY = 1f
        dragPreview.alpha = 1f
    }

    private fun findResidentIndexAt(x: Float, y: Float): Int {
        if (!isInsideView(column, x, y)) return -1
        val panelLoc = IntArray(2)
        val scrollLoc = IntArray(2)
        val childLoc = IntArray(2)
        getLocationInWindow(panelLoc)
        iconScroll.getLocationInWindow(scrollLoc)
        val winY = y + panelLoc[1]
        if (winY < scrollLoc[1] || winY > scrollLoc[1] + iconScroll.height) return -1
        val halfGap = dp(ITEM_GAP_DP) / 2f
        for (i in 0 until residentContainer.childCount) {
            val child = residentContainer.getChildAt(i) ?: continue
            child.getLocationInWindow(childLoc)
            if (winY >= childLoc[1] - halfGap && winY <= childLoc[1] + child.height + halfGap) {
                return i
            }
        }
        return -1
    }

    /**
     * Resolves the target resident index from un-translated layout coordinates (`child.top` /
     * `child.bottom`) with a 32% entry hysteresis band so active shove animations never cause
     * ping-pong swap oscillation.
     */
    private fun findTargetResidentIndex(localY: Float): Int {
        val count = residentContainer.childCount
        if (count == 0) return -1
        var bestIndex = -1
        var bestDist = Float.MAX_VALUE
        for (i in 0 until count) {
            val child = residentContainer.getChildAt(i) ?: continue
            val centerY = (child.top + child.bottom) * 0.5f
            val dist = abs(localY - centerY)
            if (dist < bestDist) {
                bestDist = dist
                bestIndex = i
            }
        }
        if (bestIndex < 0 || bestIndex == reorderIndex) return bestIndex
        val candidate = residentContainer.getChildAt(bestIndex) ?: return reorderIndex
        val inset = candidate.height * REORDER_HYSTERESIS_FRACTION
        return if (bestIndex > reorderIndex) {
            if (localY >= candidate.top + inset) bestIndex else reorderIndex
        } else {
            if (localY <= candidate.bottom - inset) bestIndex else reorderIndex
        }
    }

    // ------------------------------------------------------------------------------------
    // Drag-to-split layer (enabled in COLLAPSED and LIBRARY modes)
    // ------------------------------------------------------------------------------------

    private fun setUpSplitLayer() {
        val accent = accentColor()
        splitHighlight.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor((accent and 0x00FFFFFF) or (0x2E shl 24))
            setStroke(dp(2), (accent and 0x00FFFFFF) or (0xCC shl 24))
        }
        splitHighlight.visibility = GONE
    }

    private fun startSplitDrag() {
        if (splitDragging || mode == Mode.EDIT) return
        val hit = findAppAt(downX, downY) ?: return
        splitDragging = true
        splitDragApp = hit.first
        dragFromLibrary = hit.second
        activeSplitZone = SplitZone.NONE
        hideKeyboard()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        cancelChildTouch()

        column.alpha = 0.25f
        if (mode != Mode.COLLAPSED) {
            expandedContainer.alpha = 0.18f
            fullscreenBackdrop.alpha = 0.22f
        }
        dragPreview.setImageDrawable(
            hit.first.icon.constantState?.newDrawable()?.mutate() ?: hit.first.icon
        )
        dragPreview.visibility = VISIBLE
        dragPreview.alpha = 0.94f
        dragPreview.scaleX = 1.05f
        dragPreview.scaleY = 1.05f
        moveSplitPreview(downX, downY)
        updateSplitState(downX, downY)
    }

    private fun cancelChildTouch() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun updateSplitDrag(x: Float, y: Float) {
        moveSplitPreview(x, y)
        updateSplitState(x, y)
    }

    private fun moveSplitPreview(x: Float, y: Float) {
        val halfW = (if (dragPreview.width > 0) dragPreview.width else dp(ICON_SIZE_DP)) / 2f
        val halfH = (if (dragPreview.height > 0) dragPreview.height else dp(ICON_SIZE_DP)) / 2f
        dragPreview.translationX = x - halfW
        dragPreview.translationY = y - halfH
    }

    private fun updateSplitState(x: Float, y: Float) {
        val zone = resolveSplitZone(x, y)
        if (zone == activeSplitZone && (zone == SplitZone.NONE) == (splitHighlight.visibility == GONE)) {
            return
        }
        activeSplitZone = zone
        if (zone == SplitZone.NONE) {
            splitHighlight.visibility = GONE
            return
        }

        val screenW = if (width > 0) width else resources.displayMetrics.widthPixels
        val screenH = if (height > 0) height else resources.displayMetrics.heightPixels
        val margin = dp(SPLIT_PREVIEW_MARGIN_DP)
        val halfGap = dp(SPLIT_PREVIEW_GAP_DP) / 2
        val usableLeft = safeInsetLeft + margin
        val usableTop = safeInsetTop + margin
        val usableRight = (screenW - safeInsetRight - margin).coerceAtLeast(usableLeft + 1)
        val usableBottom = (screenH - safeInsetBottom - margin).coerceAtLeast(usableTop + 1)
        val landscape = screenW > screenH

        val left: Int
        val top: Int
        val right: Int
        val bottom: Int
        if (landscape) {
            val midX = (usableLeft + usableRight) / 2
            top = usableTop
            bottom = usableBottom
            if (zone == SplitZone.TOP_OR_LEFT) {
                left = usableLeft
                right = (midX - halfGap).coerceAtLeast(left + 1)
            } else {
                left = (midX + halfGap).coerceAtMost(usableRight - 1)
                right = usableRight
            }
        } else {
            val midY = (usableTop + usableBottom) / 2
            left = usableLeft
            right = usableRight
            if (zone == SplitZone.TOP_OR_LEFT) {
                top = usableTop
                bottom = (midY - halfGap).coerceAtLeast(top + 1)
            } else {
                top = (midY + halfGap).coerceAtMost(usableBottom - 1)
                bottom = usableBottom
            }
        }

        val lp = splitHighlight.layoutParams as LayoutParams
        lp.width = right - left
        lp.height = bottom - top
        lp.leftMargin = left
        lp.topMargin = top
        splitHighlight.layoutParams = lp
        splitHighlight.visibility = VISIBLE
    }

    private fun resolveSplitZone(x: Float, y: Float): SplitZone {
        if (dragFromLibrary) {
            if (hypot((x - downX).toDouble(), (y - downY).toDouble()) < dp(LIBRARY_DRAG_CANCEL_DP)) {
                return SplitZone.NONE
            }
        } else if (isInsideView(column, x, y)) {
            return SplitZone.NONE
        }
        val screenW = (if (width > 0) width else resources.displayMetrics.widthPixels).toFloat()
        val screenH = (if (height > 0) height else resources.displayMetrics.heightPixels).toFloat()
        return if (screenW > screenH) {
            if (x < screenW / 2f) SplitZone.TOP_OR_LEFT else SplitZone.BOTTOM_OR_RIGHT
        } else {
            if (y < screenH / 2f) SplitZone.TOP_OR_LEFT else SplitZone.BOTTOM_OR_RIGHT
        }
    }

    private fun finishSplitDrag(x: Float, y: Float) {
        val app = splitDragApp
        val zone = resolveSplitZone(x, y)
        cleanupSplitDrag()
        if (app != null && zone != SplitZone.NONE) {
            onSplitDrop?.invoke(app, zone)
        }
    }

    private fun cleanupSplitDrag() {
        splitDragging = false
        dragFromLibrary = false
        splitDragApp = null
        activeSplitZone = SplitZone.NONE
        column.animate().cancel()
        expandedContainer.animate().cancel()
        fullscreenBackdrop.animate().cancel()
        column.alpha = 1f
        expandedContainer.alpha = if (mode == Mode.COLLAPSED) libraryProgress else 1f
        fullscreenBackdrop.alpha = if (mode == Mode.COLLAPSED) libraryProgress else 1f
        dragPreview.animate().cancel()
        dragPreview.visibility = GONE
        dragPreview.scaleX = 1f
        dragPreview.scaleY = 1f
        dragPreview.alpha = 1f
        splitHighlight.visibility = GONE
    }

    private fun isInsideView(target: View, x: Float, y: Float): Boolean {
        if (target.visibility != VISIBLE || target.width <= 0 || target.height <= 0) return false
        val rootLoc = IntArray(2)
        val targetLoc = IntArray(2)
        getLocationInWindow(rootLoc)
        target.getLocationInWindow(targetLoc)
        val winX = x + rootLoc[0]
        val winY = y + rootLoc[1]
        return winX >= targetLoc[0] && winX <= targetLoc[0] + target.width &&
            winY >= targetLoc[1] && winY <= targetLoc[1] + target.height
    }

    private fun findAppAt(x: Float, y: Float): Pair<SidebarApps.App, Boolean>? {
        val panelLoc = IntArray(2)
        val childLoc = IntArray(2)
        getLocationInWindow(panelLoc)
        val winX = x + panelLoc[0]
        val winY = y + panelLoc[1]

        if (isInsideView(column, x, y)) {
            val scrollLoc = IntArray(2)
            iconScroll.getLocationInWindow(scrollLoc)
            if (winY >= scrollLoc[1] && winY <= scrollLoc[1] + iconScroll.height) {
                val halfGap = dp(ITEM_GAP_DP) / 2f
                for (i in 0 until residentContainer.childCount) {
                    val child = residentContainer.getChildAt(i)
                    val app = child.tag as? SidebarApps.App ?: continue
                    child.getLocationInWindow(childLoc)
                    if (winY >= childLoc[1] - halfGap &&
                        winY <= childLoc[1] + child.height + halfGap
                    ) {
                        return app to false
                    }
                }
            }
        }

        if (mode == Mode.LIBRARY && isInsideView(libraryRecycler, x, y)) {
            for (i in 0 until libraryRecycler.childCount) {
                val child = libraryRecycler.getChildAt(i) ?: continue
                val app = child.getTag(R.id.tag_library_app) as? SidebarApps.App ?: continue
                child.getLocationInWindow(childLoc)
                if (winX >= childLoc[0] && winX < childLoc[0] + child.width &&
                    winY >= childLoc[1] && winY < childLoc[1] + child.height
                ) {
                    return app to true
                }
            }
        }
        return null
    }

    // ------------------------------------------------------------------------------------
    // Touch & key handling
    // ------------------------------------------------------------------------------------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (dismissing) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastTouchX = ev.x
                lastTouchY = ev.y
                reorderPendingIndex = -1
                edgeSwiping = false
                edgeSwipeStartedOnColumn = mode == Mode.COLLAPSED && isInsideView(column, ev.x, ev.y)
                if (mode == Mode.COLLAPSED && !splitDragging && !reordering && !edgeSwipeStartedOnColumn) {
                    if (SystemClock.uptimeMillis() - shownAtUptime > OUTSIDE_GRACE_MS) {
                        onDismissRequested?.invoke()
                    }
                    return true
                }
                if (!reordering && !splitDragging) {
                    val residentIdx = findResidentIndexAt(ev.x, ev.y)
                    if (residentIdx >= 0) {
                        reorderPendingIndex = residentIdx
                        val delay = if (mode == Mode.EDIT) {
                            REORDER_LONG_PRESS_MS
                        } else {
                            COLLAPSED_REORDER_LONG_PRESS_MS
                        }
                        postDelayed(reorderLongPressRunnable, delay)
                    } else if (mode != Mode.EDIT && findAppAt(ev.x, ev.y) != null) {
                        postDelayed(splitLongPressRunnable, SPLIT_LONG_PRESS_MS)
                    }
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_MOVE -> {
                lastTouchX = ev.x
                lastTouchY = ev.y
                if (reordering) {
                    updateReorderDrag(ev.x, ev.y)
                    return true
                }
                if (splitDragging) {
                    updateSplitDrag(ev.x, ev.y)
                    return true
                }
                val dx = ev.x - downX
                val dy = ev.y - downY
                // In edit mode, when the sidebar doesn't need scrolling, dragging vertically on a
                // resident icon starts reordering immediately with zero hold wait.
                if (mode == Mode.EDIT && reorderPendingIndex >= 0 &&
                    !iconScroll.canScrollVertically(-1) && !iconScroll.canScrollVertically(1) &&
                    abs(dy) > touchSlop && abs(dy) > abs(dx)
                ) {
                    removeCallbacks(reorderLongPressRunnable)
                    startReorderDrag(allowSplitTransition = false)
                    if (reordering) {
                        updateReorderDrag(ev.x, ev.y)
                        return true
                    }
                }
                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    removeCallbacks(splitLongPressRunnable)
                }
                if (abs(dx) > reorderStartSlop || abs(dy) > reorderStartSlop) {
                    removeCallbacks(reorderLongPressRunnable)
                    reorderPendingIndex = -1
                }
                // OpenHarmony swipe-toward-edge dismiss on collapsed sidebar pill
                if (mode == Mode.COLLAPSED && edgeSwipeStartedOnColumn) {
                    val towardEdge = if (isLeft) -dx else dx
                    if (!edgeSwiping && towardEdge > touchSlop && towardEdge > abs(dy) * 1.35f) {
                        edgeSwiping = true
                        removeCallbacks(reorderLongPressRunnable)
                        removeCallbacks(splitLongPressRunnable)
                        reorderPendingIndex = -1
                        cancelChildTouch()
                    }
                    if (edgeSwiping) {
                        val clamped = towardEdge.coerceAtLeast(0f)
                        val base = collapsedRestingTx()
                        column.translationX = base + if (isLeft) -clamped else clamped
                        return true
                    }
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(splitLongPressRunnable)
                removeCallbacks(reorderLongPressRunnable)
                reorderPendingIndex = -1
                if (edgeSwiping) {
                    edgeSwiping = false
                    edgeSwipeStartedOnColumn = false
                    val towardEdge = if (isLeft) -(ev.x - downX) else (ev.x - downX)
                    if (towardEdge >= dp(EDGE_DISMISS_SWIPE_DP)) {
                        onDismissRequested?.invoke()
                    } else {
                        column.animate()
                            .translationX(collapsedRestingTx())
                            .setDuration(DOCK_SHIFT_MS)
                            .setInterpolator(HarmonySpringInterpolator())
                            .start()
                    }
                    return true
                }
                edgeSwipeStartedOnColumn = false
                if (reordering) {
                    finishReorderDrag(commit = true)
                    return true
                }
                if (splitDragging) {
                    finishSplitDrag(ev.x, ev.y)
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(splitLongPressRunnable)
                removeCallbacks(reorderLongPressRunnable)
                reorderPendingIndex = -1
                if (edgeSwiping) {
                    edgeSwiping = false
                    column.translationX = collapsedRestingTx()
                }
                edgeSwipeStartedOnColumn = false
                if (reordering) {
                    finishReorderDrag(commit = false)
                    return true
                }
                if (splitDragging) {
                    cleanupSplitDrag()
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            handleBackNavigation()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(splitLongPressRunnable)
        removeCallbacks(reorderLongPressRunnable)
        stopReorderAutoScroll()
        clearPendingShoveListener()
        finishPendingReorderSettle()
        slideAnimator?.cancel()
        slideAnimator = null
        dismissAnimator?.cancel()
        dismissAnimator = null
        libraryAnimator?.cancel()
        libraryAnimator = null
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------------------------
    // Vector-style canvas drawables
    // ------------------------------------------------------------------------------------

    private fun allAppsIcon(): Drawable {
        val size = dp(ACTION_ICON_SIZE_DP)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        paint.color = buttonPillColor()
        val r = size * 0.28f
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), r, r, paint)

        paint.color = Color.WHITE
        val pad = size * 0.24f
        val gap = size * 0.10f
        val cell = (size - pad * 2 - gap) / 2f
        val cr = cell * 0.30f
        for (row in 0..1) {
            for (col in 0..1) {
                val left = pad + col * (cell + gap)
                val top = pad + row * (cell + gap)
                canvas.drawRoundRect(RectF(left, top, left + cell, top + cell), cr, cr, paint)
            }
        }
        return BitmapDrawable(resources, bitmap)
    }

    private fun editIcon(): Drawable {
        val size = dp(ACTION_ICON_SIZE_DP)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        paint.color = buttonPillColor()
        val r = size * 0.28f
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), r, r, paint)

        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.strokeWidth = dp(2).toFloat()
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND

        val box = Path().apply {
            moveTo(size * 0.56f, size * 0.30f)
            lineTo(size * 0.32f, size * 0.30f)
            quadTo(size * 0.27f, size * 0.30f, size * 0.27f, size * 0.35f)
            lineTo(size * 0.27f, size * 0.68f)
            quadTo(size * 0.27f, size * 0.73f, size * 0.32f, size * 0.73f)
            lineTo(size * 0.65f, size * 0.73f)
            quadTo(size * 0.70f, size * 0.73f, size * 0.70f, size * 0.68f)
            lineTo(size * 0.70f, size * 0.44f)
        }
        canvas.drawPath(box, paint)
        canvas.drawLine(size * 0.48f, size * 0.52f, size * 0.73f, size * 0.27f, paint)
        return BitmapDrawable(resources, bitmap)
    }

    private fun doneIcon(): Drawable {
        val size = dp(ACTION_ICON_SIZE_DP)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        paint.color = accentColor()
        val r = size * 0.28f
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), r, r, paint)

        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.strokeWidth = dp(2).toFloat() * 1.15f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val check = Path().apply {
            moveTo(size * 0.30f, size * 0.52f)
            lineTo(size * 0.44f, size * 0.66f)
            lineTo(size * 0.71f, size * 0.36f)
        }
        canvas.drawPath(check, paint)
        return BitmapDrawable(resources, bitmap)
    }

    private fun backArrowIcon(): Drawable {
        val size = dp(20)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = foregroundColor()
            strokeWidth = dp(2).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val cy = size / 2f
        canvas.drawLine(size * 0.24f, cy, size * 0.78f, cy, paint)
        val head = Path().apply {
            moveTo(size * 0.46f, size * 0.24f)
            lineTo(size * 0.22f, cy)
            lineTo(size * 0.46f, size * 0.76f)
        }
        canvas.drawPath(head, paint)
        return BitmapDrawable(resources, bitmap)
    }

    private fun searchGlyphIcon(): Drawable {
        val size = dp(18)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = secondaryForegroundColor()
            strokeWidth = dp(2).toFloat() * 0.85f
            strokeCap = Paint.Cap.ROUND
        }
        val radius = size * 0.28f
        val cx = size * 0.44f
        val cy = size * 0.44f
        canvas.drawCircle(cx, cy, radius, paint)
        canvas.drawLine(cx + radius * 0.72f, cy + radius * 0.72f, size * 0.84f, size * 0.84f, paint)
        return BitmapDrawable(resources, bitmap)
    }

    private fun clearGlyphIcon(): Drawable {
        val size = dp(18)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = secondaryForegroundColor()
            strokeWidth = dp(2).toFloat() * 0.85f
            strokeCap = Paint.Cap.ROUND
        }
        val p = size * 0.28f
        canvas.drawLine(p, p, size - p, size - p, paint)
        canvas.drawLine(size - p, p, p, size - p, paint)
        return BitmapDrawable(resources, bitmap)
    }

    private fun addBadgeIcon(): Drawable {
        val size = dp(18)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        paint.color = accentColor()
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)

        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.strokeWidth = dp(2).toFloat() * 0.9f
        paint.strokeCap = Paint.Cap.ROUND
        val arm = size * 0.24f
        canvas.drawLine(size / 2f - arm, size / 2f, size / 2f + arm, size / 2f, paint)
        canvas.drawLine(size / 2f, size / 2f - arm, size / 2f, size / 2f + arm, paint)
        return BitmapDrawable(resources, bitmap)
    }

    private fun removeBadgeIcon(): Drawable {
        val size = dp(16)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        paint.color = 0xFFD93025.toInt()
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)

        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.strokeWidth = dp(2).toFloat() * 0.85f
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(size * 0.30f, size / 2f, size * 0.70f, size / 2f, paint)
        return BitmapDrawable(resources, bitmap)
    }

    // ------------------------------------------------------------------------------------
    // AOSP / AviumUI native blur & DayNight theming
    // ------------------------------------------------------------------------------------

    /** Uses AOSP platform BackgroundBlurDrawable for the collapsed frosted pill. */
    private fun installBlurBackground(view: View): Drawable? {
        val root = view.viewRootImpl ?: return null
        return try {
            val blur = root.createBackgroundBlurDrawable()
            blur.setCornerRadius(dp(PANEL_CORNER_RADIUS_DP).toFloat())
            blur.setBlurRadius(dp(PANEL_BLUR_RADIUS_DP))
            blur.setColor(pillSurfaceColor())
            blur
        } catch (e: Throwable) {
            Log.w(TAG, "Background blur unavailable, keeping plain background", e)
            null
        }
    }

    private fun pillFallbackBackground(): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(PANEL_CORNER_RADIUS_DP).toFloat()
            setColor(pillSurfaceColor())
        }
    }

    private fun backCircleDrawable(): RippleDrawable {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (isNightMode()) 0x22FFFFFF else 0x14000000)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor()), bg, mask)
    }

    private fun buttonPillColor(): Int {
        return if (isNightMode()) 0x44FFFFFF else 0x55444444
    }

    private fun dividerColor(): Int {
        return if (isNightMode()) 0x33FFFFFF else 0x26000000
    }

    /** Soft vertical divider that fades gently at top and bottom ends. */
    private fun verticalDividerDrawable(): GradientDrawable {
        val mid = dividerColor()
        val clear = mid and 0x00FFFFFF
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(clear, mid, mid, clear)
        )
    }

    private fun pillSurfaceColor(): Int {
        val surface = resolveThemeColor(android.R.attr.colorBackground, 0xFFFFFFFF.toInt())
        val alpha = ((surface ushr 24) and 0xFF).let { if (it == 0xFF) PILL_ALPHA else it }
        return (surface and 0x00FFFFFF) or (alpha shl 24)
    }

    private fun expandedBackdropColor(): Int {
        val surface = resolveThemeColor(android.R.attr.colorBackground, 0xFF000000.toInt())
        return (surface and 0x00FFFFFF) or (EXPANDED_SCRIM_ALPHA shl 24)
    }

    private fun foregroundColor(): Int {
        return resolveThemeColor(android.R.attr.textColorPrimary, Color.WHITE)
    }

    private fun secondaryForegroundColor(): Int {
        val base = foregroundColor()
        return (base and 0x00FFFFFF) or (0x99 shl 24)
    }

    private fun accentColor(): Int {
        return resolveThemeColor(android.R.attr.colorAccent, 0xFF4F6FFF.toInt())
    }

    private fun rippleColor(): Int =
        resolveThemeColor(android.R.attr.colorControlHighlight, RIPPLE_FALLBACK_COLOR)

    private fun resolveThemeColor(attribute: Int, fallback: Int): Int {
        return try {
            val themed = ContextThemeWrapper(context, R.style.Theme_AviumSidebar_Panel)
            val value = TypedValue()
            if (themed.theme.resolveAttribute(attribute, value, true)) {
                if (value.resourceId != 0) themed.getColor(value.resourceId) else value.data
            } else {
                fallback
            }
        } catch (e: Throwable) {
            fallback
        }
    }

    private fun isNightMode(): Boolean {
        return (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    /**
     * Exact analytical damped harmonic oscillator matching OpenHarmony's
     * `curves.interpolatingSpring(velocity=0, mass=1, stiffness=350, damping=28)`.
     */
    private class HarmonySpringInterpolator : TimeInterpolator {
        private val stiffness = 350.0
        private val damping = 28.0
        private val durationSec = SPRING_ANIM_MS / 1000.0
        private val omega0 = sqrt(stiffness)
        private val zeta = damping / (2.0 * omega0)
        private val omegaD = omega0 * sqrt(1.0 - zeta * zeta)
        private val sinCoeff = zeta / sqrt(1.0 - zeta * zeta)

        override fun getInterpolation(input: Float): Float {
            if (input <= 0f) return 0f
            if (input >= 1f) return 1f
            val t = input * durationSec
            val decay = exp(-zeta * omega0 * t)
            val value = 1.0 - decay * (cos(omegaD * t) + sinCoeff * sin(omegaD * t))
            return value.toFloat()
        }
    }

    /**
     * Hardware-friendly alpha-masking container using `PorterDuff.Mode.DST_OUT` so the child
     * scrolling list fades cleanly into transparent/AOSP-blurred backdrops at its exact top and
     * bottom bounds without Android's `clipToPadding=false` fading-edge stripe artifacts.
     */
    private class FadingEdgeFrameLayout(
        context: Context,
        private val topFadePx: Int,
        private val bottomFadePx: Int,
        private val canScrollUp: () -> Boolean,
        private val canScrollDown: () -> Boolean
    ) : FrameLayout(context) {

        private val topPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        }
        private val bottomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (h > 0) {
                topPaint.shader = LinearGradient(
                    0f, 0f, 0f, topFadePx.toFloat(),
                    Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP
                )
                bottomPaint.shader = LinearGradient(
                    0f, (h - bottomFadePx).toFloat(), 0f, h.toFloat(),
                    Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP
                )
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            val fadeTop = topFadePx > 0 && canScrollUp()
            val fadeBottom = bottomFadePx > 0 && canScrollDown()
            if (!fadeTop && !fadeBottom) {
                super.dispatchDraw(canvas)
                return
            }
            val saveCount = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
            super.dispatchDraw(canvas)
            if (fadeTop) {
                canvas.drawRect(0f, 0f, width.toFloat(), topFadePx.toFloat(), topPaint)
            }
            if (fadeBottom) {
                canvas.drawRect(
                    0f, (height - bottomFadePx).toFloat(),
                    width.toFloat(), height.toFloat(),
                    bottomPaint
                )
            }
            canvas.restoreToCount(saveCount)
        }
    }

    private class MaxHeightScrollView(context: Context) : ScrollView(context) {
        var maxHeightPx: Int = Int.MAX_VALUE
            set(value) {
                if (field != value) {
                    field = value
                    requestLayout()
                }
            }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            val constrainedHeight = if (mode == MeasureSpec.UNSPECIFIED) {
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            } else {
                MeasureSpec.makeMeasureSpec(min(size, maxHeightPx), MeasureSpec.AT_MOST)
            }
            super.onMeasure(widthMeasureSpec, constrainedHeight)
        }
    }

    companion object {
        private const val TAG = "SidebarPanelView"
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_APP = 1
        private const val VIEW_TYPE_SPACER = 2

        private const val SIDEBAR_WIDTH_DP = 64
        private const val ITEM_SIZE_DP = 52
        private const val ITEM_GAP_DP = 2
        private const val ACTION_TOP_GAP_DP = 4
        private const val PANEL_CORNER_RADIUS_DP = 20
        private const val PANEL_BLUR_RADIUS_DP = 24
        private const val COLLAPSED_EDGE_MARGIN_DP = 16
        private const val EDGE_DISMISS_SWIPE_DP = 30
        private const val LANDSCAPE_SEARCH_WIDTH_DP = 264

        private const val PORTRAIT_VISIBLE_ITEMS = 7.3f
        private const val LANDSCAPE_VISIBLE_ITEMS = 4.3f

        private const val ACTION_ICON_SIZE_DP = 40
        private const val ICON_SIZE_DP = 40
        private const val LIBRARY_ICON_SIZE_DP = 48
        private const val LIBRARY_COLUMNS_PORTRAIT = 4
        private const val LIBRARY_COLUMNS_LANDSCAPE = 6

        private const val SPLIT_LONG_PRESS_MS = 380L
        private const val REORDER_LONG_PRESS_MS = 180L
        private const val COLLAPSED_REORDER_LONG_PRESS_MS = 300L
        private const val DRAG_LIFT_MS = 130L
        private const val DRAG_SETTLE_MS = 160L
        private const val DRAG_LIFT_SCALE = 1.18f
        private const val REORDER_HYSTERESIS_FRACTION = 0.32f
        private const val SPLIT_ESCAPE_DP = 34
        private const val OUTSIDE_GRACE_MS = 150L
        private const val SPRING_ANIM_MS = 420L
        private const val DISMISS_ANIM_MS = 210L
        private const val EXPANDED_DISMISS_MS = 180L
        private const val LIBRARY_ENTER_MS = 280L
        private const val LIBRARY_EXIT_MS = 240L
        private const val DOCK_SHIFT_MS = 240L
        private const val ITEM_ADD_ANIM_MS = 260L
        private const val SHOVE_ANIM_MS = 230L
        private const val LIBRARY_DRAG_CANCEL_DP = 36
        private const val SPLIT_PREVIEW_MARGIN_DP = 12
        private const val SPLIT_PREVIEW_GAP_DP = 12
        private const val PILL_ALPHA = 0xCC
        private const val EXPANDED_SCRIM_ALPHA = 0xBE
        private const val RIPPLE_FALLBACK_COLOR = 0x33808080
    }
}
