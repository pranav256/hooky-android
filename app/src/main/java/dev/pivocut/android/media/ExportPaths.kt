package dev.pivocut.android.media

import java.io.File

// Retain old staging files and exports without moving user media.
internal fun exportDirectories(movies: File?, files: File): List<File> =
    listOfNotNull(movies, File(files, "exports")).flatMap { root ->
        listOf(File(root, "Pivocut"), File(root, "Hooky"))
    }
