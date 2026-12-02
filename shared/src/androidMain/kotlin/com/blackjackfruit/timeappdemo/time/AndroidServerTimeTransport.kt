package com.blackjackfruit.timeappdemo.time

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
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
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Android [ServerTimeTransport]: browse `_tsserver._tcp` with [NsdManager],
 * take the first server whose TXT has an `mqtt` port, connect with Eclipse
 * Paho and subscribe to [ServerTime.TIME_TOPIC]. Any failure or lost
 * connection reports [ServerTimeListener.onDisconnected] and starts over
 * (browse again) after a back-off of 1 s doubling to 30 s.
 *
 * All state lives on one worker thread ([handler]); NSD and Paho callbacks
 * hop onto it.
 */
class AndroidServerTimeTransport(context: Context) : ServerTimeTransport {

    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val thread = HandlerThread("server-time").apply { start() }
    private val handler = Handler(thread.looper)
    private val resolveExecutor = Executors.newSingleThreadExecutor()

    // Touched on [handler] only.
    private var listener: ServerTimeListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var client: MqttAsyncClient? = null
    private var retryMs = ServerTime.FIRST_RETRY_MS
    private var generation = 0  // bumps on every (re)start: stale callbacks are dropped

    override fun start(listener: ServerTimeListener) {
        handler.post {
            this.listener = listener
            retryMs = ServerTime.FIRST_RETRY_MS
            browse()
        }
    }

    override fun stop() {
        handler.post {
            listener = null
            generation++
            handler.removeCallbacksAndMessages(null)
            stopBrowsing()
            closeClient()
        }
    }

    // ── discovery ──────────────────────────────────────────────

    private fun browse() {
        val gen = ++generation
        stopBrowsing()
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                handler.post { if (gen == generation) resolve(info, gen) }
            }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                handler.post { if (gen == generation) { discovery = null; retryLater() } }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discovery = l
        try {
            nsd.discoverServices(ServerTime.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: RuntimeException) {
            discovery = null
            retryLater()
        }
    }

    private fun stopBrowsing() {
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
    }

    @Suppress("DEPRECATION") // resolveService: the callback API below 34 too
    private fun resolve(info: NsdServiceInfo, gen: Int) {
        val l = object : NsdManager.ResolveListener {
            override fun onServiceResolved(resolved: NsdServiceInfo) {
                handler.post { if (gen == generation) onResolved(resolved, gen) }
            }
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        if (Build.VERSION.SDK_INT >= 34) {
            nsd.resolveService(info, resolveExecutor, l)
        } else {
            nsd.resolveService(info, l)
        }
    }

    private fun onResolved(info: NsdServiceInfo, gen: Int) {
        if (client != null) return  // already connecting to the first server
        val port = info.attributes[ServerTime.TXT_MQTT_PORT]
            ?.decodeToString()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return
        val host = hostOf(info) ?: return
        stopBrowsing()
        connect(host, port, gen)
    }

    @Suppress("DEPRECATION") // NsdServiceInfo.host: hostAddresses needs 34
    private fun hostOf(info: NsdServiceInfo): String? {
        val address: InetAddress? = if (Build.VERSION.SDK_INT >= 34) {
            info.hostAddresses.firstOrNull { it.address.size == 4 } ?: info.hostAddresses.firstOrNull()
        } else {
            info.host
        }
        return address?.hostAddress
    }

    // ── MQTT ───────────────────────────────────────────────────

    private fun connect(host: String, port: Int, gen: Int) {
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
            isAutomaticReconnect = false  // we re-browse instead: the server may have moved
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
        handler.postDelayed({ if (gen == generation && listener != null) browse() }, delay)
    }
}
