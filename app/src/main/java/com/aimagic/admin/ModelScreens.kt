package com.aimagic.admin

import org.json.JSONArray
import org.json.JSONObject

private const val MODELS = "/v1/models"
private const val ROUTING = "${MODELS}/gateway-routing"
private const val DEFAULT = "Use backend default"

internal fun modelsPage() = Page("Models and routing", "Owner AI model controls") { body ->
    link(body, "Gateway routing", "Assignments by product and operation") { open(routingPage()) }
    link(body, "Gemini catalog", "Browse and import supported provider models") { open(modelCatalogPage()) }
    link(body, "Legacy fallback chain", "Primary, ordered fallback and disabled models") { open(fallbackPage()) }
    link(body, "Legacy image routing", "Ordered image model list") { open(imageModelPage()) }
    link(body, "Legacy model performance", "Counts, latency and health resets") { open(modelHealthPage()) }
    link(body, "Run a test generation", "Check an individual model against the legacy pool") { open(modelTestPage()) }
}

private fun routingPage() = Page("Gateway routing", "Effective provider model by task") { body ->
    load(body, { api.get(ROUTING) }) { data ->
        val routes = data.items("routes")
        if (routes.isEmpty()) empty(body)
        else routes.groupBy { it.string("product") }.forEach { (product, operations) ->
            val group = section(body, readable(product))
            operations.forEach { entry ->
                val selected = entry.string("selected_model").ifBlank { entry.string("default_model") }
                link(group, readable(entry.string("operation")), selected) { open(routeEditor(entry.string("product"), entry.string("operation"))) }
            }
        }
    }
}

private fun strings(value: JSONArray?): List<String> =
    if (value == null) emptyList() else (0 until value.length()).map(value::getString)

private fun routeEditor(product: String, operation: String) = Page("Model assignment", "${readable(product)} · ${readable(operation)}") { body ->
    load(body, { api.get(ROUTING) }) { routing ->
        val route = routing.items("routes").firstOrNull { it.string("product") == product && it.string("operation") == operation }
        if (route == null) { empty(body, "This operation is no longer available."); return@load }
        val scope = json("product" to product, "operation" to operation)
        val kind = route.string("kind")
        val imports = routing.items("imported").filter { kind in strings(it.optJSONArray("kinds")) }.map { it.string("id") }.filter(String::isNotBlank)
        val selected = route.string("selected_model")
        val choices = (listOf(DEFAULT) + imports + listOf(selected).filter(String::isNotBlank)).distinct()
        val card = section(body, "Routing", featured = true)
        stats(card, "Backend default" to route.string("default_model"), "Operation kind" to kind)
        val model = choice(card, "Assigned model", choices, selected.ifBlank { DEFAULT })
        action(card, "Get a recommendation") {
            perform(card, "Checking recommendation…", mutation = false, task = {
                api.call("POST", "${ROUTING}/recommend", body = scope).objectValue()
            }) { data ->
                val suggestion = data.string("model")
                if (suggestion.isBlank()) toast("No recommendation available.")
                else if (suggestion in choices) {
                    model.setSelection(choices.indexOf(suggestion))
                    toast("Recommendation selected. Review before applying.")
                } else label(card, "Recommended: ${suggestion}. Import it from the catalog before assigning.", 14, palette.muted)
            }
        }
        action(card, "Review assignment", primary = true) {
            val choice = model.selected()
            val value = if (choice == DEFAULT) null else choice
            if (value.orEmpty() == selected) { toast("No changes to save."); return@action }
            val change = json("assignments" to JSONArray().put(json("product" to product, "operation" to operation, "model" to value)))
            confirm("Change model assignment?", "${selected.ifBlank { route.string("default_model") }} → ${value ?: route.string("default_model")}") {
                update(card, "PATCH", ROUTING, change) { toast("Assignment updated"); back() }
            }
        }
        action(card, "Open provider catalog") { open(modelCatalogPage()) }
    }
}

private fun modelCatalogPage() = Page("Gemini catalog", "Provider models supported by the backend") { body ->
    val filter = section(body, "Find models")
    val input = field(filter, "Model name or ID")
    val result = column()
    fun show(offset: Int) {
        val filterText = input.value()
        load(result, { api.get("${MODELS}/gemini-catalog").items("models") }) { entries ->
            val rows = entries.filter { it.string("id").contains(filterText, true) || it.string("name").contains(filterText, true) }
            val page = rows.drop(offset).take(PAGE_SIZE)
            if (page.isEmpty()) empty(result)
            page.forEach { model ->
                val id = model.string("id")
                val card = section(result, model.string("displayName", id))
                label(card, id, 14, palette.muted)
                val kinds = strings(model.optJSONArray("kinds"))
                label(card, kinds.joinToString(" · ", transform = ::readable), 13, palette.muted)
                if (kinds.isNotEmpty()) action(card, "Import model") {
                    confirm("Import this model?", "${id}\n\nIt will be available for compatible Gateway assignments.") {
                        update(card, "PATCH", ROUTING, json("import_models" to JSONArray(listOf(id)))) { toast("Model imported") }
                    }
                }
            }
            pager(result, offset, page.size, rows.size, ::show)
        }
    }
    action(filter, "Apply search") { show(0) }
    body.addView(result)
    show(0)
}

private fun fallbackPage() = Page("Legacy fallback chain", "Primary and fallback models for the legacy API") { body ->
    val path = "${MODELS}/config"
    load(body, { api.get(path) }) { data ->
        val models = strings(data.optJSONArray("fallback_models"))
        val disabled = strings(data.optJSONArray("disabled_models"))
        val primary = data.string("primary_model")
        val panel = section(body, "Ordered routing", featured = true)
        stats(panel, "Active primary" to primary)
        models.forEachIndexed { index, name ->
            val row = section(panel, "${index + 1}. ${name}")
            val isDisabled = name in disabled
            label(row, if (isDisabled) "Disabled" else "Enabled", 14, palette.muted)
            action(row, if (isDisabled) "Enable model" else "Disable model") {
                confirm("Change fallback availability?", name) {
                    update(row, "POST", "${path}/fallback/${segment(name)}/toggle", json("disabled" to !isDisabled))
                }
            }
            action(row, "Remove from chain") {
                confirm("Remove this fallback?", name, "Remove") { update(row, "DELETE", "${path}/fallback/${segment(name)}") }
            }
        }
        val editor = section(body, "Edit fallback order")
        val order = field(editor, "One model ID per line", models.joinToString("\n"), multiline = true)
        action(editor, "Review fallback order", primary = true) {
            val updated = order.value().lines().map(String::trim).filter(String::isNotBlank)
            if (updated.isEmpty() || updated.distinct().size != updated.size) { order.error = "Enter a unique, nonempty model list"; return@action }
            confirm("Replace fallback order?", updated.joinToString("\n")) {
                update(editor, "PATCH", path, json("fallback_models" to JSONArray(updated)))
            }
        }
        val add = section(body, "Insert a fallback")
        val model = field(add, "Model ID")
        val slot = choice(add, "Position", listOf("end", "start"))
        action(add, "Add model") {
            if (model.value().isBlank()) { model.error = "Enter a model ID"; return@action }
            confirm("Add a fallback?", "${model.value()} at the ${slot.selected()} of the list.") {
                update(add, "POST", "${path}/fallback", json("model" to model.value(), "position" to slot.selected()))
            }
        }
    }
}

private fun imageModelPage() = Page("Legacy image routing", "Models are tried in the configured order") { body ->
    val path = "${MODELS}/config/image"
    load(body, { api.get(path) }) { data ->
        val panel = section(body, "Image models")
        val input = field(panel, "One model ID per line", strings(data.optJSONArray("image_models")).joinToString("\n"), multiline = true)
        action(panel, "Review image models", primary = true) {
            val ids = input.value().lines().map(String::trim).filter(String::isNotBlank)
            if (ids.isEmpty() || ids.distinct().size != ids.size) { input.error = "Enter a unique, nonempty model list"; return@action }
            confirm("Apply image model order?", ids.joinToString("\n")) {
                update(panel, "PUT", path, json("image_models" to JSONArray(ids)))
            }
        }
    }
}

private fun modelHealthPage() = Page("Legacy model performance", "Health records from the legacy pool") { body ->
    load(body, { api.get(MODELS) }) { response ->
        val models = response.items("models")
        if (models.isEmpty()) empty(body)
        models.forEach { entry ->
            val model = entry.string("model", entry.string("name"))
            if (model.isNotBlank()) link(body, model, entry.string("status")) { open(modelPerformancePage(model)) }
        }
    }
}

private fun modelPerformancePage(model: String) = Page("Model health", model) { body ->
    val path = "${MODELS}/${segment(model)}"
    val panel = section(body, "Health counters")
    val counts = column().also { panel.addView(it) }
    load(counts, { api.get("${path}/stats") }) { data ->
        stats(counts, *data.keys().asSequence().filter { data.opt(it) !is JSONObject }.map { readable(it) to data.opt(it) }.toList().toTypedArray())
    }
    action(panel, "Reset health stats") {
        confirm("Reset model health stats?", "Clear retained health counters for this model.", "Reset") {
            update(panel, "PATCH", path, json("action" to "reset"))
        }
    }
}

private fun modelTestPage() = Page("Test a model", "Run a live test against the legacy key pool") { body ->
    val card = section(body, "Model check")
    val model = field(card, "Model ID")
    val result = column().also { card.addView(it) }
    action(card, "Run test", primary = true) {
        if (model.value().isBlank()) { model.error = "Enter a model ID"; return@action }
        confirm("Run a test generation?", model.value(), "Run test") {
            perform(card, "Testing model…", mutation = false, task = { api.call("POST", "/v1/debug/test-model", body = json("model" to model.value())).objectValue() }) { data ->
                result.removeAllViews()
                fields(result, data, listOf("ok", "model", "status", "latency_ms", "error"))
            }
        }
    }
}
