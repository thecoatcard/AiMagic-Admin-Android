package com.aimagic.admin

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.*
import java.util.concurrent.Executors
import org.json.JSONObject

internal class Page(val title: String, val subtitle: String, val render: MainActivity.(LinearLayout) -> Unit) {
    var scrollY = 0
}
class MainActivity : Activity() {
    internal val updates by lazy { AppUpdates.get(this) }
    internal var api = AiMagicApi()
    internal var role: Role? = null
    internal var account = ""
    internal lateinit var palette: Palette
        private set
    private val themes by lazy { FrontendThemes(assets) }
    private val fonts by lazy { BrandFonts(assets) }
    private val executor = Executors.newFixedThreadPool(5)
    private lateinit var store: SessionStore
    private lateinit var root: LinearLayout
    private var serial = 0
    private var writing = false
    private var tab = 0
    private val stacks = List(5) { mutableListOf<Page>() }
    private var current: Page? = null
    private var currentScroll: ScrollView? = null
    private val refreshReads = mutableMapOf<LinearLayout, () -> Unit>()
    private val liveReads = mutableMapOf<LinearLayout, () -> Unit>()
    private val readIdentities = mutableMapOf<LinearLayout, Any>()
    private val readStates = mutableMapOf<LinearLayout, String>()
    private var syncLabel: TextView? = null
    private val snapshots = object : LinkedHashMap<Any, JSONObject>(48, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, JSONObject>?) = size > 48
    }
    private val syncHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastSync = 0L
    private val syncTick = object : Runnable {
        override fun run() {
            if (role != null && !writing && activeDialog == null) syncLive()
            syncHandler.postDelayed(this, 35_000)
        }
    }
    private val settings by lazy { getSharedPreferences("ui_settings", MODE_PRIVATE) }
    private var theme by lazyTheme()
    private val ticketNoteDrafts = mutableMapOf<String, StaffNoteDraft>()
    internal fun ticketNoteDraft(id: String) = ticketNoteDrafts.getOrPut(id) { StaffNoteDraft() }
    private val ticketDrafts = mutableMapOf<String, TicketReplyDraft>()
    internal fun ticketReplyDraft(id: String) = ticketDrafts.getOrPut(id) { TicketReplyDraft() }
    private var pendingPicker: ((android.net.Uri) -> Unit)? = null
    internal var activeDialog: AlertDialog? = null
        private set

    private fun lazyTheme() = object : kotlin.properties.ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = settings.getString("theme", "Light") ?: "Light"
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) { settings.edit().putString("theme", value).apply() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        store = SessionStore(this)
        cacheDir.resolve("exports").listFiles()?.forEach { it.delete() }
        api.token = store.read()
        if (api.token == null) signIn() else resumeSession()
    }

    override fun onDestroy() {
        syncHandler.removeCallbacks(syncTick)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        updates.checkAutomatically()
        if (role != null && android.os.SystemClock.elapsedRealtime() - lastSync >= 20_000) syncLive()
        syncHandler.postDelayed(syncTick, 35_000)
    }

    override fun onStop() {
        syncHandler.removeCallbacks(syncTick)
        super.onStop()
    }

    private fun syncLive() {
        lastSync = android.os.SystemClock.elapsedRealtime()
        liveReads.values.toList().forEach { it() }
    }

    @Deprecated("Android back dispatch")
    override fun onBackPressed() {
        if (writing) return
        when {
            role != null && stacks[tab].size > 1 -> back()
            role != null && tab != 0 -> selectTab(0)
            role == null && current?.title == "Check your email" -> signIn()
            else -> super.onBackPressed()
        }
    }

    private fun resumeSession() {
        display(Page("AiMagic Admin", "Secure sign-in") { body ->
            val state = section(body, "Checking your session")
            load(state, { api.get("/auth/me") }) { acceptIdentity(it) }
        })
    }

    internal fun selectTab(index: Int) {
        if (writing) return
        tab = index
        if (stacks[index].isEmpty()) stacks[index].add(rootPage(index))
        display(stacks[index].last())
    }

    internal fun open(page: Page) {
        if (writing) return
        stacks[tab].add(page)
        display(page)
    }

    internal fun back() {
        if (writing) return
        if (stacks[tab].size > 1) stacks[tab].removeAt(stacks[tab].lastIndex)
        selectTab(tab)
    }

    internal fun refresh() {
        if (writing) return
        refreshReads.values.toList().forEach { it() }
    }

    private fun refreshAffected(panel: LinearLayout) {
        val ancestors = generateSequence(panel as View?) { it.parent as? View }.toList()
        val containing = refreshReads.entries.firstOrNull { it.key in ancestors }
        if (containing != null) containing.value()
        else if (refreshReads.size == 1) refreshReads.values.single()()
        else refreshReads.entries.toList().filter { (view, _) ->
            generateSequence(view as View?) { it.parent as? View }.any { it === panel }
        }.forEach { it.value() }
    }

    internal fun refreshSection(section: LinearLayout) { refreshReads[section]?.invoke() }

    private fun rootPage(index: Int) = when (index) {
        0 -> overviewPage()
        1 -> usersPage()
        2 -> supportPage()
        3 -> usagePage()
        else -> morePage()
    }

    private fun display(page: Page) {
        currentScroll?.let { current?.scrollY = it.scrollY }
        serial++
        refreshReads.clear()
        liveReads.clear()
        readStates.clear()
        readIdentities.clear()
        syncLabel = null
        current = page
        val systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        palette = themes.resolve(theme, systemDark)
        val signedIn = role != null
        root = column().apply {
            background = AmbientCanvas(palette, dp(24), dots = !signedIn)
            setOnApplyWindowInsetsListener { view, insets ->
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        setContentView(root)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                if (palette.dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
        val compact = signedIn && page.title in setOf("Users", "User details", "Support", "Ticket", "Usage")
        if (signedIn) renderToolbar(page, compact)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        currentScroll = scroll
        val center = FrameLayout(this)
        val body = column().apply { setPadding(dp(16), dp(14), dp(16), dp(22)) }
        center.addView(body, FrameLayout.LayoutParams(-1, -2,
            if (signedIn) Gravity.TOP else Gravity.CENTER_VERTICAL))
        scroll.addView(center, FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (!signedIn) {
            val shield = iconTile(SpatialIcon.SHIELD, palette.accent, dp(28), 16)
            body.addView(shield, LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(12)
            })
            SpatialMotion.float(shield, dp(4).toFloat())
        }
        val title = if (!compact) label(body, page.title, 30, palette.ink, true, 6).apply {
            typeface = fonts.typeface(true, 700)
            letterSpacing = -.02f
            if (!signedIn) gravity = Gravity.CENTER
        } else null
        if (!signedIn && title != null) title.post {
            val width = title.paint.measureText(title.text.toString()).coerceAtLeast(1f)
            val start = (title.width - width) / 2
            title.paint.shader = LinearGradient(start, 0f, start + width, title.height.toFloat(),
                palette.accent, palette.info, Shader.TileMode.CLAMP)
            title.invalidate()
        }
        if (page.subtitle.isNotBlank() && (!compact || page.title in setOf("Support", "Usage"))) label(body, page.subtitle, 14, palette.muted, false, 14).apply {
            if (!signedIn) gravity = Gravity.CENTER
        }
        val content = column().also { body.addView(it) }
        page.render.invoke(this, content)
        if (page.scrollY > 0) scroll.post { scroll.scrollTo(0, page.scrollY) }
        if (signedIn) renderNavigation()
        SpatialMotion.appear(body, dp(10).toFloat())
        root.requestApplyInsets()
    }

    private fun renderToolbar(page: Page, compact: Boolean) {
        val top = row().apply {
            setPadding(dp(10), dp(4), dp(6), dp(4))
            gravity = Gravity.CENTER_VERTICAL
            background = spatialSurface(palette, 1, dp(20))
        }
        if (stacks[tab].size > 1) top.addView(iconAction(SpatialIcon.BACK, "Go back", ::back), LinearLayout.LayoutParams(dp(48), dp(48)))
        else top.addView(iconTile(SpatialIcon.SHIELD, palette.accent, dp(17), 8), LinearLayout.LayoutParams(dp(32), dp(32)))
        top.addView(text(if (compact) page.title else "AiMagic", if (compact) 19 else 16, palette.ink, true).apply {
            if (compact) typeface = fonts.typeface(true, 700)
            letterSpacing = -.02f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, dp(43), 1f))
        syncLabel = text("", 11, palette.muted, true).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            maxLines = 2
        }
        top.addView(syncLabel, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) })
        top.addView(iconAction(SpatialIcon.REFRESH, "Refresh screen", ::refresh), LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(top, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(12), dp(8), dp(12), 0)
        })
    }

    private fun renderNavigation() {
        val nav = row().apply {
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = spatialSurface(palette, 2, dp(20))
            elevate(6)
        }
        val items = listOf("Overview" to SpatialIcon.GRID, "Users" to SpatialIcon.USERS,
            "Support" to SpatialIcon.SUPPORT, "Usage" to SpatialIcon.CHART, "More" to SpatialIcon.MENU)
        items.forEachIndexed { index, (name, icon) ->
            val selected = index == tab
            val color = if (selected) palette.accent else palette.muted
            val item = column().apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(53)
                isFocusable = true
                contentDescription = name
                isSelected = selected
                background = touchSurface(rounded(if (selected) palette.accent.opacity(.12f) else Color.TRANSPARENT, 12), palette, dp(12))
                addView(iconView(icon, color), LinearLayout.LayoutParams(dp(19), dp(19)))
                addView(text(name, 10, color, selected).apply {
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
                setOnClickListener { if (!selected) selectTab(index) }
                SpatialMotion.press(this)
            }
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
        }
        root.addView(nav, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), dp(7)) })
    }

    private fun signIn(initialEmail: String = "", notice: String = "") {
        display(Page("Coatcard AiMagic", "Sign in with your staff email") { body ->
            val panel = section(body, "Sign In", featured = true)
            SpatialMotion.appear(panel, 0f, scale = .95f, delay = 150)
            label(panel, "Enter your email to receive a one-time password", 14, palette.muted, bottom = 12)
            if (notice.isNotBlank()) label(panel, notice, 14, palette.warning, bottom = 12)
            val email = field(panel, "Work email", initialEmail, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
            action(panel, "Send sign-in code", primary = true) {
                val address = email.text.toString().trim().lowercase()
                if (!android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
                    email.error = "Enter a valid email address"
                    return@action
                }
                requestCode(panel, address)
            }
            label(body, "Access is limited to AiMagic administrators and owners.", 13, palette.muted)
        })
    }

    private fun requestCode(panel: LinearLayout, email: String) {
        perform(panel, "Sending code…", signedIn = false, mutation = false, task = {
            api.call("POST", "/auth/login", body = json("email" to email, "client" to ADMIN_MOBILE_CLIENT),
                signedIn = false).objectValue()
        }) { verify(email, System.currentTimeMillis(), it.string("session_client") == ADMIN_MOBILE_CLIENT) }
    }

    private fun verify(email: String, sentAt: Long, isolatedSession: Boolean) {
        display(Page("Check your email", email) { body ->
            val panel = section(body, "Enter your six-digit code", featured = true)
            SpatialMotion.appear(panel, 0f, scale = .95f, delay = 150)
            val otp = field(panel, "Sign-in code", inputType = InputType.TYPE_CLASS_NUMBER).apply {
                filters = arrayOf(android.text.InputFilter.LengthFilter(6))
                setAutofillHints("smsOTPCode")
            }
            action(panel, "Verify and sign in", primary = true) {
                val code = otp.text.toString().trim()
                if (!code.matches(Regex("[0-9]{6}"))) {
                    otp.error = "Enter all six digits"
                    return@action
                }
                perform(panel, "Verifying…", signedIn = false, mutation = false, task = {
                    val body = json("email" to email, "otp" to code)
                    if (isolatedSession) body.put("client", ADMIN_MOBILE_CLIENT)
                    val token = api.call("POST", "/auth/verify", body = body, signedIn = false)
                        .objectValue().string("token")
                    check(token.isNotBlank())
                    api.token = token
                    try {
                        api.get("/auth/me").also { identity ->
                            if (Role.from(identity.string("role")) == null) {
                                runCatching { api.call("POST", "/auth/logout") }
                            } else {
                                store.save(token)
                            }
                        }
                    } catch (error: Exception) {
                        api.token = null
                        throw error
                    }
                }) { acceptIdentity(it) }
            }
            action(panel, "Resend code") {
                val remaining = 60 - (System.currentTimeMillis() - sentAt) / 1000
                if (remaining > 0) toast("You can request another code in ${remaining}s.")
                else requestCode(panel, email)
            }
            action(panel, "Use another email") { signIn(email) }
        })
    }

    private fun acceptIdentity(identity: JSONObject) {
        role = Role.from(identity.string("role"))
        account = identity.string("email")
        if (role == null) clearSession("Use an AiMagic administrator or owner account.") else selectTab(0)
    }

    internal fun signOut(panel: LinearLayout) {
        confirm("Sign out?", "You will need a new email code to use this app again.", "Sign out") {
            val priorToken = api.token
            clearSession("Signed out on this device. Server sign-out could not be confirmed.")
            if (priorToken != null) executor.execute {
                runCatching {
                    AiMagicApi().apply { token = priorToken }.call("POST", "/auth/logout")
                }
            }
        }
    }

    internal fun chooseTheme() {
        val choices = themes.choices.toTypedArray()
        showDialog(AlertDialog.Builder(this, dialogTheme()).setTitle("Appearance")
            .setSingleChoiceItems(choices, choices.indexOf(theme)) { dialog, index ->
                theme = choices[index]
                dialog.dismiss()
                current?.let(::display)
            }.setNegativeButton("Cancel", null).create())
    }

    private fun clearSession(message: String) {
        api.token = null
        store.clear()
        cacheDir.resolve("exports").listFiles()?.forEach { it.delete() }
        role = null
        account = ""
        stacks.forEach { it.clear() }
        snapshots.clear()
        ticketDrafts.clear()
        ticketNoteDrafts.clear()
        pendingPicker = null
        signIn(notice = message)
    }

    internal fun <T> load(container: LinearLayout, task: () -> T, show: (T) -> Unit) {
        watch(container, task, show)
    }

    internal fun <T> loadScoped(container: LinearLayout, identity: Any, task: () -> T, show: (T) -> Unit) {
        watch(container, task, show, identity = identity)
    }

    internal fun live(container: LinearLayout, key: Any, task: () -> JSONObject,
        onAccessLost: () -> Unit = {}, ignoreChangesTo: Set<String> = emptySet(),
        onData: (JSONObject) -> Unit = {}, show: (JSONObject) -> Unit) {
        watch(container, task, show, snapshots[key], true, { snapshots[key] = it }, {
            snapshots.remove(key)
            onAccessLost()
        }, { value ->
            if (ignoreChangesTo.isEmpty()) value.toString()
            else value.keys().asSequence().filter { it !in ignoreChangesTo }.sorted().map { it to value.opt(it).toString() }
                .toList().toString()
        }, onData, identity = key)
    }

    private fun <T> watch(
        container: LinearLayout, task: () -> T, show: (T) -> Unit,
        cached: T? = null, live: Boolean = false, remember: (T) -> Unit = {}, forget: () -> Unit = {},
        digest: (T) -> String = { it.toString() }, onData: (T) -> Unit = {}, identity: Any? = null
    ) {
        if (identity != null && readIdentities.put(container, identity) != identity) {
            container.removeAllViews()
        }
        val active = Any()
        container.setTag(R.id.active_load, active)
        val check = serial
        var previous = cached?.let(digest)
        var inFlight = false
        var queued = false
        fun removeStatus() {
            (0 until container.childCount).map(container::getChildAt)
                .firstOrNull { it.tag == "read-status" }?.let(container::removeView)
        }
        removeStatus()
        var hasContent = container.childCount > 0
        fun render(value: T) {
            container.removeAllViews()
            show(value)
            hasContent = true
        }
        if (cached != null) {
            render(cached)
            onData(cached)
        }
        fun setReadState(state: String) {
            readStates[container] = state
            syncLabel?.text = when {
                readStates.containsValue("Cached") -> "Cached"
                readStates.containsValue("Syncing") -> "Syncing…"
                else -> ""
            }
        }
        fun fetch(force: Boolean = false) {
            if (inFlight) {
                if (force) queued = true
                return
            }
            inFlight = true
            removeStatus()
            val marker = if (hasContent) null else {
                if (live) section(container).apply {
                    label(this, "Loading…", 12, palette.muted, bottom = 9)
                    repeat(2) {
                        addView(View(this@MainActivity).apply { background = rounded(palette.soft, 7) },
                            LinearLayout.LayoutParams(-1, dp(13)).apply { bottomMargin = dp(8) })
                    }
                } else label(container, "Loading…", 12, palette.muted, bottom = 6)
            }
            marker?.tag = "read-status"
            setReadState("Syncing")
            executor.execute {
                val result = runCatching(task)
                runOnUiThread {
                    if (isDestroyed || serial != check || container.getTag(R.id.active_load) !== active) return@runOnUiThread
                    inFlight = false
                    if (marker != null) container.removeView(marker)
                    result.fold({ value ->
                        remember(value)
                        setReadState("")
                        val next = digest(value)
                        if (!hasContent || previous != next) render(value)
                        previous = next
                        onData(value)
                    }) { error ->
                        if (handleSessionError(error)) return@fold
                        val accessLost = error is ApiFailure && error.status in setOf(403, 404)
                        if (accessLost || !hasContent) {
                            container.removeAllViews()
                            hasContent = false
                            previous = null
                        }
                        if (accessLost) forget()
                        setReadState(if (hasContent) "Cached" else "")
                        val status = column().apply { tag = "read-status" }
                        container.addView(status)
                        label(status, if (hasContent) "Sync unavailable · Showing last loaded data" else errorText(error),
                            13, palette.muted, bottom = 6)
                        if (!hasContent) action(status, "Retry") { fetch() }
                    }
                    if (queued) {
                        queued = false
                        fetch()
                    }
                }
            }
        }
        refreshReads[container] = { fetch(true) }
        if (live) liveReads[container] = { fetch() } else liveReads.remove(container)
        fetch()
    }

    internal fun <T> perform(
        container: LinearLayout, busy: String = "Saving…", signedIn: Boolean = true,
        mutation: Boolean = true, task: () -> T, done: (T) -> Unit
    ) {
        if (writing) return
        writing = true
        val disabled = disableActions(container)
        val status = label(container, busy, 14, palette.muted)
        val check = serial
        executor.execute {
            val result = runCatching(task)
            runOnUiThread {
                writing = false
                if (isDestroyed || serial != check) return@runOnUiThread
                disabled.forEach { it.isEnabled = true }
                result.fold({ response -> container.removeView(status); done(response) }) { error ->
                    if (signedIn && handleSessionError(error)) return@fold
                    status.setTextColor(palette.warning)
                    status.text = if (mutation && (error !is ApiFailure || error.status >= 500)) {
                        "Outcome unknown. Refresh and check the current state before trying again."
                    } else errorText(error)
                }
            }
        }
    }

    private fun disableActions(view: View): List<View> {
        val disabled = mutableListOf<View>()
        if (view.isClickable && view.isEnabled) { view.isEnabled = false; disabled.add(view) }
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) disabled.addAll(disableActions(view.getChildAt(index)))
        }
        return disabled
    }

    private fun handleSessionError(error: Throwable): Boolean {
        if (error is ApiFailure && api.token != null && (error.status == 401 || error.code == "ACCOUNT_BLOCKED")) {
            clearSession(error.message.orEmpty())
            return true
        }
        return false
    }

    private fun errorText(error: Throwable) =
        if (error is ApiFailure) error.message.orEmpty()
        else if (error is java.io.IOException) "Connection failed. Check your network and try again."
        else "The app could not read this response. Try refreshing."

    internal fun update(
        panel: LinearLayout, method: String, path: String, body: JSONObject? = null,
        query: Map<String, String> = emptyMap(), upload: okhttp3.RequestBody? = null,
        onSuccess: ((Payload) -> Unit)? = null
    ) {
        perform(panel, task = { api.call(method, path, query, body, upload) }) {
            if (onSuccess != null) onSuccess(it) else { toast("Saved"); refreshAffected(panel) }
        }
    }

    internal fun confirm(title: String, detail: String, accept: String = "Confirm", work: () -> Unit) {
        showDialog(AlertDialog.Builder(this, dialogTheme()).setTitle(title).setMessage(detail)
            .setNegativeButton("Cancel", null).setPositiveButton(accept) { _, _ -> work() }.create())
    }

    private fun showDialog(dialog: AlertDialog) {
        activeDialog?.dismiss()
        activeDialog = dialog
        dialog.setOnDismissListener { if (activeDialog === dialog) activeDialog = null }
        dialog.show()
        dialog.window?.let { dialogWindow ->
            dialogWindow.setBackgroundDrawable(spatialSurface(palette, 3, dp(20)))
            dialogWindow.setDimAmount(if (palette.dark) .58f else .34f)
            dialogWindow.decorView.clipToOutline = true
            dialogWindow.decorView.setPadding(dp(5), dp(5), dp(5), dp(5))
            val available = resources.displayMetrics.widthPixels
            dialogWindow.setLayout((available - dp(36)).coerceAtMost(dp(480)), -2)
            if (android.os.Build.VERSION.SDK_INT >= 31) dialogWindow.setBackgroundBlurRadius(dp(18))
            SpatialMotion.appear(dialogWindow.decorView, 0f, duration = 300, scale = .95f)
        }
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL).forEach { button ->
            dialog.getButton(button)?.setTextColor(palette.accent)
        }
        dialog.findViewById<TextView>(android.R.id.message)?.apply {
            typeface = fonts.typeface(false, 400)
            setTextColor(palette.ink)
        }
    }

    private fun dialogTheme(): Int = if (palette.dark) android.R.style.Theme_Material_Dialog_Alert
        else android.R.style.Theme_Material_Light_Dialog_Alert

    internal fun pick(type: String, callback: (android.net.Uri) -> Unit) {
        pendingPicker = callback
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); setType(type) }, 201)
    }

    @Deprecated("Activity result bridge")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 201) return
        val callback = pendingPicker
        pendingPicker = null
        if (resultCode == RESULT_OK) data?.data?.let { callback?.invoke(it) }
    }

    internal fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    internal fun text(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = fonts.typeface(false, if (bold) 600 else 400)
        letterSpacing = -.011f
        setLineSpacing(0f, 1.16f)
    }

    internal fun rounded(color: Int, radius: Int = 20): GradientDrawable = shape(color, dp(radius))

    private fun View.elevate(level: Int, tint: Int = palette.shadow) {
        elevation = dp(level).toFloat()
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            outlineAmbientShadowColor = tint
            outlineSpotShadowColor = tint
        }
    }

    internal fun iconView(icon: SpatialIcon, color: Int) = ImageView(this).apply {
        setImageDrawable(IconDrawable(icon, color))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    internal fun iconTile(icon: SpatialIcon, color: Int, size: Int = dp(18), radius: Int = 9) =
        FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(color.opacity(.20f), color.opacity(.08f))).apply {
                cornerRadius = dp(radius).toFloat()
                setStroke(1, color.opacity(.12f))
            }
            addView(iconView(icon, color), FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        }

    internal fun iconAction(icon: SpatialIcon, title: String, work: () -> Unit) = FrameLayout(this).apply {
        addView(iconView(icon, palette.muted), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        contentDescription = title
        background = touchSurface(rounded(Color.TRANSPARENT, 12), palette, dp(12))
        isFocusable = true
        setOnClickListener { work() }
        SpatialMotion.press(this)
    }

    internal fun label(parent: LinearLayout, value: String, size: Int = 15, color: Int = palette.ink, bold: Boolean = false, bottom: Int = 0): TextView =
        text(value, size, color, bold).also {
            parent.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) })
        }

    internal fun section(parent: LinearLayout, title: String = "", featured: Boolean = false, solid: Boolean = false): LinearLayout {
        val panel = column().apply {
            background = spatialSurface(palette, if (featured) 3 else 1, dp(20), solid)
            elevate(if (featured) 4 else 2)
            setPadding(dp(16), dp(15), dp(16), dp(15))
        }
        parent.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        if (title.isNotBlank()) label(panel, title, 18, bold = true, bottom = 9).apply {
            typeface = fonts.typeface(true, 700)
            letterSpacing = -.02f
        }
        return panel
    }

    internal fun filters(parent: LinearLayout, title: String): LinearLayout {
        lateinit var fields: LinearLayout
        compactAction(parent, title, SpatialIcon.FILTER) {
            fields.visibility = if (fields.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        fields = section(parent).apply { visibility = View.GONE }
        return fields
    }

    private fun button(title: String, description: String = title, primary: Boolean = false, work: () -> Unit) =
        text(title, 14, if (primary) palette.accentInk else palette.ink, true).apply {
            contentDescription = description
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minHeight = dp(46)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = touchSurface(shape(if (primary) palette.accent else palette.surfaceColor(2), dp(12),
                if (primary) null else palette.rim), palette, dp(12))
            if (primary) {
                elevate(3, palette.accent)
            }
            SpatialMotion.press(this)
            setOnClickListener { work() }
        }

    internal fun action(parent: LinearLayout, title: String, primary: Boolean = false, work: () -> Unit) {
        parent.addView(button(title, primary = primary, work = work), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(5); bottomMargin = dp(5)
        })
    }

    internal fun link(parent: LinearLayout, title: String, detail: String = "", work: () -> Unit) {
        val card = section(parent)
        val first = row().apply { gravity = Gravity.CENTER_VERTICAL }
        first.addView(text(title, 16, palette.ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        first.addView(iconView(SpatialIcon.NEXT, palette.muted), LinearLayout.LayoutParams(dp(17), dp(17)))
        card.addView(first)
        if (detail.isNotBlank()) label(card, detail, 13, palette.muted)
        card.isFocusable = true
        card.background = touchSurface(spatialSurface(palette, 1, dp(20)), palette, dp(20))
        SpatialMotion.press(card, scale = 1f, lift = -dp(2).toFloat())
        card.setOnClickListener { work() }
    }

    internal fun field(parent: LinearLayout, title: String, initial: String = "", inputType: Int = InputType.TYPE_CLASS_TEXT, multiline: Boolean = false): EditText {
        val heading = label(parent, title, 13, palette.muted, true)
        val edit = EditText(this).apply {
            id = View.generateViewId()
            this.inputType = inputType or if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
            setSingleLine(!multiline)
            if (multiline) minLines = 3
            setText(initial)
            textSize = 14f
            typeface = fonts.typeface(false, 400)
            setTextColor(palette.ink)
            setHintTextColor(palette.muted)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), shape(palette.surface, dp(12), palette.ring, dp(2)))
                addState(intArrayOf(), shape(palette.surface, dp(12), palette.input))
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minHeight = dp(48)
        }
        heading.labelFor = edit.id
        parent.addView(edit, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(10) })
        return edit
    }

    internal fun choice(parent: LinearLayout, title: String, options: List<String>, initial: String = options.first()): Spinner {
        val heading = label(parent, title, 13, palette.muted, true)
        val spinner = Spinner(android.view.ContextThemeWrapper(this, if (palette.dark) android.R.style.Theme_Material
            else android.R.style.Theme_Material_Light), Spinner.MODE_DIALOG).apply {
            id = View.generateViewId()
            prompt = title
            minimumHeight = dp(48)
            backgroundTintList = ColorStateList.valueOf(palette.muted)
        }
        heading.labelFor = spinner.id
        spinner.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, options) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View =
                text(options[position], 15, palette.ink).apply { setPadding(dp(8), dp(12), dp(6), dp(12)) }
        }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spinner.setSelection(options.indexOf(initial).coerceAtLeast(0))
        parent.addView(spinner, LinearLayout.LayoutParams(-1, dp(51)))
        return spinner
    }

    internal fun toggle(parent: LinearLayout, title: String, enabled: Boolean): Switch =
        Switch(this).apply {
            text = title
            isChecked = enabled
            setTextColor(palette.ink)
            buttonTint()
            minHeight = dp(48)
            parent.addView(this)
        }

    private fun Switch.buttonTint() {
        thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(palette.accent, palette.muted))
    }

    internal fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
}
