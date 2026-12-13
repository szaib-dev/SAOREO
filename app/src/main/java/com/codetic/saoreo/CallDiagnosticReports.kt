package com.codetic.saoreo

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors

internal data class SavedCallReport(val id: String, val startedAt: Long, val endedAt: Long?, val text: String)

/** Keep both the beginning and the latest measurements when a long call fills the budget. */
internal class CallDiagnosticTimeline(private val sampleLimit: Int = 90) {
    private val samples = mutableListOf<Pair<Long, String>>()
    private val events = mutableListOf<String>()
    fun sample(elapsed: Long, details: String) {
        if (samples.size >= sampleLimit) {
            val older = samples.take(sampleLimit / 2).filterIndexed { i, _ -> i % 2 == 0 }
            val newer = samples.drop(sampleLimit / 2)
            samples.clear(); samples.addAll(older); samples.addAll(newer)
        }
        samples += elapsed to details.take(1_800)
    }
    fun event(elapsed: Long, name: String, details: String) {
        require(name.matches(Regex("[A-Z0-9_]{1,48}")))
        if (events.size >= 160) events.removeAt(8)
        events += "${elapsed}ms $name ${details.take(300)}".trimEnd()
    }
    fun render(): String = "Network samples (older samples may be condensed):\n" +
        samples.joinToString("\n\n") { (time, text) -> "At ${time}ms\n$text" } +
        "\n\nCall events:\n" + events.joinToString("\n")
}

/** Local checkpoints only. No signaling/protocol changes, remote installation or upload required. */
internal class CallDiagnosticReports private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("saoreo_call_diagnostics", Context.MODE_PRIVATE)
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SAOREO-call-reports").apply { isDaemon = true }
    }
    private val mutable = MutableStateFlow(load())
    val reports = mutable.asStateFlow()

    private fun load(): List<SavedCallReport> = runCatching {
        val array = JSONArray(prefs.getString("reports", "[]"))
        (0 until array.length()).take(6).map { i -> array.getJSONObject(i).let {
            SavedCallReport(it.getString("id"), it.getLong("started"),
                it.optLong("ended").takeIf { value -> value > 0 }, it.getString("text"))
        } }
    }.getOrDefault(emptyList()).ifEmpty {
        prefs.getString("recent", null)?.takeIf { it.isNotBlank() }?.let {
            listOf(SavedCallReport("previous", 0, null, "Previous call (time unavailable)\n\n$it"))
        }.orEmpty()
    }

    @Synchronized fun save(report: SavedCallReport) {
        val next = (mutable.value.filterNot { it.id == report.id } + report)
            .sortedByDescending { it.startedAt }.take(6)
        mutable.value = next
        writer.execute {
            val json = JSONArray()
            next.forEach { item -> json.put(JSONObject().put("id", item.id).put("started", item.startedAt)
                .put("ended", item.endedAt ?: JSONObject.NULL).put("text", item.text)) }
            // Serial commits keep a finished report durable and prevent older checkpoints winning.
            prefs.edit().putString("reports", json.toString()).commit()
        }
    }

    /** Test-only durability barrier; never blocks the call or UI thread. */
    internal fun awaitSaved() { writer.submit {}.get(10, java.util.concurrent.TimeUnit.SECONDS) }

    companion object {
        @Volatile private var instance: CallDiagnosticReports? = null
        fun get(context: Context): CallDiagnosticReports = instance ?: synchronized(this) {
            instance ?: CallDiagnosticReports(context.applicationContext).also { instance = it }
        }
        internal fun reopenForTest(context: Context) = CallDiagnosticReports(context)
    }
}

internal class ActiveCallDiagnosticReport {
    private val id = UUID.randomUUID().toString()
    private val startedAt = System.currentTimeMillis()
    val timeline = CallDiagnosticTimeline()
    fun checkpoint(elapsed: Long, ended: Boolean = false): SavedCallReport {
        val end = if (ended) System.currentTimeMillis() else null
        val header = "SAOREO call diagnostic report\nReport: $id\n" +
            "App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) / ${BuildConfig.SOURCE_COMMIT}\n" +
            "Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.SDK_INT}\n" +
            "Started (UTC): ${Instant.ofEpochMilli(startedAt)}\n" +
            (end?.let { "Ended (UTC): ${Instant.ofEpochMilli(it)}\n" }
                ?: "Status: last in-call checkpoint; retained if the call or app stops unexpectedly\n") +
            "Elapsed: ${elapsed}ms\nLocal phone measurements only. No audio, video, chat content or credentials included.\n\n"
        return SavedCallReport(id, startedAt, end, header + timeline.render())
    }
}
