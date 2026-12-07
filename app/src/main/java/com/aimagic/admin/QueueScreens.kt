package com.aimagic.admin

import android.text.InputType
import org.json.JSONObject

private const val QUEUE = "/v1/queue"

internal fun queuePage() = Page("Legacy queue", "Worker jobs and known batch lookup") { body ->
    val card = section(body, "Queue counts", featured = true)
    val counts = column().also { card.addView(it) }
    load(counts, { api.get("${QUEUE}/status") }) { data ->
        label(counts, data.string("queue"), 14, palette.muted)
        val states = data.obj("counts")
        stats(counts, *listOf("waiting", "active", "delayed", "paused", "failed", "completed").map { readable(it) to states.opt(it) }.toTypedArray())
    }
    val controls = section(body, "Queue controls")
    action(controls, "Pause queue") {
        confirm("Pause the queue?", "Waiting jobs will stop starting until the queue is resumed.", "Pause") { update(controls, "POST", "${QUEUE}/pause") }
    }
    action(controls, "Resume queue") {
        confirm("Resume the queue?", "Workers can start processing waiting jobs.", "Resume") { update(controls, "POST", "${QUEUE}/resume") }
    }
    val retry = section(body, "Retry")
    val limit = field(retry, "Maximum failed jobs to retry", "20", InputType.TYPE_CLASS_NUMBER)
    action(retry, "Review bulk retry") {
        val value = limit.value().toIntOrNull()
        if (value == null || value !in 1..1000) { limit.error = "Enter 1–1,000"; return@action }
        confirm("Retry failed jobs?", "Retry up to ${value} failed jobs.", "Retry") {
            update(retry, "POST", "${QUEUE}/retry", query = mapOf("limit" to value.toString())) {
                toast("${it.objectValue().optInt("retried")} retried"); refresh()
            }
        }
    }
    val known = field(retry, "Known job ID")
    action(retry, "Retry job by ID") {
        if (known.value().isBlank()) { known.error = "Enter a job ID"; return@action }
        confirm("Retry this job?", known.value(), "Retry") { update(retry, "POST", "${QUEUE}/jobs/${segment(known.value())}/retry") }
    }
    val lookup = section(body, "Batch lookup")
    val batch = field(lookup, "Known batch ID")
    action(lookup, "Look up batch") {
        if (batch.value().isBlank()) batch.error = "Enter a batch ID"
        else open(batchPage(batch.value()))
    }
    val maintenance = section(body, "Queue maintenance")
    listOf("failed", "completed").forEach { state ->
        action(maintenance, "Remove ${state} jobs") {
            confirm("Remove ${state} jobs?", "This permanently removes retained ${state} jobs and any available results.", "Remove jobs") {
                update(maintenance, "DELETE", "${QUEUE}/${state}") {
                    toast("${it.objectValue().optInt("drained")} removed"); refresh()
                }
            }
        }
    }
}

private fun batchPage(id: String) = Page("Batch", id) { body ->
    load(body, { api.get("${QUEUE}/batch/${segment(id)}") }) { data ->
        val items = data.items("jobs")
        val state = section(body, "Batch status", featured = true)
        stats(state, "Total" to data.opt("total"), "Completed" to data.opt("completed"), "Failed" to data.opt("failed"),
            "Pending" to data.opt("pending"), "Expired results" to items.count { it.string("state") == "deleted" })
        if (items.isEmpty()) empty(body)
        items.forEach { item ->
            val job = item.string("job_id")
            val card = section(body, "Job ${item.optInt("prompt_index") + 1}")
            fields(card, item, listOf("job_id", "state", "error"))
            if (role == Role.OWNER && item.string("state") == "failed") action(card, "Retry job") {
                confirm("Retry this job?", job, "Retry") { update(card, "POST", "${QUEUE}/jobs/${segment(job)}/retry") }
            }
        }
    }
}
