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
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.UserInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PointF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.avium.smartsidebar.util.SidebarApps
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * App picker, styled after the launcher's all apps drawer. The apps already in the panel come
 * first (long press to drag them into the wanted order), the remaining apps are listed below and
 * are added with a tap.
 */
class AppPickerActivity : Activity() {

    private val userId: Int = UserHandle.myUserId()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sidebar-picker-loader").apply { isDaemon = true }
    }

    private var blacklistMode = false
    private val selected = ArrayList<Entry>()
    private val others = ArrayList<Entry>()
    private lateinit var overlayRoot: FrameLayout
    private lateinit var selectedLabel: TextView
    private lateinit var selectedAdapter: AppGridAdapter
    private lateinit var othersAdapter: AppGridAdapter
    private lateinit var selectedGrid: GridView
    private lateinit var dragOverlay: LinearLayout
    private lateinit var dragOverlayIcon: ImageView
    private lateinit var dragOverlayLabel: TextView

    private var query: String = ""
    private var isDragging = false
    private var dragFrom = -1
    private var draggedEntry: Entry? = null
    private var draggingKey: String? = null
    private var settlingKey: String? = null
    private var pendingDragPosition = -1
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var lastEventX = 0f
    private var lastEventY = 0f
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f
    private var autoScrolling = false
    private var pendingShoveListener: ViewTreeObserver.OnPreDrawListener? = null
    private val shoveInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private val dragStartSlop by lazy { maxOf(touchSlop, dp(12)) }
    private val pendingDragRunnable = Runnable {
        val position = pendingDragPosition
        cancelPendingDrag()
        if (position >= 0) {
            startReordering(position)
        }
    }
    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            if (!isDragging) {
                autoScrolling = false
                return
            }
            val gridLoc = IntArray(2)
            selectedGrid.getLocationOnScreen(gridLoc)
            val localY = lastRawY - gridLoc[1]
            val edgeZone = dp(40).toFloat()
            val maxSpeed = dp(9).toFloat()
            val delta = when {
                localY < edgeZone && selectedGrid.canScrollVertically(-1) -> {
                    val ratio = ((edgeZone - localY) / edgeZone).coerceIn(0.15f, 1f)
                    -(maxSpeed * ratio).toInt().coerceAtLeast(1)
                }

                localY > selectedGrid.height - edgeZone && selectedGrid.canScrollVertically(1) -> {
                    val ratio = ((localY - (selectedGrid.height - edgeZone)) / edgeZone)
                        .coerceIn(0.15f, 1f)
                    (maxSpeed * ratio).toInt().coerceAtLeast(1)
                }

                else -> 0
            }
            if (delta != 0) {
                selectedGrid.scrollListBy(delta)
                evaluateDragSwap(lastRawX, lastRawY)
            }
            selectedGrid.postOnAnimation(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        blacklistMode = intent?.getBooleanExtra(EXTRA_BLACKLIST, false) ?: false
        applyWindowScrim()
        applyBlurBehind()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val baseH = dp(8)
            val baseTop = dp(12)
            val baseBottom = dp(8)
            setPadding(baseH, baseTop, baseH, baseBottom)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.ime()
                )
                view.setPadding(
                    baseH + bars.left,
                    baseTop + bars.top,
                    baseH + bars.right,
                    baseBottom + bars.bottom
                )
                insets
            }
        }
        root.addView(buildHeader())
        root.addView(buildSearch())

        selectedAdapter = AppGridAdapter(this, true) { entry -> remove(entry) }
        selectedGrid = buildGrid(selectedAdapter)
        selectedLabel = buildSectionLabel(getString(R.string.picker_selected))
        root.addView(selectedLabel)
        root.addView(selectedGrid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        othersAdapter = AppGridAdapter(this, false) { entry -> add(entry) }
        val othersGrid = buildGrid(othersAdapter)
        root.addView(buildSectionLabel(getString(R.string.picker_more_apps)))
        root.addView(othersGrid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        root.addView(buildDoneButton())

        dragOverlay = buildDragOverlay()
        overlayRoot = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(
                root,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                dragOverlay,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                )
            )
        }
        setContentView(overlayRoot)
        refresh()
        loadEntriesAsync()
    }

    override fun onDestroy() {
        cancelPendingDrag()
        stopAutoScroll()
        clearPendingShoveListener()
        finishPendingSettle()
        loader.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------------------------
    // Sections
    // ------------------------------------------------------------------------------------

    private fun buildSectionLabel(title: String): TextView {
        return TextView(this).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(12), dp(6), dp(12), dp(2))
            setTextColor(if (isNight()) 0xFFAAAAAA.toInt() else 0xFF666666.toInt())
        }
    }

    private fun buildGrid(adapter: AppGridAdapter): GridView {
        return GridView(this).apply {
            numColumns = COLUMNS
            horizontalSpacing = dp(4)
            verticalSpacing = dp(12)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            this.adapter = adapter
            setPadding(0, dp(4), 0, dp(4))
        }
    }

    private fun buildDragOverlay(): LinearLayout {
        val accentColor = resolveThemeColor(android.R.attr.colorAccent, 0xFF4F6FFF.toInt())
        val labelColor = resolveThemeColor(android.R.attr.textColorPrimary, Color.WHITE)
        val iconContainer = FrameLayout(this)
        dragOverlayIcon = ImageView(this)
        iconContainer.addView(
            dragOverlayIcon,
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)
        )
        val badge = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accentColor)
            }
        }
        iconContainer.addView(
            badge,
            FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END)
        )
        dragOverlayLabel = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
            setTextColor(labelColor)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            elevation = dp(12).toFloat()
            visibility = View.GONE
            addView(iconContainer, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(
                dragOverlayLabel,
                LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun refresh() {
        if (isDragging) finishDrag()
        finishPendingSettle()
        val visibleSelected = filter(selected)
        selectedAdapter.submit(visibleSelected)
        othersAdapter.submit(filter(others))
        updateSelectedHeader()

        // GridView wrap_content only measures one row; size explicitly but cap the height so the
        // "more apps" section below always stays reachable when many apps are selected.
        val rows = (visibleSelected.size + COLUMNS - 1) / COLUMNS
        val desiredHeight = rows * dp(ROW_HEIGHT_DP) + dp(8)
        val maxSelectedHeight = (resources.displayMetrics.heightPixels * MAX_SELECTED_FRACTION).toInt()
            .coerceAtLeast(dp(ROW_HEIGHT_DP + 8))
        selectedGrid.layoutParams = (selectedGrid.layoutParams as LinearLayout.LayoutParams).apply {
            height = min(desiredHeight, maxSelectedHeight)
        }
    }

    private fun updateSelectedHeader() {
        if (blacklistMode) {
            selectedLabel.text = getString(R.string.picker_blacklist_selected_count, selected.size)
            return
        }
        val count = selected.size
        selectedLabel.text = if (count > SidebarApps.MAX_ENTRIES) {
            getString(R.string.picker_selected_overflow, count, SidebarApps.MAX_ENTRIES)
        } else {
            getString(R.string.picker_selected_count, count, SidebarApps.MAX_ENTRIES)
        }
    }

    private fun filter(source: List<Entry>): List<Entry> {
        if (query.isEmpty()) return source
        return source.filter {
            it.label.toString().lowercase(Locale.getDefault()).contains(query) ||
                it.packageName.lowercase(Locale.getDefault()).contains(query)
        }
    }

    // ------------------------------------------------------------------------------------
    // Selection and ordering
    // ------------------------------------------------------------------------------------

    private fun add(entry: Entry) {
        others.remove(entry)
        selected.add(entry)
        refresh()
        persist()
    }

    private fun remove(entry: Entry) {
        selected.remove(entry)
        others.add(entry)
        others.sortBy { it.label.toString().lowercase(Locale.getDefault()) }
        refresh()
        persist()
    }

    private fun persist() {
        if (blacklistMode) {
            SmartSidebarConfig.setBlacklist(
                contentResolver, userId, selected.map { it.packageName }.distinct()
            )
        } else {
            SmartSidebarConfig.setApps(
                contentResolver, userId,
                selected.map {
                    SmartSidebarConfig.makeAppEntry(
                        it.info.componentName.flattenToString(), it.userId
                    )
                }
            )
        }
    }

    // ------------------------------------------------------------------------------------
    // Drag to reorder (direct touch overlay + OnPreDrawListener 2D shove animation)
    // ------------------------------------------------------------------------------------

    private fun startReordering(position: Int) {
        if (isDragging || blacklistMode || query.isNotEmpty() || selected.size < 2) return
        val shown = selectedAdapter.items()
        val entry = shown.getOrNull(position) ?: return
        val indexInSelected = selected.indexOf(entry)
        if (indexInSelected < 0) return
        val childIndex = position - selectedGrid.firstVisiblePosition
        val cell = selectedGrid.getChildAt(childIndex) ?: return

        finishPendingSettle()
        isDragging = true
        dragFrom = indexInSelected
        draggedEntry = entry
        draggingKey = entry.key

        selectedGrid.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        cancelChildTouch()

        val overlayLoc = IntArray(2)
        val cellLoc = IntArray(2)
        overlayRoot.getLocationOnScreen(overlayLoc)
        cell.getLocationOnScreen(cellLoc)

        dragOverlayIcon.setImageDrawable(entry.icon)
        dragOverlayLabel.text = entry.label
        val lp = dragOverlay.layoutParams as FrameLayout.LayoutParams
        val targetWidth = cell.width.takeIf { it > 0 } ?: dp(72)
        if (lp.width != targetWidth) {
            lp.width = targetWidth
            dragOverlay.layoutParams = lp
        }

        dragOffsetX = lastRawX - cellLoc[0]
        dragOffsetY = lastRawY - cellLoc[1]
        dragOverlay.animate().cancel()
        dragOverlay.translationX = (cellLoc[0] - overlayLoc[0]).toFloat()
        dragOverlay.translationY = (cellLoc[1] - overlayLoc[1]).toFloat()
        dragOverlay.scaleX = 1f
        dragOverlay.scaleY = 1f
        dragOverlay.alpha = 1f
        dragOverlay.visibility = View.VISIBLE
        dragOverlay.animate()
            .scaleX(DRAG_LIFT_SCALE)
            .scaleY(DRAG_LIFT_SCALE)
            .alpha(0.96f)
            .setDuration(DRAG_LIFT_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()

        cell.animate().cancel()
        cell.translationX = 0f
        cell.translationY = 0f
        cell.visibility = View.INVISIBLE

        startAutoScroll()
    }

    private fun cancelChildTouch() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_CANCEL, lastEventX, lastEventY, 0
        )
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun updateDrag(rawX: Float, rawY: Float) {
        lastRawX = rawX
        lastRawY = rawY
        val overlayLoc = IntArray(2)
        overlayRoot.getLocationOnScreen(overlayLoc)
        dragOverlay.translationX = (rawX - overlayLoc[0]) - dragOffsetX
        dragOverlay.translationY = (rawY - overlayLoc[1]) - dragOffsetY
        evaluateDragSwap(rawX, rawY)
    }

    /** Captures each visible cell's live visual coordinates (`left + tx`, `top + ty`). */
    private fun captureCellVisualPositions(): Map<String, PointF> {
        val shown = selectedAdapter.items()
        val firstVisible = selectedGrid.firstVisiblePosition
        val result = HashMap<String, PointF>(selectedGrid.childCount)
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            val entry = shown.getOrNull(firstVisible + index) ?: continue
            result[entry.key] = PointF(
                child.left + child.translationX,
                child.top + child.translationY
            )
        }
        return result
    }

    /**
     * Animates every displaced cell in both X and Y on the exact pre-draw pass immediately after
     * `GridView` completes layout for the reordered list, eliminating `post()`-before-layout misses
     * and recycled-view glitches.
     */
    private fun scheduleShove(before: Map<String, PointF>) {
        clearPendingShoveListener()
        val vto = selectedGrid.viewTreeObserver
        if (!vto.isAlive) return
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                clearPendingShoveListener()
                val shown = selectedAdapter.items()
                val firstVisible = selectedGrid.firstVisiblePosition
                for (index in 0 until selectedGrid.childCount) {
                    val child = selectedGrid.getChildAt(index) ?: continue
                    val entry = shown.getOrNull(firstVisible + index) ?: continue
                    child.animate().cancel()
                    child.translationX = 0f
                    child.translationY = 0f
                    if (entry.key == draggingKey) {
                        child.visibility = View.INVISIBLE
                        continue
                    }
                    child.visibility = View.VISIBLE
                    val previous = before[entry.key] ?: continue
                    val dx = previous.x - child.left
                    val dy = previous.y - child.top
                    if (abs(dx) < 0.5f && abs(dy) < 0.5f) continue
                    child.translationX = dx
                    child.translationY = dy
                    child.animate()
                        .translationX(0f)
                        .translationY(0f)
                        .setDuration(SHOVE_DURATION_MS)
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
        val vto = selectedGrid.viewTreeObserver
        if (vto.isAlive) {
            vto.removeOnPreDrawListener(listener)
        }
    }

    private fun startAutoScroll() {
        if (!autoScrolling) {
            autoScrolling = true
            selectedGrid.postOnAnimation(autoScrollRunnable)
        }
    }

    private fun stopAutoScroll() {
        if (autoScrolling) {
            autoScrolling = false
            selectedGrid.removeCallbacks(autoScrollRunnable)
        }
    }

    private fun finishDrag() {
        stopAutoScroll()
        clearPendingShoveListener()
        val finalIndex = dragFrom
        val key = draggingKey
        isDragging = false
        dragFrom = -1
        draggedEntry = null
        persist()

        val destChild = if (finalIndex >= 0) {
            selectedGrid.getChildAt(finalIndex - selectedGrid.firstVisiblePosition)
        } else {
            null
        }
        if (destChild == null || key == null) {
            draggingKey = null
            settlingKey = null
            dragOverlay.animate().cancel()
            dragOverlay.visibility = View.GONE
            dragOverlay.scaleX = 1f
            dragOverlay.scaleY = 1f
            dragOverlay.alpha = 1f
            revealAllSelectedCells()
            return
        }

        settlingKey = key
        val overlayLoc = IntArray(2)
        val destLoc = IntArray(2)
        overlayRoot.getLocationOnScreen(overlayLoc)
        destChild.getLocationOnScreen(destLoc)
        val destX = (destLoc[0] - overlayLoc[0]).toFloat()
        val destY = (destLoc[1] - overlayLoc[1]).toFloat()

        dragOverlay.animate().cancel()
        dragOverlay.animate()
            .translationX(destX)
            .translationY(destY)
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(DRAG_SETTLE_MS)
            .setInterpolator(shoveInterpolator)
            .withEndAction {
                if (settlingKey == key) {
                    finishPendingSettle()
                }
            }
            .start()
    }

    private fun finishPendingSettle() {
        if (settlingKey == null && draggingKey == null) return
        settlingKey = null
        draggingKey = null
        dragOverlay.animate().cancel()
        dragOverlay.visibility = View.GONE
        dragOverlay.scaleX = 1f
        dragOverlay.scaleY = 1f
        dragOverlay.alpha = 1f
        revealAllSelectedCells()
    }

    private fun revealAllSelectedCells() {
        if (!::selectedGrid.isInitialized) return
        for (i in 0 until selectedGrid.childCount) {
            selectedGrid.getChildAt(i)?.visibility = View.VISIBLE
        }
    }

    /**
     * Long press and drag tracking are handled here so dragging is direct, lag-free, and never
     * conflicts with GridView recycling or clickable child cells.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!blacklistMode && query.isEmpty() && ::selectedAdapter.isInitialized) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    lastEventX = ev.x
                    lastEventY = ev.y
                    if (settlingKey != null) {
                        finishPendingSettle()
                    }
                    val hit = findSelectedCell(ev.rawX, ev.rawY)
                    if (hit != null && selected.size >= 2) {
                        pendingDragPosition = hit.second
                        mainHandler.removeCallbacks(pendingDragRunnable)
                        mainHandler.postDelayed(pendingDragRunnable, DRAG_START_DELAY_MS)
                    }
                }

                MotionEvent.ACTION_MOVE -> {
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    lastEventX = ev.x
                    lastEventY = ev.y
                    if (isDragging) {
                        updateDrag(ev.rawX, ev.rawY)
                        return true
                    }
                    if (pendingDragPosition >= 0 &&
                        (abs(ev.rawX - downRawX) > dragStartSlop ||
                            abs(ev.rawY - downRawY) > dragStartSlop)
                    ) {
                        cancelPendingDrag()
                    }
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    cancelPendingDrag()
                    if (isDragging) {
                        finishDrag()
                        return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun cancelPendingDrag() {
        mainHandler.removeCallbacks(pendingDragRunnable)
        pendingDragPosition = -1
    }

    /** Visible cell and adapter position under the given raw screen coordinates. */
    private fun findSelectedCell(rawX: Float, rawY: Float): Pair<View, Int>? {
        val location = IntArray(2)
        selectedGrid.getLocationOnScreen(location)
        val localX = rawX - location[0] + selectedGrid.scrollX
        val localY = rawY - location[1] + selectedGrid.scrollY
        val firstVisible = selectedGrid.firstVisiblePosition
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            if (localX >= child.left && localX < child.right &&
                localY >= child.top && localY < child.bottom
            ) {
                return child to (firstVisible + index)
            }
        }
        return null
    }

    /** Evaluates whether the dragged overlay has entered a new grid slot and shoves smoothly. */
    private fun evaluateDragSwap(rawX: Float, rawY: Float) {
        if (!isDragging || dragFrom < 0 || blacklistMode) return
        val location = IntArray(2)
        selectedGrid.getLocationOnScreen(location)
        val localX = rawX - location[0] + selectedGrid.scrollX
        val localY = rawY - location[1] + selectedGrid.scrollY

        val to = findTargetSlot(localX, localY)
        if (to < 0 || to == dragFrom || to >= selected.size) return

        val before = captureCellVisualPositions()
        val item = selected.removeAt(dragFrom)
        selected.add(to, item)
        dragFrom = to
        selectedAdapter.submit(ArrayList(selected))
        selectedGrid.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        scheduleShove(before)
    }

    /**
     * Resolves target slot from un-translated `child.left/top/right/bottom` with a 12% inner
     * hysteresis inset so active 2D shove animations never cause ping-pong swap oscillation.
     */
    private fun findTargetSlot(localX: Float, localY: Float): Int {
        val count = selectedGrid.childCount
        if (count == 0) return -1
        val firstVisible = selectedGrid.firstVisiblePosition
        var bestPos = -1
        var bestChild: View? = null
        var bestDist = Float.MAX_VALUE
        for (index in 0 until count) {
            val child = selectedGrid.getChildAt(index) ?: continue
            val cx = (child.left + child.right) * 0.5f
            val cy = (child.top + child.bottom) * 0.5f
            val dist = hypot((localX - cx).toDouble(), (localY - cy).toDouble()).toFloat()
            if (dist < bestDist) {
                bestDist = dist
                bestPos = firstVisible + index
                bestChild = child
            }
        }
        if (bestPos < 0 || bestPos == dragFrom || bestChild == null) return bestPos

        // Allow dropping into trailing empty space on the last row to move to the end.
        if (bestPos == selected.lastIndex &&
            localX >= bestChild.right && localY >= bestChild.top
        ) {
            return bestPos
        }

        val insetX = bestChild.width * GRID_HYSTERESIS_FRACTION
        val insetY = bestChild.height * GRID_HYSTERESIS_FRACTION
        val col = bestPos % COLUMNS
        val row = bestPos / COLUMNS
        val lastRow = selected.lastIndex / COLUMNS
        val leftBound = if (col == 0) Float.NEGATIVE_INFINITY else bestChild.left + insetX
        val rightBound = if (col == COLUMNS - 1) Float.POSITIVE_INFINITY else bestChild.right - insetX
        val topBound = if (row == 0) Float.NEGATIVE_INFINITY else bestChild.top + insetY
        val bottomBound = if (row == lastRow) Float.POSITIVE_INFINITY else bestChild.bottom - insetY
        val insideInner = localX >= leftBound && localX <= rightBound &&
            localY >= topBound && localY <= bottomBound
        return if (insideInner) bestPos else dragFrom
    }

    // ------------------------------------------------------------------------------------
    // Data
    // ------------------------------------------------------------------------------------

    private fun loadEntriesAsync() {
        val appContext = applicationContext
        val isBlacklist = blacklistMode
        val currentUser = userId

        loader.execute {
            val blacklist = SmartSidebarConfig.getBlacklist(appContext.contentResolver, currentUser)
            val blacklistedPackages = blacklist.toSet()
            val configured: List<String> = if (isBlacklist) {
                blacklist
            } else {
                SmartSidebarConfig.getApps(appContext.contentResolver, currentUser)
            }
            val installed = SidebarApps.loadAllInstalled(appContext, currentUser)
            val userInfoCache = HashMap<Int, UserInfo?>()
            val byKey = LinkedHashMap<String, Entry>(installed.size)
            val seenBlacklistPackages = HashSet<String>()

            for ((entryKey, info) in installed) {
                val pkg = info.applicationInfo.packageName
                if (isBlacklist) {
                    // Blacklist is stored per package name, so show one entry per package
                    // (preferring the current user, which loadAllInstalled enumerates first)
                    // to avoid leaving a cloned duplicate behind when unselecting.
                    if (!seenBlacklistPackages.add(pkg)) continue
                } else if (pkg in blacklistedPackages) {
                    continue
                }
                val icon = try {
                    info.getBadgedIcon(0)
                } catch (e: Exception) {
                    null
                }
                byKey[entryKey] = Entry(
                    info = info,
                    packageName = pkg,
                    label = if (isBlacklist) {
                        info.label
                    } else {
                        SidebarApps.decoratedLabel(appContext, info, currentUser, userInfoCache)
                    },
                    icon = icon,
                    userId = info.user.getIdentifier()
                )
            }

            val loadedSelected = ArrayList<Entry>()
            val selectedKeys = HashSet<String>()
            if (isBlacklist) {
                for (entry in byKey.values) {
                    if (entry.packageName in blacklistedPackages && selectedKeys.add(entry.key)) {
                        loadedSelected.add(entry)
                    }
                }
                loadedSelected.sortBy { it.label.toString().lowercase(Locale.getDefault()) }
            } else {
                for (raw in configured) {
                    val pkg = SmartSidebarConfig.appEntryComponent(raw).substringBefore('/')
                    val entryUser = SmartSidebarConfig.appEntryUserId(raw)
                    val item = if (entryUser < 0) {
                        byKey[SidebarApps.entryKey(currentUser, pkg)]
                    } else {
                        byKey[SidebarApps.entryKey(entryUser, pkg)]
                            ?: byKey[SidebarApps.entryKey(currentUser, pkg)]
                    }
                    if (item != null && selectedKeys.add(item.key)) {
                        loadedSelected.add(item)
                    }
                }
            }

            val loadedOthers = ArrayList<Entry>()
            for (entry in byKey.values) {
                if (entry.key !in selectedKeys) {
                    loadedOthers.add(entry)
                }
            }
            loadedOthers.sortBy { it.label.toString().lowercase(Locale.getDefault()) }

            mainHandler.post {
                if (isDestroyed || isFinishing) return@post
                selected.clear()
                selected.addAll(loadedSelected)
                others.clear()
                others.addAll(loadedOthers)
                refresh()
            }
        }
    }

    data class Entry(
        val info: LauncherActivityInfo,
        val packageName: String,
        val label: CharSequence,
        val icon: Drawable?,
        /** Profile the app lives in; cloned applications have their own user. */
        val userId: Int
    ) {
        val key: String get() = SidebarApps.entryKey(userId, packageName)
    }

    // ------------------------------------------------------------------------------------
    // Views
    // ------------------------------------------------------------------------------------

    private fun applyWindowScrim() {
        val surface = resolveThemeColor(android.R.attr.colorBackground, 0xFF000000.toInt())
        val scrim = GradientDrawable().apply {
            setColor((surface and 0x00FFFFFF) or (WINDOW_SCRIM_ALPHA shl 24))
        }
        window.setBackgroundDrawable(scrim)
    }

    private fun applyBlurBehind() {
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            val attrs = window.attributes
            attrs.setBlurBehindRadius(dp(48))
            window.attributes = attrs
        } catch (e: Throwable) {
            // Blur is best effort; the translucent background still looks acceptable.
        }
    }

    private fun buildHeader(): View {
        return TextView(this).apply {
            text = getString(
                if (blacklistMode) R.string.blacklist_title else R.string.manage_apps_title
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(dp(16), 0, dp(16), dp(8))
        }
    }

    private fun buildSearch(): View {
        val search = EditText(this).apply {
            hint = getString(R.string.search_apps)
            setSingleLine()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(resolveThemeColor(android.R.attr.colorControlHighlight, 0x22000000))
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    query = s?.toString()?.trim()?.lowercase(Locale.getDefault()) ?: ""
                    if (::selectedAdapter.isInitialized) refresh()
                }

                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), dp(4))
            addView(search)
        }
    }

    private fun buildDoneButton(): View {
        val done = TextView(this).apply {
            text = getString(android.R.string.ok)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(resolveThemeColor(android.R.attr.colorAccent, 0xFF4F6FFF.toInt()))
            }
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener { finish() }
        }
        return LinearLayout(this).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(done, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
    }

    private inner class AppGridAdapter(
        private val context: Context,
        private val isSelectedSection: Boolean,
        private val onToggle: (Entry) -> Unit
    ) : BaseAdapter() {

        private var items: List<Entry> = emptyList()
        private val accentColor = resolveThemeColor(android.R.attr.colorAccent, 0xFF4F6FFF.toInt())
        private val labelColor = resolveThemeColor(android.R.attr.textColorPrimary, Color.WHITE)

        fun items(): List<Entry> = items

        fun submit(newItems: List<Entry>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size

        override fun getItem(position: Int): Entry = items[position]

        override fun getItemId(position: Int): Long = items[position].key.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder: CellHolder
            val cell: LinearLayout
            if (convertView != null && convertView.tag is CellHolder) {
                cell = convertView as LinearLayout
                holder = convertView.tag as CellHolder
            } else {
                cell = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                val iconContainer = FrameLayout(context)
                val iconView = ImageView(context)
                iconContainer.addView(
                    iconView,
                    FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)
                )
                if (isSelectedSection) {
                    val badge = View(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(accentColor)
                        }
                    }
                    iconContainer.addView(
                        badge,
                        FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END)
                    )
                }
                cell.addView(iconContainer, LinearLayout.LayoutParams(dp(56), dp(56)))

                val labelView = TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                    setTextColor(labelColor)
                }
                cell.addView(
                    labelView,
                    LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT)
                )

                holder = CellHolder(iconView, labelView)
                cell.tag = holder
            }

            val entry = items[position]
            holder.icon.setImageDrawable(entry.icon)
            holder.label.text = entry.label
            cell.visibility = if (isSelectedSection && entry.key == draggingKey) {
                View.INVISIBLE
            } else {
                View.VISIBLE
            }
            cell.setOnClickListener { onToggle(entry) }
            return cell
        }

        private fun dp(value: Int): Int {
            return (value * context.resources.displayMetrics.density).toInt()
        }
    }

    private class CellHolder(
        val icon: ImageView,
        val label: TextView
    )

    private fun resolveThemeColor(attribute: Int, fallback: Int): Int {
        return try {
            val value = TypedValue()
            if (theme.resolveAttribute(attribute, value, true)) {
                if (value.resourceId != 0) getColor(value.resourceId) else value.data
            } else {
                fallback
            }
        } catch (e: Throwable) {
            fallback
        }
    }

    private fun isNight(): Boolean {
        return (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    companion object {
        private const val COLUMNS = 4
        private const val WINDOW_SCRIM_ALPHA = 0xB3
        private const val ROW_HEIGHT_DP = 92
        private const val MAX_SELECTED_FRACTION = 0.42f
        private const val DRAG_START_DELAY_MS = 200L
        private const val DRAG_LIFT_MS = 130L
        private const val DRAG_SETTLE_MS = 165L
        private const val DRAG_LIFT_SCALE = 1.14f
        private const val GRID_HYSTERESIS_FRACTION = 0.12f
        private const val SHOVE_DURATION_MS = 240L
        const val EXTRA_BLACKLIST = "blacklist"

        fun intentFor(context: Context, blacklist: Boolean): Intent {
            return Intent(context, AppPickerActivity::class.java).apply {
                putExtra(EXTRA_BLACKLIST, blacklist)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
