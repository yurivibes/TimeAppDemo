import CocoaMQTT
import Foundation
import Network
import Shared

/// iOS side of the server's live time (`ServerTimeTransport` in :shared):
/// NWBrowser finds `_tsserver._tcp` and the broker port in its TXT `mqtt`
/// record, a short NWConnection to the service resolves the server's IPv4
/// address, then CocoaMQTT subscribes to `mt/system/time`.
///
/// Any failure or lost connection reports `onDisconnected()` and starts over
/// (browse again) after a back-off of 1 s doubling to 30 s. All state lives on
/// `queue`; `generation` drops callbacks from an earlier attempt.
final class ServerTimeTransportIOS: NSObject, ServerTimeTransport {
    private let queue = DispatchQueue(label: "server-time")
    private let constants = ServerTime.shared

    private var listener: ServerTimeListener?
    private var browser: NWBrowser?
    private var probe: NWConnection?
    private var mqtt: CocoaMQTT?
    private var retryMs: Int64 = 0
    private var generation = 0

    func start(listener: ServerTimeListener) {
        queue.async {
            self.listener = listener
            self.retryMs = self.constants.FIRST_RETRY_MS
            self.browse()
        }
    }

    func stop() {
        queue.async {
            self.listener = nil
            self.generation += 1
            self.cancelAll()
        }
    }

    // MARK: discovery

    private func browse() {
        generation += 1
        let gen = generation
        cancelAll()
        let browser = NWBrowser(
            for: .bonjourWithTXTRecord(type: constants.SERVICE_TYPE, domain: nil),
            using: NWParameters()
        )
        browser.browseResultsChangedHandler = { [weak self] results, _ in
            guard let self, gen == self.generation, self.probe == nil, self.mqtt == nil else { return }
            for result in results {
                guard case let .bonjour(txt) = result.metadata,
                      let value = txt[self.constants.TXT_MQTT_PORT],
                      let port = UInt16(value), port > 0 else { continue }
                self.resolve(result.endpoint, mqttPort: port, gen: gen)
                return
            }
        }
        browser.stateUpdateHandler = { [weak self] state in
            guard let self, gen == self.generation else { return }
            if case .failed = state { self.lost() }
        }
        self.browser = browser
        browser.start(queue: queue)
    }

    /// Connects to the service once (its HTTP port) only to learn its address.
    private func resolve(_ endpoint: NWEndpoint, mqttPort: UInt16, gen: Int) {
        let params = NWParameters.tcp
        if let ip = params.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options {
            ip.version = .v4
        }
        let connection = NWConnection(to: endpoint, using: params)
        probe = connection
        connection.stateUpdateHandler = { [weak self] state in
            guard let self, gen == self.generation else { return }
            switch state {
            case .ready:
                let host = Self.address(of: connection.currentPath?.remoteEndpoint)
                connection.cancel()
                self.probe = nil
                if let host {
                    self.browser?.cancel()
                    self.browser = nil
                    self.connect(host: host, port: mqttPort, gen: gen)
                } else {
                    self.lost()
                }
            case .failed, .waiting:
                connection.cancel()
                self.probe = nil
                self.lost()
            default:
                break
            }
        }
        connection.start(queue: queue)
    }

    /// The bare address: NWEndpoint's description adds the interface scope
    /// (`192.168.125.70%en0`), which the MQTT socket can't resolve.
    private static func address(of endpoint: NWEndpoint?) -> String? {
        guard case let .hostPort(host, _) = endpoint else { return nil }
        let text: String
        switch host {
        case let .ipv4(address): text = "\(address)"
        case let .ipv6(address): text = "\(address)"
        case let .name(name, _): text = name
        @unknown default: return nil
        }
        return text.split(separator: "%", maxSplits: 1).first.map(String.init)
    }

    // MARK: MQTT

    private func connect(host: String, port: UInt16, gen: Int) {
        let topic = constants.TIME_TOPIC
        let client = CocoaMQTT(clientID: "timeappdemo-\(UUID().uuidString)", host: host, port: port)
        client.keepAlive = UInt16(constants.KEEP_ALIVE_S)
        client.cleanSession = true
        client.autoReconnect = false  // browse again instead: the server may have moved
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
        browser?.cancel()
        browser = nil
        probe?.cancel()
        probe = nil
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
            self.browse()
        }
    }
}
