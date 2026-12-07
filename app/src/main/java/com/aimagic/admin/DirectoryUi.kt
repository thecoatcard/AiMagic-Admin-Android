package com.aimagic.admin

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView

internal data class Badge(val text: String, val color: Int)

internal fun MainActivity.badge(item: Badge): TextView = text(item.text, 11, palette.ink, true).apply {
    background = shape(item.color.opacity(.12f), dp(8), item.color.opacity(.26f))
    setPadding(dp(8), dp(4), dp(8), dp(4))
}

internal fun MainActivity.avatar(email: String, size: Int): TextView {
    val name = email.substringBefore('@')
    val parts = name.split('.', '_', '-', '+').filter(String::isNotBlank)
    val initials = if (parts.size > 1) parts.take(2).joinToString("") { it.take(1) } else name.take(2)
    return text(initials.uppercase().ifBlank { "?" }, size, palette.accent, true).apply {
        gravity = Gravity.CENTER
        background = rounded(palette.accent.opacity(.12f), 12)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}

internal fun MainActivity.statusBadge(status: String): Badge = Badge(readable(status), when (status.lowercase()) {
    "active", "succeeded", "resolved" -> palette.success
    "blocked", "failed", "high" -> palette.danger
    "in_progress", "unresolved", "medium" -> palette.warning
    "open", "premium" -> palette.accent
    else -> palette.muted
})

internal fun MainActivity.compactRecord(
    parent: LinearLayout, title: String, subtitle: String = "", identity: String? = null,
    icon: SpatialIcon = SpatialIcon.SUPPORT, badges: List<Badge> = emptyList(),
    checked: Boolean? = null, onCheck: (Boolean) -> Unit = {}, open: () -> Unit
) {
    val surface = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = touchSurface(spatialSurface(palette, 1, dp(16), solid = true), palette, dp(16))
        setPadding(dp(12), dp(5), dp(7), dp(5))
    }
    val target = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        isFocusable = true
        setOnClickListener { open() }
    }
    val leading = if (identity == null) iconTile(icon, palette.accent) else avatar(identity, 13)
    target.addView(leading, LinearLayout.LayoutParams(dp(39), dp(39)).apply { marginEnd = dp(11) })
    val copy = column().apply { setPadding(0, dp(6), 0, dp(6)) }
    label(copy, title, 14, palette.ink, true, if (subtitle.isBlank() && badges.isEmpty()) 0 else 3)
    if (subtitle.isNotBlank()) label(copy, subtitle, 12, palette.muted, bottom = if (badges.isEmpty()) 0 else 5)
    if (badges.isNotEmpty()) {
        val rail = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val group = row()
        badges.filter { it.text.isNotBlank() }.forEach { item ->
            group.addView(badge(item), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(5) })
        }
        rail.addView(group)
        copy.addView(rail)
    }
    target.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
    target.addView(iconView(SpatialIcon.NEXT, palette.muted), LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(5) })
    surface.addView(target, LinearLayout.LayoutParams(0, -2, 1f))
    if (checked != null) surface.addView(CheckBox(this).apply {
        contentDescription = "Select ${title}"
        isChecked = checked
        buttonTintList = ColorStateList.valueOf(palette.accent)
        setOnCheckedChangeListener { _, value -> onCheck(value) }
    }, LinearLayout.LayoutParams(dp(48), dp(48)))
    parent.addView(surface, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
}

internal fun MainActivity.compactAction(parent: LinearLayout, title: String, icon: SpatialIcon, primary: Boolean = false, open: () -> Unit) {
    val view = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPadding(dp(11), dp(5), dp(11), dp(5))
        background = touchSurface(shape(if (primary) palette.accent else palette.surface, dp(12), palette.rim), palette, dp(12))
        isFocusable = true
        setOnClickListener { open() }
    }
    val color = if (primary) palette.accentInk else palette.ink
    view.addView(iconView(icon, color), LinearLayout.LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(9) })
    view.addView(text(title, 13, color, true), LinearLayout.LayoutParams(0, -2, 1f))
    if (!primary) view.addView(iconView(SpatialIcon.NEXT, palette.muted), LinearLayout.LayoutParams(dp(15), dp(15)))
    parent.addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
}

internal fun MainActivity.filterRail(parent: LinearLayout, initial: String, options: List<Pair<String, String>>, onChange: (String) -> Unit) {
    val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
    val rail = row()
    val items = options.map { (value, caption) ->
        val item = text(caption, 12, palette.ink, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(13), 0, dp(13), 0)
            isFocusable = true
        }
        rail.addView(item, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(7) })
        value to item
    }
    fun select(next: String) {
        items.forEach { (value, item) ->
            item.isSelected = value == next
            item.background = touchSurface(shape(if (item.isSelected) palette.accent.opacity(.12f) else palette.surface,
                dp(10), if (item.isSelected) palette.accent else palette.rim), palette, dp(10))
        }
    }
    items.forEach { (value, item) -> item.setOnClickListener { select(value); onChange(value) } }
    select(initial)
    scroll.addView(rail)
    parent.addView(scroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
}
