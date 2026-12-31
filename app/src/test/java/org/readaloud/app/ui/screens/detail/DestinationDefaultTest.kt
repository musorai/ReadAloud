// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Test
import org.readaloud.app.domain.model.DownloadDestination

class DestinationDefaultTest {

    @Test
    fun serverBooksAlwaysCacheToDevice() {
        assertEquals(
            DestinationAction.DEVICE,
            resolveDownloadAction(
                sourceIsServer = true,
                serverConfigured = true,
                destination = DownloadDestination.SERVER,
                remember = false,
            ),
        )
    }

    @Test
    fun unconfiguredFallsBackToDevice() {
        assertEquals(
            DestinationAction.DEVICE,
            resolveDownloadAction(
                sourceIsServer = false,
                serverConfigured = false,
                destination = DownloadDestination.BOTH,
                remember = true,
            ),
        )
    }

    @Test
    fun askWithoutRememberOpensSheet() {
        assertEquals(
            DestinationAction.SHEET,
            resolveDownloadAction(
                sourceIsServer = false,
                serverConfigured = true,
                destination = DownloadDestination.ASK,
                remember = false,
            ),
        )
    }

    @Test
    fun rememberedAskNeverHappensButFallsToDevice() {
        assertEquals(
            DestinationAction.DEVICE,
            resolveDownloadAction(
                sourceIsServer = false,
                serverConfigured = true,
                destination = DownloadDestination.ASK,
                remember = true,
            ),
        )
    }

    @Test
    fun rememberedDestinationActsDirectly() {
        assertEquals(
            DestinationAction.SERVER,
            resolveDownloadAction(
                sourceIsServer = false,
                serverConfigured = true,
                destination = DownloadDestination.SERVER,
                remember = true,
            ),
        )
        assertEquals(
            DestinationAction.BOTH,
            resolveDownloadAction(
                sourceIsServer = false,
                serverConfigured = true,
                destination = DownloadDestination.BOTH,
                remember = true,
            ),
        )
    }
}