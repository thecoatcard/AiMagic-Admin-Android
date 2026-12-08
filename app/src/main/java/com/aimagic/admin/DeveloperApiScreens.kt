package com.aimagic.admin

import android.text.InputType
import android.util.Patterns
import android.widget.LinearLayout
import org.json.JSONObject

private const val DEVELOPER_SYSTEM = "/v1/admin/system"
private const val DEVELOPER_KEYS = "/v1/admin/developer/keys"
private const val DEVELOPER_ACCESS = "/v1/admin/developer/access"
private const val MAX_SAFE_LIMIT = 9_007_199_254_740_991L

internal fun developerApiPage() = Page("Developer API", "Owner controls for the private beta") { body ->
    val panel = section(body, "API endpoint")
    label(panel, "$API_ORIGIN/api/v1", 15).setTextIsSelectable(true)
    action(panel, "Open API reference") { openExternal("https://coatcardaimagic.vercel.app/developers/docs") }
    link(body, "Runtime and hourly caps", "Pause the API or change the limits shared across an account’s keys") {
        open(developerRuntimePage())
    }
    link(body, "Beta account access", "Approve or remove access for a Premium account") {
        open(developerAccessPage())
    }
    link(body, "Developer keys", "Find and revoke account keys without revealing secrets") {
        open(developerKeysPage())
    }
}

private fun developerRuntimePage() = Page("Runtime and hourly caps", "Each hourly cap applies per account") { body ->
    load(body, { api.get(DEVELOPER_SYSTEM) }) { data ->
        if (!data.has("developer_api_enabled")) {
            empty(body, "Developer API controls are unavailable on this backend.")
            return@load
        }
        val access = section(body, "API access")
        val flags = linkedMapOf(
            "developer_api_enabled" to "Developer API beta",
            "developer_api_public" to "Public access"
        )
        val switches = flags.mapValues { (key, title) ->
            val env = if (key == "developer_api_enabled") "developer_api_env_enabled" else "developer_api_env_public"
            toggle(access, title, data.optBoolean(key)).apply {
                isEnabled = data.optBoolean(env)
                if (!isEnabled) label(access, "$title is locked by the deployment configuration.", 13, palette.muted)
            }
        }
        val sharedCaps = data.optBoolean("gateway_hourly_limits_shared")
        val caps = section(body, if (sharedCaps) "Shared hourly account limits" else "Developer API hourly limits")
        if (sharedCaps) label(caps, "API keys and standard app requests share these caps.", 13, palette.muted)
        label(caps, "Turning a cap off keeps its saved value. Per-key rate limits and concurrency still apply.", 13, palette.muted)
        val capFields = linkedMapOf(
            "developer_api_hourly_requests" to "Requests per hour",
            "developer_api_hourly_tokens" to "Tokens per hour"
        ).filterKeys { data.has(it) }
        val capSwitches = capFields.mapValues { (key, title) -> toggle(caps, "Limit ${title.lowercase()}", data.optBoolean("${key}_enabled", true)) }
        val inputs = capFields.mapValues { (key, title) ->
            field(caps, title, data.string(key), InputType.TYPE_CLASS_NUMBER)
        }
        action(caps, "Review Developer API changes", primary = true) {
            val change = JSONObject()
            val summary = mutableListOf<String>()
            switches.forEach { (key, view) ->
                if (view.isEnabled && view.isChecked != data.optBoolean(key)) {
                    change.put(key, view.isChecked)
                    summary.add("${flags.getValue(key)}: ${stateLabel(view.isChecked)}")
                }
            }
            inputs.forEach { (key, input) ->
                val value = input.value().toLongOrNull()
                if (value == null || value !in 1L..MAX_SAFE_LIMIT) {
                    input.error = "Enter a positive whole number up to $MAX_SAFE_LIMIT"
                    return@action
                }
                val enabled = capSwitches.getValue(key).isChecked
                val flag = "${key}_enabled"
                if (value != data.optLong(key)) change.put(key, value)
                if (enabled != data.optBoolean(flag, true)) change.put(flag, enabled)
                if (change.has(key) || change.has(flag)) {
                    summary.add("${capFields.getValue(key)}: ${if (enabled) value.toString() else "Off (saved cap: $value)"}")
                }
            }
            if (change.length() == 0) { toast("No changes to save."); return@action }
            confirm("Apply Developer API settings?", summary.joinToString("\n")) {
                update(caps, "PATCH", DEVELOPER_SYSTEM, change)
            }
        }
    }
}

private fun stateLabel(enabled: Boolean) = if (enabled) "On" else "Off"

private fun developerAccessPage() = Page("Beta account access", "Grant or remove access by email") { body ->
    val panel = section(body, "Account")
    val email = field(panel, "Account email", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    label(panel, "Approval allows eligible Premium accounts to create and use developer keys. Enable the beta before changing access.", 13, palette.muted)
    listOf(true to "Grant beta access", false to "Remove beta access").forEach { (enabled, title) ->
        action(panel, title, primary = enabled) {
            val address = email.value()
            if (address.length > 254 || !Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
                email.error = "Enter a valid account email"
                return@action
            }
            confirm("$title?", "Account: $address", title) {
                update(panel, "PUT", "$DEVELOPER_ACCESS/${segment(address)}", json("enabled" to enabled))
            }
        }
    }
}

private fun developerKeysPage() = Page("Developer keys", "Search by account or browse all keys") { body ->
    val filters = section(body, "Filter")
    label(filters, "Enable the beta before listing or revoking keys.", 13, palette.muted)
    val email = field(filters, "Account email (optional)", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    val entries = column().also { body.addView(it) }
    fun fetch(address: String, offset: Int) {
        load(entries, {
            api.get(DEVELOPER_KEYS, mapOf("email" to address, "limit" to (PAGE_SIZE + 1).toString(), "skip" to offset.toString()))
        }) { data ->
            val matches = data.items("keys")
            val page = matches.take(PAGE_SIZE)
            if (page.isEmpty()) empty(entries, "No developer keys found.")
            page.forEach { key ->
                val record = section(entries, key.string("name", "Developer key"))
                val revoked = key.string("revoked_at").isNotBlank()
                val ownerEmail = key.string("account_email")
                stats(record, "Account" to ownerEmail, "Key prefix" to key.string("prefix"),
                    "Status" to if (revoked) "Revoked" else "Active",
                    "Beta access" to if (key.optBoolean("developer_api_access")) "Approved" else "Off")
                fields(record, key, listOf("created_at", "last_used_at"))
                val id = key.string("key_id")
                if (!revoked && id.isNotBlank()) action(record, "Revoke key") {
                    confirm("Revoke this developer key?", "$ownerEmail · ${key.string("prefix")}\nThe key will stop working.", "Revoke key") {
                        update(record, "DELETE", "$DEVELOPER_KEYS/${segment(id)}")
                    }
                }
            }
            if (offset > 0) action(entries, "Previous page") { fetch(address, offset - PAGE_SIZE) }
            if (matches.size > PAGE_SIZE) action(entries, "Next page") { fetch(address, offset + PAGE_SIZE) }
        }
    }
    action(filters, "Find keys", primary = true) {
        val address = email.value()
        if (address.isNotEmpty() && (address.length > 254 || !Patterns.EMAIL_ADDRESS.matcher(address).matches())) {
            email.error = "Enter a valid account email or leave it empty"
            return@action
        }
        fetch(address, 0)
    }
    fetch("", 0)
}
