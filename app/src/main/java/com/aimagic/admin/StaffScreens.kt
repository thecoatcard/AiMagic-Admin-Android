package com.aimagic.admin

import android.text.InputType
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit

internal fun displayTime(value: String): String = if (value.isBlank()) "Unavailable" else runCatching {
    java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a")
        .withZone(java.time.ZoneId.systemDefault()).format(Instant.parse(value))
}.getOrDefault(value)

internal fun readable(value: String) = value.replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() }
internal fun android.widget.EditText.value() = text.toString().trim()
internal fun android.widget.Spinner.selected() = selectedItem.toString()
internal fun String.filterValue() = if (startsWith("All ")) "" else this

internal fun MainActivity.stats(panel: LinearLayout, vararg data: Pair<String, Any?>) {
    data.forEach { (label, value) ->
        val line = row()
        line.addView(text(label, 14, palette.muted), LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(text(if (value == null || value == JSONObject.NULL || value == "") "—" else value.toString(), 14, palette.ink, true))
        line.setPadding(0, dp(5), 0, dp(5))
        panel.addView(line)
    }
}

internal fun MainActivity.fields(panel: LinearLayout, entry: JSONObject, fields: List<String>) {
    fields.forEach { key ->
        val value = entry.string(key)
        if (value.isNotBlank()) {
            label(panel, readable(key), 13, palette.muted, true)
            label(panel, value, 15, palette.ink, false, 9)
        }
    }
}

internal fun MainActivity.empty(panel: LinearLayout, message: String = "No results for these filters.") {
    label(panel, message, 14, palette.muted)
}

internal fun MainActivity.pager(panel: LinearLayout, offset: Int, count: Int, total: Int, visit: (Int) -> Unit) {
    if (count <= 0) {
        if (offset > 0) {
            label(panel, "No results on this page.", 13, palette.muted, bottom = 5)
            action(panel, "Previous page") { visit((offset - PAGE_SIZE).coerceAtLeast(0)) }
        }
        return
    }
    if (total <= 0) return
    label(panel, "${offset + 1}–${offset + count} of ${total}", 13, palette.muted, bottom = 5)
    if (offset > 0) action(panel, "Previous page") { visit((offset - PAGE_SIZE).coerceAtLeast(0)) }
    if (offset + count < total && count > 0) action(panel, "Next page") { visit(offset + count) }
}

internal const val PAGE_SIZE = 20

internal fun overviewPage() = Page("System Command", "Platform snapshot: gateway traffic, key health, and queue latency.") { body ->
    val kpis = column().also { body.addView(it) }
    load(kpis, { api.get("/v1/users/stats") }) { data ->
        val statuses = data.obj("by_status")
        val total = data.optLong("total")
        val premium = data.obj("by_plan").optLong("premium")
        val formatter = java.text.NumberFormat.getIntegerInstance()
        val metrics = listOf(
            DashboardMetric("Total Users", data.opt("total"), "${statuses.optInt("active")} active · ${statuses.optInt("blocked")} blocked", SpatialIcon.USERS, palette.info),
            DashboardMetric("Premium Users", data.obj("by_plan").opt("premium"), if (total > 0) "${premium * 100 / total}% of users" else "", SpatialIcon.SHIELD, palette.warning),
            DashboardMetric("Legacy requests", data.opt("total_api_calls"), "Current accounts only", SpatialIcon.ACTIVITY, palette.success),
            DashboardMetric("Total Referrals", data.opt("total_referrals"), "", SpatialIcon.HEART, palette.danger)
        )
        val columns = if (resources.configuration.fontScale > 1.2f) 1 else 2
        metrics.chunked(columns).forEachIndexed { index, pair ->
            val line = row().apply {
                clipChildren = false
                clipToPadding = false
            }
            pair.forEachIndexed { position, metric ->
                val slot = column()
                line.addView(slot, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    if (position > 0) marginStart = dp(12)
                })
                val card = section(slot, solid = true)
                val header = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                header.addView(text(metric.title, 12, palette.muted, true), LinearLayout.LayoutParams(0, -2, 1f))
                header.addView(iconTile(metric.icon, metric.color), LinearLayout.LayoutParams(dp(32), dp(32)))
                card.addView(header)
                label(card, (metric.value as? Number)?.let(formatter::format) ?: "—", 24, palette.ink, true, 2)
                if (metric.note.isNotBlank()) label(card, metric.note, 11, palette.muted)
                card.minimumHeight = dp(116)
            }
            kpis.addView(line, LinearLayout.LayoutParams(-1, -2))
            SpatialMotion.appear(line, dp(10).toFloat(), delay = index * 75L)
        }
    }
    val p = section(body, "System health", featured = true)
    val health = column().also { p.addView(it) }
    load(health, { api.get("/v1/admin/health") }) { data -> renderHealth(health, data) }
    val support = section(body, "Support")
    val tickets = column().also { support.addView(it) }
    load(tickets, { api.get("/v1/tickets/stats") }) { data ->
        val statuses = data.obj("by_status")
        stats(tickets, "Open" to statuses.optInt("open"), "In progress" to statuses.optInt("in_progress"), "High priority across all statuses" to data.obj("by_priority").optInt("high"))
        action(tickets, "Open support inbox") { selectTab(2) }
    }
    val usage = section(body, "Gateway activity · 7 days")
    val counts = column().also { usage.addView(it) }
    load(counts, { api.get("/v1/admin/ai/usage", mapOf("limit" to "1")) }) { data ->
        val totals = data.obj("totals")
        val hasAttemptTotals = !totals.isNull("total_attempts")
        stats(counts, (if (hasAttemptTotals) "Logical requests" else "Attempts") to totals.opt("total_requests"), "Succeeded" to totals.opt("succeeded"), "Failed" to totals.opt("failed"), "Unresolved" to totals.opt("unresolved"))
        (totals.opt("cancelled") as? Number)?.let { stats(counts, "Cancelled" to it) }
        if (hasAttemptTotals) stats(counts, "Attempt events" to totals.opt("total_attempts"))
        action(counts, "View usage") { selectTab(3) }
    }
    val keys = section(body, "Gateway key health")
    val states = column().also { keys.addView(it) }
    load(states, { api.get("/v1/admin/ai/keys/health") }) { data ->
        val values = data.obj("keys")
        stats(states, *values.keys().asSequence().map { readable(it) to values.opt(it) }.toList().toTypedArray())
    }
}

private data class DashboardMetric(val title: String, val value: Any?, val note: String, val icon: SpatialIcon, val color: Int)

internal fun MainActivity.renderHealth(panel: LinearLayout, data: JSONObject) {
    val dependencyError = listOf("mongo", "redis", "key_pool", "queue").any { data.obj(it).string("status") in setOf("error", "degraded") }
    val pulse = data.string("pulse", "Unknown")
    val tone = when {
        pulse == "critical" -> palette.danger
        dependencyError || pulse != "healthy" -> palette.warning
        else -> palette.success
    }
    val pill = row().apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        background = shape(tone.opacity(.11f), dp(18), tone.opacity(.27f))
        setPadding(dp(9), dp(5), dp(9), dp(5))
    }
    pill.addView(android.view.View(this).apply { background = rounded(tone, 5) },
        LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(7) })
    pill.addView(text(if (dependencyError) "Dependency issue" else readable(pulse), 12, palette.ink, true))
    panel.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })
    label(panel, "Updated ${displayTime(data.string("timestamp"))}", 13, palette.muted, bottom = 8)
    stats(panel, "MongoDB" to readable(data.obj("mongo").string("status", "Unknown")),
        "Redis" to readable(data.obj("redis").string("status", "Unknown")),
        "Jobs waiting" to data.obj("queue").opt("waiting"),
        "Failed jobs" to data.obj("queue").opt("failed"),
        "Legacy workers in use" to data.opt("load_pct")?.let { "${it}%" },
        "Failures in last 5 min" to data.obj("failure_rate").opt("last_5_min"))
}

internal fun usersPage(): Page {
    var applied = emptyMap<String, String>()
    var offset = 0
    val selected = linkedSetOf<String>()
    return Page("Users", "Find accounts, entitlements and access") { body ->
        val search = section(body)
        val searchLine = row().apply { gravity = android.view.Gravity.BOTTOM }
        search.addView(searchLine)
        val input = column()
        searchLine.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        val email = field(input, "Search users", applied["email"].orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        email.hint = "Search by email"
        val filter = filters(body, "More filters")
        val plan = choice(filter, "Plan", listOf("All plans", "free", "premium"), applied["plan"].orEmpty())
        val roleFilter = choice(filter, "Role", listOf("All roles", "user", "admin", "owner"), applied["role"].orEmpty())
        val sort = choice(filter, "Sort by", listOf("created", "email", "usage"), applied["sort"] ?: "created")
        val results = column()
        fun show(skip: Int) {
            offset = skip
            val query = applied + mapOf("skip" to skip.toString(), "limit" to PAGE_SIZE.toString())
            live(results, "users:$query", { api.get("/v1/users", query) }) { data ->
                val users = data.items("users")
                val header = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                header.addView(text("Directory", 17, palette.ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                val selection = text("${selected.size} selected", 12, palette.accent, true)
                header.addView(selection)
                results.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
                if (users.isEmpty()) empty(results)
                users.forEach { user ->
                    val address = user.string("email")
                    val selectable = address != account && user.string("role") != "owner"
                    compactRecord(results, address, readable(user.string("role")), identity = address,
                        badges = listOf(statusBadge(user.string("plan")), statusBadge(user.string("status"))),
                        checked = if (selectable) address in selected else null,
                        onCheck = { checked ->
                            if (checked) selected.add(address) else selected.remove(address)
                            selection.text = "${selected.size} selected"
                        }) { open(userPage(address, user)) }
                }
                if (users.isNotEmpty()) action(results, "Review selected users") {
                    if (selected.isEmpty()) toast("Select at least one user.")
                    else if (selected.size > 100) toast("Select at most 100 users.")
                    else open(userBulkPage(selected.toList()))
                }
                pager(results, skip, users.size, data.optInt("total"), ::show)
            }
        }
        fun apply(status: String = applied["status"].orEmpty()) {
            applied = linkedMapOf("email" to email.value(), "status" to status, "plan" to plan.selected().filterValue(),
                "role" to roleFilter.selected().filterValue(), "sort" to sort.selected())
            selected.clear()
            filter.visibility = android.view.View.GONE
            show(0)
        }
        searchLine.addView(iconAction(SpatialIcon.SEARCH, "Search directory") { apply() }.apply {
            background = touchSurface(rounded(palette.accent.opacity(.12f), 12), palette, dp(12))
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8); bottomMargin = dp(10) })
        email.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        email.setOnEditorActionListener { _, id, _ ->
            if (id == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { apply(); true } else false
        }
        action(filter, "Apply filters", primary = true) { apply() }
        filterRail(body, applied["status"].orEmpty(), listOf("" to "All users", "active" to "Active", "blocked" to "Blocked")) { apply(it) }
        body.addView(results)
        show(offset)
    }
}

private fun userBulkPage(emails: List<String>) = Page("Bulk user actions", "${emails.size} selected") { body ->
    val panel = section(body, "Selected accounts")
    label(panel, emails.joinToString("\n"), 14, bottom = 12)
    val operation = choice(panel, "Action", listOf("Block", "Unblock", "Set free", "Extend Premium"))
    val duration = choice(panel, "Premium extension", listOf("30 days", "7 days"))
    action(panel, "Review change", primary = true) {
        val selectedAction = operation.selected()
        val action = when (selectedAction) {
            "Block" -> "block"
            "Unblock" -> "unblock"
            else -> "set_plan"
        }
        val data = json("emails" to JSONArray(emails), "action" to action)
        if (action == "set_plan") {
            data.put("plan", if (selectedAction == "Extend Premium") "premium" else "free")
            data.put("duration", if (duration.selected() == "7 days") "1w" else "1m")
        }
        confirm(selectedAction, "Change ${emails.size} selected accounts? Plan changes can clear custom daily limits. Premium extends an active expiry.") {
            update(panel, "POST", "/v1/users/bulk", data) { response ->
                val result = response.objectValue()
                open(Page("User action result", selectedAction) { page ->
                    val card = section(page, "Server result")
                    stats(card, "Matched" to result.opt("matched"), "Modified" to result.opt("modified"))
                    action(card, "Return to users") { selectTab(1); back(); back() }
                })
            }
        }
    }
}

private fun userPage(email: String, preview: JSONObject) = Page("User details", email) { body ->
    val path = "/v1/users/${segment(email)}"
    val identity = section(body, featured = true)
    val identityRow = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
    identityRow.addView(avatar(email, 19), LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) })
    val identityText = column()
    label(identityText, email, 16, palette.ink, true, 5)
    val badges = row()
    identityText.addView(badges)
    identityRow.addView(identityText, LinearLayout.LayoutParams(0, -2, 1f))
    identity.addView(identityRow)
    fun showBadges(user: JSONObject) {
        badges.removeAllViews()
        listOf("role", "status").map { statusBadge(user.string(it)) }.forEach {
            badges.addView(badge(it), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
    }
    showBadges(preview)
    val details = column().also { body.addView(it) }
    live(details, "profile:$email", { api.get(path) }, onAccessLost = { identity.visibility = android.view.View.GONE }) { user ->
        identity.visibility = android.view.View.VISIBLE
        showBadges(user)
        val card = section(details, "Account details")
        stats(card, "Plan" to readable(user.string("plan")), "Premium expires" to user.string("premium_expires_at").takeIf(String::isNotBlank)?.let(::displayTime),
            "Last sign-in" to user.string("last_login").takeIf(String::isNotBlank)?.let(::displayTime),
            "Referral count" to user.opt("referral_count"))
        if (user.string("role") != "owner") compactAction(card, "Change plan", SpatialIcon.SHIELD) { open(planPage(email, user)) }
        val limits = section(details, "Request limits")
        stats(limits, "Per minute override" to user.obj("limits").opt("max_requests_per_min"),
            "Per day override" to user.obj("limits").opt("max_requests_per_day"))
        if (user.string("role") != "owner") compactAction(limits, "Edit usage limits", SpatialIcon.SLIDERS) {
            open(limitPage(email, user.obj("limits")))
        }
        val tools = section(details, "Activity and support")
        compactAction(tools, "View Gateway usage", SpatialIcon.CHART) { open(usagePage(email)) }
        compactAction(tools, "View tickets", SpatialIcon.SUPPORT) { open(supportPage(email)) }
        compactAction(tools, "Start support message", SpatialIcon.COMPOSE) { open(directTicketPage(email)) }
        if (user.string("role") == "owner") return@live
        val access = section(details, "Manage user")
        if (email != account || user.string("status") == "blocked") {
            val block = user.string("status") != "blocked"
            val name = if (block) "Block account" else "Unblock account"
            action(access, name) {
                confirm(name, "${email}\n\n" + if (block) "This stops account access and invalidates legacy sessions." else "This restores account access.") {
                    update(access, "PATCH", "${path}/${if (block) "block" else "unblock"}")
                }
            }
        }
        if (role == Role.OWNER && email != account) {
            val security = section(details, "Owner actions")
            val current = user.string("role")
            val target = if (current == "admin") "user" else "admin"
            action(security, "Change role to ${target}") {
                confirm("Change staff access?", "Set ${email} to ${target}. Existing legacy sessions are invalidated.") {
                    update(security, "PATCH", "${path}/role", json("role" to target))
                }
            }
            action(security, "Delete account") {
                confirm("Delete account?", "Remove ${email} from the user directory and invalidate the account session. Existing operational records may remain.", "Delete") {
                    update(security, "DELETE", path) { toast("Account deleted"); back() }
                }
            }
        }
    }
}

private fun limitPage(email: String, limits: JSONObject) = Page("Usage limits", email) { body ->
    val panel = section(body, "Account overrides")
    label(panel, "Leave a field unchanged by clearing it. Enter a positive integer for any override you want to set.", 14, palette.muted, bottom = 10)
    val perMinute = field(panel, "Requests per minute", limits.string("max_requests_per_min"), InputType.TYPE_CLASS_NUMBER)
    val perDay = field(panel, "Requests per day", limits.string("max_requests_per_day"), InputType.TYPE_CLASS_NUMBER)
    action(panel, "Review limits", primary = true) {
        val data = JSONObject()
        listOf("max_requests_per_min" to perMinute, "max_requests_per_day" to perDay).forEach { (key, input) ->
            if (input.value().isNotBlank()) {
                val count = input.value().toIntOrNull()
                if (count == null || count <= 0) { input.error = "Enter a positive whole number"; return@action }
                data.put(key, count)
            }
        }
        if (data.length() == 0) { toast("Enter at least one override."); return@action }
        confirm("Save limits?", "Apply the entered limits to ${email}?") {
            update(panel, "PATCH", "/v1/users/${segment(email)}/limits", data) { toast("Limits saved"); back() }
        }
    }
}

private fun planPage(email: String, user: JSONObject) = Page("Change plan", email) { body ->
    val panel = section(body, "Entitlement")
    stats(panel, "Current plan" to readable(user.string("plan")), "Current expiry" to user.string("premium_expires_at").takeIf(String::isNotBlank)?.let(::displayTime))
    val plan = choice(panel, "New plan", listOf("free", "premium"), user.string("plan"))
    val duration = choice(panel, "Premium duration", listOf("30 days", "7 days"))
    action(panel, "Review plan", primary = true) {
        val next = plan.selected()
        val terms = if (next == "premium") "Sets Premium expiry to ${duration.selected()} from now. An existing expiry may become earlier." else "Removes Premium entitlement."
        confirm("Set ${next} plan?", "${email}\n\n${terms}\n\nThis clears a custom daily request limit.") {
            update(panel, "PATCH", "/v1/users/${segment(email)}/plan",
                json("plan" to next, "duration" to if (duration.selected() == "7 days") "1w" else "1m")) {
                toast("Plan updated"); back()
            }
        }
    }
}

internal fun gatewayWindow(days: Long, now: Instant = Instant.now()): Map<String, String> {
    val end = now.truncatedTo(ChronoUnit.MILLIS)
    return mapOf("from" to end.minus(days, ChronoUnit.DAYS).toString(), "to" to end.toString())
}
