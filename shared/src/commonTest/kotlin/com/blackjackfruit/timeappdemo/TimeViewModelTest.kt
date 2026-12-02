package com.blackjackfruit.timeappdemo

import com.blackjackfruit.timeappdemo.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class TimeViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private val date = "Saturday, November 14"

    @Test
    fun followsTheLiveTimeWhileTheTimeScreenIsOpen() = runTest(dispatcher) {
        val feed = MutableSharedFlow<String?>()
        var started = 0
        var stopped = 0
        val source = TimeSource { feed.onStart { started++ }.onCompletion { stopped++ } }
        val vm = TimeViewModel(timeSource = source, dateText = { date })

        assertEquals(AppState.Landing, vm.state.value)
        assertEquals(0, started)  // nothing connects on the landing screen

        vm.showTime()
        runCurrent()
        assertEquals(AppState.ShowingTime(null, date), vm.state.value)
        assertEquals(1, started)

        feed.emit("10:22PM")
        runCurrent()
        assertEquals(AppState.ShowingTime("10:22PM", date), vm.state.value)

        // Cleared / disconnected: back to "no time" (--:--), not the last one.
        feed.emit(null)
        runCurrent()
        assertEquals(AppState.ShowingTime(null, date), vm.state.value)

        vm.back()
        runCurrent()
        assertEquals(AppState.Landing, vm.state.value)
        assertEquals(1, stopped)  // leaving the screen stops the feed

        feed.emit("10:23PM")  // nobody listens any more
        runCurrent()
        assertEquals(AppState.Landing, vm.state.value)
    }

    @Test
    fun showTimeTwiceStartsOneFeed() = runTest(dispatcher) {
        var started = 0
        val vm = TimeViewModel(
            timeSource = { MutableSharedFlow<String?>().onStart { started++ } },
            dateText = { date },
        )
        vm.showTime()
        vm.showTime()
        runCurrent()
        assertEquals(1, started)
        vm.back()
    }
}
