package com.blackjackfruit.timeappdemo.time

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The server's live feed (Esp32-Server docs/server-protocol.md, section 4a):
 * an MQTT broker on the server, found over mDNS. Only the time topic is used.
 */
object ServerTime {
    /** mDNS / DNS-SD service type the server (and the MonkeyTester fake) advertises. */
    const val SERVICE_TYPE = "_tsserver._tcp"

    /** TXT record key holding the broker's TCP port. */
    const val TXT_MQTT_PORT = "mqtt"

    /** Retained, republished every second: `{"time":"10:22PM"}`. */
    const val TIME_TOPIC = "mt/system/time"

    /** Keep-alive the clients ask for (the protocol says at most 30 s). */
    const val KEEP_ALIVE_S = 30

    /** First reconnect delay; doubles up to [MAX_RETRY_MS]. */
    const val FIRST_RETRY_MS = 1_000L
    const val MAX_RETRY_MS = 30_000L
}

private val json = Json { isLenient = false }

/**
 * The text to show for one message on [ServerTime.TIME_TOPIC]: the `time`
 * string exactly as sent. An empty payload (the retained message was cleared),
 * anything that is not a JSON object with a string `time`, or a blank `time`
 * means "no time" (null).
 */
fun parseTimePayload(payload: String): String? {
    if (payload.isEmpty()) return null
    val obj = try {
        json.parseToJsonElement(payload) as? JsonObject
    } catch (e: IllegalArgumentException) {
        null
    } ?: return null
    val time = obj["time"] as? JsonPrimitive ?: return null
    if (!time.isString) return null
    return time.content.ifBlank { null }
}

/** Callbacks a [ServerTimeTransport] reports through. Any thread. */
interface ServerTimeListener {
    /** A message arrived on [ServerTime.TIME_TOPIC] (UTF-8; "" = cleared). */
    fun onTimePayload(payload: String)

    /** Not connected (any more): searching, connecting or reconnecting. */
    fun onDisconnected()
}

/**
 * The platform part: find the server over mDNS ([ServerTime.SERVICE_TYPE],
 * port from TXT [ServerTime.TXT_MQTT_PORT]), connect to its broker, subscribe
 * to [ServerTime.TIME_TOPIC] and keep reconnecting until [stop].
 * Android: NsdManager + Eclipse Paho. iOS: NWBrowser + CocoaMQTT, written in
 * Swift in iosApp and handed to MainViewController.
 */
interface ServerTimeTransport {
    fun start(listener: ServerTimeListener)
    fun stop()
}
