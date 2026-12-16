/*
 * SPDX-FileCopyrightText: 2023 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package org.microg.gms.moduleinstall

import android.os.Bundle
import android.util.Log
import com.google.android.gms.common.Feature
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.google.android.gms.common.api.internal.IStatusCallback
import com.google.android.gms.common.internal.ConnectionInfo
import com.google.android.gms.common.internal.GetServiceRequest
import com.google.android.gms.common.internal.IGmsCallbacks
import com.google.android.gms.common.moduleinstall.ModuleAvailabilityResponse
import com.google.android.gms.common.moduleinstall.ModuleAvailabilityResponse.AvailabilityStatus.STATUS_ALREADY_AVAILABLE
import com.google.android.gms.common.moduleinstall.ModuleAvailabilityResponse.AvailabilityStatus.STATUS_UNKNOWN_MODULE
import com.google.android.gms.common.moduleinstall.ModuleInstallIntentResponse
import com.google.android.gms.common.moduleinstall.ModuleInstallResponse
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusCodes
import com.google.android.gms.common.moduleinstall.internal.ApiFeatureRequest
import com.google.android.gms.common.moduleinstall.internal.IModuleInstallCallbacks
import com.google.android.gms.common.moduleinstall.internal.IModuleInstallService
import com.google.android.gms.common.moduleinstall.internal.IModuleInstallStatusListener
import org.microg.gms.BaseService
import org.microg.gms.common.GmsService

private const val TAG = "ModuleInstall"

class ModuleInstallService : BaseService(TAG, GmsService.MODULE_INSTALL) {
    override fun handleServiceRequest(callback: IGmsCallbacks, request: GetServiceRequest, service: GmsService) {
        val binder = ModuleInstallServiceImpl().asBinder()
        callback.onPostInitCompleteWithConnectionInfo(CommonStatusCodes.SUCCESS, binder, ConnectionInfo().apply {
            features = arrayOf(Feature("moduleinstall", 7))
        })
    }
}

class ModuleInstallServiceImpl : IModuleInstallService.Stub() {
    override fun areModulesAvailable(callbacks: IModuleInstallCallbacks?, request: ApiFeatureRequest?) {
        val available = areFeaturesLocallyAvailable(request?.features)
        Log.d(TAG, "areModulesAvailable: features=${request?.features?.map { "${it.name}:${it.version}" }} -> $available")
        val response = if (available) {
            ModuleAvailabilityResponse(true, STATUS_ALREADY_AVAILABLE)
        } else {
            ModuleAvailabilityResponse(false, STATUS_UNKNOWN_MODULE)
        }
        runCatching { callbacks?.onModuleAvailabilityResponse(Status.SUCCESS, response) }
    }

    override fun installModules(callbacks: IModuleInstallCallbacks?, request: ApiFeatureRequest?, listener: IModuleInstallStatusListener?) {
        val available = areFeaturesLocallyAvailable(request?.features)
        Log.d(TAG, "installModules: features=${request?.features?.map { "${it.name}:${it.version}" }} -> available=$available")
        if (available) {
            runCatching { callbacks?.onModuleInstallResponse(Status.SUCCESS, ModuleInstallResponse(0, true)) }
        } else {
            runCatching {
                callbacks?.onModuleInstallResponse(
                    Status(ModuleInstallStatusCodes.UNKNOWN_MODULE, "Requested module is not available"),
                    ModuleInstallResponse(0, true)
                )
            }
        }
    }

    override fun getInstallModulesIntent(callbacks: IModuleInstallCallbacks?, request: ApiFeatureRequest?) {
        Log.d(TAG, "getInstallModulesIntent: features=${request?.features?.map { "${it.name}:${it.version}" }}")
        runCatching {
            callbacks?.onModuleInstallIntentResponse(
                Status(ModuleInstallStatusCodes.UNKNOWN_MODULE, "Module install intent unavailable"),
                ModuleInstallIntentResponse(null)
            )
        }
    }

    override fun releaseModules(callback: IStatusCallback?, request: ApiFeatureRequest?) {
        Log.d(TAG, "releaseModules: features=${request?.features?.map { "${it.name}:${it.version}" }}")
        runCatching { callback?.onResult(Status.SUCCESS) }
    }

    override fun unregisterListener(callback: IStatusCallback?, listener: IModuleInstallStatusListener?) {
        Log.d(TAG, "unregisterListener")
        runCatching { callback?.onResult(Status.SUCCESS) }
    }

    private fun areFeaturesLocallyAvailable(features: List<Feature>?): Boolean {
        if (features.isNullOrEmpty()) return true
        return features.all { feature ->
            val name = feature.name?.takeIf { it.isNotEmpty() } ?: return@all false
            findLocalModuleVersion(name) >= feature.version
        }
    }

    private fun findLocalModuleVersion(featureName: String): Long {
        val candidates = listOf(
            featureName,
            "com.google.android.gms.$featureName",
            "com.google.android.gms.${featureName.replace('.', '_')}"
        )
        for (moduleId in candidates) {
            try {
                val descriptor = Class.forName("com.google.android.gms.dynamite.descriptors.$moduleId.ModuleDescriptor")
                return descriptor.getDeclaredField("MODULE_VERSION").getInt(null).toLong()
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}