/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package com.google.android.gms.auth.aang;

import android.net.Network;
import android.os.Parcel;

import androidx.annotation.NonNull;

import com.google.android.gms.common.internal.safeparcel.AbstractSafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelable;
import com.google.android.gms.common.internal.safeparcel.SafeParcelableCreatorAndWriter;

import org.microg.gms.common.Hide;

import java.util.List;

@Hide
@SafeParcelable.Class
public class GetTokenRequest extends AbstractSafeParcelable {

    @Field(1)
    public final GoogleAccount account;

    @Field(2)
    public final String consentResult;

    @Field(3)
    public final List<String> oauth2Scopes;

    @Field(4)
    public final List<String> webLoginUrls;

    @Field(5)
    public final List<String> clientLoginScopes;

    @Field(6)
    public final List<String> oauth2TokenIdScopes;

    @Field(7)
    public final int delegationType;

    @Field(8)
    public final String delegateeUserId;

    @Field(9)
    public final boolean ignoreCache;

    @Field(10)
    public final byte[] requestOptions;

    @Field(11)
    public final String clientPackageName;

    @Field(12)
    public final boolean handleNotification;

    @Field(13)
    public final Network network;

    @Field(14)
    public final boolean suppressProgressScreen;

    @Field(15)
    public final int authMode;

    @Constructor
    public GetTokenRequest(
            @Param(1) GoogleAccount account,
            @Param(2) String consentResult,
            @Param(3) List<String> oauth2Scopes,
            @Param(4) List<String> webLoginUrls,
            @Param(5) List<String> clientLoginScopes,
            @Param(6) List<String> oauth2TokenIdScopes,
            @Param(7) int delegationType,
            @Param(8) String delegateeUserId,
            @Param(9) boolean ignoreCache,
            @Param(10) byte[] requestOptions,
            @Param(11) String clientPackageName,
            @Param(12) boolean handleNotification,
            @Param(13) Network network,
            @Param(14) boolean suppressProgressScreen,
            @Param(15) int authMode
    ) {
        this.account = account;
        this.consentResult = consentResult;
        this.oauth2Scopes = oauth2Scopes;
        this.webLoginUrls = webLoginUrls;
        this.clientLoginScopes = clientLoginScopes;
        this.oauth2TokenIdScopes = oauth2TokenIdScopes;
        this.delegationType = delegationType;
        this.delegateeUserId = delegateeUserId;
        this.ignoreCache = ignoreCache;
        this.requestOptions = requestOptions;
        this.clientPackageName = clientPackageName;
        this.handleNotification = handleNotification;
        this.network = network;
        this.suppressProgressScreen = suppressProgressScreen;
        this.authMode = authMode;
    }

    @Override
    public void writeToParcel(@NonNull Parcel dest, int flags) {
        CREATOR.writeToParcel(this, dest, flags);
    }

    public static final SafeParcelableCreatorAndWriter<GetTokenRequest> CREATOR = findCreator(GetTokenRequest.class);
}
