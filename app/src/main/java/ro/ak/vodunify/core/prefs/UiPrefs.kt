package ro.ak.vodunify.core.prefs

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import ro.ak.vodunify.core.playback.BadgePriority
import ro.ak.vodunify.core.playback.PosterBadgeMode
import ro.ak.vodunify.core.playback.PosterBadgePolicy
import ro.ak.vodunify.core.playback.PosterBadgeSettings
import ro.ak.vodunify.core.playback.PosterStage
import ro.ak.vodunify.core.playback.StreamingService

/**
 * Setările de interfață (Setări → Interfață), citite sincron de ecrane, păstrate în SharedPreferences.
 */
object UiPrefs {
    private const val MAX_SEARCH_HISTORY = 10
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val historySerializer = ListSerializer(String.serializer())
    private var prefs: SharedPreferences? = null

    private val _rowAnimation = MutableStateFlow(true)

    /** Acasă / Calendar / Lista mea pe TV: rândul cu focus apare pe loc (false) sau urcă animat (true, implicit). */
    val rowAnimation: StateFlow<Boolean> = _rowAnimation.asStateFlow()

    private val _calendarMonthRows = MutableStateFlow(3)
    val calendarMonthRows: StateFlow<Int> = _calendarMonthRows.asStateFlow()

    private val _calendarDefaultTab = MutableStateFlow("ALL")
    val calendarDefaultTab: StateFlow<String> = _calendarDefaultTab.asStateFlow()

    private val _calendarDefaultMode = MutableStateFlow("TODAY")
    val calendarDefaultMode: StateFlow<String> = _calendarDefaultMode.asStateFlow()

    private val _posterBadges = MutableStateFlow(PosterBadgeSettings())
    val posterBadges = _posterBadges.asStateFlow()

    private val _homeRows = MutableStateFlow(HomeRowsConfig())
    val homeRows: StateFlow<HomeRowsConfig> = _homeRows.asStateFlow()

    private val _watchNextEnabled = MutableStateFlow(true)
    val watchNextEnabled: StateFlow<Boolean> = _watchNextEnabled.asStateFlow()

    private val _searchHistory = MutableStateFlow<List<String>>(emptyList())
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("ui_settings", Context.MODE_PRIVATE)
        prefs = p
        _rowAnimation.value = p.getBoolean("row_animation_v3", true)
        _calendarMonthRows.value = p.getInt("calendar_month_rows", 3).coerceIn(2, 3)
        _calendarDefaultTab.value = p.getString("calendar_default_tab", "ALL") ?: "ALL"
        _calendarDefaultMode.value = p.getString("calendar_default_mode", "TODAY") ?: "TODAY"
        _posterBadges.value = PosterBadgeSettings(
            policies = PosterStage.entries.associateWith { stage ->
                val fallback = PosterBadgePolicy.default(stage)
                val mode = PosterBadgeMode.entries.firstOrNull {
                    it.name == p.getString("badge_mode_${stage.name}", null) &&
                        (it != PosterBadgeMode.ALL_WITH_LAST || stage != PosterStage.UNWATCHED)
                } ?: fallback.mode
                val order = tokens(p.getString("badge_priorities_${stage.name}", null))
                    .mapNotNull { token -> fallback.priorities.firstOrNull { it.name == token } }
                PosterBadgePolicy(mode, (order + fallback.priorities).distinct())
            },
            serviceOrder = p.getString("badge_service_order", null)?.let { tokens(it).distinct() }
                ?: PosterBadgeSettings.defaultServiceOrder,
        )
        _homeRows.value = p.getString("home_rows_json", null)?.let { raw ->
            runCatching { json.decodeFromString(HomeRowsConfig.serializer(), raw) }.getOrNull()
        } ?: HomeRowsConfig()
        _watchNextEnabled.value = p.getBoolean("watch_next_enabled", true)
        _searchHistory.value = p.getString("search_history_json", null)?.let { raw ->
            runCatching { json.decodeFromString(historySerializer, raw) }.getOrNull()
        }?.take(MAX_SEARCH_HISTORY).orEmpty()
    }

    fun setRowAnimation(value: Boolean) {
        _rowAnimation.value = value
        prefs?.edit()?.putBoolean("row_animation_v3", value)?.apply()
    }

    fun setCalendarMonthRows(value: Int) {
        val rows = value.coerceIn(2, 3)
        _calendarMonthRows.value = rows
        prefs?.edit()?.putInt("calendar_month_rows", rows)?.apply()
    }

    fun setCalendarDefaultTab(tabName: String) {
        val normalized = if (tabName in setOf("ALL", "SHOWS", "MOVIES")) tabName else "ALL"
        if (_calendarDefaultTab.value == normalized) return
        _calendarDefaultTab.value = normalized
        prefs?.edit()?.putString("calendar_default_tab", normalized)?.apply()
    }

    fun setCalendarDefaultMode(modeName: String) {
        val normalized = if (modeName in setOf("TODAY", "DAY", "WEEK", "MONTH", "UPCOMING")) modeName else "TODAY"
        if (_calendarDefaultMode.value == normalized) return
        _calendarDefaultMode.value = normalized
        prefs?.edit()?.putString("calendar_default_mode", normalized)?.apply()
    }

    fun setPosterBadgeMode(stage: PosterStage, mode: PosterBadgeMode) {
        setPosterBadgePolicy(stage, _posterBadges.value.policy(stage).copy(mode = mode))
    }

    fun setPosterBadgePriorities(stage: PosterStage, priorities: List<BadgePriority>) {
        setPosterBadgePolicy(stage, _posterBadges.value.policy(stage).copy(priorities = priorities))
    }

    private fun setPosterBadgePolicy(stage: PosterStage, policy: PosterBadgePolicy) {
        val current = _posterBadges.value
        _posterBadges.value = current.copy(policies = current.policies + (stage to policy))
        prefs?.edit()?.putString("badge_mode_${stage.name}", policy.mode.name)
            ?.putString("badge_priorities_${stage.name}", policy.priorities.joinToString(",") { it.name })?.apply()
    }

    fun setPosterBadgeServiceOrder(order: List<String>) {
        _posterBadges.value = _posterBadges.value.copy(serviceOrder = order)
        prefs?.edit()?.putString("badge_service_order", order.joinToString(","))?.apply()
    }

    fun applyPosterBadges(settings: PosterBadgeSettings) {
        if (_posterBadges.value == settings) return
        _posterBadges.value = settings
        val edit = prefs?.edit() ?: return
        PosterStage.entries.forEach { stage ->
            val p = settings.policy(stage)
            edit.putString("badge_mode_${stage.name}", p.mode.name)
            edit.putString("badge_priorities_${stage.name}", p.priorities.joinToString(",") { it.name })
        }
        edit.putString("badge_service_order", settings.serviceOrder.joinToString(","))
        edit.apply()
    }

    @Synchronized
    fun setHomeRowVisible(groupId: String, visible: Boolean) {
        val current = _homeRows.value
        val nextHidden = if (visible) current.hidden - groupId else current.hidden + groupId
        if (nextHidden == current.hidden) return
        val updated = current.copy(hidden = nextHidden, updatedAt = System.currentTimeMillis())
        _homeRows.value = updated
        saveHomeRows(updated)
    }

    @Synchronized
    fun moveHomeRow(groupId: String, delta: Int, installedServices: List<StreamingService>) {
        if (delta == 0) return
        val current = _homeRows.value
        val list = current.resolvedOrder(installedServices).toMutableList()
        val idx = list.indexOf(groupId)
        if (idx < 0) return

        val installedGroupIds = installedServices.mapTo(HashSet()) { HomeRowsConfig.serviceGroupId(it.id) }
        fun isShown(id: String): Boolean = !id.startsWith("service_") || id in installedGroupIds

        val targetIdx = if (!isShown(groupId)) {
            (idx + delta).coerceIn(0, list.lastIndex)
        } else {
            var cursor = idx
            var remaining = kotlin.math.abs(delta)
            val step = if (delta < 0) -1 else 1
            while (remaining > 0) {
                var next = cursor + step
                while (next in list.indices && !isShown(list[next])) {
                    next += step
                }
                if (next !in list.indices) break
                cursor = next
                remaining--
            }
            cursor
        }
        if (targetIdx == idx) return
        list.removeAt(idx)
        list.add(targetIdx, groupId)

        val updated = current.copy(order = list, updatedAt = System.currentTimeMillis())
        _homeRows.value = updated
        saveHomeRows(updated)
    }

    @Synchronized
    fun resetHomeRows() {
        val updated = HomeRowsConfig(updatedAt = System.currentTimeMillis())
        _homeRows.value = updated
        saveHomeRows(updated)
    }

    @Synchronized
    fun applyHomeRows(config: HomeRowsConfig) {
        if (_homeRows.value == config) return
        _homeRows.value = config
        saveHomeRows(config)
    }

    private fun saveHomeRows(config: HomeRowsConfig) {
        prefs?.edit()?.putString("home_rows_json", json.encodeToString(HomeRowsConfig.serializer(), config))?.apply()
    }

    fun setWatchNextEnabled(value: Boolean) {
        if (_watchNextEnabled.value == value) return
        _watchNextEnabled.value = value
        prefs?.edit()?.putBoolean("watch_next_enabled", value)?.apply()
    }

    @Synchronized
    fun addSearchHistory(query: String) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return
        val updated = (listOf(trimmed) + _searchHistory.value.filterNot { it.equals(trimmed, ignoreCase = true) })
            .take(MAX_SEARCH_HISTORY)
        if (updated == _searchHistory.value) return
        _searchHistory.value = updated
        prefs?.edit()?.putString("search_history_json", json.encodeToString(historySerializer, updated))?.apply()
    }

    @Synchronized
    fun clearSearchHistory() {
        if (_searchHistory.value.isEmpty()) return
        _searchHistory.value = emptyList()
        prefs?.edit()?.remove("search_history_json")?.apply()
    }

    private fun tokens(value: String?): List<String> = value.orEmpty().split(',').filter { it.isNotEmpty() }
}
