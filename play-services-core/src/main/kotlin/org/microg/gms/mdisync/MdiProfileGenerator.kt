/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.mdisync

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.util.Base64
import android.util.Log
import org.microg.gms.people.PeopleManager
import java.io.File

private const val TAG = "MdiProfileGenerator"

object MdiProfileGenerator {

    // Base verified stock profile_info.pb template (1375 bytes, with =mo monogram URL)
    private const val BASE_TEMPLATE_B64 =
        "Cs8FCswFGsEFChUxMDg3MjIwMzYwNDg3NjYyNTU5ODYSdIABp4yds540sgFHGkESFTEwODcyMjAzNjA0ODc2NjI1NTk4NiCflqib" +
        "wI2YAyoNI2VpL3BubHZvb1RZPTABOgwIyv3t1wYQmJqwhQEIABICbWXIAQEiFTEwODcyMjAzNjA0ODc2NjI1NTk4NigAYABoAWgG" +
        "Gl4KIRgBShUxMDg3MjIwMzYwNDg3NjYyNTU5ODZgAXgBCAEQABIMYWthc2ggc3JpcmFtIgVha2FzaCoGc3JpcmFtggEMYWthc2gg" +
        "c3JpcmFtag1zcmlyYW0sIGFrYXNoIsABCh8YAUoVMTA4NzIyMDM2MDQ4NzY2MjU1OTg2eAEIARAAEl9odHRwczovL2xoMy5nb29n" +
        "bGV1c2VyY29udGVudC5jb20vYS9BQ2c4b2NKeUdyUTdaa01Jb0RndXdQSjBpc1Y5WVUyYnFDdi1fZFVoMHdSSENDdy15MjQyRy0w" +
        "az1tbxgBIjBFaFV4TURnM01qSXdNell3TkRnM05qWXlOVFU1T0RZb0FUQ1oxNXFTX19fX19fOEI4AUIGQzIxODVCSi8KHxgBShUx" +
        "MDg3MjIwMzYwNDg3NjYyNTU5ODZ4AQgBEAASBW90aGVyGgVPdGhlclJBCh8YAUoVMTA4NzIyMDM2MDQ4NzY2MjU1OTg2YAF4ARAA" +
        "Ehhha2FzaC5zcmlyYW1Ab3V0bG9vay5jb21IAVICCAGCA1YSFTEwODcyMjAzNjA0ODc2NjI1NTk4NhgBGAYKGxAAShUxMDg3MjIw" +
        "MzYwNDg3NjYyNTU5ODZ4AUAAWhoKGGFrYXNoLnNyaXJhbUBvdXRsb29rLmNvbZIDIRADChsYAUoVMTA4NzIyMDM2MDQ4NzY2MjU1" +
        "OTg2eAEYGtIBHSVFZ3dCQWdNSUNTNDBOemc1TzA4YUF3RUZCdz09KgAKAm1lEAES/AQKaGFuZHJvaWQ6Ly9jb20uZ29vZ2xlLmFu" +
        "ZHJvaWQuZ21zL2ZpbGVzL21kaXN5bmMvc2hhcmVkL2RhdGFkb3dubG9hZC9wdWJsaWMvZGF0YWRvd25sb2FkZmlsZV8xNzg5OTk0" +
        "Mjg0MDg5EmhhbmRyb2lkOi8vY29tLmdvb2dsZS5hbmRyb2lkLmdtcy9maWxlcy9tZGlzeW5jL3NoYXJlZC9kYXRhZG93bmxvYWQv" +
        "cHVibGljL2RhdGFkb3dubG9hZGZpbGVfMTc4OTk5NDI4NDA5MBpoYW5kcm9pZDovL2NvbS5nb29nbGUuYW5kcm9pZC5nbXMvZmls" +
        "ZXMvbWRpc3luYy9zaGFyZWQvZGF0YWRvd25sb2FkL3B1YmxpYy9kYXRhZG93bmxvYWRmaWxlXzE3ODk5OTQyODQwOTEiaGFuZHJv" +
        "aWQ6Ly9jb20uZ29vZ2xlLmFuZHJvaWQuZ21zL2ZpbGVzL21kaXN5bmMvc2hhcmVkL2RhdGFkb3dubG9hZC9wdWJsaWMvZGF0YWRv" +
        "d25sb2FkZmlsZV8xNzg5OTk0Mjg0MDkyKmhhbmRyb2lkOi8vY29tLmdvb2dsZS5hbmRyb2lkLmdtcy9maWxlcy9tZGlzeW5jL3No" +
        "YXJlZC9kYXRhZG93bmxvYWQvcHVibGljL2RhdGFkb3dubG9hZGZpbGVfMTc4OTk5NDI4NDA5MzJoYW5kcm9pZDovL2NvbS5nb29n" +
        "bGUuYW5kcm9pZC5nbXMvZmlsZXMvbWRpc3luYy9zaGFyZWQvZGF0YWRvd25sb2FkL3B1YmxpYy9kYXRhZG93bmxvYWRmaWxlXzE3" +
        "ODk5OTQyODQwOTQaDAibh/TXBhCAvPnFAw=="

    // Base verified stock avatar monogram image (989 bytes PNG, letter "a" on magenta circle)
    private const val DEFAULT_AVATAR_PNG_B64 =
        "iVBORw0KGgoAAAANSUhEUgAAAE8AAABPCAIAAAAlVg/RAAAAA3NCSVQICAjb4U/gAAAABmJLR0QAwgAYAFuEGnpwAAADg0lEQVR4" +
        "nO2ZW0gUURjHz1zcq+64au5okuK9pUQiM1ukRIhSgooywkqiMKyHeiqQwIcgDHrogl0IIqMnLy8aFqQ9SEJ2U9GypNJNZVHXSd3V" +
        "XVdnt4e1cVozfPlm7Xh+T+fMfLvn/2Mu55xdqpUvRmsGOtgBFIXY4guxxRdiiy/EFl+ILb4QW3whtvhCbPGF2OILscUXYosvxBZf" +
        "1pYtq/B4jF5jyEpR8RFz41POHqvHJig5ukK2oZmJcWUFYZlJat5IqX4PKno9oxPOjz9sj5qFlk4FYlAK/OuVdOW46ehORq9ZrsDr" +
        "nhtreN13/j50EvBrm3733Lr9Of+uoTUhpqJcRq/pPX0TNAxzMjQD7tvjLx2OLclHFOXvzv90Cs0dIzWv7I3t0z1W37xXzRsplvGf" +
        "1SXHig6X48NXuDyw19ZUlCupugdGektvO7sH5AUxJfmJFcW0VoUQQjRlKsodfvAcLg/gDMRZzOrYiIWO19d/tSZAFSFkq24Rmjuk" +
        "rjaJh8uDQK8to1FJt6U4M2tvbP9rmf3Z+6h92f42rVVzFvNk2yegSIC2QkvnSuaVidYeeVebYIKzDf5aam58St6lWMBIiq6lDFmp" +
        "3PY0NlzP6DSIppQc2o8StnxxXvSBHP3GDaxRL72igwKsrSomIr2qjNuWhpjgPzII1DYk0pBRV65NlE0qotc9OOYZnfS6Zn2+xcPG" +
        "XZvhYsgBtE29USpXnekbtl6vtze+WVqZa3sCF0MOlG1IpIHLSZe6M33DnQUV4rQbaLgVAvU4RR/csbjp8fkGbzUEXRXB2ar4cKkt" +
        "zsyO1rctV7m+dA9QhqVA2XpdHqnNaNV/vKtkhG1JjisrBMqwFChbR1e/bBAq/uKhpTX8sTzzwwsq3ig/SNH/4VpKeNHhsQmqmIU9" +
        "UFRhVkZdufCyy9ljZTm9YWsKl50WuikeMbTXPUdrQqQPMmFaoEgIdAayN72LPbXb36ZYhrOYOYs5oMY3Lw7da4o7s3dhi4sQa9DB" +
        "RQK8bb5dfhywvwlAdLqGqp5ar9WKTpd0UJNggosEu6DrPlJpq24J2OUghHzzoqPz++ezdwYqaxFCnpEJ6ZQW0laJ3xwRQjEn8kMz" +
        "EliDDiFq1ibYm95OtX9RYNwAFLJdJayKrYliEFt8Ibb4QmzxhdjiC7HFF2KLL8QWX4gtvhBbfCG2+EJs8YXY4svasv0Fcu/6ROQF" +
        "PhMAAAAASUVORK5CYII="

    private val DATADOWNLOAD_FILES = listOf(
        "datadownloadfile_1789994284089",
        "datadownloadfile_1789994284090",
        "datadownloadfile_1789994284091",
        "datadownloadfile_1789994284092",
        "datadownloadfile_1789994284093",
        "datadownloadfile_1789994284094"
    )

    fun generateProfileInfo(context: Context, accountName: String): ByteArray {
        val raw = Base64.decode(BASE_TEMPLATE_B64, Base64.DEFAULT)
        val pkg = context.packageName

        // Write downloaded avatar files so MobStore can serve them to Google Photos
        writeAvatarFiles(context, pkg, accountName)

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
            Log.d(TAG, "generateProfileInfo: successfully wrote profile_info.pb (${raw.size} bytes)")
        } catch (e: Exception) {
            Log.w(TAG, "generateProfileInfo: failed to cache profile_info.pb", e)
        }

        return raw
    }

    private fun writeAvatarFiles(context: Context, pkg: String, accountName: String) {
        try {
            val cachedAvatar = if (accountName.isNotEmpty()) {
                PeopleManager.getOwnerAvatarFile(context, accountName, false)
            } else null

            val avatarBytes = if (cachedAvatar != null && cachedAvatar.exists()) {
                cachedAvatar.readBytes()
            } else {
                Base64.decode(DEFAULT_AVATAR_PNG_B64, Base64.DEFAULT)
            }

            val dirCandidates = listOf(
                File(context.filesDir, "mdisync/shared/datadownload/public"),
                File(context.filesDir, "files/mdisync/shared/datadownload/public"),
                File(context.filesDir, "mobstore/$pkg/files/mdisync/shared/datadownload/public"),
                File(context.filesDir, "mobstore/com.google.android.gms/files/mdisync/shared/datadownload/public"),
                File(context.filesDir, "mobstore/$pkg/mdisync/shared/datadownload/public"),
                File(context.filesDir, "mobstore/com.google.android.gms/mdisync/shared/datadownload/public")
            )

            for (dir in dirCandidates) {
                dir.mkdirs()
                for (fileName in DATADOWNLOAD_FILES) {
                    val file = File(dir, fileName)
                    if (!file.exists()) {
                        file.writeBytes(avatarBytes)
                    }
                }
            }
            Log.d(TAG, "writeAvatarFiles: successfully initialized avatar datadownload files")
        } catch (e: Exception) {
            Log.w(TAG, "writeAvatarFiles: failed to write avatar files", e)
        }
    }
}
