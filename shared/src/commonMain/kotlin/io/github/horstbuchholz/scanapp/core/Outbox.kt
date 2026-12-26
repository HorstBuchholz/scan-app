package io.github.horstbuchholz.scanapp.core

import kotlinx.io.Sink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class OutboxItem(val name: String, val folder: String, val files: List<String>)

/**
 * Finished scans that are not on the server yet. A scan is written to disk first and leaves
 * the phone only after the server has confirmed the full size, so a failed upload loses nothing.
 */
internal class Outbox(root: Path) {
    private val fs = SystemFileSystem
    private val dir = Path(root, "outbox")
    private val work = Path(root, "work")

    init {
        fs.createDirectories(dir)
        clearWork()
    }

    private fun deleteTree(path: Path) {
        if (!fs.exists(path)) return
        if (fs.metadataOrNull(path)?.isDirectory == true) fs.list(path).forEach(::deleteTree)
        fs.delete(path, mustExist = false)
    }

    fun clearWork() {
        deleteTree(work)
        fs.createDirectories(work)
    }

    fun writePage(name: String, data: ByteArray): Path {
        val path = Path(work, name)
        fs.sink(path).buffered().use { it.write(data) }
        return path
    }

    fun read(path: Path): ByteArray = fs.source(path).buffered().use { it.readBytes(size(path)) }

    private fun kotlinx.io.Source.readBytes(size: Long): ByteArray {
        val out = ByteArray(size.toInt())
        var at = 0
        while (at < out.size) {
            val n = readAtMostTo(out, at, out.size)
            if (n < 0) throw ScanException("Zwischengespeicherte Seite ist unvollständig")
            at += n
        }
        return out
    }

    /** Create a new item. It becomes visible in the outbox only when [write] has finished. */
    fun add(name: String, folder: String, files: List<Pair<String, (Sink) -> Unit>>): OutboxItem {
        val building = Path(work, "item")
        deleteTree(building)
        fs.createDirectories(building)
        for ((fileName, write) in files) fs.sink(Path(building, fileName)).buffered().use(write)
        val item = OutboxItem(name, folder, files.map { it.first })
        fs.sink(Path(building, INDEX)).buffered().use { it.writeString(Json.encodeToString(OutboxItem.serializer(), item)) }
        fs.atomicMove(building, Path(dir, name))
        return item
    }

    fun items(): List<OutboxItem> = fs.list(dir).sortedBy { it.name }.mapNotNull { path ->
        val index = Path(path, INDEX)
        if (!fs.exists(index)) return@mapNotNull null
        Json.decodeFromString<OutboxItem>(fs.source(index).buffered().use { it.readString() })
    }

    fun file(item: OutboxItem, name: String) = Path(Path(dir, item.name), name)
    fun exists(path: Path) = fs.exists(path)
    fun size(path: Path): Long = fs.metadataOrNull(path)?.size ?: throw ScanException("Datei ${path.name} fehlt")
    fun source(path: Path) = fs.source(path).buffered()
    fun deleteFile(path: Path) = fs.delete(path, mustExist = false)
    fun remove(item: OutboxItem) = deleteTree(Path(dir, item.name))

    private companion object {
        const val INDEX = "item.json"
    }
}

private inline fun <T : AutoCloseable, R> T.use(block: (T) -> R): R {
    var failure: Throwable? = null
    try {
        return block(this)
    } catch (e: Throwable) {
        failure = e
        throw e
    } finally {
        if (failure == null) close() else try { close() } catch (_: Throwable) { }
    }
}
