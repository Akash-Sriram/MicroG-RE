// RE specific changes
/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.mdisync

import android.accounts.AccountManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import org.microg.gms.people.DatabaseHelper
import org.microg.gms.people.PeopleManager
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

private const val TAG = "MdiProfileGenerator"

object MdiProfileGenerator {

    // Google Material Avatar 20 Colors
    private val GOOGLE_PALETTE = listOf(
        "C2185B", "D81B60", "8E24AA", "5E35B1", "3949AB",
        "1E88E5", "039BE5", "00ACC1", "00897B", "43A047",
        "7CB342", "C0CA33", "FDD835", "FFB300", "FB8C00",
        "F4511E", "6D4C41", "757575", "546E7A", "E53935"
    )

    private fun getDatadownloadFiles(accountName: String): List<String> {
        val baseId = 1780000000000L + (abs(accountName.hashCode().toLong()) % 900000000L)
        return (0..5).map { "datadownloadfile_${baseId + it}" }
    }

    private data class AccountProfile(
        val gaiaId: String,
        val displayName: String,
        val givenName: String,
        val familyName: String,
        val avatarUrl: String,
        val hexColor: String
    )

    private fun getPaletteColor(accountName: String): String {
        val hash = abs(accountName.hashCode())
        return GOOGLE_PALETTE[hash % GOOGLE_PALETTE.size]
    }

    private fun resolveAccountProfile(context: Context, accountName: String): AccountProfile {
        var gaiaId: String? = null
        var displayName: String? = null
        var givenName: String? = null
        var familyName: String? = null
        var avatarUrl: String? = null

        // 1. Query pluscontacts.db for real Google account metadata
        try {
            val dbHelper = DatabaseHelper(context)
            val cursor = dbHelper.getOwner(accountName)
            if (cursor != null) {
                if (cursor.moveToNext()) {
                    val idxGaia = cursor.getColumnIndex("gaia_id")
                    if (idxGaia >= 0 && !cursor.isNull(idxGaia)) gaiaId = cursor.getString(idxGaia)
                    val idxName = cursor.getColumnIndex("display_name")
                    if (idxName >= 0 && !cursor.isNull(idxName)) displayName = cursor.getString(idxName)
                    val idxGiven = cursor.getColumnIndex("given_name")
                    if (idxGiven >= 0 && !cursor.isNull(idxGiven)) givenName = cursor.getString(idxGiven)
                    val idxFamily = cursor.getColumnIndex("family_name")
                    if (idxFamily >= 0 && !cursor.isNull(idxFamily)) familyName = cursor.getString(idxFamily)
                    val idxAvatar = cursor.getColumnIndex("avatar")
                    if (idxAvatar >= 0 && !cursor.isNull(idxAvatar)) avatarUrl = cursor.getString(idxAvatar)
                }
                cursor.close()
            }
            dbHelper.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error querying DatabaseHelper for $accountName", e)
        }

        // 2. Query AccountManager userData fallbacks
        if (gaiaId.isNullOrEmpty()) {
            try {
                val am = AccountManager.get(context)
                val acc = am.accounts.firstOrNull { it.name.equals(accountName, ignoreCase = true) }
                if (acc != null) {
                    gaiaId = am.getUserData(acc, "GoogleUserId") ?: am.getUserData(acc, "accountId")
                }
            } catch (_: Exception) {}
        }
        if (gaiaId.isNullOrEmpty()) {
            val hash = abs(accountName.hashCode().toLong())
            gaiaId = "10" + String.format(java.util.Locale.US, "%018d", hash)
        }

        if (displayName.isNullOrEmpty()) {
            val localPart = accountName.substringBefore('@').replace('.', ' ')
            displayName = localPart.split(" ").filter { it.isNotEmpty() }
                .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        }
        if (givenName.isNullOrEmpty()) {
            givenName = displayName.substringBefore(' ')
        }
        if (familyName.isNullOrEmpty()) {
            familyName = displayName.substringAfter(' ', "")
        }
        val hexColor = getPaletteColor(accountName)
        if (avatarUrl.isNullOrEmpty()) {
            avatarUrl = "https://lh3.googleusercontent.com/a/default-user=mo"
        }

        return AccountProfile(gaiaId, displayName, givenName, familyName, avatarUrl, hexColor)
    }

    private fun renderMonogramBitmap(initial: String, hexColor: String): ByteArray {
        val size = 120
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        paint.color = Color.parseColor("#$hexColor")
        paint.style = Paint.Style.FILL
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)

        paint.color = Color.WHITE
        paint.textSize = size * 0.52f
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        paint.textAlign = Paint.Align.CENTER

        val metrics = paint.fontMetrics
        val baseline = (size / 2f) - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(initial.uppercase(), size / 2f, baseline, paint)

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    fun generateProfileInfo(context: Context, accountName: String): ByteArray {
        val profile = resolveAccountProfile(context, accountName)
        val raw = buildDynamicProfileInfo(accountName, profile)
        val pkg = context.packageName

        // Write downloaded or dynamically rendered avatar files so MobStore can serve them
        writeAvatarFiles(context, pkg, accountName, profile)

        // Cache profile_info.pb to all potential paths
        try {
            val accountTargets = listOf(
                accountName,
                "app.revanced:$accountName",
                "com.google:$accountName",
                "0"
            ).filter { it.isNotEmpty() }.distinct()
            for (acc in accountTargets) {
                val paths = listOf(
                    File(context.filesDir, "mobstore/$pkg/managed/mdisync/$acc/profilesync/public/profile_info.pb"),
                    File(context.filesDir, "managed/mdisync/$acc/profilesync/public/profile_info.pb"),
                    File(context.filesDir, "mobstore/com.google.android.gms/managed/mdisync/$acc/profilesync/public/profile_info.pb"),
                    File(context.filesDir, "mobstore/0/managed/mdisync/$acc/profilesync/public/profile_info.pb")
                )
                for (f in paths) {
                    f.parentFile?.mkdirs()
                    f.writeBytes(raw)
                    val lockFile = File(f.parentFile, "${f.name}.lock")
                    if (!lockFile.exists()) {
                        lockFile.createNewFile()
                    }
                }
            }
            Log.d(TAG, "generateProfileInfo: successfully generated and cached profile_info.pb for $accountName (${raw.size} bytes, gaia=${profile.gaiaId})")
        } catch (e: Exception) {
            Log.w(TAG, "generateProfileInfo: failed to cache profile_info.pb", e)
        }

        return raw
    }

    private fun writeAvatarFiles(context: Context, pkg: String, accountName: String, profile: AccountProfile) {
        try {
            val cachedAvatar = if (accountName.isNotEmpty()) {
                PeopleManager.getOwnerAvatarFile(context, accountName, false)
            } else null

            val avatarBytes = if (cachedAvatar != null && cachedAvatar.exists() && cachedAvatar.length() > 0) {
                cachedAvatar.readBytes()
            } else {
                val initial = (profile.displayName.takeIf { it.isNotEmpty() } ?: accountName).trim().firstOrNull()?.toString() ?: "A"
                renderMonogramBitmap(initial, profile.hexColor)
            }

            val dirCandidates = listOf(
                File(context.filesDir, "mdisync/shared/datadownload/public"),
                File(context.filesDir, "files/mdisync/shared/datadownload/public"),
                File(context.filesDir, "mobstore/$pkg/files/mdisync/shared/datadownload/public"),
                File(context.filesDir, "mobstore/com.google.android.gms/files/mdisync/shared/datadownload/public"),
                File(context.filesDir, "mobstore/$pkg/mdisync/shared/datadownload/public"),
                File(context.filesDir, "mobstore/com.google.android.gms/mdisync/shared/datadownload/public")
            )

            val files = getDatadownloadFiles(accountName)
            for (dir in dirCandidates) {
                dir.mkdirs()
                for (fileName in files) {
                    val file = File(dir, fileName)
                    if (!file.exists() || file.length() == 0L) {
                        file.writeBytes(avatarBytes)
                    }
                }
            }
            Log.d(TAG, "writeAvatarFiles: successfully initialized avatar datadownload files (${avatarBytes.size} bytes)")
        } catch (e: Exception) {
            Log.w(TAG, "writeAvatarFiles: failed to write avatar files", e)
        }
    }

    private fun buildDynamicProfileInfo(accountName: String, profile: AccountProfile): ByteArray {
        val gaiaId = profile.gaiaId
        val name = profile.displayName
        val first = profile.givenName
        val last = profile.familyName
        val email = accountName
        val avatarUrl = profile.avatarUrl
        val hexColor = profile.hexColor

        // Name Proto (Field 3)
        val mName = ProtoWriter().apply {
            writeInt32(3, 1)
            writeString(9, gaiaId)
            writeInt32(12, 1)
            writeInt32(15, 1)
            writeInt32(1, 1)
            writeInt32(2, 0)
        }
        val pName = ProtoWriter().apply {
            writeMessage(1, mName)
            writeString(2, name)
            writeString(4, first)
            writeString(5, last)
            writeString(16, name)
            writeString(13, if (last.isNotEmpty()) "$last, $first" else name)
        }

        // Photo Proto (Field 4)
        val mPhoto = ProtoWriter().apply {
            writeInt32(3, 1)
            writeString(9, gaiaId)
            writeInt32(15, 1)
            writeInt32(1, 1)
            writeInt32(2, 0)
        }
        val pPhoto = ProtoWriter().apply {
            writeMessage(1, mPhoto)
            writeString(2, avatarUrl)
            writeInt32(3, 1)
            writeInt32(7, 1)
            writeString(8, hexColor)
        }

        // Email Proto (Field 10)
        val mEmail = ProtoWriter().apply {
            writeInt32(3, 1)
            writeString(9, gaiaId)
            writeInt32(12, 1)
            writeInt32(15, 1)
            writeInt32(2, 0)
        }
        val pEmail = ProtoWriter().apply {
            writeMessage(1, mEmail)
            writeString(2, email)
            writeInt32(9, 1)
            val emailSub = ProtoWriter().apply { writeInt32(1, 1) }
            writeMessage(10, emailSub)
        }

        // Person Data
        val person = ProtoWriter().apply {
            writeString(1, gaiaId)
            val meta2 = ProtoWriter().apply {
                writeInt64(16, System.currentTimeMillis())
                val meta2Sub = ProtoWriter().apply {
                    val meta2SubInner = ProtoWriter().apply {
                        writeString(2, gaiaId)
                        writeInt64(4, System.currentTimeMillis() * 1000)
                        writeInt32(6, 1)
                    }
                    writeMessage(3, meta2SubInner)
                    writeString(2, "me")
                }
                writeMessage(22, meta2Sub)
                writeInt32(25, 1)
                writeString(4, gaiaId)
                writeInt32(5, 0)
                writeInt32(12, 0)
                writeInt32(13, 1)
                writeInt32(13, 6)
            }
            writeMessage(2, meta2)
            writeMessage(3, pName)
            writeMessage(4, pPhoto)
            writeMessage(10, pEmail)
        }

        val pContainer = ProtoWriter().apply {
            writeMessage(3, person)
            writeBytes(5, byteArrayOf())
            writeString(1, "me")
            writeInt32(2, 1)
        }

        val rootF1 = ProtoWriter().apply {
            writeMessage(1, pContainer)
        }

        val root = ProtoWriter().apply {
            writeMessage(1, rootF1)

            // Field 2: URIs
            val f2 = ProtoWriter().apply {
                val files = getDatadownloadFiles(accountName)
                files.forEachIndexed { idx, fname ->
                    writeString(idx + 1, "android://com.google.android.gms/files/mdisync/shared/datadownload/public/$fname")
                }
            }
            writeMessage(2, f2)

            // Field 3: Timestamp
            val f3 = ProtoWriter().apply {
                val nowSec = (System.currentTimeMillis() / 1000).toInt()
                writeInt32(1, nowSec)
                writeInt32(2, 0)
            }
            writeMessage(3, f3)
        }

        return root.toByteArray()
    }

    private class ProtoWriter {
        private val stream = ByteArrayOutputStream()

        fun writeVarint(value: Long) {
            var v = value
            while (v and 0x7FL.inv() != 0L) {
                stream.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            stream.write((v and 0x7F).toInt())
        }

        fun writeTag(fieldNumber: Int, wireType: Int) {
            writeVarint(((fieldNumber shl 3) or wireType).toLong())
        }

        fun writeInt32(fieldNumber: Int, value: Int) {
            writeTag(fieldNumber, 0)
            writeVarint(value.toLong())
        }

        fun writeInt64(fieldNumber: Int, value: Long) {
            writeTag(fieldNumber, 0)
            writeVarint(value)
        }

        fun writeString(fieldNumber: Int, value: String?) {
            if (value.isNullOrEmpty()) return
            val bytes = value.toByteArray(Charsets.UTF_8)
            writeTag(fieldNumber, 2)
            writeVarint(bytes.size.toLong())
            stream.write(bytes)
        }

        fun writeBytes(fieldNumber: Int, bytes: ByteArray?) {
            if (bytes == null || bytes.isEmpty()) return
            writeTag(fieldNumber, 2)
            writeVarint(bytes.size.toLong())
            stream.write(bytes)
        }

        fun writeMessage(fieldNumber: Int, writer: ProtoWriter) {
            writeBytes(fieldNumber, writer.toByteArray())
        }

        fun toByteArray(): ByteArray = stream.toByteArray()
    }
}
