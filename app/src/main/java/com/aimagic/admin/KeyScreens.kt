package com.aimagic.admin

import android.widget.CheckBox
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject

private const val KEYS = "/v1/keys"

internal fun keysPage() = Page("Provider keys", "Inspect credentials and manage provider capacity") { body ->
    link(body, "Gateway credentials", "Encrypted inventory, probes and cooldowns") { open(keyListPage(true)) }
    link(body, "Legacy pool", "Masked keys used by legacy requests") { open(keyListPage(false)) }
}

private fun keyListPage(gateway: Boolean) = Page(if (gateway) "Gateway credentials" else "Legacy pool", "Owner provider controls") { body ->
    val path = if (gateway) "${KEYS}/gateway" else KEYS
    val controls = section(body, "Pool actions")
    action(controls, "Clear cooldowns") {
        confirm("Clear pool cooldowns?", "This makes eligible cooled-down keys available sooner and can increase provider traffic.", "Clear cooldowns") {
            update(controls, "POST", "${path}/clear-cooldowns")
        }
    }
    if (!gateway) {
        val statsPanel = column().also { controls.addView(it) }
        load(statsPanel, { api.get("${KEYS}/pool-stats") }) { data ->
            stats(statsPanel, *listOf("active", "cooldown", "disabled").map { readable(it) to data.opt(it) }.toTypedArray())
        }
    }
    val filter = section(body, "Inventory")
    val state = choice(filter, "Status", listOf("All statuses", "active", "cooldown", "disabled", "quarantined", "leaked", "revoked", "invalid", "restricted"))
    val content = column()
    var selected = linkedSetOf<String>()
    fun list(offset: Int) {
        selected = linkedSetOf()
        load(content, {
            val payload = api.call("GET", path).parsed()
            if (payload is JSONArray) payload.objects()
            else (payload as JSONObject).items(if (gateway) "credentials" else "keys")
        }) { entries ->
            val filterState = state.selected().filterValue()
            val rows = entries.filter { filterState.isBlank() || keyState(it) == filterState }
            val page = rows.drop(offset).take(PAGE_SIZE)
            if (page.isEmpty()) empty(content, "No credentials match.")
            page.forEach { entry ->
                val id = keyId(entry, gateway)
                if (id.isBlank()) return@forEach
                val hint = keyHint(entry, gateway)
                link(content, hint, readable(keyState(entry))) { open(credentialPage(entry, gateway)) }
                content.addView(CheckBox(this).apply {
                    text = "Select ${hint}"
                    setTextColor(palette.muted)
                    setOnCheckedChangeListener { _, checked -> if (checked) selected.add(id) else selected.remove(id) }
                })
            }
            if (page.isNotEmpty()) action(content, "Review selected keys") {
                if (selected.isEmpty()) toast("Select at least one key.")
                else open(keyBulkPage(gateway, selected.toList()))
            }
            pager(content, offset, page.size, rows.size, ::list)
        }
    }
    action(filter, "Apply filter") { list(0) }
    body.addView(content)
    list(0)
}

private fun keyId(entry: JSONObject, gateway: Boolean): String =
    if (gateway) entry.string("id") else entry.string("key", entry.string("display_hint"))

private fun keyHint(entry: JSONObject, gateway: Boolean): String =
    if (gateway) entry.string("display_hint", keyId(entry, gateway)) else keyId(entry, false)

private fun keyState(entry: JSONObject): String = entry.string("status", entry.string("state", "unknown"))

private fun credentialPage(entry: JSONObject, gateway: Boolean) = Page("Credential", keyHint(entry, gateway)) { body ->
    val id = keyId(entry, gateway)
    val base = if (gateway) "${KEYS}/gateway" else KEYS
    val path = "${base}/${segment(id)}"
    val details = section(body, "Inventory", featured = true)
    stats(details, "Status" to readable(keyState(entry)), "Cooldown remaining" to entry.opt("cooldownRemainingMs")?.let { "${it} ms" })
    fields(details, entry, listOf("reason", "created_at"))
    val latest = entry.optJSONObject("lastTest") ?: entry.optJSONObject("last_test")
    if (latest != null) fields(details, latest, listOf("status", "category", "model", "latency_ms", "at"))
    val metrics = section(body, "Recorded usage")
    val result = column().also { metrics.addView(it) }
    load(result, { api.get("${path}/stats") }) { data ->
        stats(result, "Total requests" to data.opt("total_requests"), "Successes" to data.opt("success_count"), "Failures" to data.opt("failure_count"),
            "Average latency" to data.opt("avg_latency_ms"), "Last used" to data.string("last_used").takeIf(String::isNotBlank)?.let(::displayTime))
    }
    val controls = section(body, "Credential actions")
    val model = field(controls, "Test model (optional)")
    action(controls, "Run provider test") {
        val data = JSONObject()
        if (model.value().isNotBlank()) data.put("model", model.value())
        if (gateway) data.put("credential_ids", JSONArray(listOf(id)))
        confirm("Test this credential?", "Run a live provider probe for ${keyHint(entry, gateway)}.", "Run test") {
            update(controls, "POST", if (gateway) "${base}/test" else "${path}/test", data) { response ->
                val outcome = response.objectValue()
                open(keyResultPage("Provider test", if (gateway) outcome.items("results") else listOf(outcome)))
            }
        }
    }
    if (keyState(entry) in setOf("active", "cooldown", "disabled")) {
        val newState = if (keyState(entry) == "disabled") "enable" else "disable"
        action(controls, readable(newState) + " key") {
            confirm("${readable(newState)} this key?", "Change availability for ${keyHint(entry, gateway)}.") {
                update(controls, "PATCH", "${path}/${newState}") { toast("Credential updated"); back() }
            }
        }
    }
}

private fun keyBulkPage(gateway: Boolean, ids: List<String>) = Page("Bulk key actions", "${ids.size} selected") { body ->
    val panel = section(body, if (gateway) "Gateway credentials" else "Legacy pool")
    val operation = choice(panel, "Action", listOf("test", "enable", "disable", "delete"))
    action(panel, "Review action", primary = true) {
        val verb = operation.selected()
        val path = if (gateway) "${KEYS}/gateway" else KEYS
        val input = json((if (gateway) "credential_ids" else "keys") to JSONArray(ids))
        confirm("${readable(verb)} selected keys?", "${readable(verb)} ${ids.size} selected credentials. Review individual outcomes when the request finishes.") {
            val route = if (gateway && verb == "test") "${path}/test" else "${path}/bulk-${verb}"
            update(panel, "POST", route, input) { data ->
                open(keyResultPage("${readable(verb)} results", data.objectValue().items("results")))
            }
        }
    }
}

private fun keyResultPage(title: String, results: List<JSONObject>) = Page(title, "Provider credential outcomes") { body ->
    if (results.isEmpty()) empty(body)
    results.forEach { result ->
        val panel = section(body, result.string("display_hint", result.string("key", result.string("id", "Result"))))
        fields(panel, result, listOf("status", "removed", "ok", "category", "model", "provider_status", "latency_ms", "reason", "error"))
    }
}
