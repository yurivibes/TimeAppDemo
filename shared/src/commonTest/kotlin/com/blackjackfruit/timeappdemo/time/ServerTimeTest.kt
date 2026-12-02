package com.blackjackfruit.timeappdemo.time

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ParseTimePayloadTest {
    @Test
    fun timeStringIsShownExactlyAsSent() {
        assertEquals("10:22PM", parseTimePayload("""{"time":"10:22PM"}"""))
        assertEquals("10:22PM", parseTimePayload("""{ "time":"10:22PM" }"""))
        assertEquals("10:22 PM", parseTimePayload("""{"time":"10:22 PM"}"""))
        assertEquals("22:22", parseTimePayload("""{"time":"22:22","extra":1}"""))
    }

    @Test
    fun anythingElseIsNoTime() {
        assertNull(parseTimePayload(""))  // retained message cleared
        assertNull(parseTimePayload("not json"))
        assertNull(parseTimePayload("""{"ts_ms":0,"time_synced":false}"""))
        assertNull(parseTimePayload("""{"time":1022}"""))
        assertNull(parseTimePayload("""{"time":null}"""))
        assertNull(parseTimePayload("""{"time":"  "}"""))
        assertNull(parseTimePayload("""["10:22PM"]"""))
        assertNull(parseTimePayload(""""10:22PM""""))
        assertNull(parseTimePayload("""{"time":"10:22PM""""))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MqttTimeSourceTest {
    private class FakeTransport : ServerTimeTransport {
        var listener: ServerTimeListener? = null
        var starts = 0
        var stops = 0
        override fun start(listener: ServerTimeListener) {
            starts++
            this.listener = listener
        }
        override fun stop() {
            stops++
            listener = null
        }
    }

    @Test
    fun startsWithNoTimeThenFollowsTheTopic() = runTest {
        val transport = FakeTransport()
        val seen = mutableListOf<String?>()
        val job = launch { MqttTimeSource(transport).times().take(5).toList(seen) }
        runCurrent()
        assertEquals(1, transport.starts)
        val l = transport.listener!!
        l.onTimePayload("""{"time":"10:22PM"}""")
        runCurrent()
        l.onTimePayload("""{"time":"10:22PM"}""")  // same every second: not repeated
        runCurrent()
        l.onTimePayload("""{"time":"10:23PM"}""")
        runCurrent()
        l.onDisconnected()
        runCurrent()
        l.onTimePayload("")
        runCurrent()
        l.onTimePayload("""{"time":"10:24PM"}""")
        runCurrent()
        job.join()
        assertEquals(listOf(null, "10:22PM", "10:23PM", null, "10:24PM"), seen)
        assertEquals(1, transport.stops)  // completing the collection stops it
    }

    @Test
    fun cancellingTheCollectionStopsTheTransport() = runTest {
        val transport = FakeTransport()
        assertNull(MqttTimeSource(transport).times().first())
        assertEquals(1, transport.starts)
        assertEquals(1, transport.stops)
        assertNull(transport.listener)
    }
}
