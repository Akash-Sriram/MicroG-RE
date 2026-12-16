/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package com.google.android.gms.mobstore;

import android.net.Uri;
import android.os.Parcel;

import androidx.annotation.NonNull;

import com.google.android.gms.common.internal.safeparcel.AbstractSafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelableCreatorAndWriter;

import org.microg.gms.common.Hide;

@Hide
@SafeParcelable.Class
public class RenameRequest extends AbstractSafeParcelable {

    @Field(1)
    public final Uri srcUri;

    @Field(2)
    public final Uri dstUri;

    @Constructor
    public RenameRequest(@Param(1) Uri srcUri, @Param(2) Uri dstUri) {
        this.srcUri = srcUri;
        this.dstUri = dstUri;
    }

    @Override
    public void writeToParcel(@NonNull Parcel dest, int flags) {
        CREATOR.writeToParcel(this, dest, flags);
    }

    public static final SafeParcelableCreatorAndWriter<RenameRequest> CREATOR = findCreator(RenameRequest.class);
}
