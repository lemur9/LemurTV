package io.github.lemur9.lemurtv.player

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal data class Line(val ms: Long, val text: String, val lane: Int, val pixels: Float = 0f, val color: Int = -1)

internal const val COMMENT_TTL = 3 * 86_400_000L

internal fun commentDigest(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

// The header records the original fetch time. File mtime tracks recency for eviction only.
internal class CommentDisk(private val folder: File, private val limit: Long = 50L * 1024 * 1024) {
    fun read(key: String, now: Long = System.currentTimeMillis()): List<Line>? {
        val file = File(folder, key)
        if (!file.isFile) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val age = now - input.readLong()
                val count = input.readInt()
                if (age !in 0L..COMMENT_TTL || count !in 1..120000 || file.length() > limit)
                    throw IOException("Expired or invalid comment cache")
                List(count) {
                    val ms = input.readLong()
                    val color = input.readInt()
                    Line(ms, input.readUTF(), 0, color = color)
                }
            }.also { file.setLastModified(now) }
        } catch (_: IOException) {
            file.delete()
            null
        }
    }

    fun write(key: String, lines: List<Line>, now: Long = System.currentTimeMillis()) {
        if (lines.size !in 1..120000) return
        folder.mkdirs()
        val tmp = File(folder, "$key.tmp")
        try {
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeLong(now)
                out.writeInt(lines.size)
                lines.forEach { line ->
                    out.writeLong(line.ms)
                    out.writeInt(line.color)
                    out.writeUTF(line.text)
                }
            }
            if (tmp.length() > limit || !tmp.renameTo(File(folder, key))) return
            File(folder, key).setLastModified(now)
            val files = folder.listFiles() ?: return
            var size = files.sumOf { it.length() }
            for (file in files.sortedBy { it.lastModified() }) {
                if (size <= limit && now - file.lastModified() <= COMMENT_TTL) break
                val length = file.length()
                if (file.delete()) size -= length
            }
        } catch (_: IOException) {
            // A full or unavailable cache must not prevent rendering.
        } finally {
            tmp.delete()
        }
    }

    fun clear() = folder.listFiles()?.map { it.delete() }?.all { it } ?: !folder.exists()
}
