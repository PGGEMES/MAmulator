package org.classicmac.app

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import org.classicmac.app.emulator.MacSurfaceView
import org.classicmac.app.ui.ClassicMacApp

class MainActivity : ComponentActivity() {
    private val model by viewModels<ClassicMacViewModel>()
    internal var emulatorSurface: MacSurfaceView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ClassicMacApp(this, model, ::rotate) }
    }

    override fun onResume() {
        super.onResume()
        model.setForeground(true)
    }

    override fun onPause() {
        model.setForeground(false)
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val surface = emulatorSurface
        if (surface != null && model.playing && surface.handleVolumeKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun rotate() {
        requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }
}
