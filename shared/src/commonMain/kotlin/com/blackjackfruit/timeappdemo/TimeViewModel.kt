package com.blackjackfruit.timeappdemo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.blackjackfruit.timeappdemo.time.TimeSource
import com.blackjackfruit.timeappdemo.time.todayText
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the app shows: the landing screen, or the time screen with its texts. */
sealed interface AppState {
    data object Landing : AppState

    /** [time] is null while the server has published no time (shown as --:--). */
    data class ShowingTime(val time: String?, val date: String) : AppState
}

/**
 * Switches between the two screens and, while the time screen is open, follows
 * the server's live time from [timeSource] (MQTT `mt/system/time`). Leaving
 * the time screen stops following it (and disconnects).
 */
class TimeViewModel(
    private val timeSource: TimeSource,
    private val dateText: () -> String = { todayText() },
) : ViewModel() {

    private val _state = MutableStateFlow<AppState>(AppState.Landing)
    val state: StateFlow<AppState> = _state.asStateFlow()

    private var following: Job? = null

    fun showTime() {
        if (_state.value is AppState.ShowingTime) return
        _state.value = AppState.ShowingTime(time = null, date = dateText())
        following = viewModelScope.launch {
            timeSource.times().collect { time ->
                _state.update { current ->
                    if (current is AppState.ShowingTime) {
                        current.copy(time = time, date = dateText())
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun back() {
        following?.cancel()
        following = null
        _state.value = AppState.Landing
    }
}
