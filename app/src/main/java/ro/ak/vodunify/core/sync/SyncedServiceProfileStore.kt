package ro.ak.vodunify.core.sync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import ro.ak.vodunify.core.device.DeviceInfo
import ro.ak.vodunify.core.playback.AppRegistry
import ro.ak.vodunify.core.playback.InstalledApp
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.TargetApp
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Profilul de servicii și etichete sincronizat de pe TV către telefon:
 * pe telefon, unde Netflix / HBO Max / Prime Video nu sunt instalate fizic, aplicația poate afișa
 * aceleași rafturi de streaming pe Acasă, aceleași etichete pe postere și aceleași surse în Calendar.
 */
@Singleton
class SyncedServiceProfileStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val isTv: Boolean by lazy { DeviceInfo.isTv(context) }

    private val _profile = MutableStateFlow(readProfile())
    val profile: StateFlow<SyncedServiceProfile?> = _profile.asStateFlow()

    private val _useTvProfile = MutableStateFlow(prefs.getBoolean(KEY_USE_TV_PROFILE, true))
    val useTvProfile: StateFlow<Boolean> = _useTvProfile.asStateFlow()

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    fun setUseTvProfile(enabled: Boolean) {
        if (_useTvProfile.value == enabled) return
        prefs.edit().putBoolean(KEY_USE_TV_PROFILE, enabled).apply()
        _useTvProfile.value = enabled
        _version.value += 1
    }

    fun updateFromSync(profile: SyncedServiceProfile?) {
        if (profile == null) return
        if (_profile.value == profile) return
        prefs.edit().putString(KEY_PROFILE, json.encodeToString(SyncedServiceProfile.serializer(), profile)).apply()
        _profile.value = profile
        _version.value += 1
    }

    fun isActiveOnThisDevice(): Boolean = !isTv && _useTvProfile.value && _profile.value != null

    /** Serviciile și playerul standard din profilul TV, mapate pe [TargetApp] pentru badge-uri și rafturi. */
    fun effectiveApps(localInstalled: Map<TargetApp, InstalledApp>): Map<TargetApp, InstalledApp> {
        if (!isActiveOnThisDevice()) return localInstalled
        val prof = _profile.value ?: return localInstalled
        val merged = LinkedHashMap(localInstalled)
        prof.services.forEach { svc ->
            val app = TargetApp.byId(svc.appId) ?: return@forEach
            if (app !in merged) {
                merged[app] = InstalledApp(app, svc.packageName, svc.displayName)
            }
        }
        prof.defaultPlayer?.let(TargetApp::byId)?.let { playerApp ->
            if (playerApp !in merged) {
                val pkg = playerApp.packages.firstOrNull() ?: "tv.synced.${playerApp.id}"
                merged[playerApp] = InstalledApp(playerApp, pkg, playerApp.displayName)
            }
        }
        return merged
    }

    /** Aplică numele și furnizorii TMDb ai serviciilor custom adăugate pe TV. */
    fun syncCustomServicesToRegistry() {
        if (!isActiveOnThisDevice()) return
        val prof = _profile.value ?: return
        prof.services.filter { it.serviceId?.startsWith("custom") == true }.forEach { svc ->
            val service = StreamingService.byId(svc.serviceId ?: return@forEach) ?: return@forEach
            val target = TargetApp.byId(service.appId) ?: return@forEach
            if (AppRegistry.packageFor(target) == null) {
                AppRegistry.addService(service, svc.customProviderId, svc.displayName, svc.packageName)
            }
        }
    }

    private fun readProfile(): SyncedServiceProfile? =
        runCatching { prefs.getString(KEY_PROFILE, null)?.let { json.decodeFromString(SyncedServiceProfile.serializer(), it) } }.getOrNull()

    companion object {
        const val PREFS_NAME = "synced_service_profile"
        private const val KEY_PROFILE = "profile_json"
        private const val KEY_USE_TV_PROFILE = "use_tv_profile"
    }
}
