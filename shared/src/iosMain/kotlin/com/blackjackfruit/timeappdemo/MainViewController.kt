package com.blackjackfruit.timeappdemo

import androidx.compose.ui.window.ComposeUIViewController
import com.blackjackfruit.timeappdemo.time.MqttTimeSource
import com.blackjackfruit.timeappdemo.time.ServerTimeTransport

/**
 * [transport] is the iOS side of the server's live time (NWBrowser +
 * CocoaMQTT), written in Swift in iosApp (`ServerTimeTransportIOS`).
 */
fun MainViewController(transport: ServerTimeTransport) =
    ComposeUIViewController { App(MqttTimeSource(transport)) }
