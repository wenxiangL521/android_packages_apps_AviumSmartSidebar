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
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.avium.smartsidebar.R
import org.avium.smartsidebar.util.SidebarApps
import kotlin.math.abs
import kotlin.math.min

/**
 * Full-screen overlay root hosting the rounded side panel column and the drag-to-split preview.
 *
 * <p>Tapping an icon launches the app in the configured popup mode (mini window / bubble). Long
 * pressing an icon and dragging it outside the panel highlights the target split half (top/bottom
 * in portrait, left/right in landscape); dropping back onto the panel cancels the drag.
 */
class SidebarPanelView(
    context: Context,
    private val isLeft: Boolean
) : FrameLayout(context) {

    /** Target split half when dropping a dragged icon outside the panel. */
    enum class SplitZone { NONE, TOP_OR_LEFT, BOTTOM_OR_RIGHT }

    var onAppClicked: ((SidebarApps.App) -> Unit)? = null
    var onEditClicked: (() -> Unit)? = null
    var onDismissRequested: (() -> Unit)? = null
    var onSplitDrop: ((SidebarApps.App, SplitZone) -> Unit)? = null

    private var blurDrawable: Drawable? = null
    private var slideAnimator: ValueAnimator? = null
    private var shownAtUptime = 0L

    private var safeInsetLeft = 0
    private var safeInsetTop = 0
    private var safeInsetRight = 0
    private var safeInsetBottom = 0

    /** Holds the icons; excess items scroll vertically inside [iconScroll]. */
    private val iconColumn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private val iconScroll = MaxHeightScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = false
        addView(iconColumn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        layoutParams = LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
    }

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(6), dp(10), dp(6), dp(10))
        background = panelBackground()
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                installBlurBackground(view)
            }

            override fun onViewDetachedFromWindow(view: View) {
                blurDrawable = null
            }
        })
        addView(iconScroll)
    }

    private val splitHighlight = View(context)
    private val dragPreview = ImageView(context)

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private val longPressRunnable = Runnable { startDrag() }

    private var dragging = false
    private var dragApp: SidebarApps.App? = null
    private var activeSplitZone = SplitZone.NONE

    init {
        isClickable = true
        setUpDragLayer()
        val columnLp = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = (if (isLeft) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
            marginStart = dp(2)
            marginEnd = dp(2)
        }
        addView(column, columnLp)
        // Drag preview sits above the panel column so the dragged icon stays visible everywhere.
        dragPreview.visibility = GONE
        addView(dragPreview, LayoutParams(dp(56), dp(56)))

        setOnApplyWindowInsetsListener { _, insets ->
            val safe = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            safeInsetLeft = safe.left
            safeInsetTop = safe.top
            safeInsetRight = safe.right
            safeInsetBottom = safe.bottom
            val lp = column.layoutParams as LayoutParams
            lp.leftMargin = safe.left + dp(2)
            lp.rightMargin = safe.right + dp(2)
            lp.topMargin = safe.top
            lp.bottomMargin = safe.bottom
            column.layoutParams = lp
            updateScrollMaxHeight()
            insets
        }
    }

    // ------------------------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------------------------

    fun bind(apps: List<SidebarApps.App>) {
        iconColumn.removeAllViews()
        for (app in apps) {
            iconColumn.addView(buildIcon(app))
        }
        // The add button is the last entry of the list: scroll to the bottom to reach it.
        iconColumn.addView(buildEditButton())
        updateScrollMaxHeight()
    }

    fun markShown(animate: Boolean) {
        shownAtUptime = SystemClock.uptimeMillis()
        slideAnimator?.cancel()
        if (!animate) {
            column.translationX = 0f
            return
        }
        val widthPx = column.width.takeIf { it > 0 } ?: dp(PANEL_WIDTH_DP)
        val slide = if (isLeft) -widthPx.toFloat() else widthPx.toFloat()
        column.translationX = slide
        slideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PANEL_SLIDE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                column.translationX = slide * (1f - animation.animatedFraction)
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h != oldh) {
            updateScrollMaxHeight()
        }
    }

    private fun updateScrollMaxHeight() {
        val visibleItems = if (resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        ) LANDSCAPE_VISIBLE_ITEMS else MAX_VISIBLE_ITEMS
        val desired = dp(ITEM_SIZE_DP + 2) * visibleItems
        val viewportHeight = if (height > 0) height else resources.displayMetrics.heightPixels
        val available = (viewportHeight - safeInsetTop - safeInsetBottom -
            column.paddingTop - column.paddingBottom - dp(16)).coerceAtLeast(dp(ITEM_SIZE_DP))
        iconScroll.maxHeightPx = min(desired, available)
    }

    // ------------------------------------------------------------------------------------
    // Drag-to-split layer
    // ------------------------------------------------------------------------------------

    private fun setUpDragLayer() {
        val accent = resolveThemeColor(android.R.attr.colorAccent, 0xFF4F6FFF.toInt())
        splitHighlight.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor((accent and 0x00FFFFFF) or (0x2E shl 24))
            setStroke(dp(2), (accent and 0x00FFFFFF) or (0xCC shl 24))
        }
        splitHighlight.visibility = GONE
        addView(splitHighlight, LayoutParams(0, 0, Gravity.TOP or Gravity.START))
    }

    private fun startDrag() {
        if (dragging) return
        val app = findAppAt(downX, downY) ?: return
        dragging = true
        dragApp = app
        activeSplitZone = SplitZone.NONE
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        cancelChildTouch()

        column.alpha = 0.45f
        dragPreview.setImageDrawable(app.icon)
        dragPreview.visibility = VISIBLE
        dragPreview.alpha = 0.9f
        moveDragPreview(downX, downY)
        updateDragState(downX, downY)
    }

    private fun cancelChildTouch() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun updateDrag(x: Float, y: Float) {
        moveDragPreview(x, y)
        updateDragState(x, y)
    }

    private fun moveDragPreview(x: Float, y: Float) {
        val halfW = (if (dragPreview.width > 0) dragPreview.width else dp(56)) / 2f
        val halfH = (if (dragPreview.height > 0) dragPreview.height else dp(56)) / 2f
        dragPreview.translationX = x - halfW
        dragPreview.translationY = y - halfH
    }

    private fun updateDragState(x: Float, y: Float) {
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
        if (isInsideColumn(x, y)) {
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

    private fun finishDrag(x: Float, y: Float) {
        val app = dragApp
        val zone = resolveSplitZone(x, y)
        cleanupDrag()
        if (app != null && zone != SplitZone.NONE) {
            onSplitDrop?.invoke(app, zone)
        }
    }

    private fun cancelDrag() {
        cleanupDrag()
    }

    private fun cleanupDrag() {
        dragging = false
        dragApp = null
        activeSplitZone = SplitZone.NONE
        column.alpha = 1f
        dragPreview.visibility = GONE
        splitHighlight.visibility = GONE
    }

    private fun isInsideColumn(x: Float, y: Float): Boolean {
        val left = column.left + column.translationX
        val top = column.top + column.translationY
        return x >= left && x <= left + column.width &&
            y >= top && y <= top + column.height
    }

    /** Resolves which scrolled icon in [iconColumn] sits under the given local coordinates. */
    private fun findAppAt(x: Float, y: Float): SidebarApps.App? {
        if (!isInsideColumn(x, y)) return null
        val panelLoc = IntArray(2)
        val childLoc = IntArray(2)
        getLocationInWindow(panelLoc)
        val winX = x + panelLoc[0]
        val winY = y + panelLoc[1]
        for (index in 0 until iconColumn.childCount) {
            val child = iconColumn.getChildAt(index)
            val app = child.tag as? SidebarApps.App ?: continue
            child.getLocationInWindow(childLoc)
            if (winX >= childLoc[0] && winX < childLoc[0] + child.width &&
                winY >= childLoc[1] && winY < childLoc[1] + child.height
            ) {
                return app
            }
        }
        return null
    }

    // ------------------------------------------------------------------------------------
    // Touch & key handling
    // ------------------------------------------------------------------------------------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                if (!dragging && !isInsideColumn(ev.x, ev.y)) {
                    if (SystemClock.uptimeMillis() - shownAtUptime > OUTSIDE_GRACE_MS) {
                        onDismissRequested?.invoke()
                    }
                    return true
                }
                if (!dragging && findAppAt(ev.x, ev.y) != null) {
                    postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS)
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    updateDrag(ev.x, ev.y)
                    return true
                }
                if (abs(ev.x - downX) > touchSlop || abs(ev.y - downY) > touchSlop) {
                    removeCallbacks(longPressRunnable)
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                if (dragging) {
                    finishDrag(ev.x, ev.y)
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                if (dragging) {
                    cancelDrag()
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            onDismissRequested?.invoke()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPressRunnable)
        slideAnimator?.cancel()
        slideAnimator = null
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------------------------
    // Children & theming
    // ------------------------------------------------------------------------------------

    private fun buildIcon(app: SidebarApps.App): FrameLayout {
        val container = FrameLayout(context)
        val image = ImageView(context)
        image.setImageDrawable(app.icon)
        image.contentDescription = app.label
        container.addView(
            image,
            LayoutParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP), Gravity.CENTER)
        )
        container.background = RippleDrawable(
            ColorStateList.valueOf(rippleColor()), null, null
        )
        container.isClickable = true
        container.tag = app
        container.setOnClickListener { onAppClicked?.invoke(app) }
        container.layoutParams = LinearLayout.LayoutParams(
            dp(ITEM_SIZE_DP), dp(ITEM_SIZE_DP)
        ).apply { bottomMargin = dp(2) }
        return container
    }

    /** Add button, drawn like the app icons so that it matches the list. */
    private fun buildEditButton(): FrameLayout {
        val container = FrameLayout(context)
        val icon = ImageView(context)
        icon.setImageDrawable(addIcon())
        icon.contentDescription = context.getString(R.string.manage_apps_title)
        container.addView(
            icon,
            LayoutParams(dp(ADD_ICON_SIZE_DP), dp(ADD_ICON_SIZE_DP), Gravity.CENTER)
        )
        container.background = RippleDrawable(
            ColorStateList.valueOf(rippleColor()), null, null
        )
        container.isClickable = true
        container.setOnClickListener { onEditClicked?.invoke() }
        container.layoutParams = LinearLayout.LayoutParams(
            dp(ITEM_SIZE_DP), dp(ITEM_SIZE_DP)
        )
        return container
    }

    /** A plus in a circle, matching the weight of the launcher icons. */
    private fun addIcon(): Drawable {
        val size = dp(ADD_ICON_SIZE_DP)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        paint.color = if (isNightMode()) 0x33FFFFFF else 0x22000000
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = foregroundColor()
        paint.strokeWidth = dp(2).toFloat()
        paint.strokeCap = Paint.Cap.ROUND
        val arm = size * 0.22f
        canvas.drawLine(size / 2f - arm, size / 2f, size / 2f + arm, size / 2f, paint)
        canvas.drawLine(size / 2f, size / 2f - arm, size / 2f, size / 2f + arm, paint)
        return BitmapDrawable(resources, bitmap)
    }

    /**
     * Uses the platform blur drawable: it tracks the view bounds, so the frosted background moves
     * together with the panel while it slides in, with the same rounded shape.
     */
    private fun installBlurBackground(view: View) {
        val root = view.viewRootImpl ?: return
        try {
            val blur = root.createBackgroundBlurDrawable()
            blur.setCornerRadius(dp(20).toFloat())
            blur.setBlurRadius(dp(PANEL_BLUR_RADIUS_DP))
            blur.setColor(backgroundColor())
            blurDrawable = blur
            view.background = blur
        } catch (e: Throwable) {
            Log.w(TAG, "Background blur unavailable, keeping the plain background", e)
        }
    }

    private fun panelBackground(): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(backgroundColor())
        }
    }

    /** Panel surface colour, resolved from the DayNight theme so that it follows the system mode. */
    private fun backgroundColor(): Int {
        val surface = resolveThemeColor(android.R.attr.colorBackground, 0xFFFFFFFF.toInt())
        val alpha = ((surface ushr 24) and 0xFF).let { if (it == 0xFF) PANEL_ALPHA else it }
        return (surface and 0x00FFFFFF) or (alpha shl 24)
    }

    private fun foregroundColor(): Int {
        return resolveThemeColor(android.R.attr.textColorPrimary, Color.WHITE)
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
        private const val ITEM_SIZE_DP = 52
        private const val PANEL_BLUR_RADIUS_DP = 24
        private const val MAX_VISIBLE_ITEMS = 8
        private const val LANDSCAPE_VISIBLE_ITEMS = 5
        private const val ADD_ICON_SIZE_DP = 40
        private const val ICON_SIZE_DP = 40
        private const val LONG_PRESS_TIMEOUT_MS = 420L
        private const val OUTSIDE_GRACE_MS = 150L
        private const val PANEL_SLIDE_MS = 200L
        private const val SPLIT_PREVIEW_MARGIN_DP = 12
        private const val SPLIT_PREVIEW_GAP_DP = 12
        private const val PANEL_ALPHA = 0xCC
        private const val RIPPLE_FALLBACK_COLOR = 0x33808080

        /** Fallback panel width in dp before first layout. */
        const val PANEL_WIDTH_DP = 76
    }
}
