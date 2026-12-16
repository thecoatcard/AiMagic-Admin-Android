package com.aimagic.admin

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.FileProvider
import java.io.File
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject

internal fun supportPage(forEmail: String = ""): Page {
    var applied = linkedMapOf("status" to if (forEmail.isBlank()) "open" else "", "email" to forEmail)
    var skip = 0
    val selected = linkedSetOf<String>()
    return Page("Support", if (forEmail.isBlank()) "Triage tickets and reply to users" else forEmail) { body ->
        compactAction(body, "Start support message", SpatialIcon.COMPOSE, primary = true) { open(directTicketPage(forEmail)) }
        val filter = filters(body, "Search and filter tickets")
        val priority = choice(filter, "Priority", listOf("All priorities", "high", "medium", "low"), applied["priority"].orEmpty())
        val search = field(filter, "Search subject or message", applied["search"].orEmpty())
        val user = field(filter, "User email", applied["email"].orEmpty())
        val from = field(filter, "From date (YYYY-MM-DD)", applied["from"].orEmpty())
        val to = field(filter, "To date (YYYY-MM-DD)", applied["to"].orEmpty())
        val results = column()
        fun show(offset: Int) {
            skip = offset
            val query = applied + mapOf("limit" to PAGE_SIZE.toString(), "skip" to offset.toString())
            live(results, "tickets:$query", { api.get("/v1/tickets", query) }) { response ->
                val tickets = response.items("tickets")
                val heading = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                heading.addView(text("Inbox", 17, palette.ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                val selection = text("${selected.size} selected", 12, palette.accent, true)
                heading.addView(selection)
                results.addView(heading, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
                if (tickets.isEmpty()) empty(results)
                tickets.forEach { ticket ->
                    val id = ticket.string("id")
                    val subject = ticket.string("subject", "Ticket")
                    val priorityBadge = statusBadge(ticket.string("priority"))
                    compactRecord(results, subject, ticket.string("user_email"), icon = SpatialIcon.SUPPORT,
                        badges = listOf(statusBadge(ticket.string("status")), priorityBadge.copy(text = "${priorityBadge.text} priority")),
                        checked = id in selected, onCheck = { checked ->
                            if (checked) selected.add(id) else selected.remove(id)
                            selection.text = "${selected.size} selected"
                        }) { open(ticketPage(id)) }
                }
                if (tickets.isNotEmpty()) action(results, "Review selected tickets") {
                    if (selected.isEmpty()) toast("Select at least one ticket.")
                    else if (selected.size > 100) toast("Select at most 100 tickets.")
                    else open(bulkTicketsPage(selected.toList()))
                }
                pager(results, offset, tickets.size, response.optInt("total"), ::show)
            }
        }
        fun apply(status: String) {
            if (!validateDates(from, to)) return
            applied = linkedMapOf("status" to status, "priority" to priority.selected().filterValue(), "search" to search.value(),
                "email" to user.value(), "from" to from.value(), "to" to to.value())
            selected.clear()
            filter.visibility = android.view.View.GONE
            show(0)
        }
        action(filter, "Apply filters", primary = true) { apply(applied["status"].orEmpty()) }
        filterRail(body, applied["status"].orEmpty(), listOf("open" to "Open", "in_progress" to "In progress",
            "resolved" to "Resolved", "closed" to "Closed", "" to "All")) { apply(it) }
        body.addView(results)
        show(skip)
    }
}

internal fun validateDates(vararg fields: android.widget.EditText): Boolean {
    fields.forEach { field ->
        if (field.value().isNotBlank() && runCatching { java.time.LocalDate.parse(field.value()) }.isFailure) {
            field.error = "Use YYYY-MM-DD"
            return false
        }
    }
    if (fields.size == 2 && fields.all { it.value().isNotBlank() } && fields[0].value() > fields[1].value()) {
        fields[1].error = "End date must follow start date"
        return false
    }
    return true
}

internal fun directTicketPage(initialEmail: String) = Page("Start support message", "The user receives an email about this conversation.") { body ->
    val panel = section(body, "New conversation")
    val email = field(panel, "User email", initialEmail, android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    val message = field(panel, "Message", multiline = true)
    action(panel, "Review message", primary = true) {
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email.value()).matches()) { email.error = "Enter a valid email"; return@action }
        if (message.value().isBlank()) { message.error = "Enter a message"; return@action }
        confirm("Start this conversation?", "Your message will be sent to ${email.value()}.", "Send message") {
            update(panel, "POST", "/v1/tickets/direct", json("userEmail" to email.value().lowercase(), "text" to message.value())) {
                val id = it.objectValue().string("id")
                if (id.isNotBlank()) open(ticketPage(id)) else back()
            }
        }
    }
}

private fun bulkTicketsPage(ids: List<String>) = Page("Bulk ticket update", "${ids.size} selected") { body ->
    val panel = section(body, "New status")
    val status = choice(panel, "Status", listOf("resolved", "closed"))
    action(panel, "Review update", primary = true) {
        confirm("Update selected tickets?", "Mark ${ids.size} selected tickets as ${status.selected()}.") {
            update(panel, "POST", "/v1/tickets/bulk-close", json("ids" to JSONArray(ids), "status" to status.selected())) {
                val result = it.objectValue()
                open(Page("Ticket action result", "Bulk update") { page ->
                    val card = section(page, "Server result")
                    stats(card, "Matched" to result.opt("matched"), "Modified" to result.opt("modified"))
                    action(card, "Return to inbox") { back(); back() }
                })
            }
        }
    }
}

internal class TicketReplyDraft {
    var message: String = ""
    var image: UploadFile? = null

    fun clearIfMatches(sentMessage: String, sentImage: UploadFile?): Boolean {
        if (message != sentMessage || image !== sentImage) return false
        message = ""
        image = null
        return true
    }
}

internal data class StaffNoteSnapshot(val text: String, val version: String?) {
    companion object {
        fun read(ticket: JSONObject): StaffNoteSnapshot? {
            if (!ticket.has("admin_notes_version")) return null
            val version = ticket.opt("admin_notes_version")
            if (version != JSONObject.NULL && (version !is String || version.isBlank())) return null
            return StaffNoteSnapshot(ticket.string("admin_notes"), version as? String)
        }
    }
}

internal class StaffNoteDraft {
    var text = ""
    var baseline: StaffNoteSnapshot? = null
        private set
    var protectedEditing = false
        private set
    var conflict = false
        private set
    val isDirty get() = baseline?.text != text

    fun observe(snapshot: StaffNoteSnapshot?, readOnlyText: String? = null) {
        protectedEditing = snapshot != null
        if (snapshot != null && !conflict && (baseline == null || !isDirty)) {
            baseline = snapshot
            text = snapshot.text
        } else if (snapshot == null && readOnlyText != null && !conflict && (baseline == null || !isDirty)) {
            text = readOnlyText
        }
    }

    fun markConflict() { conflict = true }

    fun acceptReviewed(snapshot: StaffNoteSnapshot) {
        baseline = snapshot
        protectedEditing = true
        conflict = false
    }

    fun confirmSaved(snapshot: StaffNoteSnapshot, submitted: String) {
        acceptReviewed(snapshot)
        if (text == submitted) text = snapshot.text
    }

    fun submission(): JSONObject? {
        val original = baseline ?: return null
        if (!protectedEditing || conflict || !isDirty) return null
        return json("admin_notes" to text, "expected_admin_notes_version" to original.version)
    }
}

private fun ticketPage(id: String) = Page("Ticket", "Support conversation") { body ->
    val path = "/v1/tickets/${segment(id)}"
    val conversation = column().also { body.addView(it) }
    val actions = column().also { body.addView(it) }
    var noteInput: android.widget.EditText? = null
    var noteStatus: android.widget.TextView? = null
    val noteDraft = ticketNoteDraft(id)
    fun renderNoteState() {
        noteInput?.let { input ->
            if (input.text.toString() != noteDraft.text) input.setText(noteDraft.text)
            input.isEnabled = noteDraft.protectedEditing
        }
        noteStatus?.text = when {
            !noteDraft.protectedEditing -> "Protected note editing is unavailable on this server."
            noteDraft.conflict -> "Another staff member changed this note. Review the latest note before saving."
            else -> ""
        }
    }
    live(conversation, "ticket:$id", { api.get(path) }, onAccessLost = {
        actions.removeAllViews()
        noteInput = null
        noteStatus = null
        noteDraft.observe(null)
    }, ignoreChangesTo = setOf("admin_notes", "admin_notes_version", "updated_at"), onData = { ticket ->
        noteDraft.observe(StaffNoteSnapshot.read(ticket), ticket.string("admin_notes"))
        renderNoteState()
    }) { ticket ->
        val summary = section(conversation, ticket.string("subject", "Support ticket"), featured = true)
        label(summary, ticket.string("user_email"), 14, palette.muted)
        val badges = row().apply { setPadding(0, dp(8), 0, dp(6)) }
        val priority = statusBadge(ticket.string("priority"))
        listOf(statusBadge(ticket.string("status")), priority.copy(text = "${priority.text} priority")).forEach {
            badges.addView(badge(it), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        summary.addView(badges)
        val description = ticket.string("description")
        if (description.isNotBlank()) label(summary, description, 15, bottom = 5)
        if (ticket.string("screenshot_id").isNotBlank()) action(summary, "Open original attachment") { open(imagePage("Ticket attachment", "${path}/screenshot")) }
        compactAction(summary, "Edit status and priority", SpatialIcon.SLIDERS) { open(ticketStatusPage(ticket)) }
        val thread = section(conversation, "Conversation")
        val messages = ticket.items("messages")
        if (messages.isEmpty()) empty(thread, "No messages yet.")
        messages.forEachIndexed { index, item ->
            val bubble = section(thread, readable(item.string("role", "Message")), featured = item.string("role") != "user")
            label(bubble, displayTime(item.string("created_at")), 12, palette.muted, bottom = 5)
            if (item.string("text").isNotBlank()) label(bubble, item.string("text"))
            if (item.string("screenshot_id").isNotBlank()) action(bubble, "Open image") {
                open(imagePage("Message attachment", "${path}/screenshot", mapOf("msg_idx" to index.toString())))
            }
        }
        if (noteInput != null) return@live
        val editor = section(actions, "Reply to user")
        val draft = ticketReplyDraft(id)
        val reply = field(editor, "Message", draft.message, multiline = true)
        reply.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: android.text.Editable?) {
                draft.message = text?.toString().orEmpty()
            }
        })
        val name = label(editor, draft.image?.name ?: "No attachment", 13, palette.muted)
        action(editor, "Choose image") {
            pick("image/*") { uri ->
                val file = selectedFile(uri, IMAGE_TYPES, 12L * 1024 * 1024)
                if (file != null) { draft.image = file; name.text = file.name }
            }
        }
        action(editor, "Send reply", primary = true) {
            val submitted = draft.message
            val message = submitted.trim()
            val file = draft.image
            if (message.isBlank() && file == null) { reply.error = "Enter a message or attach an image"; return@action }
            val upload = file?.let { multipart("screenshot", it, mapOf("text" to message)) }
            update(editor, "POST", "${path}/messages", body = if (upload == null) json("text" to message) else null, upload = upload) {
                if (draft.clearIfMatches(submitted, file)) {
                    reply.text.clear()
                    name.text = "No attachment"
                }
                toast("Reply sent")
                refreshSection(conversation)
            }
        }
        val notes = section(actions, "Private staff notes")
        val note = field(notes, "Notes visible to administrators and owners", noteDraft.text, multiline = true)
        noteInput = note
        noteStatus = label(notes, "", 13, palette.muted)
        note.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: android.text.Editable?) {
                noteDraft.text = text?.toString().orEmpty()
            }
        })
        action(notes, "Save private notes") {
            if (note.text.length > 2000) { note.error = "Use at most 2,000 characters"; return@action }
            val change = noteDraft.submission() ?: run {
                toast(if (noteDraft.conflict) "Review the latest note first." else if (!noteDraft.protectedEditing)
                    "Protected note editing is unavailable." else "No changes to save.")
                return@action
            }
            val submitted = noteDraft.text
            perform(notes, task = {
                try {
                    StaffNoteSnapshot.read(api.call("PATCH", path, body = change).objectValue())
                        ?: error("Protected note update response missing version")
                } catch (error: ApiFailure) {
                    if (error.status == 409 && error.code == "TICKET_NOTE_CONFLICT") null else throw error
                }
            }) { saved ->
                if (saved == null) noteDraft.markConflict()
                else {
                    noteDraft.confirmSaved(saved, submitted)
                    toast("Notes saved")
                    refreshSection(conversation)
                }
                renderNoteState()
            }
        }
        action(notes, "Review latest note") {
            perform(notes, "Loading latest note.", mutation = false, task = {
                StaffNoteSnapshot.read(api.get(path))
            }) { latest ->
                if (latest == null) {
                    noteDraft.observe(null)
                    renderNoteState()
                    return@perform
                }
                confirm("Review latest staff note", latest.text.ifBlank { "The latest note is empty." }, "Keep my draft") {
                    noteDraft.acceptReviewed(latest)
                    renderNoteState()
                }
            }
        }
        if (role == Role.OWNER) {
            val danger = section(actions, "Owner actions")
            action(danger, "Delete ticket") {
                confirm("Delete ticket?", "Permanently remove this conversation.", "Delete") {
                    update(danger, "DELETE", path) { toast("Ticket deleted"); back() }
                }
            }
        }
    }
}

private fun ticketStatusPage(ticket: JSONObject) = Page("Ticket status", ticket.string("subject")) { body ->
    val panel = section(body, "Triage")
    val status = choice(panel, "Status", listOf("open", "in_progress", "resolved", "closed"), ticket.string("status"))
    val priority = choice(panel, "Priority", listOf("low", "medium", "high"), ticket.string("priority"))
    action(panel, "Save changes", primary = true) {
        val path = "/v1/tickets/${segment(ticket.string("id"))}"
        val change = JSONObject()
        if (status.selected() != ticket.string("status")) change.put("status", status.selected())
        if (priority.selected() != ticket.string("priority")) change.put("priority", priority.selected())
        if (change.length() == 0) toast("No changes to save.")
        else update(panel, "PATCH", path, change) { toast("Ticket updated"); back() }
    }
}

internal val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp")
internal data class UploadFile(val uri: Uri, val name: String, val type: String, val size: Long, val limit: Long)

internal fun MainActivity.selectedFile(uri: Uri, allowed: Set<String>, limit: Long): UploadFile? {
    val type = contentResolver.getType(uri).orEmpty()
    var name = "attachment"
    var size = -1L
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) {
            if (!it.isNull(0)) name = it.getString(0)
            if (!it.isNull(1)) size = it.getLong(1)
        }
    }
    if (type !in allowed) { toast("This file type is not supported."); return null }
    if (size > limit) { toast("Choose a file under ${limit / (1024 * 1024)} MB."); return null }
    return UploadFile(uri, name, type, size, limit)
}

internal fun MainActivity.multipart(field: String, file: UploadFile, fields: Map<String, String> = emptyMap()): RequestBody {
    val body = object : RequestBody() {
        override fun contentType() = file.type.toMediaType()
        override fun contentLength() = file.size
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            val stream = contentResolver.openInputStream(file.uri) ?: throw java.io.IOException("Attachment unavailable")
            stream.source().use { source ->
                var sent = 0L
                val buffer = okio.Buffer()
                while (true) {
                    val count = source.read(buffer, 8192)
                    if (count < 0) break
                    sent += count
                    if (sent > file.limit) throw java.io.IOException("Attachment exceeds the upload limit")
                    sink.write(buffer, count)
                }
            }
        }
    }
    return MultipartBody.Builder().setType(MultipartBody.FORM).apply {
        fields.forEach { (key, value) -> addFormDataPart(key, value) }
        addFormDataPart(field, file.name, body)
    }.build()
}

internal fun imagePage(title: String, path: String, query: Map<String, String> = emptyMap()) = Page(title, "") { body ->
    val panel = section(body)
    load(panel, {
        val bytes = api.call("GET", path, query, download = true).bytes
        decodePreview(2000) { bytes.inputStream() }
    }) { image ->
        panel.addView(ImageView(this).apply {
            adjustViewBounds = true
            contentDescription = title
            setImageBitmap(image)
        }, LinearLayout.LayoutParams(-1, -2))
    }
}

internal fun decodePreview(maxSize: Int, open: () -> java.io.InputStream?): android.graphics.Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unreadable image" }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSize) sample *= 2
    return open()?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        ?: throw IllegalArgumentException("Unreadable image")
}

internal fun MainActivity.shareFile(name: String, mime: String, bytes: ByteArray) {
    val folder = File(cacheDir, "exports").apply { mkdirs() }
    val file = File.createTempFile("aimagic-", "-${name}", folder)
    file.writeBytes(bytes)
    val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = android.content.ClipData.newUri(contentResolver, name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(intent, "Share ${name}"))
}
