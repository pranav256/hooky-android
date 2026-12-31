package dev.pivocut.android.storage

import android.content.Context

class AnalysisSettings(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "hooky_analysis_settings",
        Context.MODE_PRIVATE,
    )

    fun getModel(): String = preferences.getString("gemini_model", DEFAULT_GEMINI_MODEL)
        ?: DEFAULT_GEMINI_MODEL

    fun alternateModel(): String? = preferences.getString("alternate_model", null)

    fun setModel(value: String, backup: String = alternateModel().orEmpty()) {
        val model = validatedModelName(value)
        val alternate = if (backup.isBlank()) null else validatedModelName(backup)
        check(preferences.edit().putString("gemini_model", model).putString("alternate_model", alternate).commit()) {
            "The Gemini models could not be saved. Try again."
        }
    }

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"
    }
}

internal fun validatedModelName(value: String): String {
    val model = value.trim()
    require(model.isNotEmpty() && model.all {
        it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-"
    }) {
        "Enter a model name using letters, numbers, dots, underscores, or hyphens."
    }
    return model
}
