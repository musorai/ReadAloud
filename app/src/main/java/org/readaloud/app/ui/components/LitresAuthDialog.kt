// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.components

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.readaloud.app.R

/**
 * The Litres WebView sign-in dialog (LITRES_PROVIDER_DESIGN 9, plan LI4.1):
 * loads the store's own login page in a WebView - the app never handles
 * credentials (LI0.4: scripted logins are rejected by the store's edge; a
 * real browser engine is the only working flow). The [authState] flips to
 * SignedIn when the manager's harvest poller finds the session cookie - the
 * dialog closes itself via [onAuthenticated]; dismissal without completion
 * cancels the Connecting state via [onDismiss].
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LitresAuthDialog(
    authState: org.readaloud.app.data.remote.litres.LitresAuthManager.State,
    onAuthenticated: () -> Unit,
    onDismiss: () -> Unit,
) {
    val signedIn = authState == org.readaloud.app.data.remote.litres.LitresAuthManager.State.SignedIn
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_litres_sign_in)) },
        text = {
            if (signedIn) {
                Text(stringResource(R.string.settings_litres_signed_in_chip))
            } else {
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(520.dp),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            loadUrl("https://www.litres.ru/auth/login/")
                        }
                    },
                )
            }
        },
        confirmButton = {
            if (signedIn) {
                TextButton(onClick = onAuthenticated) {
                    Text(stringResource(R.string.settings_litres_done))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_litres_cancel))
            }
        },
    )
}
