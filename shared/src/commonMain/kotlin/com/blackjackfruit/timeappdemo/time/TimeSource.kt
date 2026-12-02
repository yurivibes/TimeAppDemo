package com.blackjackfruit.timeappdemo.time

import kotlinx.coroutines.flow.Flow

/** Where the time screen gets the time it shows. */
fun interface TimeSource {
    /**
     * The time text to show (e.g. "10:22PM"), live: a new value whenever the
     * server publishes one, and null whenever there is no time to show (no
     * server found yet, not connected, or the server published none).
     * Collecting starts the connection; cancelling the collection stops it.
     */
    fun times(): Flow<String?>
}
