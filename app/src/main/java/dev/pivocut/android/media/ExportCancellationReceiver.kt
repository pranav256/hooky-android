package dev.pivocut.android.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
open class ExportCancellationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val jobId = intent.getStringExtra(MediaExportWorker.KEY_JOB_ID) ?: return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val workId = intent.getStringExtra("workId")
                if (intent.data?.host == "studio") dev.pivocut.android.integration.MakeClipsWorker.cancel(appContext, jobId, workId)
                else MediaExportWorker.cancel(appContext, jobId, workId)
            } catch (error: Exception) {
                Log.e("PivocutExports", "Unable to cancel export", error)
            } finally {
                pending.finish()
            }
        }
    }
}
