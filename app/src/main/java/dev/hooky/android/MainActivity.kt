package dev.hooky.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.hooky.android.integration.GeminiHookyAnalyzer
import dev.hooky.android.integration.KotlinHookyDomain
import dev.hooky.android.ui.HookyApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HookyApp(
                repository = (application as HookyApplication).repository,
                analyzer = GeminiHookyAnalyzer(applicationContext),
                domain = KotlinHookyDomain(),
            )
        }
    }
}
