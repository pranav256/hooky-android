package dev.hooky.android.integration

import android.content.Context
import androidx.work.WorkerParameters

// WorkManager persists this class name for unfinished jobs.
@androidx.media3.common.util.UnstableApi
class MakeClipsWorker(context: Context, parameters: WorkerParameters) :
    dev.pivocut.android.integration.MakeClipsWorker(context, parameters)
