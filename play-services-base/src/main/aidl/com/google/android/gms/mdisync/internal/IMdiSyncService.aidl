/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package com.google.android.gms.mdisync.internal;

import com.google.android.gms.common.api.ApiMetadata;
import com.google.android.gms.mdisync.CallerInfo;
import com.google.android.gms.mdisync.internal.IMdiSyncCallbacks;
import com.google.android.gms.mdisync.internal.SyncRequest;

interface IMdiSyncService {
    void sync(IMdiSyncCallbacks callbacks, in SyncRequest request, in CallerInfo callerInfo, in ApiMetadata apiMetadata) = 0;
}
