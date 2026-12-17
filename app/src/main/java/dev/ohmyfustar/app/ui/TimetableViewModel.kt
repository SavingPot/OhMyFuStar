package dev.ohmyfustar.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ohmyfustar.app.data.AppPrefs
import dev.ohmyfustar.app.data.CookieCodec
import dev.ohmyfustar.app.data.CookiePersistence
import dev.ohmyfustar.app.data.Timetable
import dev.ohmyfustar.app.data.TimetableRepository
import dev.ohmyfustar.app.data.TokenExpiredException
import dev.ohmyfustar.app.data.parseTimetable
import dev.ohmyfustar.app.reminder.NextClassNotifier
import dev.ohmyfustar.app.reminder.ReminderScheduler
import dev.ohmyfustar.app.widget.TimetableWidget
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Cookie

data class UiState(
    val token: String? = null,
    /** Manual semester override; blank means auto-detect. */
    val xnm: String = "",
    val xqm: String = "",
    /** Detected semester label, e.g. "2026-2027 第1学期". */
    val detected: String = "",
    val timetable: Timetable? = null,
    val week: Int = 1,
    /** The real current week; used to hide the "回到本周" action. */
    val currentWeek: Int = 1,
    val reminderEnabled: Boolean = true,
    val reminderFirst: Int = 45,
    val reminderSecond: Int = 23,
    val loading: Boolean = false,
    val error: String? = null,
)

class TimetableViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = AppPrefs.get(app)
    private val repository = TimetableRepository(
        object : CookiePersistence {
            override fun load(): List<Cookie> =
                CookieCodec.decode(prefs.getString("cookies", null))

            override fun save(cookies: List<Cookie>) {
                prefs.edit().putString("cookies", CookieCodec.encode(cookies)).apply()
            }
        }
    )

    private val _state = MutableStateFlow(
        UiState(
            token = prefs.getString("oauth_url", null),
            xnm = prefs.getString("sem_xnm", "") ?: "",
            xqm = prefs.getString("sem_xqm", "") ?: "",
            detected = prefs.getString("cache_detected", "") ?: "",
            timetable = prefs.getString("cache_json", null)?.let {
                runCatching { parseTimetable(it) }.getOrNull()
            },
            week = prefs.getInt("cache_week", prefs.getInt("last_week", 1)),
            currentWeek = prefs.getInt(
                "cache_current_week",
                prefs.getInt("last_week", 1),
            ),
            reminderEnabled = prefs.getBoolean(ReminderScheduler.KEY_ENABLED, true),
            reminderFirst = prefs.getInt(ReminderScheduler.KEY_FIRST, 45),
            reminderSecond = prefs.getInt(ReminderScheduler.KEY_SECOND, 23),
        )
    )
    val state = _state.asStateFlow()

    private var job: Job? = null

    init {
        val token = _state.value.token
        val fresh = System.currentTimeMillis() - prefs.getLong("cache_time", 0L) < 10 * 60_000L
        NextClassNotifier.clearHidden(getApplication())
        if (token != null && !fresh) refresh()
        refreshExtras()
        ReminderScheduler.reschedule(getApplication(), catchUp = true)
    }

    /** Keeps the "next class" notification and home-screen widget in sync. */
    private fun refreshExtras() {
        val app = getApplication<Application>()
        NextClassNotifier.update(app)
        viewModelScope.launch {
            runCatching { TimetableWidget().updateAll(app) }
        }
    }

    fun saveReminderSettings(enabled: Boolean, first: Int, second: Int) {
        val a = first.coerceIn(1, 180)
        val b = second.coerceIn(1, 180)
        prefs.edit()
            .putBoolean(ReminderScheduler.KEY_ENABLED, enabled)
            .putInt(ReminderScheduler.KEY_FIRST, a)
            .putInt(ReminderScheduler.KEY_SECOND, b)
            .apply()
        _state.update {
            it.copy(
                reminderEnabled = enabled,
                reminderFirst = a,
                reminderSecond = b,
            )
        }
        if (enabled) ReminderScheduler.ensureChannel(getApplication())
        ReminderScheduler.reschedule(getApplication(), catchUp = true)
    }

    fun importToken(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("https://")) {
            _state.update { it.copy(error = "需要 getOauthCodeNew 的完整 URL") }
            return
        }
        prefs.edit().putString("oauth_url", clean).apply()
        _state.update { it.copy(token = clean, error = null) }
        refresh()
    }

    /** Blank values switch the app back to auto-detection. */
    fun setSemester(xnm: String, xqm: String) {
        val x = xnm.trim()
        val q = xqm.trim()
        prefs.edit().putString("sem_xnm", x).putString("sem_xqm", q).apply()
        _state.update { it.copy(xnm = x, xqm = q) }
        refresh()
    }

    fun clearToken() {
        prefs.edit()
            .remove("oauth_url")
            .remove("cookies")
            .remove("cache_json")
            .remove("cache_xnm")
            .remove("cache_xqm")
            .remove("cache_week1")
            .remove("cache_detected")
            .remove("cache_time")
            .apply()
        _state.update {
            it.copy(token = null, timetable = null, detected = "", error = null)
        }
        refreshExtras()
        ReminderScheduler.reschedule(getApplication(), catchUp = false)
    }

    fun refresh() {
        val s = _state.value
        val token = s.token ?: return
        load(token, s.xnm, s.xqm, null)
    }

    fun loadWeek(week: Int) {
        val s = _state.value
        val token = s.token ?: return
        if (week !in 1..30) return
        load(token, s.xnm, s.xqm, week)
    }

    private fun load(token: String, xnm: String, xqm: String, forcedWeek: Int?) {
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val result = withContext(Dispatchers.IO) {
                    repository.load(
                        oauthUrl = token,
                        xnmOverride = xnm,
                        xqmOverride = xqm,
                        forcedWeek = forcedWeek,
                        cachedXnm = prefs.getString("cache_xnm", "") ?: "",
                        cachedXqm = prefs.getString("cache_xqm", "") ?: "",
                        cachedWeek1 = prefs.getString("cache_week1", "") ?: "",
                    )
                }
                val label = listOfNotNull(
                    result.timetable.year.takeIf { it.isNotBlank() },
                    result.timetable.term.takeIf { it.isNotBlank() }?.let { "第${it}学期" },
                ).joinToString(" ")
                val newCurrentWeek =
                    if (forcedWeek == null) result.week else _state.value.currentWeek
                prefs.edit()
                    .putString("cache_xnm", result.semester.xnm)
                    .putString("cache_xqm", result.semester.xqm)
                    .putString("cache_week1", result.week1)
                    .putString("cache_json", result.raw)
                    .putString("cache_detected", label)
                    .putInt("cache_week", result.week)
                    .putInt("cache_current_week", newCurrentWeek)
                    .putInt("last_week", result.week)
                    .putLong("cache_time", System.currentTimeMillis())
                    .apply()
                _state.update {
                    it.copy(
                        timetable = result.timetable,
                        week = result.week,
                        currentWeek = newCurrentWeek,
                        loading = false,
                        detected = label,
                    )
                }
                ReminderScheduler.reschedule(getApplication(), catchUp = true)
                refreshExtras()
            } catch (e: CancellationException) {
                throw e
            } catch (e: TokenExpiredException) {
                _state.update {
                    it.copy(
                        loading = false,
                        error = "token 已失效，请重新扫码导入" +
                            (e.message?.let { m -> " [$m]" } ?: ""),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update {
                    it.copy(
                        loading = false,
                        error = e.message ?: "加载失败，请检查校园网或 token",
                    )
                }
            }
        }
    }
}