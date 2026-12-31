// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.detail

import org.readaloud.app.domain.model.DownloadDestination

enum class DestinationAction { SHEET, DEVICE, SERVER, BOTH }

/**
 * Pure resolution of what a whole-book Download tap does (Phase 9 Task 9.4):
 * server books and unconfigured setups cache to device; a remembered default
 * acts directly; otherwise the destination sheet opens.
 */
fun resolveDownloadAction(
    sourceIsServer: Boolean,
    serverConfigured: Boolean,
    destination: DownloadDestination,
    remember: Boolean,
): DestinationAction {
    if (sourceIsServer || !serverConfigured) return DestinationAction.DEVICE
    if (destination == DownloadDestination.ASK && !remember) return DestinationAction.SHEET
    return when (destination) {
        DownloadDestination.DEVICE -> DestinationAction.DEVICE
        DownloadDestination.SERVER -> DestinationAction.SERVER
        DownloadDestination.BOTH -> DestinationAction.BOTH
        DownloadDestination.ASK -> DestinationAction.DEVICE
    }
}