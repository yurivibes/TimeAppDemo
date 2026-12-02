package com.blackjackfruit.timeappdemo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.blackjackfruit.timeappdemo.time.AndroidServerTimeTransport
import com.blackjackfruit.timeappdemo.time.MqttTimeSource
import com.blackjackfruit.timeappdemo.time.TimeSource
import kotlinx.coroutines.flow.flowOf

class MainActivity : ComponentActivity() {
    // The server's live time: mDNS + MQTT (connects only while the time screen is open).
    private val timeSource: TimeSource by lazy {
        MqttTimeSource(AndroidServerTimeTransport(applicationContext))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            App(timeSource)
        }
    }
}

@Preview
@Composable
fun AppAndroidPreview() {
    App(TimeSource { flowOf("10:22PM") })
}
