package com.aimagic.admin

import android.text.InputType
import android.widget.LinearLayout
import org.json.JSONObject

private const val SYSTEM = "/v1/admin/system"
private const val ALERTS = "/v1/admin/alerts"
private const val WHITELIST = "/v1/admin/whitelist"

internal fun settingsPage() = Page("Platform settings", "Owner controls") { body ->
    link(body, "Runtime flags", "Maintenance, sign-in and processing options") { open(runtimePage()) }
    link(body, "Plan limits", "Daily request limits and session caps") { open(limitsPage()) }
    link(body, "Login whitelist", "Allowed emails and domains") { open(whitelistPage()) }
    link(body, "Email and alerts", "Delivery preferences, thresholds and throttles") { open(alertsPage()) }
    link(body, "Payment details", "UPI destinations and QR image") { open(paymentPage()) }
}

private fun runtimePage() = Page("Runtime flags", "These settings affect live traffic") { body ->
    load(body, { api.get(SYSTEM) }) { data ->
        val panel = section(body, "Runtime")
        val flags = linkedMapOf(
            "maintenance_mode" to "Maintenance mode",
            "registration_enabled" to "Email sign-in enabled",
            "hivemind_enabled" to "Hivemind context enabled",
            "gateway_fast_path" to "Gateway fast path enabled"
        )
        val toggles = flags.mapValues { (key, title) -> toggle(panel, title, data.optBoolean(key)) }
        val temperature = field(panel, "Default generation temperature", data.string("gen_temperature"), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val tokens = field(panel, "Default maximum output tokens", data.string("gen_max_tokens"), InputType.TYPE_CLASS_NUMBER)
        action(panel, "Review runtime changes", primary = true) {
            val change = JSONObject()
            toggles.forEach { (key, view) -> if (view.isChecked != data.optBoolean(key)) change.put(key, view.isChecked) }
            if (temperature.value() != data.string("gen_temperature")) {
                val raw = temperature.value()
                val value = raw.toDoubleOrNull()
                if (raw.isNotBlank() && (value == null || value !in 0.0..2.0)) { temperature.error = "Enter a value from 0 to 2"; return@action }
                change.put("gen_temperature", value ?: JSONObject.NULL)
            }
            if (tokens.value() != data.string("gen_max_tokens")) {
                val raw = tokens.value()
                val value = raw.toIntOrNull()
                if (raw.isNotBlank() && (value == null || value < 1)) { tokens.error = "Enter a positive whole number"; return@action }
                change.put("gen_max_tokens", value ?: JSONObject.NULL)
            }
            if (change.length() == 0) { toast("No changes to save."); return@action }
            val summary = change.keys().asSequence().joinToString("\n") { "${flags[it] ?: readable(it)}: ${data.opt(it)} → ${change.opt(it)}" }
            val warning = if (change.has("registration_enabled") && !change.optBoolean("registration_enabled"))
                "\n\nThis blocks new OTP requests, including staff sign-in." else ""
            confirm("Apply runtime changes?", summary + warning) { update(panel, "PATCH", SYSTEM, change) }
        }
    }
}

private fun limitsPage() = Page("Plan limits", "Default request and concurrent session limits") { body ->
    val card = section(body, "Daily requests")
    val fields = column().also { card.addView(it) }
    load(fields, { api.get("${SYSTEM}/plan-limits") }) { data ->
        listOf("free", "premium").forEach { plan ->
            val initial = data.obj(plan).string("daily_requests")
            val input = field(fields, "${readable(plan)} daily requests", initial, InputType.TYPE_CLASS_NUMBER)
            action(fields, "Save ${readable(plan)} limit") {
                val value = input.value().toIntOrNull()
                if (value == null || value < 1) { input.error = "Enter a positive whole number"; return@action }
                confirm("Change ${plan} daily limit?", "${initial} → ${value} requests per day.") {
                    update(fields, "PATCH", "${SYSTEM}/plan-limits", json("plan" to plan, "daily_requests" to value))
                }
            }
        }
    }
    val session = section(body, "System defaults")
    val defaults = column().also { session.addView(it) }
    load(defaults, { api.get(SYSTEM) }) { data ->
        val names = linkedMapOf("default_per_min" to "Requests per minute", "max_sessions_user" to "User sessions", "max_sessions_admin" to "Staff sessions")
        val inputs = names.mapValues { (key, text) -> field(defaults, text, data.string(key), InputType.TYPE_CLASS_NUMBER) }
        action(defaults, "Review defaults") {
            val change = JSONObject()
            inputs.forEach { (key, input) ->
                val value = input.value().toIntOrNull()
                if (value == null || value < 1) { input.error = "Enter a positive whole number"; return@action }
                if (value != data.optInt(key)) change.put(key, value)
            }
            if (change.length() == 0) { toast("No changes to save."); return@action }
            confirm("Save system defaults?", change.keys().asSequence().joinToString("\n") { "${names[it]}: ${data.opt(it)} → ${change.opt(it)}" }) {
                update(defaults, "PATCH", SYSTEM, change)
            }
        }
    }
}

private fun whitelistPage() = Page("Login whitelist", "Manage permitted sign-in addresses and domains") { body ->
    val add = section(body, "New rule")
    val kind = choice(add, "Rule type", listOf("email", "domain"))
    val value = field(add, "Email address or domain")
    val note = field(add, "Note (optional)")
    action(add, "Add rule", primary = true) {
        val normalized = value.value().lowercase().removePrefix("@")
        val valid = if (kind.selected() == "email") android.util.Patterns.EMAIL_ADDRESS.matcher(normalized).matches()
            else android.util.Patterns.DOMAIN_NAME.matcher(normalized).matches() && normalized.contains('.')
        if (!valid || normalized.length > 200) { value.error = "Enter a valid ${kind.selected()}"; return@action }
        if (note.value().length > 500) { note.error = "Use at most 500 characters"; return@action }
        confirm("Add whitelist rule?", "Allow sign-in for ${normalized}.") {
            update(add, "POST", WHITELIST, json("type" to kind.selected(), "value" to normalized, "note" to note.value()))
        }
    }
    val rules = section(body, "Existing rules")
    val entries = column().also { rules.addView(it) }
    load(entries, {
        val data = api.call("GET", WHITELIST).parsed()
        if (data is org.json.JSONArray) data.objects() else (data as JSONObject).items("rules")
    }) { rows ->
        if (rows.isEmpty()) empty(entries, "No whitelist rules.")
        rows.forEach { item ->
            val row = section(entries, item.string("value"))
            fields(row, item, listOf("type", "note"))
            action(row, "Remove rule") {
                confirm("Remove whitelist rule?", "This can prevent affected users from requesting new sign-in codes.", "Remove") {
                    update(row, "DELETE", WHITELIST, json("type" to item.string("type"), "value" to item.string("value")))
                }
            }
        }
    }
}

private fun alertsPage() = Page("Email and alerts", "Delivery, thresholds and throttles") { body ->
    val prefs = section(body, "Email categories")
    val states = column().also { prefs.addView(it) }
    load(states, { api.get("${SYSTEM}/emails") }) { data ->
        val names = linkedMapOf("security" to "Security", "status" to "Account status", "tickets" to "Support tickets",
            "quota" to "Quota warnings", "admin_health" to "Admin health")
        val switches = names.mapValues { (key, name) -> toggle(states, name, data.optBoolean(key)) }
        label(states, "Sign-in email is always enabled.", 13, palette.muted, bottom = 8)
        action(states, "Save email categories") {
            val change = JSONObject()
            switches.forEach { (key, switch) -> if (switch.isChecked != data.optBoolean(key)) change.put(key, switch.isChecked) }
            if (change.length() == 0) toast("No changes to save.")
            else update(states, "PATCH", "${SYSTEM}/emails", change)
        }
    }
    val thresholds = section(body, "Alert thresholds")
    val fields = column().also { thresholds.addView(it) }
    load(fields, { api.get("${ALERTS}/thresholds") }) { data ->
        val names = linkedMapOf("alert_failure_threshold" to "Failures", "alert_queue_threshold" to "Queue backlog", "alert_pool_low_threshold" to "Low pool count")
        val inputs = names.mapValues { (key, name) -> field(fields, name, data.string(key), InputType.TYPE_CLASS_NUMBER) }
        action(fields, "Save alert thresholds") {
            val change = JSONObject()
            inputs.forEach { (key, input) ->
                val value = input.value().toIntOrNull()
                if (value == null || value < 1) { input.error = "Enter a positive whole number"; return@action }
                if (value != data.optInt(key)) change.put(key, value)
            }
            if (change.length() == 0) toast("No changes to save.")
            else update(fields, "PATCH", "${ALERTS}/thresholds", change)
        }
    }
    val tools = section(body, "Alert operations")
    action(tools, "Manage email throttles") { open(throttlesPage()) }
    action(tools, "Send test email") {
        confirm("Send a test email?", "The backend will send a test alert to the configured Owner.", "Send test") {
            update(tools, "POST", "${ALERTS}/test") { toast("Test email sent") }
        }
    }
    action(tools, "Request daily summary") {
        confirm("Request daily summary?", "The backend will prepare and email the summary.", "Request") {
            update(tools, "POST", "${ALERTS}/daily-summary") { toast("Daily summary requested") }
        }
    }
}

private fun throttlesPage() = Page("Alert throttles", "Temporary email suppression") { body ->
    load(body, { api.get("${ALERTS}/throttles") }) { data ->
        val entries = data.items("throttles")
        if (entries.isEmpty()) empty(body, "No active throttles.")
        else action(body, "Clear all throttles") {
            confirm("Clear all alert throttles?", "Notifications may be sent again for active conditions.", "Clear all") {
                update(body, "DELETE", "${ALERTS}/throttles")
            }
        }
        entries.forEach { entry ->
            val key = entry.string("key")
            val panel = section(body, key.removePrefix("alert:"))
            stats(panel, "Seconds remaining" to entry.opt("ttl_seconds"))
            action(panel, "Clear throttle") {
                confirm("Clear this alert throttle?", key) { update(panel, "DELETE", "${ALERTS}/throttles/${segment(key.removePrefix("alert:"))}") }
            }
        }
    }
}

private fun paymentPage() = Page("Payment details", "Destinations shown to users for manual Premium payment") { body ->
    load(body, { api.get("/v1/system/payment-details") }) { data ->
        val panel = section(body, "UPI destinations")
        val first = field(panel, "Primary UPI ID", data.string("upi_1"))
        val second = field(panel, "Secondary UPI ID", data.string("upi_2"))
        action(panel, "Review destination changes", primary = true) {
            val change = JSONObject()
            listOf("upi_1" to first, "upi_2" to second).forEach { (key, input) ->
                val value = input.value()
                if (value.length > 100) { input.error = "Use at most 100 characters"; return@action }
                if (value.isNotBlank() && !value.matches(Regex("[A-Za-z0-9._-]+@[A-Za-z0-9._-]+"))) {
                    input.error = "Enter a UPI ID, for example account@bank"; return@action
                }
                if (value != data.string(key)) change.put(key, value)
            }
            if (change.length() == 0) { toast("No changes to save."); return@action }
            val review = change.keys().asSequence().joinToString("\n") { "${readable(it)}: ${data.string(it).ifBlank { "empty" }} → ${change.string(it).ifBlank { "empty" }}" }
            confirm("Change payment destinations?", review) { update(panel, "PATCH", "${SYSTEM}/payment", change) }
        }
        val qr = section(body, "Payment QR")
        if (data.optBoolean("has_qr")) {
            action(qr, "View current QR") { open(imagePage("Payment QR", "/v1/system/payment-qr")) }
            action(qr, "Remove QR") {
                confirm("Remove payment QR?", "Users will no longer see a QR payment option.", "Remove") {
                    update(qr, "DELETE", "${SYSTEM}/payment-qr")
                }
            }
        }
        action(qr, "Choose QR image") {
            pick("image/*") { uri ->
                val file = selectedFile(uri, IMAGE_TYPES, 8L * 1024 * 1024) ?: return@pick
                open(Page("Review payment QR", file.name) { review ->
                    val image = section(review, "Selected image")
                    load(image, { decodePreview(600) { contentResolver.openInputStream(file.uri) } }) { preview ->
                        image.addView(android.widget.ImageView(this).apply {
                            adjustViewBounds = true
                            contentDescription = "Selected payment QR"
                            setImageBitmap(preview)
                        })
                        action(image, "Publish this QR", primary = true) {
                            confirm("Replace the payment QR?", "Users will see this QR for manual payments.", "Replace QR") {
                                update(image, "POST", "${SYSTEM}/payment-qr", upload = multipart("file", file)) { toast("QR updated"); back() }
                            }
                        }
                    }
                })
            }
        }
    }
}
