/*
 * This file contains code modified from
 * https://gitlab.e.foundation/e/os/GmsCore
 * https://gitlab.e.foundation/e/os/GmsCore/-/commit/1ef309b660ed6dfd880864236207518f672c4af4
 *
 * Modified and refactored by Morphe on September 1st 2026.
 * https://github.com/MorpheApp/MicroG-RE
 */

/*
 * SPDX-FileCopyrightText: 2026 Murena SAS
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.backup

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.google.gson.reflect.TypeToken
import org.microg.gms.auth.AuthConstants
import org.microg.gms.auth.AuthPrefs
import org.microg.gms.people.DatabaseHelper
import org.microg.gms.people.PeopleManager

// RE: Include cached owner profile metadata from pluscontacts.db in account backups.
data class AccountProfileData(
    val gaiaId: String? = null,
    val displayName: String? = null,
    val givenName: String? = null,
    val familyName: String? = null,
    val avatarUrl: String? = null
)

data class AccountBackupData(
    val name: String,
    val type: String,
    val password: String?,
    val userData: Map<String, String>,
    val authTokens: Map<String, String>,
    val profile: AccountProfileData? = null
)

/**
 * Serialization of microG Google accounts to/from the JSON format shared by the
 * system backup agent (GmsBackupAgent) and the manual export/import feature in
 * the account settings screen.
 */
object AccountBackup {
    private const val TAG = "AccountBackup"
    const val FILE_NAME = "accounts_backup.json"

    val USER_DATA_KEYS = listOf(
        "flags",
        "services",
        "oauthAccessToken",
        "firstName",
        "lastName",
        "GoogleUserId"
    )

    val AUTH_TOKEN_KEYS = listOf(
        "SID",
        "LSID"
    )

    /** Serializes all accounts of the default account type to JSON. */
    fun serializeAccounts(context: Context): String {
        val accountManager = AccountManager.get(context)
        val accounts = accountManager.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)
        val backups = accounts.map { account ->
            val userData = USER_DATA_KEYS.mapNotNull { key ->
                accountManager.getUserData(account, key)?.let { key to it }
            }.toMap()
            val authTokens = AUTH_TOKEN_KEYS.mapNotNull { key ->
                accountManager.peekAuthToken(account, key)?.let { key to it }
            }.toMap()
            val profile = readAccountProfile(context, account.name) // RE
            AccountBackupData(account.name, account.type, accountManager.getPassword(account), userData, authTokens, profile)
        }
        return Gson().toJson(backups)
    }

    /** Parses the account backup JSON, or null if it is invalid or empty. */
    fun parseAccounts(json: String): List<AccountBackupData>? {
        if (json.isBlank()) return null
        return try {
            Gson().fromJson(json, object : TypeToken<List<AccountBackupData>>() {}.type)
        } catch (e: JsonSyntaxException) {
            null
        }
    }

    /**
     * Restores accounts from the backup JSON and asynchronously refreshes profile
     * metadata and avatars from Google when network is available. Returns the number
     * of accounts restored, or -1 if the JSON could not be parsed.
     */
    fun restoreAccounts(context: Context, json: String): Int {
        val restored = restoreAccountsInternal(context, json) ?: return -1
        if (restored.isNotEmpty()) {
            val appContext = context.applicationContext
            Thread { refreshProfiles(appContext, restored) }.apply {
                isDaemon = true
                start()
            }
        }
        return restored.size
    }

    /**
     * Restores accounts for UI callers that handle [refreshProfiles] within their own
     * coroutine lifecycle to update the displayed name and avatar once fetched.
     */
    fun restoreAccountsForUi(context: Context, json: String): List<Account>? =
        restoreAccountsInternal(context, json)

    /** Fetches fresh userinfo and caches the owner avatar for each restored account. */
    fun refreshProfiles(context: Context, accounts: List<Account>): Boolean {
        val accountManager = AccountManager.get(context)
        var updated = false
        for (account in accounts) {
            try {
                val accountId = PeopleManager.loadUserInfo(context, account)
                if (!accountId.isNullOrEmpty()) {
                    accountManager.setUserData(account, "GoogleUserId", accountId)
                    updated = true
                }
                if (PeopleManager.getOwnerAvatarFile(context, account.name, true) != null) {
                    updated = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to refresh restored profile for ${account.name}", e)
            }
        }
        return updated
    }

    private fun restoreAccountsInternal(context: Context, json: String): List<Account>? {
        val accountBackups = parseAccounts(json) ?: return null
        val accountManager = AccountManager.get(context)
        val restored = mutableListOf<Account>()
        for (account in accountBackups) {
            val newAccount = Account(account.name, account.type)
            val exists = accountManager.getAccountsByType(account.type).any { it.name == account.name }
            if (exists) continue
            if (!accountManager.addAccountExplicitly(newAccount, account.password, null)) continue
            for ((key, value) in account.userData) {
                accountManager.setUserData(newAccount, key, value)
            }
            for ((key, value) in account.authTokens) {
                accountManager.setAuthToken(newAccount, key, value)
            }
            // RE: Match LoginActivity visibility & populate pluscontacts.db immediately on restore.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && AuthPrefs.isAuthVisible(context)) {
                accountManager.setAccountVisibility(
                    newAccount,
                    AccountManager.PACKAGE_NAME_KEY_LEGACY_NOT_VISIBLE,
                    AccountManager.VISIBILITY_USER_MANAGED_VISIBLE
                )
            }
            restoreProfileLocally(context, account)
            restored.add(newAccount)
        }
        return restored
    }

    private fun readAccountProfile(context: Context, accountName: String): AccountProfileData? {
        val dbHelper = DatabaseHelper(context)
        return try {
            dbHelper.getOwner(accountName)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                fun col(name: String): String? {
                    val idx = cursor.getColumnIndex(name)
                    return if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                }
                val profile = AccountProfileData(
                    gaiaId = col("gaia_id"),
                    displayName = col("display_name"),
                    givenName = col("given_name"),
                    familyName = col("family_name"),
                    avatarUrl = col("avatar")
                )
                if (profile.gaiaId == null && profile.displayName == null &&
                    profile.givenName == null && profile.familyName == null && profile.avatarUrl == null
                ) null else profile
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read owner profile for $accountName", e)
            null
        } finally {
            dbHelper.close()
        }
    }

    private fun restoreProfileLocally(context: Context, data: AccountBackupData) {
        val profile = data.profile
        val givenName = profile?.givenName?.takeIf { it.isNotBlank() }
            ?: data.userData["firstName"]?.takeIf { it.isNotBlank() }
        val familyName = profile?.familyName?.takeIf { it.isNotBlank() }
            ?: data.userData["lastName"]?.takeIf { it.isNotBlank() }
        val displayName = profile?.displayName?.takeIf { it.isNotBlank() }
            ?: listOfNotNull(givenName, familyName).joinToString(" ").takeIf { it.isNotBlank() }
        val gaiaId = profile?.gaiaId?.takeIf { it.isNotBlank() }
            ?: data.userData["GoogleUserId"]?.takeIf { it.isNotBlank() }
        val avatarUrl = profile?.avatarUrl?.takeIf { it.isNotBlank() }

        if (gaiaId == null && displayName == null && givenName == null && familyName == null && avatarUrl == null) {
            return
        }

        val values = ContentValues().apply {
            put("account_name", data.name)
            gaiaId?.let { put("gaia_id", it) }
            avatarUrl?.let { put("avatar", it) }
            displayName?.let { put("display_name", it) }
            givenName?.let { put("given_name", it) }
            familyName?.let { put("family_name", it) }
        }
        val dbHelper = DatabaseHelper(context)
        try {
            dbHelper.putOwner(values)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to restore cached owner profile for ${data.name}", e)
        } finally {
            dbHelper.close()
        }
    }
}
