/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.fonts

import android.content.Context
import android.net.Uri
import android.util.Log
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

internal data class FontQuerySpec(
    val family: String,
    val weight: Int = 400,
    val width: Float = 100f,
    val italic: Float = 0f,
    val bestEffort: Boolean = true
)

internal data class FontEntry(
    val family: String,
    val weight: Int,
    val width: Float,
    val italic: Float,
    val url: String
)

internal data class ResolvedFont(
    val fileId: Long,
    val file: File,
    val weight: Int,
    val italic: Int
)

internal class FontCatalog(context: Context) {
    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.filesDir, "fonts_cache").apply { mkdirs() }
    private val directoryFile = File(appContext.cacheDir, "fonts_directory.xml")
    private val directoryLock = Any()
    private val downloadLocks = ConcurrentHashMap<String, Any>()
    private val knownSystemFiles = ConcurrentHashMap<Long, File>()

    @Volatile
    private var cachedIndex: Map<String, List<FontEntry>>? = null

    @Volatile
    private var cachedIndexTimestamp: Long = 0L

    fun resolve(rawQuery: String): ResolvedFont? {
        val specs = parseQueries(rawQuery)
        if (specs.isEmpty()) return null

        for (spec in specs) {
            if (isGoogleProprietarySans(spec.family)) {
                findSystemGoogleSans(spec)?.let { file ->
                    return registerSystemFont(file, spec.weight, spec.italic)
                }
            }

            val index = getOrLoadDirectory()
            if (index.isNotEmpty()) {
                val targetFamilies = resolveCandidateFamilies(spec.family, spec.bestEffort)
                for (candidate in targetFamilies) {
                    val entries = index[candidate.lowercase()] ?: continue
                    val best = selectBestEntry(entries, spec) ?: continue
                    val downloaded = downloadFontIfNeeded(best.url)
                    if (downloaded != null) {
                        val fileId = stableIdForKey(best.url)
                        return ResolvedFont(
                            fileId = fileId,
                            file = downloaded,
                            weight = best.weight,
                            italic = if (best.italic >= 0.5f) 1 else 0
                        )
                    }
                }
            }
        }

        val primary = specs.first()
        val fallback = findSystemRoboto(primary.weight, primary.italic) ?: return null
        return registerSystemFont(fallback, primary.weight, primary.italic)
    }

    fun openCachedFile(fileId: Long): File? {
        if (fileId == LEGACY_ROBOTO_FILE_ID) {
            return File("/system/fonts/Roboto-Regular.ttf").takeIf { it.isFile }
        }
        val cached = File(cacheDir, "$fileId.ttf")
        if (cached.isFile && cached.length() > 0L) {
            cached.setLastModified(System.currentTimeMillis())
            return cached
        }
        knownSystemFiles[fileId]?.takeIf { it.isFile }?.let { return it }
        scanSystemFonts { file ->
            val id = stableIdForKey(file.absolutePath)
            knownSystemFiles[id] = file
            if (id == fileId) return file
        }
        return null
    }

    private fun registerSystemFont(file: File, weight: Int, italic: Float): ResolvedFont {
        val id = stableIdForKey(file.absolutePath)
        knownSystemFiles[id] = file
        return ResolvedFont(
            fileId = id,
            file = file,
            weight = weight,
            italic = if (italic >= 0.5f) 1 else 0
        )
    }

    private fun resolveCandidateFamilies(family: String, bestEffort: Boolean): List<String> {
        val candidates = linkedSetOf(family)
        if (isGoogleProprietarySans(family)) {
            candidates.add("Plus Jakarta Sans")
            candidates.add("DM Sans")
        } else if (bestEffort) {
            for (suffix in listOf(" Display", " Text", " Mono")) {
                if (family.endsWith(suffix, ignoreCase = true)) {
                    candidates.add(family.dropLast(suffix.length).trim())
                }
            }
        }
        return candidates.toList()
    }

    private fun isGoogleProprietarySans(family: String): Boolean {
        val lower = family.trim().lowercase()
        return lower == "google sans" ||
            lower == "google sans text" ||
            lower == "google sans display" ||
            lower == "product sans"
    }

    private fun selectBestEntry(entries: List<FontEntry>, spec: FontQuerySpec): FontEntry? {
        return entries.minByOrNull { entry ->
            val italicPenalty = abs(entry.italic - spec.italic) * 1000f
            val weightPenalty = abs(entry.weight - spec.weight).toFloat()
            val widthPenalty = abs(entry.width - spec.width) * 10f
            italicPenalty + weightPenalty + widthPenalty
        }
    }

    private fun getOrLoadDirectory(): Map<String, List<FontEntry>> {
        val now = System.currentTimeMillis()
        val current = cachedIndex
        if (current != null && now - cachedIndexTimestamp < DIRECTORY_TTL_MS) {
            return current
        }

        synchronized(directoryLock) {
            val recheck = cachedIndex
            val recheckNow = System.currentTimeMillis()
            if (recheck != null && recheckNow - cachedIndexTimestamp < DIRECTORY_TTL_MS) {
                return recheck
            }

            if (!directoryFile.isFile || recheckNow - directoryFile.lastModified() >= DIRECTORY_TTL_MS) {
                fetchDirectoryXml()
            }

            if (!directoryFile.isFile) return recheck ?: emptyMap()

            val parsed = parseDirectoryXml(directoryFile)
            if (parsed.isNotEmpty()) {
                cachedIndex = parsed
                cachedIndexTimestamp = System.currentTimeMillis()
                return parsed
            }
            return recheck ?: emptyMap()
        }
    }

    private fun fetchDirectoryXml() {
        val temp = File(directoryFile.parentFile, "fonts_directory.xml.tmp")
        try {
            val conn = (URL(DIRECTORY_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
            }
            try {
                if (conn.responseCode !in 200..299) {
                    Log.w(TAG, "Font directory request failed: HTTP ${conn.responseCode}")
                    return
                }
                conn.inputStream.use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output)
                    }
                }
                if (temp.length() > 0L) {
                    temp.renameTo(directoryFile)
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to refresh Google Fonts directory", e)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun parseDirectoryXml(file: File): Map<String, List<FontEntry>> {
        val map = HashMap<String, MutableList<FontEntry>>()
        try {
            FileInputStream(file).use { input ->
                val parser = Xml.newPullParser().apply {
                    setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                    setInput(input, "UTF-8")
                }
                var currentFamily: String? = null
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> when (parser.name) {
                            "family" -> currentFamily = parser.getAttributeValue(null, "name")?.trim()
                            "font" -> {
                                val family = currentFamily
                                val rawUrl = parser.getAttributeValue(null, "url")?.trim()
                                if (!family.isNullOrEmpty() && !rawUrl.isNullOrEmpty()) {
                                    val normalizedUrl = if (rawUrl.startsWith("//")) "https:$rawUrl" else rawUrl
                                    val weight = parser.getAttributeValue(null, "weight")?.toIntOrNull() ?: 400
                                    val width = parser.getAttributeValue(null, "width")?.toFloatOrNull() ?: 100f
                                    val italic = parser.getAttributeValue(null, "italic")?.toFloatOrNull() ?: 0f
                                    map.getOrPut(family.lowercase()) { mutableListOf() }
                                        .add(FontEntry(family, weight, width, italic, normalizedUrl))
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> if (parser.name == "family") currentFamily = null
                    }
                    event = parser.next()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse Google Fonts directory XML", e)
        }
        return map
    }

    private fun downloadFontIfNeeded(url: String): File? {
        val fileId = stableIdForKey(url)
        val target = File(cacheDir, "$fileId.ttf")
        if (target.isFile && target.length() > 0L) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }

        val lock = downloadLocks.computeIfAbsent(url) { Any() }
        synchronized(lock) {
            if (target.isFile && target.length() > 0L) {
                target.setLastModified(System.currentTimeMillis())
                return target
            }
            val temp = File(cacheDir, "$fileId.tmp")
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    requestMethod = "GET"
                }
                try {
                    if (conn.responseCode !in 200..299) {
                        Log.w(TAG, "Font download failed HTTP ${conn.responseCode}: $url")
                        return null
                    }
                    conn.inputStream.use { input ->
                        FileOutputStream(temp).use { output ->
                            input.copyTo(output)
                        }
                    }
                } finally {
                    conn.disconnect()
                }
                if (temp.length() > 0L && temp.renameTo(target)) {
                    trimCacheIfNeeded()
                    return target
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to download font: $url", e)
            } finally {
                if (temp.exists()) temp.delete()
            }
            return null
        }
    }

    private fun trimCacheIfNeeded() {
        val files = cacheDir.listFiles()?.filter { it.isFile && it.name.endsWith(".ttf") } ?: return
        var totalSize = files.sumOf { it.length() }
        if (files.size <= MAX_CACHED_FILES && totalSize <= MAX_CACHE_BYTES) return

        val sortedOldestFirst = files.sortedBy { it.lastModified() }
        var remaining = files.size
        for (file in sortedOldestFirst) {
            if (remaining <= MAX_CACHED_FILES && totalSize <= MAX_CACHE_BYTES) break
            val size = file.length()
            if (file.delete()) {
                remaining--
                totalSize -= size
            }
        }
    }

    private fun findSystemGoogleSans(spec: FontQuerySpec): File? {
        val candidates = mutableListOf<File>()
        scanSystemFonts { file ->
            val lower = file.name.lowercase()
            if (lower.startsWith("googlesans") || lower.startsWith("productsans")) {
                candidates.add(file)
            }
        }
        if (candidates.isEmpty()) return null
        val wantItalic = spec.italic >= 0.5f
        val wantBold = spec.weight >= 600
        val wantMedium = spec.weight in 450..599
        return candidates.minByOrNull { file ->
            val lower = file.name.lowercase()
            val isItalic = "italic" in lower
            val isBold = "bold" in lower
            val isMedium = "medium" in lower
            var score = 0
            if (isItalic != wantItalic) score += 100
            if (wantBold && !isBold) score += 20
            if (wantMedium && !isMedium) score += 10
            if (!wantBold && !wantMedium && (isBold || isMedium)) score += 10
            score
        }
    }

    private fun findSystemRoboto(weight: Int, italic: Float): File? {
        val wantItalic = italic >= 0.5f
        val candidates = when {
            weight >= 600 && wantItalic -> listOf("Roboto-BoldItalic.ttf", "Roboto-Bold.ttf", "Roboto-Regular.ttf")
            weight >= 600 -> listOf("Roboto-Bold.ttf", "Roboto-Medium.ttf", "Roboto-Regular.ttf")
            weight in 450..599 && wantItalic -> listOf("Roboto-MediumItalic.ttf", "Roboto-Italic.ttf", "Roboto-Regular.ttf")
            weight in 450..599 -> listOf("Roboto-Medium.ttf", "Roboto-Regular.ttf")
            wantItalic -> listOf("Roboto-Italic.ttf", "Roboto-Regular.ttf")
            else -> listOf("Roboto-Regular.ttf")
        }
        for (name in candidates) {
            for (dir in SYSTEM_FONT_DIRS) {
                val file = File(dir, name)
                if (file.isFile) return file
            }
        }
        return null
    }

    private inline fun scanSystemFonts(onFile: (File) -> Unit) {
        for (dir in SYSTEM_FONT_DIRS) {
            dir.listFiles()?.forEach { file ->
                if (file.isFile) onFile(file)
            }
        }
    }

    private fun stableIdForKey(key: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val raw = ByteBuffer.wrap(digest, 0, 8).long and Long.MAX_VALUE
        return if (raw == 0L || raw == LEGACY_ROBOTO_FILE_ID) raw + 2L else raw
    }

    companion object {
        private const val TAG = "FontsProvider"
        private const val DIRECTORY_URL = "https://fonts.gstatic.com/s/a/directory.xml"
        private const val DIRECTORY_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val MAX_CACHED_FILES = 64
        private const val MAX_CACHE_BYTES = 64L * 1024 * 1024
        internal const val LEGACY_ROBOTO_FILE_ID = 1337L

        private val SYSTEM_FONT_DIRS = listOf(
            File("/product/fonts"),
            File("/system/system_ext/fonts"),
            File("/system/fonts")
        )

        internal fun parseQueries(rawQuery: String): List<FontQuerySpec> {
            val trimmed = rawQuery.trim()
            if (trimmed.isEmpty()) return emptyList()

            if ("name=" in trimmed) {
                val params = HashMap<String, String>()
                for (pair in trimmed.split('&')) {
                    val idx = pair.indexOf('=')
                    if (idx <= 0) continue
                    val key = Uri.decode(pair.substring(0, idx)).trim().lowercase()
                    val value = Uri.decode(pair.substring(idx + 1)).trim()
                    params[key] = value
                }
                val family = params["name"]?.takeIf { it.isNotEmpty() } ?: return emptyList()
                val weight = params["weight"]?.toIntOrNull()?.coerceIn(1, 1000) ?: 400
                val width = params["width"]?.toFloatOrNull()?.coerceAtLeast(1f) ?: 100f
                val italic = params["italic"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f
                val bestEffort = params["besteffort"]?.toBooleanStrictOrNull() ?: true
                return listOf(FontQuerySpec(family, weight, width, italic, bestEffort))
            }

            // Shorthand format used by FontsContract / Google apps: "Google Sans:500" or "Caveat:400,700i"
            var currentFamily: String? = null
            return trimmed.split(',').mapNotNull { part ->
                val segment = part.trim()
                if (segment.isEmpty()) return@mapNotNull null
                val colonIdx = segment.indexOf(':')
                val family: String
                val modifier: String
                if (colonIdx >= 0) {
                    family = segment.substring(0, colonIdx).trim()
                    if (family.isEmpty()) return@mapNotNull null
                    currentFamily = family
                    modifier = segment.substring(colonIdx + 1).trim().lowercase()
                } else {
                    val activeFamily = currentFamily
                    if (activeFamily != null && isModifierToken(segment)) {
                        family = activeFamily
                        modifier = segment.lowercase()
                    } else {
                        family = segment
                        currentFamily = family
                        modifier = ""
                    }
                }
                if (modifier.isEmpty()) {
                    FontQuerySpec(family = family)
                } else {
                    var weight = 400
                    var italic = 0f
                    if ("italic" in modifier || modifier.endsWith("i")) {
                        italic = 1f
                    }
                    when {
                        "bold" in modifier || modifier == "b" || modifier == "bi" -> weight = 700
                        "medium" in modifier -> weight = 500
                        "semibold" in modifier -> weight = 600
                        "light" in modifier -> weight = 300
                        else -> {
                            val digits = modifier.filter { it.isDigit() }
                            digits.toIntOrNull()?.takeIf { it in 1..1000 }?.let { weight = it }
                        }
                    }
                    FontQuerySpec(family = family, weight = weight, italic = italic)
                }
            }
        }

        private fun isModifierToken(token: String): Boolean {
            val lower = token.lowercase()
            return lower in setOf("r", "regular", "i", "italic", "b", "bold", "bi", "bolditalic", "medium", "semibold", "light") ||
                lower.removeSuffix("i").toIntOrNull()?.let { it in 1..1000 } == true
        }
    }
}
