package com.derek.capflix.data.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The list of downloads, kept in one small JSON file on the phone and
 * mirrored in a StateFlow the screens watch. Every change goes through
 * [update], one at a time.
 */
class DownloadStore(private val file: File, private val json: Json) {
    private val lock = Any()
    private val serializer = ListSerializer(DownloadRecord.serializer())
    private val _all = MutableStateFlow(load())
    val all: StateFlow<Map<String, DownloadRecord>> = _all.asStateFlow()

    private fun load(): Map<String, DownloadRecord> {
        val list = runCatching { if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyList() }
            .getOrDefault(emptyList())
        // The app was closed mid-download: that one goes back in the queue.
        return list.associate { r ->
            r.itemId to if (r.status == DownloadStatus.Downloading) r.copy(status = DownloadStatus.Queued) else r
        }
    }

    operator fun get(id: String): DownloadRecord? = _all.value[id]

    fun records(): List<DownloadRecord> = _all.value.values.sortedBy { it.addedAt }

    /** Change one record. Return null from [change] to remove it. */
    fun update(id: String, persist: Boolean = true, change: (DownloadRecord) -> DownloadRecord?): DownloadRecord? = synchronized(lock) {
        val cur = _all.value[id] ?: return null
        val next = change(cur)
        val map = _all.value.toMutableMap()
        if (next == null) map.remove(id) else map[id] = next
        _all.value = map
        if (persist) save(map)
        next
    }

    fun put(record: DownloadRecord) = synchronized(lock) {
        val map = _all.value.toMutableMap()
        map[record.itemId] = record
        _all.value = map
        save(map)
    }

    fun remove(id: String): DownloadRecord? = synchronized(lock) {
        val map = _all.value.toMutableMap()
        val gone = map.remove(id)
        _all.value = map
        save(map)
        gone
    }

    fun clear() = synchronized(lock) {
        _all.value = emptyMap()
        save(emptyMap())
    }

    /** Write the current list (used after quiet progress updates). */
    fun flush() = synchronized(lock) { save(_all.value) }

    private fun save(map: Map<String, DownloadRecord>) {
        // Write a new file and swap it in, so a crash never leaves half a list.
        val tmp = File(file.parentFile, file.name + ".tmp")
        runCatching {
            tmp.writeText(json.encodeToString(serializer, map.values.sortedBy { it.addedAt }))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}
