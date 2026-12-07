package com.aimagic.admin

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.time.Instant

internal fun MainActivity.observeUpdates(view: View, render: (UpdateState) -> Unit) {
    var remove: (() -> Unit)? = null
    fun attach() {
        if (remove == null) remove = updates.observe(render)
    }
    view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { attach() }
        override fun onViewDetachedFromWindow(v: View) {
            remove?.invoke()
            remove = null
        }
    })
    if (view.isAttachedToWindow) attach()
}

internal fun updatesPage() = Page("App updates", "AiMagic Admin releases on GitHub") { body ->
    val version = section(body, "Installed version", featured = true)
    val history = updates.history
    val headline = row().apply { gravity = Gravity.CENTER_VERTICAL }
    headline.addView(iconTile(SpatialIcon.PACKAGE, palette.accent), LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) })
    headline.addView(text("v${history.current}", 26, palette.ink, true))
    version.addView(headline, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    stats(version, "Current version" to history.current, "Previous version" to (history.previous ?: "Not recorded"),
        "Last updated" to displayTime(Instant.ofEpochMilli(history.updatedAt).toString()))

    val releasePanel = column().also { body.addView(it) }
    var displayedPhase: UpdatePhase? = null
    var displayedRelease: AppRelease? = null
    var progress: ProgressBar? = null
    var rateLabel: TextView? = null
    var checkLabel: TextView? = null
    observeUpdates(releasePanel) { state ->
        val release = state.release
        if (displayedPhase != state.phase || displayedRelease != release) {
            displayedPhase = state.phase
            displayedRelease = release
            releasePanel.removeAllViews()
            progress = null
            rateLabel = null
            val panel = section(releasePanel, if (release == null) "GitHub releases" else "Available release")
            if (release != null) {
                label(panel, "v${release.version}", 21, palette.ink, true, 4)
                stats(panel, "Released" to displayTime(release.publishedAt), "Download size" to formatBytes(release.size))
            }
            when (state.phase) {
                UpdatePhase.IDLE -> label(panel, "Check GitHub for a newer signed build.", 14, palette.muted, bottom = 8)
                UpdatePhase.CHECKING -> label(panel, "Checking GitHub…", 14, palette.muted, bottom = 8)
                UpdatePhase.CURRENT -> label(panel, "You’re up to date", 17, palette.ink, true, 9)
                UpdatePhase.AVAILABLE -> label(panel, "Update available", 15, palette.accent, true, 8)
                UpdatePhase.DOWNLOADING, UpdatePhase.VERIFYING -> {
                    val header = row().apply { gravity = Gravity.CENTER_VERTICAL }
                    val icon = iconTile(SpatialIcon.DOWNLOAD, palette.accent)
                    header.addView(icon, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(10) })
                    header.addView(text(if (state.phase == UpdatePhase.DOWNLOADING) "Downloading update" else "Verifying installer", 15, palette.ink, true))
                    panel.addView(header, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9); bottomMargin = dp(7) })
                    SpatialMotion.float(icon, dp(3).toFloat())
                    progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progressTintList = ColorStateList.valueOf(palette.accent)
                        progressBackgroundTintList = ColorStateList.valueOf(palette.soft)
                        contentDescription = "Update download progress"
                    }.also { panel.addView(it, LinearLayout.LayoutParams(-1, dp(10))) }
                    rateLabel = label(panel, "", 12, palette.muted, bottom = 6)
                    if (state.phase == UpdatePhase.DOWNLOADING) action(panel, "Cancel download") { updates.cancelDownload() }
                }
                UpdatePhase.READY -> label(panel, "Download verified. Ready to install.", 14, palette.ink, true, 8)
                UpdatePhase.FAILED -> label(panel, state.error.orEmpty(), 14, palette.ink, bottom = 8)
            }

            when {
                state.phase == UpdatePhase.READY -> compactAction(panel, "Install update", SpatialIcon.PACKAGE, primary = true) {
                    updates.install(this)?.let(::toast)
                }
                !state.busy && release != null -> compactAction(panel, "Download update", SpatialIcon.DOWNLOAD, primary = true) {
                    updates.startDownload()
                }
            }
            if (!state.busy) compactAction(panel, "Check for updates", SpatialIcon.REFRESH) { updates.check() }
            checkLabel = label(panel, "", 12, palette.muted)
            if (release?.notes?.isNotBlank() == true) {
                val notes = section(releasePanel, "What’s new")
                label(notes, release.notes, 14)
            }
            compactAction(releasePanel, "View GitHub releases", SpatialIcon.NEXT) { openExternal(RELEASES_WEB) }
        }
        checkLabel?.text = if (state.checkedAt > 0) "Last checked ${displayTime(Instant.ofEpochMilli(state.checkedAt).toString())}" else ""
        if (release != null && progress != null) {
            val percent = ((state.received * 100) / release.size).toInt().coerceIn(0, 100)
            progress?.setProgress(percent, percent > 0)
            rateLabel?.text = "${formatBytes(state.received)} of ${formatBytes(release.size)} · ${percent}%"
        }
    }
}

private fun formatBytes(bytes: Long): String =
    if (bytes >= 1024 * 1024) "%.1f MB".format(bytes / (1024.0 * 1024.0))
    else "%.0f KB".format(bytes / 1024.0)
