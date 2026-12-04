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
import android.content.ClipData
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
import android.os.UserHandle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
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
    private lateinit var selectedLabel: TextView
    private lateinit var selectedAdapter: AppGridAdapter
    private lateinit var othersAdapter: AppGridAdapter
    private lateinit var selectedGrid: GridView

    private var query: String = ""
    private var dragFrom = -1
    private var draggedEntry: Entry? = null
    private var lastDragTarget: Entry? = null
    private var pendingDragCell: View? = null
    private var pendingDragPosition = -1
    private var downX = 0f
    private var downY = 0f
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private val pendingDragRunnable = Runnable {
        val cell = pendingDragCell
        val position = pendingDragPosition
        cancelPendingDrag()
        if (cell != null && position >= 0) {
            startReordering(cell, position)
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
        setContentView(root)
        refresh()
        loadEntriesAsync()
    }

    override fun onDestroy() {
        cancelPendingDrag()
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
            setOnDragListener { _, event -> onGridDrag(event) }
        }
    }

    private fun refresh() {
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
            selectedLabel.text = getString(R.string.picker_selected)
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
    // Drag to reorder
    // ------------------------------------------------------------------------------------

    private fun startReordering(cell: View, position: Int) {
        val shown = selectedAdapter.items()
        val entry = shown.getOrNull(position) ?: return
        dragFrom = selected.indexOf(entry)
        draggedEntry = entry
        lastDragTarget = null
        if (dragFrom < 0) return
        cell.startDragAndDrop(
            ClipData.newPlainText("", ""), View.DragShadowBuilder(cell), null, 0
        )
    }

    /** Visible cell positions keyed by profile-aware [Entry.key]. */
    private fun captureCellPositions(): Map<String, PointF> {
        val shown = selectedAdapter.items()
        val firstVisible = selectedGrid.firstVisiblePosition
        val result = HashMap<String, PointF>()
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            val entry = shown.getOrNull(firstVisible + index) ?: continue
            result[entry.key] = PointF(child.left.toFloat(), child.top.toFloat())
        }
        return result
    }

    private fun animateShove(before: Map<String, PointF>) {
        val shown = selectedAdapter.items()
        val firstVisible = selectedGrid.firstVisiblePosition
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            val entry = shown.getOrNull(firstVisible + index) ?: continue
            val previous = before[entry.key] ?: continue
            val dx = previous.x - child.left
            val dy = previous.y - child.top
            if (dx == 0f && dy == 0f) continue
            child.animate().cancel()
            child.translationX = dx
            child.translationY = dy
            child.animate()
                .translationX(0f)
                .translationY(0f)
                .setDuration(SHOVE_DURATION_MS)
                .setInterpolator(OvershootInterpolator(1.1f))
                .start()
        }
    }

    /**
     * Long press detection is handled here rather than through GridView's long click listener,
     * which does not fire reliably alongside clickable child cells.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!blacklistMode && query.isEmpty() && ::selectedAdapter.isInitialized) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val hit = findSelectedCell(ev.rawX, ev.rawY)
                    if (hit != null) {
                        pendingDragCell = hit.first
                        pendingDragPosition = hit.second
                        pendingDragCell?.postDelayed(pendingDragRunnable, DRAG_START_DELAY_MS)
                    }
                }

                MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.x - downX) > touchSlop || abs(ev.y - downY) > touchSlop) {
                        cancelPendingDrag()
                    }
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> cancelPendingDrag()
            }
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = ev.x
            downY = ev.y
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun cancelPendingDrag() {
        pendingDragCell?.removeCallbacks(pendingDragRunnable)
        pendingDragCell = null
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

    /**
     * One drag listener on the grid instead of one per cell so recycled cells never report stale
     * swap positions.
     */
    private fun onGridDrag(event: DragEvent): Boolean {
        return when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> true
            DragEvent.ACTION_DRAG_LOCATION -> {
                onDragMoved(event.x, event.y)
                true
            }

            DragEvent.ACTION_DRAG_ENDED -> {
                dragFrom = -1
                draggedEntry = null
                lastDragTarget = null
                persist()
                true
            }

            else -> true
        }
    }

    /** Swap the dragged entry with the entry under the finger, once per newly entered entry. */
    private fun onDragMoved(x: Float, y: Float) {
        if (dragFrom < 0 || blacklistMode) return
        val hit = cellEntryAt(x, y) ?: return
        if (hit.second == draggedEntry) {
            lastDragTarget = null
            return
        }
        if (hit.second == lastDragTarget) return
        lastDragTarget = hit.second
        val to = selected.indexOf(hit.second)
        if (to < 0 || to == dragFrom) return
        val before = captureCellPositions()
        val item = selected.removeAt(dragFrom)
        selected.add(to, item)
        dragFrom = to
        selectedAdapter.submit(filter(selected))
        selectedGrid.post { animateShove(before) }
    }

    /** Adapter position and entry under local coordinates of [selectedGrid]. */
    private fun cellEntryAt(x: Float, y: Float): Pair<Int, Entry>? {
        val shown = selectedAdapter.items()
        val firstVisible = selectedGrid.firstVisiblePosition
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            if (x >= child.left && x < child.right && y >= child.top && y < child.bottom) {
                val position = firstVisible + index
                val entry = shown.getOrNull(position) ?: continue
                return position to entry
            }
        }
        return null
    }

    // ------------------------------------------------------------------------------------
    // Data
    // ------------------------------------------------------------------------------------

    private fun loadEntriesAsync() {
        val appContext = applicationContext
        val isBlacklist = blacklistMode
        val currentUser = userId

        loader.execute {
            val configured: List<String> = if (isBlacklist) {
                SmartSidebarConfig.getBlacklist(appContext.contentResolver, currentUser)
            } else {
                SmartSidebarConfig.getApps(appContext.contentResolver, currentUser)
            }
            val installed = SidebarApps.loadAllInstalled(appContext, currentUser)
            val userInfoCache = HashMap<Int, UserInfo?>()
            val byKey = LinkedHashMap<String, Entry>(installed.size)

            for ((entryKey, info) in installed) {
                val icon = try {
                    info.getBadgedIcon(0)
                } catch (e: Exception) {
                    null
                }
                byKey[entryKey] = Entry(
                    info = info,
                    packageName = info.applicationInfo.packageName,
                    label = SidebarApps.decoratedLabel(appContext, info, currentUser, userInfoCache),
                    icon = icon,
                    userId = info.user.getIdentifier()
                )
            }

            val loadedSelected = ArrayList<Entry>()
            val selectedKeys = HashSet<String>()
            if (isBlacklist) {
                val blacklistedPackages = configured.toSet()
                for (entry in byKey.values) {
                    if (entry.packageName in blacklistedPackages && selectedKeys.add(entry.key)) {
                        loadedSelected.add(entry)
                    }
                }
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
        private const val DRAG_START_DELAY_MS = 350L
        private const val SHOVE_DURATION_MS = 220L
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
