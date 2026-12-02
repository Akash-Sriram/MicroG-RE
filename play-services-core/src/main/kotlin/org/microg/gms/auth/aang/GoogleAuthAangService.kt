// RE specific changes
/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.auth.aang

import android.accounts.AccountManager
import android.content.Context
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.aang.AccountEventDetails
import com.google.android.gms.auth.aang.AccountStateInfo
import com.google.android.gms.auth.aang.AccountStateRequest
import com.google.android.gms.auth.aang.AccountStateResult
import com.google.android.gms.auth.aang.CheckScopesRequest
import com.google.android.gms.auth.aang.EmbeddedReauthRequest
import com.google.android.gms.auth.aang.EmbeddedReauthResult
import com.google.android.gms.auth.aang.GetTokenRequest
import com.google.android.gms.auth.aang.GetTokenResult
import com.google.android.gms.auth.aang.TokenDetails
import com.google.android.gms.auth.aang.internal.IGoogleAuthAangCallbacks
import com.google.android.gms.auth.aang.internal.IGoogleAuthAangService
import com.google.android.gms.common.Feature
import com.google.android.gms.common.api.Status
import com.google.android.gms.common.internal.ConnectionInfo
import com.google.android.gms.common.internal.GetServiceRequest
import com.google.android.gms.common.internal.IGmsCallbacks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.microg.gms.BaseService
import org.microg.gms.auth.AuthConstants
import org.microg.gms.auth.AuthManager
import org.microg.gms.auth.capabilities.CapabilityStore
import org.microg.gms.auth.capabilities.HasCapabilitiesHandler
import org.microg.gms.auth.capabilities.UserDataKeys
import org.microg.gms.common.GmsService

private const val TAG = "GmsAuthAangSvc"

class GoogleAuthAangService : BaseService(TAG, GmsService.GOOGLE_AUTH_AANG) {

    private val supportedFeatures = arrayOf(
        Feature("google_auth_api", 1L),
        Feature("sync_account_state_api", 1L),
        Feature("embedded_reauth", 1L),
        Feature("remove_account_api", 1L),
        Feature("commit_transient_account_api", 1L)
    )

    override fun handleServiceRequest(
        callback: IGmsCallbacks,
        request: GetServiceRequest,
        service: GmsService
    ) {
        val connectionInfo = ConnectionInfo().apply {
            features = supportedFeatures
        }
        val impl = GoogleAuthAangServiceImpl(this, request.packageName, this.lifecycle)
        callback.onPostInitCompleteWithConnectionInfo(0, impl.asBinder(), connectionInfo)
    }
}

class GoogleAuthAangServiceImpl(
    private val context: Context,
    private val callingPackage: String,
    override val lifecycle: Lifecycle
) : IGoogleAuthAangService.Stub(), LifecycleOwner {

    override fun syncAccountState(
        callback: IGoogleAuthAangCallbacks?,
        request: AccountStateRequest?
    ) {
        val requestedType = request?.accountType?.takeIf { it.isNotEmpty() } ?: AuthConstants.DEFAULT_ACCOUNT_TYPE
        Log.d(TAG, "syncAccountState called by $callingPackage for accountType: $requestedType")
        try {
            val accountManager = AccountManager.get(context)
            val accounts = (accountManager.getAccountsByType(requestedType).toList() +
                    accountManager.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE).toList())
                .distinctBy { it.name }
            val accountList = accounts.map { acc ->
                val gaiaId = accountManager.getUserData(acc, "GoogleUserId")
                    ?: accountManager.getUserData(acc, "accountId")
                    ?: acc.name
                AccountStateInfo(gaiaId, requestedType, acc.name)
            }
            val result = AccountStateResult(accountList, emptyList())
            callback?.onAccountStateSynced(Status.SUCCESS, result)
        } catch (e: Exception) {
            Log.w(TAG, "syncAccountState error", e)
            callback?.onAccountStateSynced(Status.SUCCESS, AccountStateResult(emptyList(), emptyList()))
        }
    }

    override fun getToken(
        callback: IGoogleAuthAangCallbacks?,
        request: GetTokenRequest?
    ) {
        Log.d(TAG, "getToken called by $callingPackage: account=${request?.account?.accountName}, gaiaId=${request?.gaiaId}, scopes=${request?.oauth2Scopes}")
        lifecycleScope.launchWhenStarted {
            try {
                val accountManager = AccountManager.get(context)
                val allAccounts = (accountManager.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE).toList() +
                        accountManager.getAccountsByType("com.google").toList()).distinctBy { it.name }

                val targetAccount = if (request?.account?.accountName?.isNotEmpty() == true) {
                    allAccounts.firstOrNull { it.name.equals(request.account.accountName, ignoreCase = true) }
                } else if (request?.gaiaId?.isNotEmpty() == true) {
                    allAccounts.firstOrNull { acc ->
                        accountManager.getUserData(acc, "GoogleUserId") == request.gaiaId ||
                                accountManager.getUserData(acc, "accountId") == request.gaiaId ||
                                acc.name.equals(request.gaiaId, ignoreCase = true)
                    }
                } else {
                    allAccounts.firstOrNull()
                }

                if (targetAccount == null) {
                    Log.w(TAG, "getToken: no matching account found for request")
                    callback?.onGetTokenResponse(Status.CANCELED, null)
                    return@launchWhenStarted
                }

                val requestedScopes = request?.oauth2Scopes?.takeIf { it.isNotEmpty() }
                    ?: request?.clientLoginScopes?.takeIf { it.isNotEmpty() }
                    ?: request?.oauth2TokenIdScopes?.takeIf { it.isNotEmpty() }
                    ?: listOf("https://www.googleapis.com/auth/userinfo.profile")
                val scopeString = "oauth2:" + requestedScopes.joinToString(" ").replaceFirst("^oauth2:", "")

                val authResponse = withContext(Dispatchers.IO) {
                    val authManager = AuthManager(context, targetAccount.name, callingPackage, scopeString).apply {
                        accountType = targetAccount.type
                    }
                    authManager.requestAuth(false)
                }

                if (authResponse?.auth != null) {
                    val expiry = if (authResponse.expiry > 0) authResponse.expiry else (System.currentTimeMillis() / 1000 + 3600)
                    val granted = authResponse.grantedScopes?.split(" ")?.filter { it.isNotEmpty() } ?: requestedScopes
                    val details = TokenDetails(expiry, granted)
                    val result = GetTokenResult(authResponse.auth, details)
                    Log.d(TAG, "getToken success for ${targetAccount.name}, expiry=$expiry")
                    callback?.onGetTokenResponse(Status.SUCCESS, result)
                } else {
                    Log.w(TAG, "getToken returned null auth for ${targetAccount.name}")
                    callback?.onGetTokenResponse(Status.INTERNAL_ERROR, null)
                }
            } catch (e: Exception) {
                Log.w(TAG, "getToken error", e)
                callback?.onGetTokenResponse(Status.INTERNAL_ERROR, null)
            }
        }
    }

    override fun commitTransientAccount(
        callback: IGoogleAuthAangCallbacks?,
        accountName: String?
    ) {
        Log.d(TAG, "commitTransientAccount called by $callingPackage for $accountName")
        callback?.onIntResult(Status.SUCCESS, 0)
    }

    override fun checkScopes(
        callback: IGoogleAuthAangCallbacks?,
        request: CheckScopesRequest?
    ) {
        val requestedScopes = request?.scopes ?: emptyList()
        val accountName = request?.account?.accountName.orEmpty()
        Log.d(TAG, "checkScopes called by $callingPackage for $accountName, scopes=$requestedScopes")

        lifecycleScope.launchWhenStarted {
            try {
                val (result, hasGoogleOneSubscription, cachedState) = withContext(Dispatchers.IO) {
                    val am = AccountManager.get(context)
                    val allAccounts = (am.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE).toList() +
                            am.getAccountsByType("com.google").toList()).distinctBy { it.name }
                    val account = allAccounts.firstOrNull { it.name.equals(accountName, ignoreCase = true) }
                        ?: allAccounts.firstOrNull()

                    if (account == null) {
                        return@withContext Triple(2, false, null)
                    }

                    val capabilityScopes = requestedScopes.filterNot { isOAuthUrlScope(it) }
                    val candidateKeyGroups = capabilityScopes.map { capabilityCandidateKeys(it) }
                    val state = if (capabilityScopes.isNotEmpty()) {
                        HasCapabilitiesHandler(context).syncForScopes(account, candidateKeyGroups)
                    } else {
                        CapabilityStore.read(am, account)
                    }

                    val services = am.getUserData(account, UserDataKeys.SERVICES)
                        ?.split(',')
                        ?.map { it.trim().lowercase() }
                        ?.filter { it.isNotEmpty() }
                        ?.toSet()
                        .orEmpty()

                    val hasGoogleOne = services.contains("googleone") ||
                            services.contains("cloudstorage") ||
                            services.contains("g1_member") ||
                            am.getUserData(account, "service_googleone")?.equals("true", ignoreCase = true) == true ||
                            am.getUserData(account, "google_one_subscribed")?.equals("true", ignoreCase = true) == true ||
                            am.getUserData(account, "entitlements")?.contains("googleone", ignoreCase = true) == true

                    var allGranted = true
                    for (scope in requestedScopes) {
                        if (isOAuthUrlScope(scope)) {
                            continue
                        }

                        val candidateKeys = capabilityCandidateKeys(scope)
                        if (candidateKeys.any { it in state.disabled }) {
                            Log.d(TAG, "checkScopes: $scope denied by CapabilityStore")
                            allGranted = false
                            break
                        }
                        if (candidateKeys.any { it in state.enabled }) {
                            Log.d(TAG, "checkScopes: $scope granted by CapabilityStore")
                            continue
                        }
                        if (candidateKeys.any { it in state.pending }) {
                            Log.d(TAG, "checkScopes: $scope pending in CapabilityStore")
                            allGranted = false
                            break
                        }

                        val normalizedService = scope.removePrefix("service_").lowercase()
                        if (normalizedService in services) {
                            Log.d(TAG, "checkScopes: $scope granted by services list")
                            continue
                        }

                        val decoded = decodeBase32(scope)
                        val isSubscription = isSubscriptionScope(scope, decoded)
                        if (isSubscription) {
                            if (!hasGoogleOne) {
                                Log.d(TAG, "checkScopes: $scope ($decoded) denied (no Google One subscription)")
                                allGranted = false
                                break
                            }
                        } else {
                            Log.d(TAG, "checkScopes: $scope ($decoded) not present in CapabilityStore after sync")
                            allGranted = false
                            break
                        }
                    }

                    Triple(if (allGranted) 1 else 2, hasGoogleOne, state)
                }

                if (cachedState == null) {
                    Log.d(TAG, "checkScopes: no account, result=2")
                } else {
                    Log.d(
                        TAG,
                        "checkScopes result=$result (hasGoogleOne=$hasGoogleOneSubscription, enabled=${cachedState.enabled.size}, disabled=${cachedState.disabled.size}) for scopes=$requestedScopes"
                    )
                }
                callback?.onIntResult(Status.SUCCESS, result)
            } catch (e: Exception) {
                Log.w(TAG, "checkScopes error", e)
                callback?.onIntResult(Status.SUCCESS, 2)
            }
        }
    }

    override fun embeddedReauth(
        callback: IGoogleAuthAangCallbacks?,
        request: EmbeddedReauthRequest?
    ) {
        Log.d(TAG, "embeddedReauth called by $callingPackage for ${request?.accountName}")
        callback?.onEmbeddedReauthCompleted(Status.SUCCESS, EmbeddedReauthResult(AccountEventDetails(true, false)))
    }

    companion object {
        // OneGoogle subscriptionTier (cltg) capability IDs used only if CapabilityStore sync is unavailable.
        private val GOOGLE_ONE_SUBSCRIPTION_CAP_IDS = setOf(
            "2403", "2404", "2405", "2519", "2520", "2521", "2522", "2523"
        )

        private fun isOAuthUrlScope(scope: String): Boolean =
            scope.startsWith("https://www.googleapis.com/auth/") || scope.startsWith("oauth2:")

        private fun capabilityCandidateKeys(scope: String): List<String> =
            if (scope.startsWith("accountcapabilities/")) {
                listOf(scope, scope.removePrefix("accountcapabilities/"))
            } else {
                listOf(scope, "accountcapabilities/$scope")
            }

        private fun decodeBase32(input: String): String? {
            val clean = input.trim().lowercase().removeSuffix("=")
            if (clean.isEmpty()) return null
            var bits = 0
            var bitCount = 0
            val bytes = ArrayList<Byte>()
            for (c in clean) {
                val v = when (c) {
                    in 'a'..'z' -> c - 'a'
                    in '2'..'7' -> c - '2' + 26
                    else -> return null
                }
                bits = (bits shl 5) or v
                bitCount += 5
                if (bitCount >= 8) {
                    bitCount -= 8
                    bytes.add(((bits shr bitCount) and 0xFF).toByte())
                }
            }
            return runCatching { String(bytes.toByteArray(), Charsets.US_ASCII) }.getOrNull()
        }

        private fun isSubscriptionScope(rawScope: String, decoded: String?): Boolean {
            val rawLower = rawScope.lowercase()
            if (rawLower.contains("googleone") || rawLower.contains("subscription") || rawLower.contains("g1_") ||
                rawLower.contains("storage") || rawLower.contains("ai_tier") || rawLower.contains("premium")) {
                return true
            }
            if (decoded == null) return false
            val decLower = decoded.lowercase()
            if (decLower.contains("googleone") || decLower.contains("subscription") || decLower.contains("g1") ||
                decLower.contains("storage") || decLower.contains("ai_tier") || decLower.contains("premium")) {
                return true
            }
            if (decLower.endsWith("-cap")) {
                val id = decLower.removeSuffix("-cap")
                if (id in GOOGLE_ONE_SUBSCRIPTION_CAP_IDS) {
                    return true
                }
            }
            return false
        }
    }
}
