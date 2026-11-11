package com.oak404.redcast.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/**
 * Motion timelines kept on disk, so a clip is fetched and decoded for its motion once, not every
 * time it comes round again. One small file per clip and frame area (a level a byte, about a
 * kilobyte for a minute), the least recently used dropped beyond [keep] files.
 *
 * Files carry [MotionTimeline.READER_VERSION] in their name: a change to how motion is read
 * leaves the old ones unread, and they're cleared out as new ones are written.
 */
class TimelineStore(private val dir: File, private val keep: Int = KEEP) {

    fun read(key: String): MotionTimeline? {
        val file = fileFor(key)
        if (!file.isFile) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val bpm = input.readInt().takeIf { it > 0 }
                val count = input.readInt()
                if (count !in 1..MAX_STEPS) throw IOException("bad length")
                val bytes = ByteArray(count)
                input.readFully(bytes)
                MotionTimeline(FloatArray(count) { (bytes[it].toInt() and 0xFF) / 255f }, bpm)
            }.also { file.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            // Cut short or damaged: read the clip again.
            file.delete()
            null
        }
    }

    fun write(key: String, timeline: MotionTimeline) {
        try {
            dir.mkdirs()
            val part = File(dir, fileFor(key).name + ".part")
            DataOutputStream(part.outputStream().buffered()).use { out ->
                out.writeInt(timeline.bpm ?: 0)
                out.writeInt(timeline.levels.size)
                out.write(ByteArray(timeline.levels.size) { (timeline.levels[it].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte() })
            }
            if (!part.renameTo(fileFor(key))) part.delete()
            trim()
        } catch (_: IOException) {
            // No room, or no cache folder: the timeline is still in memory for now.
        }
    }

    private fun trim() {
        val files = dir.listFiles() ?: return
        val (current, stale) = files.partition { it.name.endsWith(SUFFIX) }
        stale.forEach { it.delete() }
        current.sortedByDescending { it.lastModified() }.drop(keep).forEach { it.delete() }
    }

    private fun fileFor(key: String) = File(dir, key.replace(Regex("[^A-Za-z0-9_-]"), "_") + SUFFIX)

    companion object {
        const val KEEP = 500
        /** Ten minutes of steps: far more than any clip, and a bound on what a bad file can ask for. */
        private const val MAX_STEPS = 12_000
        private const val SUFFIX = ".v${MotionTimeline.READER_VERSION}.tl"
    }
}
