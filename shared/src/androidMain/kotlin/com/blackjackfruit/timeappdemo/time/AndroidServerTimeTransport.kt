package com.blackjackfruit.timeappdemo.time

import android.os.Handler
import android.os.HandlerThread
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.UUID

/**
 * Android [ServerTimeTransport]: connect with Eclipse Paho to the broker at
 * [ServerTime.BROKER_HOST]:[ServerTime.BROKER_PORT] and subscribe to
 * [ServerTime.TIME_TOPIC]. Any failure or lost connection reports
 * [ServerTimeListener.onDisconnected] and connects again after a back-off of
 * 1 s doubling to 30 s.
 *
 * All state lives on one worker thread ([handler]); Paho callbacks hop onto it.
 */
class AndroidServerTimeTransport(
    private val host: String = ServerTime.BROKER_HOST,
    private val port: Int = ServerTime.BROKER_PORT,
) : ServerTimeTransport {

    private val thread = HandlerThread("server-time").apply { start() }
    private val handler = Handler(thread.looper)

    // Touched on [handler] only.
    private var listener: ServerTimeListener? = null
    private var client: MqttAsyncClient? = null
    private var retryMs = ServerTime.FIRST_RETRY_MS
    private var generation = 0  // bumps on every (re)start: stale callbacks are dropped

    override fun start(listener: ServerTimeListener) {
        handler.post {
            this.listener = listener
            retryMs = ServerTime.FIRST_RETRY_MS
            connect()
        }
    }

    override fun stop() {
        handler.post {
            listener = null
            generation++
            handler.removeCallbacksAndMessages(null)
            closeClient()
        }
    }

    // ── MQTT ───────────────────────────────────────────────────

    private fun connect() {
        val gen = ++generation
        closeClient()
        val uriHost = if (host.contains(':')) "[$host]" else host
        val c = try {
            MqttAsyncClient("tcp://$uriHost:$port", "timeappdemo-${UUID.randomUUID()}", MemoryPersistence())
        } catch (e: Exception) {
            retryLater()
            return
        }
        client = c
        c.setCallback(object : MqttCallback {
            override fun connectionLost(cause: Throwable?) {
                handler.post { if (gen == generation) lost() }
            }
            override fun messageArrived(topic: String, message: MqttMessage) {
                if (topic == ServerTime.TIME_TOPIC) {
                    val payload = message.payload.decodeToString()
                    handler.post { if (gen == generation) listener?.onTimePayload(payload) }
                }
            }
            override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
        })
        val options = MqttConnectOptions().apply {
            mqttVersion = MqttConnectOptions.MQTT_VERSION_3_1_1
            isCleanSession = true
            keepAliveInterval = ServerTime.KEEP_ALIVE_S
            connectionTimeout = 10
            isAutomaticReconnect = false  // our own back-off below
        }
        try {
            c.connect(options, null, object : IMqttActionListener {
                override fun onSuccess(token: IMqttToken?) {
                    handler.post { if (gen == generation) subscribe(c) }
                }
                override fun onFailure(token: IMqttToken?, e: Throwable?) {
                    handler.post { if (gen == generation) lost() }
                }
            })
        } catch (e: Exception) {
            lost()
        }
    }

    private fun subscribe(c: MqttAsyncClient) {
        try {
            c.subscribe(ServerTime.TIME_TOPIC, 0, null, object : IMqttActionListener {
                override fun onSuccess(token: IMqttToken?) {
                    handler.post { retryMs = ServerTime.FIRST_RETRY_MS }
                }
                override fun onFailure(token: IMqttToken?, e: Throwable?) {
                    handler.post { lost() }
                }
            })
        } catch (e: Exception) {
            lost()
        }
    }

    private fun lost() {
        closeClient()
        listener?.onDisconnected()
        retryLater()
    }

    private fun closeClient() {
        val c = client ?: return
        client = null
        Thread {
            runCatching { if (c.isConnected) c.disconnectForcibly(0, 500) }
            runCatching { c.close(true) }
        }.start()
    }

    private fun retryLater() {
        if (listener == null) return
        val delay = retryMs
        retryMs = (retryMs * 2).coerceAtMost(ServerTime.MAX_RETRY_MS)
        val gen = ++generation
        handler.postDelayed({ if (gen == generation && listener != null) connect() }, delay)
    }
}
