package cz.rpicore.app.service.events

import android.content.Context
import cz.rpicore.app.core.json.RpiJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class StoredEvent(
    val key: String, val type: String, val category: String, val important: Boolean,
    val title: String, val text: String, val module: String? = null, val tsMs: Long,
    val shown: Boolean, val reason: String? = null,
)

@Serializable
private data class StoreFile(val events: List<StoredEvent> = emptyList(), val lastEventId: Long? = null, val motionCount: Int? = null,
                             val lastFeedTs: String? = null, val lastHostname: String? = null, val outageSince: Long? = null)

/**
 * Historie událostí (posledních [MAX]) + stav pro resume/resync (NOTIFICATIONS §5.1).
 * Místo Room stačí malý JSON soubor v privátním úložišti (≤ 500 záznamů, zápis po dávkách).
 */
class EventStore(context: Context) {
    private val file = File(context.filesDir, "events.json")
    private var data: StoreFile = runCatching { RpiJson.decodeFromString(StoreFile.serializer(), file.readText()) }.getOrDefault(StoreFile())
    private val _events = MutableStateFlow(data.events)
    val events: StateFlow<List<StoredEvent>> = _events.asStateFlow()

    val lastEventId get() = data.lastEventId
    val motionCount get() = data.motionCount
    val lastFeedTs get() = data.lastFeedTs
    /** Začátek ohlášeného výpadku, který ještě trvá – přežije i ukončení appky systémem. */
    val outageSince get() = data.outageSince
    val keys: List<String> get() = data.events.map { it.key }

    @Synchronized
    fun add(e: RpiEvent, shown: Boolean, reason: String?) {
        val se = StoredEvent(e.key, e.type, e.category.id, e.important, e.title, e.text, e.module, e.tsMs, shown, reason)
        data = data.copy(events = (listOf(se) + data.events).take(MAX))
        _events.value = data.events
        save()
    }

    @Synchronized
    fun setCursor(lastEventId: Long? = data.lastEventId, motionCount: Int? = data.motionCount, lastFeedTs: String? = data.lastFeedTs) {
        if (lastEventId == data.lastEventId && motionCount == data.motionCount && lastFeedTs == data.lastFeedTs) return
        data = data.copy(lastEventId = lastEventId, motionCount = motionCount, lastFeedTs = lastFeedTs)
        save()
    }

    @Synchronized
    fun setOutage(since: Long?) {
        if (since == data.outageSince) return
        data = data.copy(outageSince = since)
        save()
    }

    @Synchronized
    fun clear() { data = data.copy(events = emptyList()); _events.value = emptyList(); save() }

    @Synchronized
    fun wipe() { data = StoreFile(); _events.value = emptyList(); file.delete() }

    private fun save() {
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(RpiJson.encodeToString(StoreFile.serializer(), data))
            tmp.renameTo(file)
        }
    }

    companion object { const val MAX = 500 }
}
