package com.aimagic.admin

import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject

internal fun morePage() = Page("More", "Account, catalogs and operations") { body ->
    val updater = column().also { body.addView(it) }
    var caption = ""
    observeUpdates(updater) { state ->
        val next = when (state.phase) {
            UpdatePhase.AVAILABLE -> "Version ${state.release?.version} available"
            UpdatePhase.DOWNLOADING -> "Download in progress"
            UpdatePhase.VERIFYING -> "Verifying installer"
            UpdatePhase.READY -> "Ready to install"
            else -> "Installed version ${updates.history.current}"
        }
        if (next != caption) {
            caption = next
            updater.removeAllViews()
            link(updater, "App updates", caption) { open(updatesPage()) }
        }
    }
    val accountCard = section(body, "Signed in", featured = true)
    label(accountCard, account, 17, bold = true)
    label(accountCard, if (role == Role.OWNER) "Owner" else "Administrator", 14, palette.accent)
    action(accountCard, "Appearance") { chooseTheme() }
    action(accountCard, "Sign out") { signOut(accountCard) }
    link(body, "Service health", "Dependencies, latency and worker activity") { open(serviceHealthPage()) }
    link(body, "Apps and releases", "Latest builds from the release catalog") { open(releasesPage()) }
    link(body, "Tools", "Downloadable and linked utilities") { open(toolsPage()) }

    if (role == Role.OWNER) {
        label(body, "Owner operations", 20, bold = true, bottom = 10)
        link(body, "Provider keys", "Gateway credentials and legacy pool") { open(keysPage()) }
        link(body, "Developer API", "Beta access, API keys and hourly account caps") { open(developerApiPage()) }
        link(body, "Models and routing", "Gateway assignments and legacy fallback") { open(modelsPage()) }
        link(body, "Legacy queue", "Job counts, retry and maintenance") { open(queuePage()) }
        link(body, "Platform settings", "Runtime, access, limits, alerts and payment details") { open(settingsPage()) }
        link(body, "Announcements", "View and publish platform updates") { open(announcementsPage()) }
        link(body, "Audit log", "Search recorded administrative actions") { open(auditPage()) }
    }
}

private fun serviceHealthPage() = Page("Service health", "Live operational checks") { body ->
    val health = section(body, "Infrastructure", featured = true)
    val result = column().also { health.addView(it) }
    load(result, { api.get("/v1/admin/health") }) { data ->
        renderHealth(result, data)
        val redis = data.obj("redis")
        stats(result, "Redis latency" to redis.opt("latency_ms")?.let { "${it} ms" }, "Redis memory" to redis.opt("used_memory"))
        val mongo = data.obj("mongo")
        stats(result, "Mongo users" to mongo.opt("user_count"), "Mongo tickets" to mongo.opt("ticket_count"))
        listOf("key_pool", "queue", "system_config").forEach { key ->
            val dataPart = data.obj(key)
            val card = section(result, readable(key))
            if (dataPart.string("status") == "error") empty(card, "Unavailable")
            else stats(card, *dataPart.keys().asSequence().map { readable(it) to dataPart.opt(it) }.toList().toTypedArray())
        }
        val latency = section(result, "Latency")
        listOf("queue_wait", "generation").forEach { name ->
            val part = data.obj("latency").obj(name)
            label(latency, readable(name), 14, bold = true)
            stats(latency, *part.keys().asSequence().filter { it != "error" }.map { readable(it) to part.opt(it) }.toList().toTypedArray())
        }
    }
    val g = section(body, "Gateway credential health")
    val counts = column().also { g.addView(it) }
    load(counts, { api.get("/v1/admin/ai/keys/health") }) { data ->
        val values = data.obj("keys")
        stats(counts, *values.keys().asSequence().map { readable(it) to values.opt(it) }.toList().toTypedArray())
    }
}

private fun releasesPage() = Page("Apps and releases", "GitHub release catalog") { body ->
    load(body, { api.get("/v1/apps") }) { data ->
        val items = data.items("items")
        if (items.isEmpty()) empty(body, "No applications are listed.")
        items.forEach { entry ->
            link(body, entry.string("name"), "${readable(entry.string("platform"))} · " +
                if (entry.optBoolean("available")) "Latest ${entry.string("latest", "unknown")}" else "Unavailable") {
                open(releasePage(entry))
            }
        }
    }
}

private fun releasePage(entry: JSONObject) = Page(entry.string("name"), entry.string("description")) { body ->
    if (!entry.optBoolean("available")) empty(body, "Release information is unavailable.")
    entry.items("versions").forEach { version ->
        val release = section(body, version.string("version"))
        fields(release, version, listOf("file_name", "published_at"))
        if (version.string("notes_url").isNotBlank()) action(release, "Release notes") { openExternal(version.string("notes_url")) }
        if (version.string("url").isNotBlank()) action(release, "Open download") { openExternal(version.string("url")) }
        if (version.string("sha256_url").isNotBlank()) action(release, "Checksum") { openExternal(version.string("sha256_url")) }
    }
}

internal fun MainActivity.openExternal(url: String) {
    val uri = Uri.parse(url)
    if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.userInfo != null) {
        toast("This link is unavailable on mobile.")
        return
    }
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure { toast("No app can open this link.") }
}

private fun toolsPage() = Page("Tools", "Platform utility catalog") { body ->
    val controls = section(body, "Filter tools")
    val tag = field(controls, "Tag")
    val results = column()
    fun show(offset: Int) {
        val args = mapOf("tag" to tag.value(), "limit" to PAGE_SIZE.toString(), "skip" to offset.toString())
        load(results, { api.get("/v1/tools", args) }) { data ->
            val items = data.items("items")
            if (items.isEmpty()) empty(results)
            items.forEach { entry ->
                link(results, entry.string("name"), "${readable(entry.string("type"))} · " + if (entry.optBoolean("is_active")) "Active" else "Inactive") {
                    open(toolPage(entry.string("id")))
                }
            }
            pager(results, offset, items.size, data.optInt("total"), ::show)
        }
    }
    action(controls, "Apply filter") { show(0) }
    if (role == Role.OWNER) action(controls, "Create tool", primary = true) { open(editToolPage(null)) }
    body.addView(results)
    show(0)
}

private fun toolPage(id: String) = Page("Tool details", "Utility catalog") { body ->
    val itemPath = "/v1/tools/${segment(id)}"
    val adminPath = "/v1/admin/tools/${segment(id)}"
    load(body, { api.get(itemPath) }) { item ->
        val card = section(body, item.string("name"), featured = true)
        fields(card, item, listOf("description", "version", "type", "download_count", "file_name", "external_url"))
        action(card, "Download tool") {
            perform(card, "Opening download…", mutation = false, task = { api.call("GET", "${itemPath}/download", download = true) }) { result ->
                val location = result.location
                if (location != null) openExternal(location)
                else shareFile("tool.zip", "application/zip", result.bytes)
            }
        }
        if (role == Role.OWNER) {
            val operations = section(body, "Manage tool")
            action(operations, "Edit metadata") { open(editToolPage(item)) }
            action(operations, if (item.optBoolean("is_active")) "Deactivate" else "Activate") {
                confirm("Change tool visibility?", "Change whether this tool is available to users.") { update(operations, "PATCH", "${adminPath}/toggle") }
            }
            action(operations, "Delete tool") {
                confirm("Delete this tool?", "This removes the catalog entry and its stored file, if present.", "Delete") {
                    update(operations, "DELETE", adminPath) { back() }
                }
            }
        }
    }
}

private fun editToolPage(item: JSONObject?) = Page(if (item == null) "Create tool" else "Edit tool", "Owner catalog management") { body ->
    val panel = section(body, "Tool metadata")
    val type = if (item == null) choice(panel, "Type", listOf("external", "zip")) else null
    val name = field(panel, "Name", item?.string("name").orEmpty())
    val description = field(panel, "Description", item?.string("description").orEmpty(), multiline = true)
    val version = field(panel, "Version", item?.string("version").orEmpty())
    val icon = field(panel, "Icon", item?.string("icon").orEmpty())
    val tagList = item?.optJSONArray("tags")?.let { tags -> (0 until tags.length()).map(tags::getString) }.orEmpty()
    val tags = field(panel, "Tags, separated by commas", tagList.joinToString(", "))
    val url = if (item?.string("type") != "zip") field(panel, "External HTTPS URL", item?.string("external_url").orEmpty()) else null
    var file: UploadFile? = null
    if (item == null) {
        val selected = label(panel, "No ZIP selected", 13, palette.muted)
        action(panel, "Choose ZIP") {
            pick("*/*") { uri ->
                val picked = selectedFile(uri, setOf("application/zip", "application/x-zip-compressed", "application/octet-stream"), 100L * 1024 * 1024)
                if (picked != null && picked.name.endsWith(".zip", true)) {
                    file = picked
                    selected.text = picked.name
                } else toast("Choose a supported .zip file.")
            }
        }
    }
    action(panel, "Review tool", primary = true) {
        if (name.value().isBlank()) { name.error = "Enter a name"; return@action }
        if (description.value().isBlank()) { description.error = "Enter a description"; return@action }
        val tagValues = JSONArray(tags.value().split(',').map(String::trim).filter(String::isNotBlank))
        val fields = linkedMapOf("name" to name.value(), "description" to description.value(), "tags" to tagValues.toString())
        if (version.value().isNotBlank()) fields["version"] = version.value()
        if (icon.value().isNotBlank()) fields["icon"] = icon.value()
        val kind = item?.string("type") ?: type!!.selected()
        if (kind == "external") {
            val address = Uri.parse(url?.value().orEmpty())
            if (address.scheme != "https" || address.host.isNullOrBlank() || address.userInfo != null) { url?.error = "Enter an HTTPS link"; return@action }
        }
        val zip = file
        if (kind == "zip" && item == null && zip == null) { toast("Choose a ZIP file."); return@action }
        val method = if (item == null) "POST" else "PATCH"
        val path = if (item == null) "/v1/admin/tools" else "/v1/admin/tools/${segment(item.string("id"))}"
        confirm("Save ${name.value()}?", "Save this tool to the platform catalog.") {
            val data = JSONObject(fields).put("tags", tagValues)
            if (kind == "external") data.put("external_url", url!!.value())
            val upload = if (kind == "zip" && item == null && zip != null) multipart("file", zip, fields) else null
            update(panel, method, path, body = if (upload == null) data else null, upload = upload) {
                toast("Tool saved"); back()
            }
        }
    }
}

private fun announcementsPage() = Page("Announcements", "Published messages and email broadcasts") { body ->
    action(body, "New announcement", primary = true) { open(composeAnnouncementPage()) }
    val results = column().also { body.addView(it) }
    load(results, { api.call("GET", "/v1/admin/announcements").objects() }) { entries ->
        if (entries.isEmpty()) empty(results, "No announcements published.")
        entries.forEach { entry ->
            val panel = section(results, entry.string("title"))
            stats(panel, "Audience" to readable(entry.string("target_audience")), "Published" to displayTime(entry.string("created_at")))
            label(panel, entry.string("content"))
            action(panel, "Delete announcement") {
                confirm("Delete announcement?", "Remove the published item. Email already sent remains delivered.", "Delete") {
                    update(panel, "DELETE", "/v1/admin/announcements/${segment(entry.string("_id", entry.string("id")))}")
                }
            }
        }
    }
}

private fun composeAnnouncementPage() = Page("New announcement", "Review the message and recipients before publishing") { body ->
    val panel = section(body, "Draft")
    val title = field(panel, "Title")
    val content = field(panel, "Content (Markdown)", multiline = true)
    val audience = choice(panel, "Audience", listOf("all", "premium"))
    action(panel, "Preview and publish", primary = true) {
        if (title.value().isBlank()) { title.error = "Enter a title"; return@action }
        if (content.value().isBlank()) { content.error = "Enter a message"; return@action }
        val draft = json("title" to title.value(), "content" to content.value(), "target_audience" to audience.selected())
        open(Page("Preview announcement", readable(audience.selected()) + " audience") { view ->
            val preview = section(view, draft.string("title"), featured = true)
            label(preview, draft.string("content"))
            action(preview, "Publish announcement", primary = true) {
                confirm("Publish and request email delivery?", "This is visible to the selected audience and queues an email broadcast.", "Publish") {
                    update(preview, "POST", "/v1/admin/announcements", draft) {
                        toast("Published. Email delivery runs separately."); back(); back()
                    }
                }
            }
        })
    }
}

internal fun auditLocalDayBounds(
    from: String, to: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
): Map<String, String> = mapOf(
    "from" to from.takeIf(String::isNotBlank)
        ?.let { java.time.LocalDate.parse(it).atStartOfDay(zone).toInstant().toString() }.orEmpty(),
    "to" to to.takeIf(String::isNotBlank)
        ?.let { java.time.LocalDate.parse(it).plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1).toString() }.orEmpty(),
)

internal fun developerRevocationAuditFields(action: String): List<String> =
    when (action) {
        "developer_key.revoke", "developer_key.admin_revoke" -> listOf("key_id", "prefix")
        else -> emptyList()
    }

private fun auditPage() = Page("Audit log", "Recorded administrative events") { body ->
    val filters = section(body, "Audit filters")
    val actor = field(filters, "Actor email")
    val target = field(filters, "Target email")
    val event = field(filters, "Action key")
    val from = field(filters, "From local date (YYYY-MM-DD)")
    val to = field(filters, "Through local date (YYYY-MM-DD)")
    val entries = column()
    fun readFilters() = mapOf("actor_email" to actor.value(), "target_email" to target.value(), "action" to event.value(),
 "limit" to PAGE_SIZE.toString()) + auditLocalDayBounds(from.value(), to.value())
    fun show(offset: Int, applied: Map<String, String>) {
        val args = applied + ("skip" to offset.toString())
        load(entries, { api.get("/v1/admin/audit-log", args) }) { result ->
            val rows = result.items("logs")
            if (rows.isEmpty()) empty(entries)
            rows.forEach { entry ->
                link(entries, readable(entry.string("action")), "${entry.string("actor_email")} · ${displayTime(entry.string("created_at"))}") {
                    open(Page("Audit event", displayTime(entry.string("created_at"))) { view ->
                        val panel = section(view, readable(entry.string("action")))
                        fields(panel, entry, listOf("actor_email", "target_email"))
                        fields(panel, entry.obj("meta"), listOf("plan", "old_plan", "new_plan", "duration", "role", "status",
                            "count", "product", "platform", "toolId", "model", "daily_requests"))
                        fields(panel, entry.obj("meta"), developerRevocationAuditFields(entry.string("action")))
                    })
                }
            }
            pager(entries, offset, rows.size, result.optInt("total")) { next -> show(next, applied) }
        }
    }
    action(filters, "Apply filters", primary = true) {
        if (validateDates(from, to)) show(0, readFilters())
    }
    body.addView(entries)
    show(0, readFilters())
}
