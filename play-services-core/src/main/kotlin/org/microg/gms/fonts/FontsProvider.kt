/*
 * SPDX-FileCopyrightText: 2020, microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.fonts

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.ParcelFileDescriptor.MODE_READ_ONLY
// RE changes start
import android.provider.BaseColumns
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
// RE changes end

class FontsProvider : ContentProvider() {

    // RE changes start
    private val idToFile = ConcurrentHashMap<Long, File>()
    private val keyLocks = ConcurrentHashMap<String, Any>()
    // RE changes end

    override fun onCreate(): Boolean {
        Log.d(TAG, "onCreate")
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        Log.d(TAG, "call $method $arg $extras")
        return null
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        // RE changes start
        val rawQuery = selectionArgs?.firstOrNull()?.trim()
        val requestVf = selectionArgs?.any { it.equals("VF", ignoreCase = true) } == true
        Log.d(
            TAG,
            "query: $uri projection=${projection?.toList()} selection=$selection args=${selectionArgs?.joinToString(prefix = "[", postfix = "]")}"
        )

        val cols = if (!projection.isNullOrEmpty()) projection else DEFAULT_COLUMNS
        val cursor = MatrixCursor(cols)

        val parsed = rawQuery?.let { parseFontQuery(it) }
        if (parsed == null) {
            Log.w(TAG, "query: empty or unparseable font query '$rawQuery', returning fallback")
            addFontRow(cursor, cols, FALLBACK_FILE_ID, 400, false, RESULT_CODE_OK)
            return cursor
        }

        val resolved = resolveAndCacheFont(parsed)
        if (resolved != null) {
            Log.i(
                TAG,
                "query: resolved '${parsed.family}' (w=${parsed.weight}, italic=${parsed.italic}, vf=$requestVf) -> id=${resolved.fileId} file=${resolved.file.name} (${resolved.file.length()} bytes)"
            )
            addFontRow(cursor, cols, resolved.fileId, resolved.weight, resolved.italic, RESULT_CODE_OK)
        } else {
            Log.w(
                TAG,
                "query: failed to resolve '${parsed.family}' (w=${parsed.weight}, italic=${parsed.italic}), returning fallback"
            )
            addFontRow(cursor, cols, FALLBACK_FILE_ID, parsed.weight, parsed.italic, RESULT_CODE_OK)
        }
        // RE changes end
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        Log.d(TAG, "insert: $uri, $values")
        return uri
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        Log.d(TAG, "update: $uri, $values, $selection, $selectionArgs")
        return 0
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        Log.d(TAG, "delete: $uri, $selection, $selectionArgs")
        return 0
    }

    override fun getType(uri: Uri): String {
        Log.d(TAG, "getType: $uri")
        return "font/ttf"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        Log.d(TAG, "openFile: $uri mode: $mode")
        // RE changes start
        val fileId = uri.lastPathSegment?.toLongOrNull()
        val file = resolveFileForId(fileId)
        if (!file.exists()) {
            throw FileNotFoundException("Font file not found for $uri")
        }
        // RE changes end
        return ParcelFileDescriptor.open(file, MODE_READ_ONLY)
    }

    // RE changes start
    private fun resolveFileForId(fileId: Long?): File {
        if (fileId != null && fileId != FALLBACK_FILE_ID) {
            idToFile[fileId]?.takeIf { it.exists() && it.length() > 0 }?.let { return it }
            val dir = getFontsDir()
            if (dir != null) {
                val prefix = "${fileId}_"
                dir.listFiles()?.firstOrNull { it.isFile && it.name.startsWith(prefix) && it.length() > 0 }?.let {
                    idToFile[fileId] = it
                    return it
                }
            }
        }
        return File(FALLBACK_SYSTEM_FONT)
    }

    private fun getFontsDir(): File? {
        val ctx = context ?: return null
        val dir = File(ctx.filesDir, "fonts")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun resolveAndCacheFont(spec: FontQuerySpec): ResolvedFont? {
        val dir = getFontsDir() ?: return null
        val normalizedFamily = spec.family.trim().replace(WHITESPACE_REGEX, " ")
        val cacheKey = "${normalizedFamily.lowercase(Locale.US)}|${spec.weight}|${if (spec.italic) 1 else 0}"
        val fileId = computeFileId(cacheKey)
        val safeName = normalizedFamily.replace(SAFE_NAME_REGEX, "_")
        val targetFile = File(dir, "${fileId}_${safeName}_${spec.weight}_${if (spec.italic) "i" else "n"}.ttf")

        if (targetFile.exists() && targetFile.length() > 100) {
            idToFile[fileId] = targetFile
            return ResolvedFont(fileId, targetFile, spec.weight, spec.italic)
        }

        val lock = synchronized(keyLocks) { keyLocks.getOrPut(cacheKey) { Any() } }
        synchronized(lock) {
            if (targetFile.exists() && targetFile.length() > 100) {
                idToFile[fileId] = targetFile
                return ResolvedFont(fileId, targetFile, spec.weight, spec.italic)
            }

            val candidate = fetchFontFaceFromGoogleFonts(normalizedFamily, spec.weight, spec.italic)
                ?: return null

            val bytes = downloadBytes(candidate.url) ?: return null
            if (!isValidFontData(bytes)) {
                Log.w(TAG, "Downloaded bytes for '$normalizedFamily' did not look like TTF/OTF (${bytes.size} bytes)")
                return null
            }

            val tmpFile = File(dir, "${targetFile.name}.tmp")
            return try {
                FileOutputStream(tmpFile).use { it.write(bytes) }
                if (!tmpFile.renameTo(targetFile)) {
                    FileOutputStream(targetFile).use { it.write(bytes) }
                    tmpFile.delete()
                }
                idToFile[fileId] = targetFile
                ResolvedFont(fileId, targetFile, candidate.weight, candidate.italic)
            } catch (e: Exception) {
                Log.w(TAG, "Failed writing cached font for '$normalizedFamily'", e)
                tmpFile.delete()
                null
            }
        }
    }

    private fun fetchFontFaceFromGoogleFonts(
        family: String,
        weight: Int,
        italic: Boolean
    ): FontFaceCandidate? {
        val encodedFamily = URLEncoder.encode(family, "UTF-8")
        val roundedWeight = ((weight + 50) / 100 * 100).coerceIn(100, 900)
        val cssUrls = LinkedHashSet<String>()

        if (italic) {
            cssUrls.add("$GOOGLE_FONTS_CSS2?family=$encodedFamily:ital,wght@1,$weight")
            if (roundedWeight != weight) {
                cssUrls.add("$GOOGLE_FONTS_CSS2?family=$encodedFamily:ital,wght@1,$roundedWeight")
            }
            if (roundedWeight == 400) {
                cssUrls.add("$GOOGLE_FONTS_CSS2?family=$encodedFamily:ital@1")
            }
            cssUrls.add("$GOOGLE_FONTS_CSS2?family=$encodedFamily:ital,wght@1,400")
        }
        if (weight != 400) {
            cssUrls.add("$GOOGLE_FONTS_CSS2?family=$encodedFamily:wght@$weight")
            if (roundedWeight != weight) {
                cssUrls.add("$GOOGLE_FONTS_CSS2?family=$encodedFamily:wght@$roundedWeight")
            }
            cssUrls.add("$GOOGLE_FONTS_CSS2?family=$encodedFamily:ital,wght@0,$roundedWeight")
        }
        cssUrls.add("$GOOGLE_FONTS_CSS2?family=$encodedFamily")

        for (cssUrl in cssUrls) {
            val cssBytes = downloadBytes(cssUrl) ?: continue
            val cssText = cssBytes.toString(Charsets.UTF_8)
            val best = parseBestFontFace(cssText, weight, italic)
            if (best != null) {
                return best
            }
        }
        return null
    }

    private fun parseBestFontFace(cssText: String, targetWeight: Int, targetItalic: Boolean): FontFaceCandidate? {
        val candidates = ArrayList<FontFaceCandidate>()
        val blockMatcher = FONT_FACE_BLOCK_PATTERN.matcher(cssText)
        while (blockMatcher.find()) {
            val block = blockMatcher.group(1) ?: continue
            val urlMatcher = FONT_URL_PATTERN.matcher(block)
            var matchedUrl: String? = null
            while (urlMatcher.find()) {
                val u = urlMatcher.group(1)?.trim()?.trim('\'', '"') ?: continue
                if (u.startsWith("https://") || u.startsWith("http://")) {
                    matchedUrl = u
                    if (u.endsWith(".ttf", ignoreCase = true) || u.endsWith(".otf", ignoreCase = true)) {
                        break
                    }
                }
            }
            if (matchedUrl == null) continue

            val weightMatcher = FONT_WEIGHT_PATTERN.matcher(block)
            val blockWeight = if (weightMatcher.find()) {
                weightMatcher.group(1)?.toIntOrNull() ?: 400
            } else {
                400
            }
            val styleMatcher = FONT_STYLE_PATTERN.matcher(block)
            val blockItalic = if (styleMatcher.find()) {
                val s = styleMatcher.group(1)?.lowercase(Locale.US) ?: "normal"
                s == "italic" || s == "oblique"
            } else {
                false
            }
            candidates.add(FontFaceCandidate(matchedUrl, blockWeight, blockItalic))
        }
        if (candidates.isEmpty()) return null
        return candidates.minByOrNull { c ->
            val italicPenalty = if (c.italic == targetItalic) 0 else 10000
            val formatPenalty = if (c.url.endsWith(".ttf", ignoreCase = true) || c.url.endsWith(".otf", ignoreCase = true)) 0 else 50000
            italicPenalty + formatPenalty + kotlin.math.abs(c.weight - targetWeight)
        }
    }

    private fun downloadBytes(urlString: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = HTTP_TIMEOUT_MS
                readTimeout = HTTP_TIMEOUT_MS
                instanceFollowRedirects = true
                // Use Android Dalvik UA so Google Fonts CSS2 returns direct .ttf URLs instead of woff2
                setRequestProperty("User-Agent", ANDROID_TTF_USER_AGENT)
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.d(TAG, "HTTP $code for $urlString")
                return null
            }
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_FONT_BYTES) {
                        Log.w(TAG, "Font download exceeded max size for $urlString")
                        return null
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        } catch (e: Exception) {
            Log.d(TAG, "Download failed for $urlString: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun isValidFontData(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        // TrueType: 00 01 00 00, OpenType CFF: 'OTTO', Apple TrueType: 'true', Collection: 'ttcf'
        return (b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) ||
            (b0 == 'O'.code && b1 == 'T'.code && b2 == 'T'.code && b3 == 'O'.code) ||
            (b0 == 't'.code && b1 == 'r'.code && b2 == 'u'.code && b3 == 'e'.code) ||
            (b0 == 't'.code && b1 == 't'.code && b2 == 'c'.code && b3 == 'f'.code)
    }

    private fun parseFontQuery(raw: String): FontQuerySpec? {
        if (raw.isBlank()) return null

        // Key-value Android downloadable font syntax: name=Google Sans&weight=400&italic=0.0&besteffort=false
        if (raw.contains("=")) {
            var family: String? = null
            var weight = 400
            var italic = false
            for (part in raw.split("&")) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq).trim().lowercase(Locale.US)
                val value = safeUrlDecode(part.substring(eq + 1).trim())
                when (key) {
                    "name" -> family = value
                    "weight" -> weight = value.toFloatOrNull()?.toInt()?.coerceIn(100, 1000) ?: 400
                    "italic" -> {
                        val f = value.toFloatOrNull()
                        italic = (f != null && f >= 0.5f) || value.equals("true", ignoreCase = true)
                    }
                }
            }
            if (!family.isNullOrBlank()) {
                return FontQuerySpec(family, weight, italic)
            }
        }

        // Legacy Google Fonts shorthand: "Family Name:700italic" or "Google Sans"
        val colon = raw.indexOf(':')
        val family = safeUrlDecode((if (colon >= 0) raw.substring(0, colon) else raw).trim())
        if (family.isBlank()) return null

        var weight = 400
        var italic = false
        if (colon >= 0 && colon + 1 < raw.length) {
            val spec = raw.substring(colon + 1).lowercase(Locale.US)
            if (spec.contains("italic") || spec.endsWith("i")) {
                italic = true
            }
            if (spec.contains("bold")) {
                weight = 700
            }
            val digits = WEIGHT_DIGITS_REGEX.find(spec)?.value?.toIntOrNull()
            if (digits != null && digits in 100..1000) {
                weight = digits
            }
        }
        return FontQuerySpec(family, weight, italic)
    }

    private fun safeUrlDecode(value: String): String {
        return try {
            URLDecoder.decode(value, "UTF-8")
        } catch (_: Exception) {
            value.replace('+', ' ')
        }
    }

    private fun computeFileId(cacheKey: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(cacheKey.toByteArray(Charsets.UTF_8))
        var hash = 0L
        for (i in 0 until 7) {
            hash = (hash shl 8) or (digest[i].toLong() and 0xFFL)
        }
        val positive = (hash and 0x1FFFFFFFFFFFFFL) + 10000L
        return if (positive == FALLBACK_FILE_ID) positive + 1L else positive
    }

    private fun addFontRow(
        cursor: MatrixCursor,
        cols: Array<out String>,
        fileId: Long,
        weight: Int,
        italic: Boolean,
        resultCode: Int
    ) {
        val row = Array<Any?>(cols.size) { idx ->
            when (cols[idx]) {
                BaseColumns._ID -> fileId
                "file_id" -> fileId
                "font_ttc_index" -> 0
                "font_variation_settings" -> null
                "font_weight" -> weight
                "font_italic" -> if (italic) 1 else 0
                "result_code" -> resultCode
                else -> null
            }
        }
        cursor.addRow(row)
    }

    private data class FontQuerySpec(val family: String, val weight: Int, val italic: Boolean)
    private data class FontFaceCandidate(val url: String, val weight: Int, val italic: Boolean)
    private data class ResolvedFont(val fileId: Long, val file: File, val weight: Int, val italic: Boolean)

    companion object {
        private const val TAG = "FontsProvider"
        private const val FALLBACK_FILE_ID = 1337L
        private const val FALLBACK_SYSTEM_FONT = "/system/fonts/Roboto-Regular.ttf"
        private const val GOOGLE_FONTS_CSS2 = "https://fonts.googleapis.com/css2"
        private const val ANDROID_TTF_USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 14)"
        private const val HTTP_TIMEOUT_MS = 15000
        private const val MAX_FONT_BYTES = 16 * 1024 * 1024
        private const val RESULT_CODE_OK = 0

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SAFE_NAME_REGEX = Regex("[^A-Za-z0-9._-]")
        private val WEIGHT_DIGITS_REGEX = Regex("\\d{3,4}")

        private val FONT_FACE_BLOCK_PATTERN = Pattern.compile("@font-face\\s*\\{([^}]*)\\}", Pattern.DOTALL)
        private val FONT_URL_PATTERN = Pattern.compile("url\\(([^)]+)\\)")
        private val FONT_WEIGHT_PATTERN = Pattern.compile("font-weight\\s*:\\s*(\\d+)")
        private val FONT_STYLE_PATTERN = Pattern.compile("font-style\\s*:\\s*([a-zA-Z]+)")

        private val DEFAULT_COLUMNS = arrayOf(
            BaseColumns._ID,
            "file_id",
            "font_ttc_index",
            "font_variation_settings",
            "font_weight",
            "font_italic",
            "result_code"
        )
        // RE changes end
    }
}
