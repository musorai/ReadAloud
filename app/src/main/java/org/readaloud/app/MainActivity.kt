// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import org.readaloud.app.ui.navigation.ReadAloudApp
import org.readaloud.app.ui.screens.miniplayer.MiniPlayerViewModel
import org.readaloud.app.ui.screens.search.SearchViewModel
import org.readaloud.app.ui.theme.ReadAloudTheme

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /**
     * Activity-scoped (not nav-entry-scoped) so the search query, active genres,
     * and results survive tab switches. Tab entries get popped when visiting
     * other tabs; entry-scoped ViewModels would lose the user's place.
     */
    val searchViewModel: SearchViewModel by viewModels()

    /** Shell-level: the mini-player outlives tab switches and detail pushes. */
    val miniPlayerViewModel: MiniPlayerViewModel by viewModels()

    private var sharedImport by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) acceptSharedFile(intent)
        setContent {
            ReadAloudTheme {
                ReadAloudApp(
                    searchViewModel = searchViewModel,
                    miniPlayerViewModel = miniPlayerViewModel,
                    sharedImport = sharedImport,
                    onSharedImportOpened = { sharedImport = null },
                    onSharedImportCancelled = ::finish,
                )
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptSharedFile(intent)
    }

    private fun acceptSharedFile(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        @Suppress("DEPRECATION")
        val uri = org.readaloud.app.util.catching {
            (intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? Uri)
                ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
        }.getOrNull()
        sharedImport = uri?.takeIf { it.scheme == "content" }
    }
}
