package org.readaloud.app

import android.os.Bundle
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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            ReadAloudTheme {
                ReadAloudApp(
                    searchViewModel = searchViewModel,
                    miniPlayerViewModel = miniPlayerViewModel,
                )
            }
        }
    }
}