import CocoaMQTT
import Foundation
import Shared

/// iOS side of the server's live time (`ServerTimeTransport` in :shared):
/// CocoaMQTT connects to the broker at `ServerTime.BROKER_HOST`:`BROKER_PORT`
/// and subscribes to `mt/system/time`.
///
/// Any failure or lost connection reports `onDisconnected()` and connects
/// again after a back-off of 1 s doubling to 30 s. All state lives on `queue`;
/// `generation` drops callbacks from an earlier attempt.
final class ServerTimeTransportIOS: NSObject, ServerTimeTransport {
    private let queue = DispatchQueue(label: "server-time")
    private let constants = ServerTime.shared
    private let host: String
    private let port: UInt16

    private var listener: ServerTimeListener?
    private var mqtt: CocoaMQTT?
    private var retryMs: Int64 = 0
    private var generation = 0

    init(host: String = ServerTime.shared.BROKER_HOST,
         port: UInt16 = UInt16(ServerTime.shared.BROKER_PORT)) {
        self.host = host
        self.port = port
        super.init()
    }

    func start(listener: ServerTimeListener) {
        queue.async {
            self.listener = listener
            self.retryMs = self.constants.FIRST_RETRY_MS
            self.connect()
        }
    }

    func stop() {
        queue.async {
            self.listener = nil
            self.generation += 1
            self.cancelAll()
        }
    }

    // MARK: MQTT

    private func connect() {
        generation += 1
        let gen = generation
        cancelAll()
        let topic = constants.TIME_TOPIC
        let client = CocoaMQTT(clientID: "timeappdemo-\(UUID().uuidString)", host: host, port: port)
        client.keepAlive = UInt16(constants.KEEP_ALIVE_S)
        client.cleanSession = true
        client.autoReconnect = false  // our own back-off below
        client.delegateQueue = queue
        client.didConnectAck = { [weak self] mqtt, ack in
            guard let self, gen == self.generation else { return }
            if ack == .accept {
                self.retryMs = self.constants.FIRST_RETRY_MS
                mqtt.subscribe(topic, qos: .qos0)
            } else {
                self.lost()
            }
        }
        client.didReceiveMessage = { [weak self] _, message, _ in
            guard let self, gen == self.generation, message.topic == topic else { return }
            let payload = String(decoding: message.payload, as: UTF8.self)
            self.listener?.onTimePayload(payload: payload)
        }
        client.didDisconnect = { [weak self] _, _ in
            guard let self, gen == self.generation else { return }
            self.lost()
        }
        mqtt = client
        if !client.connect(timeout: 10) {
            lost()
        }
    }

    // MARK: failures

    private func lost() {
        cancelAll()
        listener?.onDisconnected()
        retryLater()
    }

    private func cancelAll() {
        if let client = mqtt {
            mqtt = nil
            client.didDisconnect = { _, _ in }
            client.disconnect()
        }
    }

    private func retryLater() {
        guard listener != nil else { return }
        let delay = retryMs
        retryMs = min(retryMs * 2, constants.MAX_RETRY_MS)
        generation += 1
        let gen = generation
        queue.asyncAfter(deadline: .now() + .milliseconds(Int(delay))) { [weak self] in
            guard let self, gen == self.generation, self.listener != nil else { return }
            self.connect()
        }
    }
}
