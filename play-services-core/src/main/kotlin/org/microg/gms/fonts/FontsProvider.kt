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
import android.util.Log
import java.io.File
import java.io.FileNotFoundException

class FontsProvider : ContentProvider() {

    private val catalog: FontCatalog by lazy {
        FontCatalog(requireNotNull(context))
    }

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
        val rawQuery = selectionArgs?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.getQueryParameter("query")?.takeIf { it.isNotBlank() }
            ?: selection?.takeIf { it.isNotBlank() && '?' !in it && !it.startsWith("query", ignoreCase = true) }
        Log.d(TAG, "query: uri=$uri rawQuery=$rawQuery selectionArgs=${selectionArgs?.joinToString(prefix = "[", postfix = "]")}")

        val columns = projection?.takeIf { it.isNotEmpty() } ?: COLUMNS
        val cursor = MatrixCursor(columns)
        val resolved = rawQuery?.let { catalog.resolve(it) }
        if (resolved != null) {
            cursor.addRow(buildRow(columns, resolved.fileId, resolved.weight, resolved.italic, RESULT_CODE_OK))
        } else {
            cursor.addRow(buildRow(columns, FontCatalog.LEGACY_ROBOTO_FILE_ID, 400, 0, RESULT_CODE_OK))
        }
        return cursor
    }

    private fun buildRow(columns: Array<out String>, fileId: Long, weight: Int, italic: Int, resultCode: Int): Array<Any?> {
        return Array(columns.size) { index ->
            when (columns[index]) {
                "_id", "file_id" -> fileId
                "font_ttc_index" -> 0
                "font_variation_settings" -> null
                "font_weight" -> weight
                "font_italic" -> italic
                "result_code" -> resultCode
                else -> null
            }
        }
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
        val fileId = uri.lastPathSegment?.toLongOrNull()
        val file = fileId?.let { catalog.openCachedFile(it) }
            ?: File("/system/fonts/Roboto-Regular.ttf").takeIf { it.isFile }
            ?: throw FileNotFoundException("Font file not found for $uri")
        return ParcelFileDescriptor.open(file, MODE_READ_ONLY)
    }

    companion object {
        private const val TAG = "FontsProvider"
        private const val RESULT_CODE_OK = 0
        private val COLUMNS = arrayOf(
            "file_id",
            "font_ttc_index",
            "font_variation_settings",
            "font_weight",
            "font_italic",
            "result_code"
        )
    }
}
