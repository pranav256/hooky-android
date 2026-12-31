package dev.pivocut.android.source

internal fun <T> List<T>.selectDownloadStream(height: (T) -> Int): T? =
    filter { height(it) in 1..144 }.maxByOrNull(height)
        ?: filter { height(it) > 0 }.minByOrNull(height)
