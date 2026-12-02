package com.blackjackfruit.timeappdemo.time

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The server's time over MQTT: starts [transport] when collected, stops it
 * when the collection is cancelled. Starts with null (nothing received yet).
 */
class MqttTimeSource(private val transport: ServerTimeTransport) : TimeSource {

    override fun times(): Flow<String?> = callbackFlow {
        trySend(null)
        transport.start(object : ServerTimeListener {
            override fun onTimePayload(payload: String) {
                trySend(parseTimePayload(payload))
            }

            override fun onDisconnected() {
                trySend(null)
            }
        })
        awaitClose { transport.stop() }
    }.conflate().distinctUntilChanged()
}
