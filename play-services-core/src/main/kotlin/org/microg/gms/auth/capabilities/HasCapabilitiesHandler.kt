/*
 * SPDX-FileCopyrightText: 2026, microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */
package org.microg.gms.auth.capabilities

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.auth.HasCapabilitiesRequest
// RE changes start
import org.microg.gms.auth.capabilities.proto.CapabilityType
// RE changes end
import java.util.concurrent.ConcurrentHashMap

/**
 * Top-level handler for IAuthManagerService.hasCapabilities. Combines a
 * local-cache fast-path with a network sync against the account_state
 * endpoint.
 */
class HasCapabilitiesHandler(private val context: Context) {

    private val am = AccountManager.get(context)

    /**
     * Returns a result code:
     *   1 = allowed, 2 = denied, 3 = unknown, 4 = visibility-denied,
     *   5 = network-retry, 6 = not-in-cache, 8 = IO error.
     */
    fun handle(request: HasCapabilitiesRequest): Int {
        val account: Account = request.account ?: return HasCapabilitiesResult.NOT_IN_CACHE
        val caps = request.capabilities?.toSet().orEmpty()
        if (caps.isEmpty()) return HasCapabilitiesResult.ALLOWED

        // 1) services-list short-circuit: caps that correspond to a service
        //    already known on this account are considered granted.
        val services = am.getUserData(account, UserDataKeys.SERVICES)
            ?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        Log.d(TAG, "handle: caps=$caps services=$services")
        val unresolved = caps.filterNot { cap ->
            if (cap.startsWith("service_"))
                services.contains(cap.removePrefix("service_"))
            else
                services.contains(cap)
        }
        if (unresolved.isEmpty()) return HasCapabilitiesResult.ALLOWED

        // 2) Local capability cache
        var state = CapabilityStore.read(am, account)

        // 3) Force a sync if the cache is empty.
        if (!state.isValidCache) {
            if (syncOnce(account)) state = CapabilityStore.read(am, account)
            if (!state.isValidCache) {
                // RE changes start
                // Chrome asks whether a restriction applies. An allowed result asserts parental
                // controls are active. Preserve unknown here and keep the existing fallback for
                // other requests, including YouTube's service eligibility checks.
                val result = if (CHROME_PARENTAL_CONTROLS in unresolved) {
                    HasCapabilitiesResult.UNKNOWN
                } else {
                    HasCapabilitiesResult.ALLOWED
                }
                Log.w(TAG, "handle: no account state, returning fallback result $result")
                return result
                // RE changes end
            }
        }

        // 4) Evaluate, and if the answer is NETWORK_RETRY refresh one more time.
        var first = CapabilityStore.evaluate(state, unresolved)
        if (first == HasCapabilitiesResult.NETWORK_RETRY) {
            syncOnce(account)
            state = CapabilityStore.read(am, account)
            first = CapabilityStore.evaluate(state, unresolved)
        }
        // RE changes start
        if (first != HasCapabilitiesResult.ALLOWED &&
            hasGoogleOneSubscription(am, account, services) &&
            unresolved.all { it in services || it in state.enabled || isSubscriptionCapabilityScope(it) }
        ) {
            return HasCapabilitiesResult.ALLOWED
        }
        // RE changes end
        return first
    }

    // RE changes start
    /**
     * Ensures [CapabilityStore] has been synced for [account] if the cache is empty
     * or if any key in [candidateKeyGroups] is absent from the local cache.
     */
    fun syncForScopes(account: Account, candidateKeyGroups: List<List<String>>): CapabilityState {
        var state = CapabilityStore.read(am, account)
        val needsSync = !state.isValidCache || candidateKeyGroups.any { keys ->
            keys.none { it in state.enabled || it in state.disabled || it in state.pending }
        }
        if (needsSync && syncOnce(account)) {
            state = CapabilityStore.read(am, account)
        }
        return state
    }
    // RE changes end

    /**
     * Fetch the latest state, merge it into AccountManager, and emit the
     * broadcast. Returns false on any error.
     */
    private fun syncOnce(account: Account): Boolean {
        val lock = lockFor(account)
        return synchronized(lock) {
            // Throttle: if a previous sync for this account succeeded within
            // [SYNC_THROTTLE_MS], reuse that result. Failed syncs do not
            // update the timestamp, so offline/retry paths are unaffected.
            val since = SystemClock.elapsedRealtime() - (lastSyncAt[account] ?: 0L)
            if (since < SYNC_THROTTLE_MS) {
                Log.d(TAG, "syncOnce: throttled (${since}ms since last success)")
                return@synchronized true
            }
            try {
                Log.d(TAG, "syncOnce: ")
                val resp = AccountStateClient(context).sync(account)
                // RE changes start
                val rawEntries = resp.capabilities?.entries.orEmpty()
                val nonDefaultEntries = rawEntries.filter { it.type != CapabilityType.TYPE_DEFAULT }
                val fresh = resp.capabilities?.let { CapabilityStore.decode(it) }
                    ?: CapabilityState(emptySet(), emptySet(), emptySet(), emptyMap(), emptyMap())
                Log.d(
                    TAG,
                    "syncOnce: services=${resp.services}, enabled=${fresh.enabled}, disabled=${fresh.disabled}, pending=${fresh.pending}, nonDefault=${nonDefaultEntries.map { "${it.name}:${it.type}:${it.status}" }}"
                )
                // RE changes end

                val changed = CapabilityStore.writeMerged(am, account, fresh, resp.services)

                if (changed) {
                    context.sendBroadcast(
                        Intent(CapabilityBroadcasts.ACTION_CHANGED)
                            .putExtra(CapabilityBroadcasts.EXTRA_ACCOUNT, account)
                    )
                }
                lastSyncAt[account] = SystemClock.elapsedRealtime()
                true
            } catch (e: Exception) {
                Log.w(TAG, "Account state sync failed: ${e.message}")
                false
            }
        }
    }

    /**
     * API-19-safe get-or-put for [accountLocks]. `computeIfAbsent` requires
     * Android API 24+, so we use [ConcurrentHashMap.putIfAbsent] (available
     * since API 1) instead.
     */
    private fun lockFor(account: Account): Any {
        accountLocks[account]?.let { return it }
        val candidate = Any()
        return accountLocks.putIfAbsent(account, candidate) ?: candidate
    }

    companion object {
        private const val TAG = "HasCapabilitiesHandler"
        private const val CHROME_PARENTAL_CONTROLS = "accountcapabilities/guydolldmfya"

        // RE changes start
        // OneGoogle subscriptionTier (cltg) capability IDs and AI feature scopes gated behind Google One.
        private val GOOGLE_ONE_SUBSCRIPTION_CAP_IDS = setOf(
            "2403", "2404", "2405", "2519", "2520", "2521", "2522", "2523"
        )

        /** Checks whether [account] has an active Google One subscription entitlement in AccountManager. */
        internal fun hasGoogleOneSubscription(
            am: AccountManager,
            account: Account,
            services: Set<String> = am.getUserData(account, UserDataKeys.SERVICES)
                ?.split(',')
                ?.map { it.trim().lowercase() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                .orEmpty()
        ): Boolean = services.any {
            it.equals("googleone", ignoreCase = true) ||
                it.equals("cloudstorage", ignoreCase = true) ||
                it.equals("g1_member", ignoreCase = true)
        } ||
                am.getUserData(account, "service_googleone")?.equals("true", ignoreCase = true) == true ||
                am.getUserData(account, "google_one_subscribed")?.equals("true", ignoreCase = true) == true ||
                am.getUserData(account, "entitlements")?.contains("googleone", ignoreCase = true) == true

        /** Decodes an unpadded Base32 capability identifier into ASCII, returning null if invalid. */
        internal fun decodeBase32Capability(input: String): String? {
            val clean = input.removePrefix("accountcapabilities/").trim().lowercase().removeSuffix("=")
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

        /** Returns true if [rawScope] or its decoded form represents a Google One subscription/AI capability. */
        internal fun isSubscriptionCapabilityScope(
            rawScope: String,
            decoded: String? = decodeBase32Capability(rawScope)
        ): Boolean {
            val rawLower = rawScope.lowercase()
            if (rawLower.contains("googleone") || rawLower.contains("subscription") || rawLower.contains("g1_") ||
                rawLower.contains("storage") || rawLower.contains("ai_tier") || rawLower.contains("premium")
            ) {
                return true
            }
            if (decoded == null) return false
            val decLower = decoded.lowercase()
            if (decLower.contains("googleone") || decLower.contains("subscription") || decLower.contains("g1") ||
                decLower.contains("storage") || decLower.contains("ai_tier") || decLower.contains("premium")
            ) {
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
        // RE changes end

        /**
         * Time window after a successful sync during which duplicate
         * syncOnce calls for the same account are short-circuited. 5 s
         * collapses the burst of concurrent hasCapabilities calls that
         * typically follows first-time account login, while leaving any
         * manual refresh issued more than 5 s later unaffected.
         */
        private const val SYNC_THROTTLE_MS = 5_000L

        /**
         * Per-account mutex. Shared across all [HasCapabilitiesHandler]
         * instances in this process — the handler itself is instantiated
         * per-call in [AuthManagerServiceImpl], so the lock map must be
         * process-scoped. Entries are never removed; the set is bounded by
         * the number of Google accounts on the device (typically 1-3).
         */
        private val accountLocks = ConcurrentHashMap<Account, Any>()

        /** Timestamp (elapsedRealtime) of the most recent successful sync. */
        private val lastSyncAt = ConcurrentHashMap<Account, Long>()
    }
}
