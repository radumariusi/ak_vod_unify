package ro.ak.vodunify.ui.settings

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ro.ak.vodunify.core.connector.ConnectorAccount
import ro.ak.vodunify.core.connector.DeviceAuthConnector
import ro.ak.vodunify.core.connector.DeviceAuthPoll
import ro.ak.vodunify.core.scrobble.DebridStreamTraktSync
import ro.ak.vodunify.core.scrobble.ScrobbleLogEntry
import ro.ak.vodunify.core.scrobble.ScrobblePuller
import ro.ak.vodunify.core.scrobble.ScrobbleRepository
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
class ScrobblerSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: ScrobbleRepository,
    private val puller: ScrobblePuller,
    private val debridTrakt: DebridStreamTraktSync,
) : ViewModel() {
    val log: StateFlow<List<ScrobbleLogEntry>> = repository.log
    val enabled: StateFlow<Boolean> = repository.enabled
    val watchedPercent: StateFlow<Int> = repository.watchedPercent

    val unresolved = repository.unresolved
    val netflix = repository.netflix
    private val _retryStatus = MutableStateFlow<String?>(null)
    val retryStatus = _retryStatus.asStateFlow()
    private var retrying = false

    val traktConnector: DeviceAuthConnector get() = debridTrakt.connector
    val traktConfigured: Boolean get() = debridTrakt.isConfigured
    val traktAccount: StateFlow<ConnectorAccount?> = debridTrakt.account
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val traktEnabled: StateFlow<Boolean> = debridTrakt.enabled
    val traktStatus: StateFlow<String?> = debridTrakt.status

    private val _traktLogin = MutableStateFlow<LoginState>(LoginState.Idle)
    val traktLogin: StateFlow<LoginState> = _traktLogin.asStateFlow()

    private val _traktSyncing = MutableStateFlow(false)
    val traktSyncing: StateFlow<Boolean> = _traktSyncing.asStateFlow()

    private var traktLoginJob: Job? = null

    fun setWatchedPercent(value: Int) = repository.setWatchedPercent(value)

    private val _installed = MutableStateFlow(false)
    val installed: StateFlow<Boolean> = _installed.asStateFlow()

    /** Un singur rând de stare: „totul e pregătit” sau exact ce lipsește. null = necunoscut. */
    private val _readiness = MutableStateFlow<List<String>?>(null)
    val readiness: StateFlow<List<String>?> = _readiness.asStateFlow()
    private var lastAutoPullAt = 0L

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _installed.value = repository.isScrobblerInstalled()
            _readiness.value = readReadiness()
        }
    }

    fun refresh() {
        val now = System.currentTimeMillis()
        if (now - lastAutoPullAt >= 30_000L) {
            lastAutoPullAt = now
            puller.pullInForegroundAsync()
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _installed.value = repository.isScrobblerInstalled()
            _readiness.value = readReadiness()
        }
    }

    private fun readReadiness(): List<String>? {
        for (auth in listOf("ro.ak.vodscrobbler.diag", "ro.ak.vodscrobbler.debug.diag")) {
            val row = runCatching {
                context.contentResolver.query(android.net.Uri.parse("content://$auth/readiness"), null, null, null, null)?.use { c ->
                    if (!c.moveToFirst() || c.columnCount < 6) null else (0 until 6).map { c.getString(it).orEmpty() }
                }
            }.getOrNull() ?: continue
            val listener = row[0]; val accessibility = row[1]; val connected = row[2]; val engines = row[3]; val spoken = row[4]
            val problems = mutableListOf<String>()
            if (listener != "1") problems += "❌ AK Scrobbler nu are acces la notificări: deschide AK Scrobbler și dă-i accesul."
            if (accessibility != "1") problems += "❌ Accesibilitatea AK Scrobbler e oprită: deschide AK Scrobbler și pornește-o."
            else if (connected != "1") problems += "❌ Accesibilitatea AK Scrobbler nu e conectată: repornește TV-ul."
            if (engines != "?" && spoken != "1") {
                problems += "⚠ Vocea Google (sinteza vocală) e activă, deci Apple TV nu-și arată titlul. TV-ul nu vorbește. " +
                    "Dezactiveaz-o o singură dată prin ADB: pm disable-user --user 0 com.google.android.tts"
            }
            return problems.ifEmpty { listOf("✅ Totul e pregătit: titlurile se citesc din orice aplicație, fără voce și fără chenar.") }
        }
        return null
    }

    fun setTraktEnabled(value: Boolean) = debridTrakt.setEnabled(value)

    fun startTraktLogin() {
        traktLoginJob?.cancel()
        traktLoginJob = viewModelScope.launch {
            _traktLogin.value = LoginState.Requesting
            val code = try {
                traktConnector.startDeviceAuth()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _traktLogin.value = LoginState.Error("Nu am putut obține codul Trakt: ${e.message}")
                return@launch
            }
            _traktLogin.value = LoginState.WaitingForUser(code)
            var interval = code.intervalSeconds.toLong()
            while (isActive) {
                delay(interval * 1_000L)
                val result = try {
                    traktConnector.pollDeviceAuth(code)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    continue
                } catch (e: Exception) {
                    DeviceAuthPoll.Failed(e.message ?: "Eroare necunoscută")
                }
                when (result) {
                    DeviceAuthPoll.Pending -> Unit
                    DeviceAuthPoll.SlowDown -> interval += 5
                    is DeviceAuthPoll.Approved -> {
                        _traktLogin.value = LoginState.Idle
                        debridTrakt.onAccountConnected()
                        syncTraktNow()
                        return@launch
                    }
                    DeviceAuthPoll.Denied -> {
                        _traktLogin.value = LoginState.Error("Accesul a fost refuzat pe Trakt.")
                        return@launch
                    }
                    DeviceAuthPoll.Expired -> {
                        _traktLogin.value = LoginState.Error("Codul a expirat. Cere unul nou.")
                        return@launch
                    }
                    is DeviceAuthPoll.Failed -> {
                        _traktLogin.value = LoginState.Error(result.message)
                        return@launch
                    }
                }
            }
        }
    }

    fun cancelTraktLogin() {
        traktLoginJob?.cancel()
        traktLoginJob = null
        _traktLogin.value = LoginState.Idle
    }

    fun syncTraktNow() {
        if (_traktSyncing.value) return
        viewModelScope.launch {
            _traktSyncing.value = true
            try {
                debridTrakt.sync(force = true)
            } finally {
                _traktSyncing.value = false
            }
        }
    }

    fun signOutTrakt() {
        cancelTraktLogin()
        viewModelScope.launch {
            debridTrakt.signOut()
        }
    }

    fun retryIdentification() {
        if (retrying) return
        retrying = true
        _retryStatus.value = "Preiau evenimentele din AK Scrobbler, verific Trakt (DebridStream), TMDb și Netflix."
        viewModelScope.launch {
            try {
                puller.pullInForeground(forceRetryUnresolved = true)
                _retryStatus.value = "Verificarea s-a încheiat."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _retryStatus.value = "Nu am putut termina verificarea: ${e.message}"
            } finally {
                retrying = false
            }
        }
    }

    fun setEnabled(value: Boolean) = repository.setEnabled(value)

    fun clearLog() = repository.clearLog()

    fun launchIntent(): Intent? {
        val pm = context.packageManager
        return (pm.getLeanbackLaunchIntentForPackage(repository.scrobblerPackage) ?: pm.getLaunchIntentForPackage(repository.scrobblerPackage))
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
