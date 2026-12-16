/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.people

import android.accounts.Account
import android.content.Context

data class OwnerProfileSnapshot(
    val gaiaId: String?,
    val displayName: String?,
    val givenName: String?,
    val familyName: String?,
    val avatarUrl: String?,
    val lastSyncTimeMs: Long
)

object OwnerProfileHelper {
    private const val REFRESH_MAX_AGE_MS = 6L * 60 * 60 * 1000

    fun readSnapshot(context: Context, accountName: String): OwnerProfileSnapshot? {
        val db = DatabaseHelper(context)
        return try {
            db.getOwner(accountName).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                fun col(name: String): String? {
                    val idx = cursor.getColumnIndex(name)
                    return if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) else null
                }
                val syncIdx = cursor.getColumnIndex("last_successful_sync_time")
                val syncMs = if (syncIdx >= 0 && !cursor.isNull(syncIdx)) cursor.getLong(syncIdx) else 0L
                OwnerProfileSnapshot(
                    gaiaId = col("gaia_id"),
                    displayName = col("display_name"),
                    givenName = col("given_name"),
                    familyName = col("family_name"),
                    avatarUrl = col("avatar"),
                    lastSyncTimeMs = syncMs
                )
            }
        } finally {
            db.close()
        }
    }

    fun getOrRefreshSnapshot(
        context: Context,
        account: Account,
        forceRefresh: Boolean = false
    ): OwnerProfileSnapshot? {
        val cached = readSnapshot(context, account.name)
        val stale = cached == null ||
            cached.avatarUrl.isNullOrEmpty() ||
            cached.displayName.isNullOrEmpty() ||
            System.currentTimeMillis() - cached.lastSyncTimeMs > REFRESH_MAX_AGE_MS
        if (!forceRefresh && !stale) return cached
        PeopleManager.loadUserInfo(context, account)
        return readSnapshot(context, account.name)
    }
}
