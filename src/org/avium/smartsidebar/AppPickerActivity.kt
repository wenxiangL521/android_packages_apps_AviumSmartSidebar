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
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/**
 * App picker, styled after the launcher's all apps drawer. The apps already in the panel come
 * first (long press to drag them into the wanted order), the remaining apps are listed below and
 * are added with a tap.
 */
class AppPickerActivity : Activity() {

    private val userId: Int = UserHandle.myUserId()
    private var blacklistMode = false
    private lateinit var selected: MutableList<Entry>
    private lateinit var others: MutableList<Entry>
    private lateinit var selectedAdapter: AppGridAdapter
    private lateinit var othersAdapter: AppGridAdapter
    private var query: String = ""
    private var dragFrom = -1
    private var draggedEntry: Entry? = null
    private var lastDragTarget: Entry? = null
    private lateinit var selectedGrid: GridView
    private var pendingDragCell: View? = null
    private var pendingDragPosition = -1
    private var downX = 0f
    private var downY = 0f
    private val touchSlop by lazy { android.view.ViewConfiguration.get(this).scaledTouchSlop }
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
        loadEntries()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(24), dp(8), dp(8))
        }
        root.addView(buildHeader())
        root.addView(buildSearch())

        selectedAdapter = AppGridAdapter(this, true) { entry, _ -> remove(entry) }
        selectedGrid = buildGrid(selectedAdapter)
        root.addView(buildSectionLabel(getString(R.string.picker_selected)))
        root.addView(selectedGrid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        othersAdapter = AppGridAdapter(this, false) { entry, _ -> add(entry) }
        val othersGrid = buildGrid(othersAdapter)
        root.addView(buildSectionLabel(getString(R.string.picker_more_apps)))
        root.addView(othersGrid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        root.addView(buildDoneButton())
        setContentView(root)
        refresh()
    }

    // ------------------------------------------------------------------------------------
    // Sections
    // ------------------------------------------------------------------------------------

    private fun buildSectionLabel(title: String): View {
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
        // GridView wrap_content only measures one row, so size the selected section by hand.
        val rows = (visibleSelected.size + COLUMNS - 1) / COLUMNS
        selectedGrid.layoutParams = (selectedGrid.layoutParams as LinearLayout.LayoutParams).apply {
            height = rows * dp(ROW_HEIGHT_DP) + dp(8)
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
                contentResolver, userId, selected.map { it.packageName }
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

    /** Where every visible cell of the selected grid currently is, keyed by package name. */
    private fun captureCellPositions(): Map<String, android.graphics.PointF> {
        val shown = selectedAdapter.items()
        val result = HashMap<String, android.graphics.PointF>()
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            val entry = shown.getOrNull(index) ?: continue
            result[entry.packageName] = android.graphics.PointF(
                child.left.toFloat(), child.top.toFloat()
            )
        }
        return result
    }

    private fun animateShove(before: Map<String, android.graphics.PointF>) {
        val shown = selectedAdapter.items()
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            val entry = shown.getOrNull(index) ?: continue
            val previous = before[entry.packageName] ?: continue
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
                .setInterpolator(android.view.animation.OvershootInterpolator(1.1f))
                .start()
        }
    }

    /**
     * Long press detection is done here rather than through the GridView long click listener,
     * which does not fire reliably for these cells: every touch goes through this method, so the
     * reorder drag can be started from the cell that is under the finger.
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (!blacklistMode && ::selectedAdapter.isInitialized) {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    val hit = findSelectedCell(ev.rawX, ev.rawY)
                    if (hit != null) {
                        pendingDragCell = hit.first
                        pendingDragPosition = hit.second
                        pendingDragCell?.postDelayed(pendingDragRunnable, DRAG_START_DELAY_MS)
                    }
                }

                android.view.MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.x - downX) > touchSlop || abs(ev.y - downY) > touchSlop) {
                        cancelPendingDrag()
                    }
                }

                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> cancelPendingDrag()
            }
        }
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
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

    /** Global position of the selected cell under the given raw coordinates. */
    private fun findSelectedCell(rawX: Float, rawY: Float): Pair<View, Int>? {
        val location = IntArray(2)
        selectedGrid.getLocationOnScreen(location)
        val localX = rawX - location[0] + selectedGrid.scrollX
        val localY = rawY - location[1] + selectedGrid.scrollY
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            if (localX >= child.left && localX < child.right &&
                localY >= child.top && localY < child.bottom
            ) {
                return child to index
            }
        }
        return null
    }

    /**
     * One listener on the grid instead of one per cell: the target is resolved from the drag
     * coordinates, otherwise recycled cells keep reporting stale positions and the two icons
     * under the finger trade places forever.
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
            // The finger is still over the dragged icon: nothing to do.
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

    /** Entry of the selected cell under the given coordinates (local to the selected grid). */
    private fun cellEntryAt(x: Float, y: Float): Pair<Int, Entry>? {
        val shown = selectedAdapter.items()
        for (index in 0 until selectedGrid.childCount) {
            val child = selectedGrid.getChildAt(index) ?: continue
            if (x >= child.left && x < child.right && y >= child.top && y < child.bottom) {
                val entry = shown.getOrNull(index) ?: continue
                return index to entry
            }
        }
        return null
    }

    // ------------------------------------------------------------------------------------
    // Data
    // ------------------------------------------------------------------------------------

    private fun loadEntries() {
        selected = ArrayList()
        others = ArrayList()
        val launcherApps = getSystemService(LauncherApps::class.java)
        val user = UserHandle.of(userId)
        val configured: List<String> = if (blacklistMode) {
            SmartSidebarConfig.getBlacklist(contentResolver, userId)
        } else {
            SmartSidebarConfig.getApps(contentResolver, userId)
        }
        val byKey = LinkedHashMap<String, Entry>()
        for (profile in profiles(user)) {
            val cloneProfile = isCloneProfile(profile)
            try {
                for (info in launcherApps.getActivityList(null, profile)) {
                    val packageName = info.applicationInfo.packageName
                    if (packageName == getPackageName()) continue
                    if (cloneProfile && !isCloneable(info)) continue
                    val key = key(profile.getIdentifier(), packageName)
                    byKey.putIfAbsent(
                        key,
                        Entry(
                            info = info,
                            packageName = packageName,
                            label = decoratedLabel(info, profile.getIdentifier()),
                            userId = profile.getIdentifier()
                        )
                    )
                }
            } catch (e: Exception) {
                // Skip this profile.
            }
        }
        for (entry in configured) {
            val packageName = SmartSidebarConfig.appEntryComponent(entry).substringBefore('/')
            val entryUser = SmartSidebarConfig.appEntryUserId(entry)
            val item = if (entryUser < 0) {
                byKey[key(userId, packageName)]
            } else {
                byKey[key(entryUser, packageName)] ?: byKey[key(userId, packageName)]
            }
            item?.let { if (!selected.contains(it)) selected.add(it) }
        }
        for (entry in byKey.values) {
            if (!selected.contains(entry)) others.add(entry)
        }
        others.sortBy { it.label.toString().lowercase(Locale.getDefault()) }
    }

    private fun key(userId: Int, packageName: String): String = "$userId/$packageName"

    private fun isCloneProfile(user: UserHandle): Boolean {
        return try {
            getSystemService(UserManager::class.java)
                ?.getUserInfo(user.getIdentifier())?.isCloneProfile ?: false
        } catch (e: Exception) {
            false
        }
    }

    /** Same rule Settings uses for the cloned apps page. */
    private fun isCloneable(info: LauncherActivityInfo): Boolean {
        val appInfo = info.applicationInfo ?: return true
        if (!appInfo.isSystemApp && !appInfo.isResourceOverlay) {
            return true
        }
        return try {
            resources.getStringArray(com.android.internal.R.array.cloneable_apps)
                ?.contains(appInfo.packageName) == true
        } catch (e: Exception) {
            false
        }
    }

    /** Enabled profiles, always including the current user. */
    private fun profiles(current: UserHandle): List<UserHandle> {
        val userManager = getSystemService(android.os.UserManager::class.java)
        val result = ArrayList<UserHandle>()
        result.add(current)
        try {
            userManager?.getEnabledProfiles()?.forEach { profile ->
                if (profile.getIdentifier() != current.getIdentifier()) result.add(profile)
            }
        } catch (e: Exception) {
            // Only the current profile is listed.
        }
        return result
    }

    /** Cloned applications get a marker so they can be told apart from the original. */
    private fun decoratedLabel(info: LauncherActivityInfo, entryUserId: Int): CharSequence {
        if (entryUserId == userId) return info.label
        val userManager = getSystemService(android.os.UserManager::class.java)
        val userInfo = try {
            userManager?.getUserInfo(entryUserId)
        } catch (e: Exception) {
            null
        }
        val marker = if (userInfo != null && userInfo.isCloneProfile) {
            getString(R.string.profile_clone)
        } else {
            userInfo?.name ?: entryUserId.toString()
        }
        return "${info.label} · $marker"
    }

    data class Entry(
        val info: LauncherActivityInfo,
        val packageName: String,
        val label: CharSequence,
        /** Profile the app lives in; cloned applications have their own user. */
        val userId: Int
    )

    // ------------------------------------------------------------------------------------
    // Views
    // ------------------------------------------------------------------------------------

    /** Ask the window manager to blur whatever is behind this translucent window. */
    /**
     * Frosted sheet behind the picker, built the same way as the AviumUI app pickers: the surface
     * colour comes from the DayNight theme, so the sheet is light in light mode and dark in dark
     * mode, and the labels keep their contrast whatever the wallpaper looks like.
     */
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
        private val onToggle: (Entry, Boolean) -> Unit
    ) : BaseAdapter() {

        private var items: List<Entry> = emptyList()

        fun items(): List<Entry> = items

        fun submit(newItems: List<Entry>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size

        override fun getItem(position: Int): Entry = items[position]

        override fun getItemId(position: Int): Long =
            items[position].packageName.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val entry = items[position]
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }

            val iconContainer = FrameLayout(context)
            iconContainer.addView(
                ImageView(context).apply {
                    setImageDrawable(entry.info.getBadgedIcon(0))
                },
                FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)
            )
            if (isSelectedSection) {
                iconContainer.addView(
                    View(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(resolveThemeColor(android.R.attr.colorAccent, 0xFF4F6FFF.toInt()))
                        }
                    },
                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END)
                )
            }
            cell.addView(iconContainer, LinearLayout.LayoutParams(dp(56), dp(56)))

            cell.addView(TextView(context).apply {
                text = entry.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
                setTextColor(resolveThemeColor(android.R.attr.textColorPrimary, Color.WHITE))
            }, LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT))

            cell.setOnClickListener { onToggle(entry, !isSelectedSection) }
            return cell
        }

        private fun dp(value: Int): Int {
            return (value * context.resources.displayMetrics.density).toInt()
        }
    }

    /** Resolves a colour from the current DayNight theme, the same way the AviumUI pickers do. */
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
