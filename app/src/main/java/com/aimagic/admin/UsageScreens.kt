package com.aimagic.admin

import android.widget.LinearLayout
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import org.json.JSONObject

internal val gatewayProductFilters = listOf("All products", "web", "flow", "interview", "dictation", "coatcard")

internal fun usagePage(initialEmail: String = ""): Page {
    var range = "7 days"
    var activeProduct = "All products"
    var activeEmail = initialEmail
    return Page("Usage", "Gateway activity by product and account") { body ->
        val filters = filters(body, "Filter Gateway usage")
        val product = choice(filters, "Product", gatewayProductFilters, activeProduct)
        val email = field(filters, "Account email", activeEmail)
        val results = column()
        fun show() {
            val days = when (range) { "24 hours" -> 1L; "30 days" -> 30L; else -> 7L }
            val query = mapOf("product" to activeProduct.filterValue(), "email" to activeEmail, "limit" to "50")
            live(results, "gateway:$days:$query", {
                api.get("/v1/admin/ai/usage", gatewayWindow(days, java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)) + query)
            }, ignoreChangesTo = setOf("from", "to")) { data ->
                val totals = section(results, "Gateway totals", featured = true, solid = true)
                label(totals, "${displayTime(data.string("from"))} to ${displayTime(data.string("to"))}", 12, palette.muted, bottom = 7)
                val stats = data.obj("totals")
                val summary = row().apply { setPadding(0, dp(4), 0, dp(8)) }
                listOf("Requests" to "total_requests", "Succeeded" to "succeeded", "Failed" to "failed").forEach { (title, key) ->
                    val tile = column().apply {
                        setPadding(dp(7), dp(9), dp(5), dp(9))
                        background = shape(palette.accent.opacity(.07f), dp(10), palette.rim)
                    }
                    label(tile, (stats.opt(key) as? Number)?.let(java.text.NumberFormat.getIntegerInstance()::format) ?: "—", 18, palette.ink, true, 2)
                    label(tile, title, 11, palette.muted)
                    summary.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(5) })
                }
                totals.addView(summary)
                stats(totals, "Cancelled" to stats.opt("cancelled"), "Unresolved" to stats.opt("unresolved"),
                    "Observed tokens" to stats.opt("observed_tokens"), "Estimated tokens" to stats.opt("estimated_tokens"))
                val breakdown = section(results, "By product")
                val top = data.items("by_product").maxOfOrNull { it.optInt("requests") } ?: 1
                data.items("by_product").forEach { entry ->
                    val name = entry.string("product")
                    stats(breakdown, readable(name) to entry.opt("requests"))
                    breakdown.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = top.coerceAtLeast(1)
                        progress = entry.optInt("requests")
                        progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                        contentDescription = "${name} requests"
                    }, LinearLayout.LayoutParams(-1, dp(9)).apply { bottomMargin = dp(8) })
                }
                if (data.items("by_product").isEmpty()) empty(breakdown)
                compactAction(breakdown, "Top accounts", SpatialIcon.USERS) { open(gatewayUsersPage(data.items("by_user"))) }
                val feed = column().also { results.addView(it) }
                label(feed, "Recent events", 17, palette.ink, true, 8)
                val events = data.items("recent_events")
                if (events.isEmpty()) empty(feed)
                events.forEach { event ->
                    compactRecord(feed, readable(event.string("operation")),
                        "${readable(event.string("product"))} · ${displayTime(event.string("occurred_at"))}",
                        icon = SpatialIcon.ACTIVITY, badges = listOf(statusBadge(event.string("status")))) {
                        open(gatewayEventPage(event))
                    }
                }
            }
        }
        action(filters, "Apply filters", primary = true) {
            activeProduct = product.selected()
            activeEmail = email.value()
            filters.visibility = android.view.View.GONE
            show()
        }
        compactAction(body, "Legacy analytics", SpatialIcon.CHART) { open(legacyUsagePage(activeEmail)) }
        filterRail(body, range, listOf("24 hours", "7 days", "30 days").map { it to it }) {
            range = it
            show()
        }
        body.addView(results)
        show()
    }
}

private fun gatewayEventPage(event: JSONObject) = Page("Gateway event", readable(event.string("status"))) { body ->
    val panel = section(body, "Request details")
    fields(panel, event, listOf("request_id", "event_id", "email", "product", "operation", "status", "latency_ms", "retries"))
    stats(panel, "Occurred" to displayTime(event.string("occurred_at")))
    val usage = event.optJSONObject("usage")
    val counts = section(body, "Token usage")
    if (usage == null) empty(counts, "No token measurement was recorded.")
    else fields(counts, usage, listOf("source", "input_tokens", "output_tokens", "total_tokens"))
}

private fun gatewayUsersPage(users: List<JSONObject>) = Page("Top Gateway accounts", "Up to 100 accounts for the selected window") { body ->
    if (users.isEmpty()) empty(body)
    users.forEach { user ->
        val address = user.string("email")
        link(body, address, "${user.optInt("requests")} requests · ${user.optInt("failed")} failed") { open(usagePage(address)) }
    }
}

private fun legacyUsagePage(email: String) = Page("Legacy analytics", "Legacy AI requests, models and errors") { body ->
    val card = section(body, "Request summary")
    val result = column().also { card.addView(it) }
    load(result, { api.get("/v1/usage") }) { data ->
        val overall = data.obj("overall")
        stats(result, "Requests" to overall.opt("total_requests"), "Retries" to overall.opt("total_retries"),
            "Average latency" to overall.opt("avg_latency_ms")?.let { "${it} ms" }, "Maximum latency" to overall.opt("max_latency_ms")?.let { "${it} ms" })
        data.items("by_model").take(12).forEach { model ->
            stats(result, model.string("model") to model.opt("requests"))
        }
    }
    link(body, "Request logs", if (email.isBlank()) "Search by model, status or user" else email) { open(logsPage(email)) }
    link(body, "Most active accounts", "Legacy requests over the last 7 days") { open(legacyUsersPage()) }
    if (role == Role.OWNER) {
        link(body, "Time series", "Hourly or daily legacy request buckets") { open(legacyTrendPage()) }
        link(body, "Errors", "Error summaries and records") { open(errorsPage()) }
        link(body, "Export CSV", "Share legacy request metadata") { open(exportPage()) }
    }
}

private val requestLogTime = DateTimeFormatter.ofPattern("d MMM uuuu, h:mm:ss a 'IST'", Locale.ENGLISH)
    .withZone(ZoneId.of("Asia/Kolkata"))

internal fun formatRequestLogTime(value: String): String = try {
    requestLogTime.format(Instant.parse(value))
} catch (_: DateTimeParseException) {
    "Time unavailable"
}

private fun logsPage(initialEmail: String) = Page("Request logs", "Legacy requests · India Standard Time") { body ->
    val panel = section(body, "Log filters")
    val address = field(panel, "Account email", initialEmail)
    val model = field(panel, "Model ID")
    val status = choice(panel, "Status", listOf("All statuses", "success", "error", "exhausted"))
    val entries = column()
    fun show(offset: Int) {
        val query = mapOf("user_email" to address.value(), "model" to model.value(), "status" to status.selected().filterValue(),
            "limit" to PAGE_SIZE.toString(), "skip" to offset.toString())
        load(entries, { api.get("/v1/logs", query) }) { data ->
            val logs = data.items("logs")
            logs.forEach { log ->
                val timestamp = formatRequestLogTime(log.string("created_at"))
                val summary = "${log.string("user_email")} · ${readable(log.string("status"))}"
                link(entries, log.string("model", "Request"), "$summary\n$timestamp") {
                    open(Page("Request log", log.string("request_id")) { view ->
                        val details = section(view)
                        label(details, "Request time", 13, palette.muted, true)
                        label(details, timestamp, 15, palette.ink, bottom = 9)
                        fields(details, log, listOf("user_email", "model", "status", "latency_ms", "retries"))
                    })
                }
            }
            if (logs.isEmpty()) empty(entries)
            pager(entries, offset, logs.size, data.optInt("total"), ::show)
        }
    }
    action(panel, "Apply filters", primary = true) { show(0) }
    body.addView(entries)
    show(0)
}

private fun legacyUsersPage() = Page("Active accounts", "Legacy requests · 7 days") { body ->
    load(body, { api.get("/v1/analytics/users") }) { data ->
        if (data.items("users").isEmpty()) empty(body)
        data.items("users").forEach { item ->
            val email = item.string("email")
            link(body, email, "${item.optInt("total_requests")} requests · ${item.optInt("error_count")} errors") { open(logsPage(email)) }
        }
    }
}

private fun legacyTrendPage() = Page("Legacy time series", "Buckets are grouped in UTC") { body ->
    val panel = section(body, "Chart controls")
    val interval = choice(panel, "Interval", listOf("day", "hour"))
    val days = choice(panel, "Days", listOf("7", "1", "14", "30"))
    val results = column()
    fun show() {
        val query = mapOf("interval" to interval.selected(), "days" to days.selected())
        load(results, { api.get("/v1/analytics/time-series", query) }) { data ->
            val chart = section(results, "Request volume")
            val buckets = data.items("buckets")
            if (buckets.isEmpty()) empty(chart)
            val max = buckets.maxOfOrNull { it.optInt("total") }?.coerceAtLeast(1) ?: 1
            buckets.takeLast(72).forEach { entry ->
                val date = entry.obj("_id")
                val key = "${date.optInt("day")}/${date.optInt("month")}" + if (date.has("hour")) " ${date.optInt("hour")}:00" else ""
                stats(chart, key to "${entry.optInt("total")} requests · ${entry.optInt("errors")} errors")
                chart.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    this.max = max
                    progress = entry.optInt("total")
                    progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                }, LinearLayout.LayoutParams(-1, dp(8)))
            }
            if (buckets.size > 72) label(chart, "Showing the most recent 72 buckets.", 13, palette.muted)
        }
    }
    action(panel, "Apply filters", primary = true) { show() }
    body.addView(results)
    show()
}

private fun errorsPage() = Page("Legacy errors", "Owner diagnostics") { body ->
    val summary = section(body, "Error types · 7 days")
    val metrics = column().also { summary.addView(it) }
    load(metrics, { api.get("/v1/analytics/errors/summary") }) { response ->
        val types = response.obj("by_type")
        stats(metrics, *types.keys().asSequence().map { it to types.opt(it) }.toList().toTypedArray())
        if (types.length() == 0) empty(metrics, "No errors in this window.")
    }
    val filters = section(body, "Find error records")
    val model = field(filters, "Model ID")
    val type = field(filters, "Error type")
    val results = column()
    fun show(offset: Int) {
        val query = mapOf("model" to model.value(), "type" to type.value(), "limit" to PAGE_SIZE.toString(), "skip" to offset.toString())
        load(results, { api.get("/v1/errors", query) }) { data ->
            val errors = data.items("errors")
            if (errors.isEmpty()) empty(results)
            errors.forEach { error ->
                val info = section(results, error.string("type", "Error"))
                fields(info, error, listOf("model", "user_email", "message", "timestamp"))
            }
            pager(results, offset, errors.size, data.optInt("total"), ::show)
        }
    }
    action(filters, "Apply filters") { show(0) }
    body.addView(results)
    show(0)
}

private fun exportPage() = Page("Export request logs", "CSV contains account emails and request metadata") { body ->
    val panel = section(body, "Export controls")
    val days = choice(panel, "Days", listOf("7", "1", "15", "30"))
    val limit = choice(panel, "Maximum rows", listOf("5000", "1000", "10000"))
    action(panel, "Review export") {
        confirm("Export request logs?", "Choose where to share the file. Exports contain user email addresses.", "Fetch CSV") {
            val daysValue = days.selected()
            val args = mapOf("days" to daysValue, "limit" to limit.selected())
            perform(panel, "Preparing CSV…", mutation = false, task = { api.call("GET", "/v1/logs/export", args, download = true) }) {
                shareFile("requests-${daysValue}d.csv", "text/csv", it.bytes)
            }
        }
    }
}
