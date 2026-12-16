package ro.ak.vodunify

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import ro.ak.vodunify.core.device.DeviceInfo
import ro.ak.vodunify.core.scrobble.ScrobblePuller
import ro.ak.vodunify.core.sync.DriveSyncRepository
import ro.ak.vodunify.ui.components.LocalLayoutSpec
import ro.ak.vodunify.ui.components.layoutSpecFor
import ro.ak.vodunify.ui.navigation.AppNavigation
import ro.ak.vodunify.ui.theme.VodUnifyTheme
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var scrobblePuller: dagger.Lazy<ScrobblePuller>
    @Inject lateinit var driveSync: dagger.Lazy<DriveSyncRepository>
    private var coldStartResume = true
    private val resumeHandler = Handler(Looper.getMainLooper())
    private var deferredScrobbleTask: Runnable? = null
    private var deferredDriveTask: Runnable? = null
    private val incomingIntent = MutableStateFlow<Intent?>(null)

    override fun onResume() {
        super.onResume()
        if (coldStartResume) {
            coldStartResume = false
            deferredScrobbleTask?.let(resumeHandler::removeCallbacks)
            deferredDriveTask?.let(resumeHandler::removeCallbacks)
            val scrobbleTask = Runnable {
                deferredScrobbleTask = null
                scrobblePuller.get().onForegroundChanged(true)
            }
            val driveTask = Runnable {
                deferredDriveTask = null
                driveSync.get().onForeground()
            }
            deferredScrobbleTask = scrobbleTask
            deferredDriveTask = driveTask
            resumeHandler.postDelayed(scrobbleTask, 2_500L)
            resumeHandler.postDelayed(driveTask, 18_000L)
        } else {
            scrobblePuller.get().onForegroundChanged(true)
            driveSync.get().onForeground()
        }
    }

    override fun onPause() {
        deferredScrobbleTask?.let(resumeHandler::removeCallbacks)
        deferredScrobbleTask = null
        deferredDriveTask?.let(resumeHandler::removeCallbacks)
        deferredDriveTask = null
        scrobblePuller.get().onForegroundChanged(false)
        super.onPause()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingIntent.value = intent
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incomingIntent.value = intent
        val isTv = DeviceInfo.isTv(this)
        setContent {
            val config = LocalConfiguration.current
            val spec = remember(isTv, config.screenWidthDp) { layoutSpecFor(isTv, config.screenWidthDp) }
            val currentIntent by incomingIntent.collectAsStateWithLifecycle()
            VodUnifyTheme(isTv = isTv) {
                CompositionLocalProvider(LocalLayoutSpec provides spec) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .safeDrawingPadding(),
                    ) {
                        AppNavigation(incomingIntent = currentIntent)
                    }
                }
            }
        }
    }
}
