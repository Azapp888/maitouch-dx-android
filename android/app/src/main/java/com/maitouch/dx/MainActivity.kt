package com.maitouch.dx

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.maitouch.dx.audio.AudioEngine
import com.maitouch.dx.ui.MainViewModel
import com.maitouch.dx.ui.MaiTouchApp
import com.maitouch.dx.ui.MaiTouchTheme

/**
 * Single-Activity entry point.
 *
 *  - `WindowCompat.setDecorFitsSystemWindows(window, false)` (edge-to-edge) + immersive sticky
 *    system bars, like the full-screen web PWA.
 *  - `android:resizeableActivity="true"` and no orientation lock live in AndroidManifest.xml, so
 *    phones, tablets, foldables and split-screen all resize the playfield (ViewportMapper adapts).
 *  - Compose UI: SongSelect ↔ Game with Settings / Result dialogs ([MaiTouchApp]).
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Edge-to-edge: the Compose canvas (MaiBackdrop / GameScreen) owns every pixel; the window
        // background matches the ink canvas bottom colour (MaiColors.BgBottom) so cutout / gesture
        // areas never flash white or a mismatched navy.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setBackgroundDrawable(ColorDrawable(0xFF04070F.toInt()))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        applyImmersive()

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            MaiTouchTheme {
                MaiTouchApp(viewModel = viewModel, windowSizeClass = windowSizeClass)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    private fun applyImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        // Dark Maicity canvas → always light system icons on transient bars.
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onDestroy() {
        if (isFinishing) {
            // AudioEngine is a process-wide singleton; release its ExoPlayers/SoundPool with the UI.
            AudioEngine.get(applicationContext).release()
        }
        super.onDestroy()
    }
}
