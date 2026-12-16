/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package com.google.android.gms.mdisync;

import android.os.Parcel;

import androidx.annotation.NonNull;

import com.google.android.gms.common.internal.safeparcel.AbstractSafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelableCreatorAndWriter;

import org.microg.gms.common.Hide;

@Hide
@SafeParcelable.Class
public class CallerInfo extends AbstractSafeParcelable {

    @Field(1)
    public final String profileName;

    @Field(2)
    public final long versionCode;

    @Constructor
    public CallerInfo(@Param(1) String profileName, @Param(2) long versionCode) {
        this.profileName = profileName;
        this.versionCode = versionCode;
    }

    @Override
    public void writeToParcel(@NonNull Parcel dest, int flags) {
        CREATOR.writeToParcel(this, dest, flags);
    }

    public static final SafeParcelableCreatorAndWriter<CallerInfo> CREATOR = findCreator(CallerInfo.class);
}
