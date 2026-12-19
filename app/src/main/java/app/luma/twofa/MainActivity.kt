package app.luma.twofa

import android.graphics.Color.BLACK
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private val model: AccountsModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge(SystemBarStyle.dark(BLACK), SystemBarStyle.dark(BLACK))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = Color.Black, surface = Color(0xff131314), surfaceContainer = Color(0xff151516),
                onSurface = Bright, onSurfaceVariant = Quiet, primary = Bright, onPrimary = Color.Black,
                error = Red, outline = Color(0xff65656b)
            )) {
                AccountsScreen(model) {
                    model.endSession()
                    finishAndRemoveTask()
                }
            }
        }
    }
}
