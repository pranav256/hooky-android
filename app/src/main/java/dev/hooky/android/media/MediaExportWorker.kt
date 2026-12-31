package dev.hooky.android.media

import android.content.Context
import androidx.work.WorkerParameters

// WorkManager persists this class name for unfinished exports.
@androidx.media3.common.util.UnstableApi
class MediaExportWorker(context: Context, parameters: WorkerParameters) :
    dev.pivocut.android.media.MediaExportWorker(context, parameters)
