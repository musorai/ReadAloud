package org.readaloud.app.data.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.readaloud.app.domain.repository.ServerCopyRepository

/** Cancels an in-flight copy job from the notification action. */
@AndroidEntryPoint
class AbsCopyCancelReceiver : BroadcastReceiver() {

    @Inject lateinit var serverCopyRepository: ServerCopyRepository

    override fun onReceive(context: Context, intent: Intent) {
        val bookKey = intent.getStringExtra(EXTRA_BOOK_KEY) ?: return
        AbsCopyWorker.cancel(context, bookKey)
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            // A suspend repository call with an unknown failure mode: catching
            // (rule 0.2) captures the failure and still lets the receiver
            // finish. Nothing cancels this ad-hoc scope.
            org.readaloud.app.util.catching { serverCopyRepository.delete(bookKey) }
            pendingResult.finish()
        }
    }

    companion object {
        const val EXTRA_BOOK_KEY = "book_key"

        fun intent(context: Context, bookKey: String): Intent =
            Intent(context, AbsCopyCancelReceiver::class.java).putExtra(EXTRA_BOOK_KEY, bookKey)
    }
}