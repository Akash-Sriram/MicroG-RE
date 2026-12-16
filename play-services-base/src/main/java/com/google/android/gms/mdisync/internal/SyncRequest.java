/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package com.google.android.gms.mdisync.internal;

import android.os.Parcel;

import androidx.annotation.NonNull;

import com.google.android.gms.common.internal.safeparcel.AbstractSafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelableCreatorAndWriter;
import com.google.android.gms.mdisync.SyncOptions;

import org.microg.gms.common.Hide;

@Hide
@SafeParcelable.Class
public class SyncRequest extends AbstractSafeParcelable {

    @Field(1)
    public final int opCode;

    @Field(2)
    public final byte[] data;

    @Field(3)
    public final SyncOptions options;

    @Field(4)
    public final long timestampMillis;

    @Constructor
    public SyncRequest(
            @Param(1) int opCode,
            @Param(2) byte[] data,
            @Param(3) SyncOptions options,
            @Param(4) long timestampMillis
    ) {
        this.opCode = opCode;
        this.data = data;
        this.options = options;
        this.timestampMillis = timestampMillis;
    }

    @Override
    public void writeToParcel(@NonNull Parcel dest, int flags) {
        CREATOR.writeToParcel(this, dest, flags);
    }

    public static final SafeParcelableCreatorAndWriter<SyncRequest> CREATOR = findCreator(SyncRequest.class);
}
