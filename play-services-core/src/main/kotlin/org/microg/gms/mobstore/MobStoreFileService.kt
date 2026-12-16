/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.mobstore

import android.content.Context
import android.net.Uri
import android.os.Parcel
import android.os.ParcelFileDescriptor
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
import com.google.android.gms.mobstore.DeleteFileRequest
import com.google.android.gms.mobstore.IMobStoreFileCallbacks
import com.google.android.gms.mobstore.IMobStoreFileService
import com.google.android.gms.mobstore.OpenFileDescriptorRequest
import com.google.android.gms.mobstore.OpenFileDescriptorResponse
import com.google.android.gms.mobstore.RenameRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.microg.gms.BaseService
import org.microg.gms.common.GmsService
import org.microg.gms.common.PackageUtils
import org.microg.gms.utils.warnOnTransactionIssues
import java.io.File

private const val TAG = "MobStoreFileService"
private const val STATUS_FILE_NOT_FOUND = 33500

private val MOBSTORE_FEATURES = arrayOf(
    Feature("mdd_download_right_now", 1, true),
    Feature("mdd_delayed_download", 1, true),
    Feature("mobstore_write_api", 1, true),
    Feature("mobstore_rename", 1, true),
    Feature("icing_get_document", 1, true)
)

class MobStoreFileService : BaseService(TAG, GmsService.MOBSTORE_FILE) {
    override fun handleServiceRequest(callback: IGmsCallbacks, request: GetServiceRequest, service: GmsService) {
        val packageName = PackageUtils.getAndCheckCallingPackageWithoutSpoofing(this, request.packageName)
        if (packageName.isNullOrEmpty()) {
            Log.w(TAG, "Rejecting connection with empty calling package: requestPkg=${request.packageName}")
            callback.onPostInitCompleteWithConnectionInfo(CommonStatusCodes.DEVELOPER_ERROR, null, null)
            return
        }
        Log.d(TAG, "handleServiceRequest: caller=$packageName, features=${request.apiFeatures?.map { it.name }}")
        callback.onPostInitCompleteWithConnectionInfo(
            CommonStatusCodes.SUCCESS,
            MobStoreFileServiceImpl(this, packageName, lifecycle).asBinder(),
            ConnectionInfo().apply { features = MOBSTORE_FEATURES }
        )
    }
}

internal class MobStoreFileServiceImpl(
    private val context: Context,
    private val callingPackage: String,
    override val lifecycle: Lifecycle
) : IMobStoreFileService.Stub(), LifecycleOwner {

    private val callerRoot: File by lazy {
        File(File(context.filesDir, "mobstore"), sanitizeSegment(callingPackage)).canonicalFile
    }

    override fun openFileDescriptor(
        callbacks: IMobStoreFileCallbacks?,
        request: OpenFileDescriptorRequest?,
        apiMetadata: ApiMetadata?
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val uri = request?.uri
            val mode = request?.mode ?: -1
            if (uri == null) {
                runCatching {
                    callbacks?.onFileDescriptorOpened(
                        Status(CommonStatusCodes.INVALID_ARGUMENT, "Missing URI"),
                        null,
                        ApiMetadata.SKIP
                    )
                }
                return@launch
            }
            var pfd: ParcelFileDescriptor? = null
            try {
                val target = resolveCallerFile(uri)
                when (mode) {
                    OpenFileDescriptorRequest.MODE_READ -> {
                        if (!target.isFile) {
                            Log.d(TAG, "openFileDescriptor(READ): missing $uri for $callingPackage")
                            callbacks?.onFileDescriptorOpened(
                                Status(STATUS_FILE_NOT_FOUND, "File not found: $uri"),
                                null,
                                ApiMetadata.SKIP
                            )
                            return@launch
                        }
                        pfd = ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
                    }

                    OpenFileDescriptorRequest.MODE_WRITE -> {
                        val parent = target.parentFile
                        check(parent == null || parent.exists() || parent.mkdirs()) {
                            "Failed to create parent directory for $uri"
                        }
                        val openFlags = ParcelFileDescriptor.MODE_READ_WRITE or
                            ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE
                        pfd = ParcelFileDescriptor.open(target, openFlags)
                    }

                    else -> {
                        callbacks?.onFileDescriptorOpened(
                            Status(CommonStatusCodes.INVALID_ARGUMENT, "Unsupported mode: $mode"),
                            null,
                            ApiMetadata.SKIP
                        )
                        return@launch
                    }
                }
                Log.d(TAG, "openFileDescriptor(mode=$mode): caller=$callingPackage uri=$uri")
                callbacks?.onFileDescriptorOpened(Status.SUCCESS, OpenFileDescriptorResponse(pfd), ApiMetadata.SKIP)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Invalid MobStore URI for $callingPackage: $uri", e)
                runCatching {
                    callbacks?.onFileDescriptorOpened(
                        Status(CommonStatusCodes.INVALID_ARGUMENT, e.message ?: "Invalid URI"),
                        null,
                        ApiMetadata.SKIP
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "openFileDescriptor failed for $callingPackage: $uri", e)
                runCatching {
                    callbacks?.onFileDescriptorOpened(Status.INTERNAL_ERROR, null, ApiMetadata.SKIP)
                }
            } finally {
                runCatching { pfd?.close() }
            }
        }
    }

    override fun deleteFile(
        callbacks: IMobStoreFileCallbacks?,
        request: DeleteFileRequest?,
        apiMetadata: ApiMetadata?
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val uri = request?.uri
            if (uri == null) {
                runCatching {
                    callbacks?.onFileDeleted(Status(CommonStatusCodes.INVALID_ARGUMENT, "Missing URI"), ApiMetadata.SKIP)
                }
                return@launch
            }
            val status = try {
                val target = resolveCallerFile(uri)
                when {
                    !target.exists() -> Status(STATUS_FILE_NOT_FOUND, "File not found: $uri")
                    target.delete() -> {
                        Log.d(TAG, "deleteFile: caller=$callingPackage uri=$uri")
                        Status.SUCCESS
                    }
                    else -> Status.INTERNAL_ERROR
                }
            } catch (e: IllegalArgumentException) {
                Status(CommonStatusCodes.INVALID_ARGUMENT, e.message ?: "Invalid URI")
            } catch (e: Exception) {
                Log.w(TAG, "deleteFile failed for $callingPackage: $uri", e)
                Status.INTERNAL_ERROR
            }
            runCatching { callbacks?.onFileDeleted(status, ApiMetadata.SKIP) }
        }
    }

    override fun rename(
        callbacks: IMobStoreFileCallbacks?,
        request: RenameRequest?,
        apiMetadata: ApiMetadata?
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val srcUri = request?.srcUri
            val dstUri = request?.dstUri
            if (srcUri == null || dstUri == null) {
                runCatching {
                    callbacks?.onRenamed(Status(CommonStatusCodes.INVALID_ARGUMENT, "Missing source or destination URI"), ApiMetadata.SKIP)
                }
                return@launch
            }
            val status = try {
                val src = resolveCallerFile(srcUri)
                val dst = resolveCallerFile(dstUri)
                if (!src.isFile) {
                    Status(STATUS_FILE_NOT_FOUND, "File not found: $srcUri")
                } else {
                    val parent = dst.parentFile
                    check(parent == null || parent.exists() || parent.mkdirs()) {
                        "Failed to create destination directory"
                    }
                    if (dst.exists()) dst.delete()
                    if (src.renameTo(dst)) {
                        Log.d(TAG, "rename: caller=$callingPackage $srcUri -> $dstUri")
                        Status.SUCCESS
                    } else {
                        Status.INTERNAL_ERROR
                    }
                }
            } catch (e: IllegalArgumentException) {
                Status(CommonStatusCodes.INVALID_ARGUMENT, e.message ?: "Invalid URI")
            } catch (e: Exception) {
                Log.w(TAG, "rename failed for $callingPackage: $srcUri -> $dstUri", e)
                Status.INTERNAL_ERROR
            }
            runCatching { callbacks?.onRenamed(status, ApiMetadata.SKIP) }
        }
    }

    private fun resolveCallerFile(uri: Uri): File {
        val scheme = sanitizeSegment(uri.scheme?.takeIf { it.isNotEmpty() } ?: "android")
        val authority = sanitizeSegment(uri.authority?.takeIf { it.isNotEmpty() } ?: "default")
        val segments = uri.pathSegments.filter { it.isNotEmpty() }
        require(segments.isNotEmpty()) { "URI has no file path: $uri" }

        var current = File(File(callerRoot, scheme), authority)
        for (segment in segments) {
            require(segment != "." && segment != "..") { "Path traversal is not allowed: $uri" }
            current = File(current, sanitizeSegment(segment))
        }
        val canonical = current.canonicalFile
        require(canonical.path.startsWith(callerRoot.path + File.separator)) {
            "Resolved path escapes caller root: $uri"
        }
        return canonical
    }

    private fun sanitizeSegment(segment: String): String {
        val cleaned = segment.replace('/', '_').replace('\\', '_').replace('\u0000', '_')
        require(cleaned.isNotEmpty() && cleaned != "." && cleaned != "..") { "Invalid path segment" }
        return cleaned
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        warnOnTransactionIssues(code, reply, flags, TAG) { super.onTransact(code, data, reply, flags) }
}
