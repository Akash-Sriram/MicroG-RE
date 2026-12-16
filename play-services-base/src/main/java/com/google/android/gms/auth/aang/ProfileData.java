/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package com.google.android.gms.auth.aang;

import android.os.Parcel;

import androidx.annotation.NonNull;

import com.google.android.gms.common.internal.safeparcel.AbstractSafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelableCreatorAndWriter;

import org.microg.gms.common.Hide;

@Hide
@SafeParcelable.Class
public class ProfileData extends AbstractSafeParcelable {

    @Field(1)
    public final String displayName;

    @Field(3)
    public final String givenName;

    @Field(4)
    public final String familyName;

    @Field(5)
    public final String avatarUrl;

    @Field(6)
    public final byte[] rawProfile;

    @Constructor
    public ProfileData(
            @Param(1) String displayName,
            @Param(3) String givenName,
            @Param(4) String familyName,
            @Param(5) String avatarUrl,
            @Param(6) byte[] rawProfile
    ) {
        this.displayName = displayName;
        this.givenName = givenName;
        this.familyName = familyName;
        this.avatarUrl = avatarUrl;
        this.rawProfile = rawProfile;
    }

    @Override
    public void writeToParcel(@NonNull Parcel dest, int flags) {
        CREATOR.writeToParcel(this, dest, flags);
    }

    public static final SafeParcelableCreatorAndWriter<ProfileData> CREATOR = findCreator(ProfileData.class);
}
