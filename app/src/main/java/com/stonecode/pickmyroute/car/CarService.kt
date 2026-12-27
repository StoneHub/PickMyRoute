package com.stonecode.pickmyroute.car

import android.app.Presentation
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.validation.HostValidator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.stonecode.pickmyroute.App
import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.ui.MapHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The app on the truck's screen, through Android Auto. */
class CarService : CarAppService() {
    override fun onCreateSession() = CarSession()

    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(this).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()
}

/**
 * One connection to the truck. The drive itself lives in [App.session], shared with the phone, so a drive
 * started on either one shows on both.
 */
class CarSession : Session(), SavedStateRegistryOwner {
    private val savedState = SavedStateRegistryController.create(this).apply { performRestore(null) }
    override val savedStateRegistry get() = savedState.savedStateRegistry

    val app get() = carContext.applicationContext as App
    val here = MutableStateFlow<LatLon?>(null)
    val map = MapHandle()
    var dark by mutableStateOf(false)
        private set

    /** The drive being looked at before it starts. */
    var looking by mutableStateOf<Pair<Drive, Route?>?>(null)

    private var gps: Job? = null

    override fun onCreateScreen(intent: Intent): Screen {
        dark = carContext.isDarkMode
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(CarSurface())
        watchLocation()
        lifecycleScope.launch {
            app.session.state.map { it != null }.distinctUntilChanged().collect { driving ->
                val screens = carContext.getCarService(ScreenManager::class.java)
                if (driving) screens.push(DrivingScreen(this@CarSession)) else screens.popToRoot()
            }
        }
        return DrivesScreen(this)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        dark = carContext.isDarkMode
    }

    fun watchLocation() {
        if (gps?.isActive == true || !app.gps.allowed) return
        gps = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { app.gps.fixes(3000).collect { here.value = it.at } }
        }
    }

    /** Puts the phone's own map on the truck's screen, behind the cards Android Auto draws. */
    private inner class CarSurface : SurfaceCallback {
        private var display: VirtualDisplay? = null
        private var window: Presentation? = null

        override fun onSurfaceAvailable(surface: SurfaceContainer) {
            close()
            // Bigger than on the phone: this screen is an arm's length away.
            val screen = carContext.getSystemService(DisplayManager::class.java)
                .createVirtualDisplay("PickMyRoute", surface.width, surface.height, surface.dpi * 3 / 2, surface.surface, 0)
            display = screen
            window = Presentation(carContext, screen.display).apply {
                setContentView(
                    ComposeView(context).apply {
                        setViewTreeLifecycleOwner(this@CarSession)
                        setViewTreeSavedStateRegistryOwner(this@CarSession)
                        setContent { CarMap(this@CarSession) }
                    },
                )
                show()
            }
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            if (!visibleArea.isEmpty) map.open = Rect(visibleArea)
        }

        override fun onSurfaceDestroyed(surface: SurfaceContainer) = close()

        private fun close() {
            window?.dismiss()
            display?.release()
            window = null
            display = null
        }
    }
}
