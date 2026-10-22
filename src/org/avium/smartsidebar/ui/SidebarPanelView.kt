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

import android.content.Context
import android.view.ContextThemeWrapper
import android.util.Log
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.graphics.drawable.Drawable
import org.avium.smartsidebar.R
import org.avium.smartsidebar.util.SidebarApps
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The side panel itself: a narrow rounded column of application icons.
 *
 * <p>The panel is hosted in a {@code TYPE_APPLICATION_OVERLAY} window sized exactly to the column,
 * so that touches outside of it reach the app below. When the user drags an icon the controller
 * expands the window to full screen (an ongoing input stream cannot be handed over to a different
 * window), which turns this same view into the drag surface.
 */
class SidebarPanelView(
    context: Context,
    private val isLeft: Boolean
) : FrameLayout(context) {

    private val TAG = "SidebarPanelView"
    private var blurDrawable: android.graphics.drawable.Drawable? = null

    /** The region the icon was dropped on. */
    enum class Zone { NONE, FLOATING, SPLIT_LEFT, SPLIT_RIGHT, REMOVE }

    /** A drop request: zone plus the floating bounds when the zone is {@link #FLOATING}. */
    data class DropResult(val zone: Zone, val bounds: Rect?)

    var onAppClicked: ((SidebarApps.App) -> Unit)? = null
    var onEditClicked: (() -> Unit)? = null
    var onDismissRequested: (() -> Unit)? = null
    /** Outside touch only: when the panel was opened by a gesture, the same finger's release can
     *  still produce an ACTION_OUTSIDE, which must not dismiss the panel immediately. */
    var onOutsideTouched: (() -> Unit)? = null
    var onDragStart: (() -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null
    var onDrop: ((SidebarApps.App, DropResult) -> Unit)? = null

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
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = (if (isLeft) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
        }
    }

    /** Holds the icons; only [MAX_VISIBLE_ITEMS] are visible at once, the rest scroll. */
    private val iconColumn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private val iconScroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = false
        addView(iconColumn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val visibleItems = if (resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE) LANDSCAPE_VISIBLE_ITEMS else MAX_VISIBLE_ITEMS
        layoutParams = LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT,
            dp(ITEM_SIZE_DP + 2) * visibleItems
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
    }

    private val dragPreview = ImageView(context)
    private val leftHighlight = View(context)
    private val rightHighlight = View(context)
    private val floatingPreview = View(context)
    private var floatingBounds: Rect? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private val longPressRunnable = Runnable { startDrag() }

    private var dragging = false
    private var dragApp: SidebarApps.App? = null

    init {
        column.addView(iconScroll)
        addView(column)
        isClickable = true
        setUpDragLayer()
    }

    // ------------------------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------------------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val visibleItems = if (resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE) LANDSCAPE_VISIBLE_ITEMS else MAX_VISIBLE_ITEMS
        val contentHeight = dp(ITEM_SIZE_DP + 2) * min(visibleItems, iconColumn.childCount)
        val availableHeight = if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            (MeasureSpec.getSize(heightMeasureSpec) - column.paddingTop - column.paddingBottom)
                .coerceAtLeast(0)
        } else {
            contentHeight
        }
        iconScroll.layoutParams.height = min(contentHeight, availableHeight)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun bind(apps: List<SidebarApps.App>) {
        iconColumn.removeAllViews()
        for (app in apps) {
            iconColumn.addView(buildIcon(app))
        }
        // The add button is the last entry of the list: scroll to the bottom to reach it.
        iconColumn.addView(buildEditButton())
    }

    // ------------------------------------------------------------------------------------
    // Drag layer
    // ------------------------------------------------------------------------------------

    private fun setUpDragLayer() {
        val accent = resolveThemeColor(android.R.attr.colorAccent, 0xFF4F6FFF.toInt())
        val bandColor = (accent and 0x00FFFFFF) or (0x4D shl 24)
        for (view in listOf(leftHighlight, rightHighlight)) {
            view.setBackgroundColor(bandColor)
            view.visibility = GONE
            addView(view, LayoutParams(0, LayoutParams.MATCH_PARENT))
        }
        (leftHighlight.layoutParams as LayoutParams).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        (rightHighlight.layoutParams as LayoutParams).apply {
            gravity = Gravity.TOP or Gravity.END
        }

        floatingPreview.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor((accent and 0x00FFFFFF) or (0x1F shl 24))
            setStroke(dp(2), (accent and 0x00FFFFFF) or (0xCC shl 24))
        }
        floatingPreview.visibility = GONE
        addView(floatingPreview, LayoutParams(0, 0))

        dragPreview.visibility = GONE
        addView(dragPreview, LayoutParams(dp(56), dp(56)))
    }

    private fun startDrag() {
        if (dragging) return
        val app = findAppAt(downX, downY) ?: return
        dragging = true
        dragApp = app
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onDragStart?.invoke()

        dragPreview.setImageDrawable(app.icon)
        dragPreview.visibility = VISIBLE
        dragPreview.alpha = 0.9f
        moveDragPreview(downX, downY)
        updateDragState(downX, downY)
    }

    private fun updateDrag(x: Float, y: Float) {
        moveDragPreview(x, y)
        updateDragState(x, y)
    }

    private fun moveDragPreview(x: Float, y: Float) {
        dragPreview.translationX = x - dragPreview.width / 2f
        dragPreview.translationY = y - dragPreview.height / 2f
    }

    private fun updateDragState(x: Float, y: Float) {
        val screenWidth = resources.displayMetrics.widthPixels.toFloat()
        val screenHeight = resources.displayMetrics.heightPixels.toFloat()
        val band = screenWidth * SPLIT_EDGE_FRACTION

        val zone = when {
            x < band -> Zone.SPLIT_LEFT
            x > screenWidth - band -> Zone.SPLIT_RIGHT
            y > screenHeight * 0.06f && y < screenHeight * 0.94f -> Zone.FLOATING
            else -> Zone.NONE
        }

        leftHighlight.visibility = if (zone == Zone.SPLIT_LEFT) VISIBLE else GONE
        rightHighlight.visibility = if (zone == Zone.SPLIT_RIGHT) VISIBLE else GONE
        if (zone == Zone.SPLIT_LEFT || zone == Zone.SPLIT_RIGHT) {
            leftHighlight.layoutParams = (leftHighlight.layoutParams as LayoutParams).apply {
                width = band.toInt()
            }
            rightHighlight.layoutParams = (rightHighlight.layoutParams as LayoutParams).apply {
                width = band.toInt()
            }
            leftHighlight.requestLayout()
            rightHighlight.requestLayout()
        }

        if (zone == Zone.FLOATING) {
            val bounds = floatingBoundsFor(x, y, screenWidth, screenHeight)
            floatingBounds = bounds
            floatingPreview.visibility = VISIBLE
            floatingPreview.layoutParams = (floatingPreview.layoutParams as LayoutParams).apply {
                width = bounds.width()
                height = bounds.height()
                leftMargin = bounds.left
                topMargin = bounds.top
            }
            floatingPreview.requestLayout()
        } else {
            floatingPreview.visibility = GONE
            floatingBounds = null
        }
    }

    private fun finishDrag(x: Float, y: Float) {
        val app = dragApp
        val result = resolveDrop(x, y)
        cleanupDrag()
        onDragEnd?.invoke()
        if (app != null && result.zone != Zone.NONE) {
            onDrop?.invoke(app, result)
        } else {
            onDismissRequested?.invoke()
        }
    }

    private fun resolveDrop(x: Float, y: Float): DropResult {
        if (isInsideColumn(x, y)) {
            return DropResult(Zone.REMOVE, null)
        }
        val screenWidth = resources.displayMetrics.widthPixels.toFloat()
        val screenHeight = resources.displayMetrics.heightPixels.toFloat()
        val band = screenWidth * SPLIT_EDGE_FRACTION
        return when {
            x < band -> DropResult(Zone.SPLIT_LEFT, null)
            x > screenWidth - band -> DropResult(Zone.SPLIT_RIGHT, null)
            y > screenHeight * 0.06f && y < screenHeight * 0.94f ->
                DropResult(Zone.FLOATING, floatingBoundsFor(x, y, screenWidth, screenHeight))
            else -> DropResult(Zone.NONE, null)
        }
    }

    private fun cancelDrag() {
        cleanupDrag()
        onDragEnd?.invoke()
        onDismissRequested?.invoke()
    }

    private fun cleanupDrag() {
        dragging = false
        dragApp = null
        dragPreview.visibility = GONE
        leftHighlight.visibility = GONE
        rightHighlight.visibility = GONE
        floatingPreview.visibility = GONE
        floatingBounds = null
    }

    private fun isInsideColumn(x: Float, y: Float): Boolean {
        val rect = Rect()
        column.getHitRect(rect)
        return rect.contains(x.toInt(), y.toInt())
    }

    private fun floatingBoundsFor(
        x: Float,
        y: Float,
        screenWidth: Float,
        screenHeight: Float
    ): Rect {
        val width = (screenWidth * FLOATING_WIDTH_FRACTION).toInt()
        val height = min((width * 9 / 16f).toInt(), (screenHeight * 0.8f).toInt())
        var left = (x - width / 2f).toInt()
        var top = (y - height / 2f).toInt()
        left = max(dp(8), min(left, screenWidth.toInt() - width - dp(8)))
        top = max(dp(8), min(top, screenHeight.toInt() - height - dp(8)))
        return Rect(left, top, left + width, top + height)
    }

    private fun findAppAt(x: Float, y: Float): SidebarApps.App? {
        for (index in 0 until column.childCount) {
            val child = column.getChildAt(index)
            val app = child.tag as? SidebarApps.App ?: continue
            val rect = Rect()
            child.getHitRect(rect)
            if (rect.contains(x.toInt(), y.toInt())) {
                return app
            }
        }
        return null
    }

    // ------------------------------------------------------------------------------------
    // Touch handling
    // ------------------------------------------------------------------------------------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                if (!dragging) {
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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouched?.invoke()
            return true
        }
        return super.onTouchEvent(event)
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
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------------------------
    // Children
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
            ColorStateList.valueOf(RIPPLE_COLOR), null, null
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
            ColorStateList.valueOf(RIPPLE_COLOR), null, null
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
        val bitmap = android.graphics.Bitmap.createBitmap(
            size, size, android.graphics.Bitmap.Config.ARGB_8888
        )
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = if (foregroundColor() == Color.WHITE) 0x33FFFFFF else 0x22000000
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = foregroundColor()
        paint.strokeWidth = dp(2).toFloat()
        paint.strokeCap = android.graphics.Paint.Cap.ROUND
        val arm = size * 0.22f
        canvas.drawLine(size / 2f - arm, size / 2f, size / 2f + arm, size / 2f, paint)
        canvas.drawLine(size / 2f, size / 2f - arm, size / 2f, size / 2f + arm, paint)
        return android.graphics.drawable.BitmapDrawable(resources, bitmap)
    }

    /**
     * Uses the platform blur drawable: it tracks the view bounds, so the frosted background moves
     * and grows together with the panel while it slides in, with the same rounded shape.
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
            val night = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            Log.d(TAG, "panel color=" + Integer.toHexString(backgroundColor()) +
                " fg=" + Integer.toHexString(foregroundColor()) + " night=" + night)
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
        resolveThemeColor(android.R.attr.colorControlHighlight, RIPPLE_COLOR)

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

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    companion object {
        private const val ITEM_SIZE_DP = 52
        private const val PANEL_BLUR_RADIUS_DP = 24
        /** Number of apps shown without scrolling. */
        private const val MAX_VISIBLE_ITEMS = 8
        private const val LANDSCAPE_VISIBLE_ITEMS = 5
        private const val ADD_ICON_SIZE_DP = 40
        private const val ICON_SIZE_DP = 40
        private const val LONG_PRESS_TIMEOUT_MS = 420L
        private const val SPLIT_EDGE_FRACTION = 0.15f
        private const val FLOATING_WIDTH_FRACTION = 0.65f
        private const val PANEL_ALPHA = 0xCC
        private const val RIPPLE_COLOR = 0x33000000

        /** Window width of the panel, in dp. */
        const val PANEL_WIDTH_DP = 76
    }
}
