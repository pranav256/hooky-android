package dev.hooky.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import dev.hooky.android.integration.GeminiHookyAnalyzer
import dev.hooky.android.ui.HookyApp
import dev.hooky.android.ui.KotlinHookyDomain

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.rgb(42, 24, 16)),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.rgb(255, 244, 207), android.graphics.Color.rgb(42, 24, 16)),
        )
        setContent {
            HookyApp(
                repository = (application as HookyApplication).repository,
                analyzer = GeminiHookyAnalyzer(applicationContext),
                domain = KotlinHookyDomain(),
            )
        }
    }
}
