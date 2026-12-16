/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.mdisync

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.os.Parcel
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.common.Feature
import com.google.android.gms.common.api.ApiMetadata
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.google.android.gms.common.internal.ConnectionInfo
import com.google.android.gms.common.internal.GetServiceRequest
import com.google.android.gms.common.internal.IGmsCallbacks
import com.google.android.gms.mdisync.CallerInfo
import com.google.android.gms.mdisync.internal.IMdiSyncCallbacks
import com.google.android.gms.mdisync.internal.IMdiSyncService
import com.google.android.gms.mdisync.internal.SyncRequest
import com.google.android.gms.mdisync.internal.SyncResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.microg.gms.BaseService
import org.microg.gms.auth.AuthConstants
import org.microg.gms.common.GmsService
import org.microg.gms.common.PackageUtils
import org.microg.gms.mdisync.proto.MdiSyncMergedPerson
import org.microg.gms.mdisync.proto.MdiSyncPersonMetadata
import org.microg.gms.mdisync.proto.MdiSyncPersonName
import org.microg.gms.mdisync.proto.MdiSyncPersonPhoto
import org.microg.gms.mdisync.proto.MdiSyncPhotoMetadata
import org.microg.gms.mdisync.proto.MdiSyncProfileEntry
import org.microg.gms.mdisync.proto.MdiSyncProfileResponse
import org.microg.gms.people.OwnerProfileHelper
import org.microg.gms.people.OwnerProfileSnapshot
import org.microg.gms.utils.warnOnTransactionIssues

private const val TAG = "MdiSyncService"

private val MDISYNC_FEATURES = arrayOf(
    Feature("mdisync_gis_backend", 1, true),
    Feature("mdisync_profile_backend", 1, true)
)

class MdiSyncService : BaseService(TAG, GmsService.MDI_SYNC) {
    override fun handleServiceRequest(callback: IGmsCallbacks, request: GetServiceRequest, service: GmsService) {
        val packageName = PackageUtils.getAndCheckCallingPackageWithoutSpoofing(this, request.packageName)
        if (packageName.isNullOrEmpty()) {
            Log.w(TAG, "Rejecting connection with empty calling package: requestPkg=${request.packageName}")
            callback.onPostInitCompleteWithConnectionInfo(CommonStatusCodes.DEVELOPER_ERROR, null, null)
            return
        }
        val account = request.account
        Log.d(TAG, "handleServiceRequest: caller=$packageName, account=${account?.name}")
        callback.onPostInitCompleteWithConnectionInfo(
            CommonStatusCodes.SUCCESS,
            MdiSyncServiceImpl(this, packageName, account, lifecycle).asBinder(),
            ConnectionInfo().apply { features = MDISYNC_FEATURES }
        )
    }
}

internal class MdiSyncServiceImpl(
    private val context: Context,
    private val callingPackage: String,
    private val requestedAccount: Account?,
    override val lifecycle: Lifecycle
) : IMdiSyncService.Stub(), LifecycleOwner {

    override fun sync(
        callbacks: IMdiSyncCallbacks?,
        request: SyncRequest?,
        callerInfo: CallerInfo?,
        apiMetadata: ApiMetadata?
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val account = resolveAccount()
            if (account == null) {
                Log.w(TAG, "sync: missing or unknown account ${requestedAccount?.name} for $callingPackage")
                runCatching {
                    callbacks?.onSyncComplete(
                        Status(CommonStatusCodes.INVALID_ACCOUNT, "Account not available"),
                        null,
                        ApiMetadata.SKIP
                    )
                }
                return@launch
            }

            try {
                val forceRefresh = (request?.opCode ?: 1) > 1
                val snapshot = OwnerProfileHelper.getOrRefreshSnapshot(context, account, forceRefresh)

                val payload = buildProfileResponseBytes(account.name, snapshot)
                Log.d(TAG, "sync: delivering ${payload.size} bytes for ${account.name} (avatar=${!snapshot?.avatarUrl.isNullOrEmpty()})")
                callbacks?.onSyncComplete(Status.SUCCESS, SyncResult(payload), ApiMetadata.SKIP)
            } catch (e: Exception) {
                Log.w(TAG, "sync failed for ${account.name}", e)
                runCatching {
                    callbacks?.onSyncComplete(Status.INTERNAL_ERROR, null, ApiMetadata.SKIP)
                }
            }
        }
    }

    private fun resolveAccount(): Account? {
        val target = requestedAccount ?: return null
        val am = AccountManager.get(context)
        return am.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE).firstOrNull {
            it.name.equals(target.name, ignoreCase = true)
        }
    }

    private fun buildProfileResponseBytes(accountName: String, snapshot: OwnerProfileSnapshot?): ByteArray {
        val am = AccountManager.get(context)
        val gaiaId = snapshot?.gaiaId ?: am.getUserData(Account(accountName, AuthConstants.DEFAULT_ACCOUNT_TYPE), "GoogleUserId")
        val displayName = snapshot?.displayName?.takeIf { it.isNotEmpty() }
            ?: accountName.substringBefore('@')

        val person = MdiSyncMergedPerson(
            metadata = listOfNotNull(gaiaId?.takeIf { it.isNotEmpty() }?.let { MdiSyncPersonMetadata(userId = it) }),
            name = listOf(
                MdiSyncPersonName(
                    displayName = displayName,
                    givenName = snapshot?.givenName?.takeIf { it.isNotEmpty() },
                    familyName = snapshot?.familyName?.takeIf { it.isNotEmpty() }
                )
            ),
            photo = listOfNotNull(
                snapshot?.avatarUrl?.takeIf { it.isNotEmpty() }?.let { url ->
                    MdiSyncPersonPhoto(
                        metadata = MdiSyncPhotoMetadata(primary = true),
                        url = url,
                        isDefault = false
                    )
                }
            )
        )

        val response = MdiSyncProfileResponse(
            entries = listOf(MdiSyncProfileEntry(person = person))
        )
        return MdiSyncProfileResponse.ADAPTER.encode(response)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        warnOnTransactionIssues(code, reply, flags, TAG) { super.onTransact(code, data, reply, flags) }
}
