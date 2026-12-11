package com.akasend.app.storage

import java.nio.charset.StandardCharsets

/**
 * Turns an untrusted, sender-provided file name into a safe single path segment.
 *
 * - Strips any directory components (both '/' and '\'), so "../../x" becomes "x".
 * - Removes control, bidi-override and reserved characters.
 * - Never returns "", "." or "..", and never starts with '.', so hidden files cannot be created.
 * - Bounds the UTF-8 length while keeping a short extension.
 */
object FileNames {
    const val MAX_BYTES = 120
    private val RESERVED = setOf('<', '>', ':', '"', '|', '?', '*', '/', '\\')
    private val BIDI = setOf('‪', '‫', '‬', '‭', '‮', '⁦', '⁧', '⁨', '⁩', '‎', '‏')

    fun sanitize(raw: String): String {
        var name = raw.substringAfterLast('/').substringAfterLast('\\')
        name = buildString {
            for (ch in name) {
                when {
                    ch.isISOControl() || ch in BIDI -> Unit
                    ch in RESERVED -> append('_')
                    else -> append(ch)
                }
            }
        }
        name = name.trim().trimStart('.').trimEnd('.', ' ')
        if (name.isEmpty()) name = "file"
        return limit(name)
    }

    private fun limit(name: String): String {
        if (utf8Len(name) <= MAX_BYTES) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0 && name.length - dot <= 12) name.substring(dot) else ""
        val base = if (ext.isEmpty()) name else name.substring(0, dot)
        return truncate(base, MAX_BYTES - utf8Len(ext)) + ext
    }

    private fun utf8Len(s: String) = s.toByteArray(StandardCharsets.UTF_8).size

    private fun truncate(s: String, maxBytes: Int): String {
        val sb = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val chars = Character.charCount(cp)
            val len = utf8Len(s.substring(i, i + chars))
            if (bytes + len > maxBytes) break
            sb.append(s, i, i + chars)
            bytes += len
            i += chars
        }
        return sb.toString().trimEnd().ifEmpty { "file" }
    }

    /** "photo.jpg" -> "photo (1).jpg", "photo (2).jpg", ... until [exists] is false. */
    fun unique(name: String, exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (n in 1..9999) {
            val candidate = "$base ($n)$ext"
            if (!exists(candidate)) return candidate
        }
        return "$base (${System.nanoTime()})$ext"
    }

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase().take(10)
}
