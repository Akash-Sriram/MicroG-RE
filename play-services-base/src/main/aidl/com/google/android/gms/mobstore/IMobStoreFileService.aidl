/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 */

package com.google.android.gms.mobstore;

import com.google.android.gms.common.api.ApiMetadata;
import com.google.android.gms.mobstore.DeleteFileRequest;
import com.google.android.gms.mobstore.IMobStoreFileCallbacks;
import com.google.android.gms.mobstore.OpenFileDescriptorRequest;
import com.google.android.gms.mobstore.RenameRequest;

interface IMobStoreFileService {
    oneway void openFileDescriptor(IMobStoreFileCallbacks callbacks, in OpenFileDescriptorRequest request, in ApiMetadata apiMetadata) = 0;
    oneway void deleteFile(IMobStoreFileCallbacks callbacks, in DeleteFileRequest request, in ApiMetadata apiMetadata) = 1;
    oneway void rename(IMobStoreFileCallbacks callbacks, in RenameRequest request, in ApiMetadata apiMetadata) = 2;
}
