package dev.ohmyfustar.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ohmyfustar.app.data.Timetable
import dev.ohmyfustar.app.data.TimetableRepository
import dev.ohmyfustar.app.data.TokenExpiredException
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiState(
    val token: String? = null,
    val xnm: String = "2026",
    val xqm: String = "3",
    val timetable: Timetable? = null,
    val week: Int = 1,
    val loading: Boolean = false,
    val error: String? = null,
)

class TimetableViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("ohmyfustar", 0)
    private val repository = TimetableRepository()

    private val _state = MutableStateFlow(
        UiState(
            token = prefs.getString("oauth_url", null),
            xnm = prefs.getString("xnm", "2026") ?: "2026",
            xqm = prefs.getString("xqm", "3") ?: "3",
            week = prefs.getInt("last_week", 1),
        )
    )
    val state = _state.asStateFlow()

    private var job: Job? = null

    init {
        if (_state.value.token != null) refresh()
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

    fun setSemester(xnm: String, xqm: String) {
        if (xnm.isBlank() || xqm.isBlank()) return
        prefs.edit().putString("xnm", xnm).putString("xqm", xqm).apply()
        _state.update { it.copy(xnm = xnm, xqm = xqm) }
        refresh()
    }

    fun clearToken() {
        prefs.edit().remove("oauth_url").apply()
        _state.update { it.copy(token = null, timetable = null, error = null) }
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
                val (data, week) = withContext(Dispatchers.IO) {
                    if (forcedWeek != null) {
                        repository.fetch(token, xnm, xqm, forcedWeek) to forcedWeek
                    } else {
                        val first = repository.fetch(token, xnm, xqm, 1)
                        val monday = first.weekDates.firstOrNull()?.let(LocalDate::parse)
                        val current = monday?.let {
                            (ChronoUnit.WEEKS.between(it, LocalDate.now()).toInt() + 1)
                                .coerceIn(1, 30)
                        } ?: 1
                        if (current == 1) first to 1
                        else repository.fetch(token, xnm, xqm, current) to current
                    }
                }
                prefs.edit().putInt("last_week", week).apply()
                _state.update { it.copy(timetable = data, week = week, loading = false) }
            } catch (e: TokenExpiredException) {
                _state.update {
                    it.copy(
                        loading = false,
                        error = "token 已失效，请重新扫码导入" +
                            (e.message?.let { m -> " [$m]" } ?: ""),
                    )
                }
            } catch (e: Exception) {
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