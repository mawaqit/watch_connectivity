import ConnectIQ
import Flutter
import UIKit

public class WatchConnectivityGarminPlugin: NSObject, FlutterPlugin, IQDeviceEventDelegate, IQAppMessageDelegate {
  private static let deviceIdsKey = "watch_connectivity_garmin/deviceIds"
  private static let deviceNamesKey = "watch_connectivity_garmin/deviceNames"
  private static let urlSchemeKey = "watch_connectivity_garmin/urlScheme"
  /// Whether any engine in this process called initialize.
  private static var isInitialized = false
  private static let appStatusTimeout: TimeInterval = 10
  private static let sendMessageTimeout: TimeInterval = 60

  let connectIQ = ConnectIQ.sharedInstance()!
  let defaults = UserDefaults.standard
  let messageHandler = StreamHandler()
  let applicationMessageHandler = StreamHandler()
  let deviceConnectionHandler = StreamHandler()
  let contextHandler = StreamHandler()
  var applicationId: String?
  var applicationIds = [String]()
  var urlScheme: String?
  private let methodChannel: FlutterMethodChannel

  init(methodChannel: FlutterMethodChannel, messageChannel: FlutterEventChannel, applicationMessageChannel: FlutterEventChannel, deviceConnectionChannel: FlutterEventChannel, contextChannel: FlutterEventChannel) {
    messageChannel.setStreamHandler(messageHandler)
    applicationMessageChannel.setStreamHandler(applicationMessageHandler)
    deviceConnectionChannel.setStreamHandler(deviceConnectionHandler)
    contextChannel.setStreamHandler(contextHandler)
    self.methodChannel = methodChannel

    super.init()
  }

  public static func register(with registrar: FlutterPluginRegistrar) {
    let methodChannel = FlutterMethodChannel(name: "watch_connectivity_garmin/methods", binaryMessenger: registrar.messenger())
    let messageChannel = FlutterEventChannel(name: "watch_connectivity_garmin/messages", binaryMessenger: registrar.messenger())
    let applicationMessageChannel = FlutterEventChannel(name: "watch_connectivity_garmin/application_messages", binaryMessenger: registrar.messenger())
    let deviceConnectionChannel = FlutterEventChannel(name: "watch_connectivity_garmin/device_connections", binaryMessenger: registrar.messenger())
    let contextChannel = FlutterEventChannel(name: "watch_connectivity_garmin/context", binaryMessenger: registrar.messenger())
    let instance = WatchConnectivityGarminPlugin(methodChannel: methodChannel, messageChannel: messageChannel, applicationMessageChannel: applicationMessageChannel, deviceConnectionChannel: deviceConnectionChannel, contextChannel: contextChannel)
    registrar.addMethodCallDelegate(instance, channel: methodChannel)
    registrar.addApplicationDelegate(instance)
  }

  public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    switch call.method {
    // Getters
    case "isSupported":
      isSupported(result)
    case "isPaired":
      isPaired(result)
    case "isReachable":
      isReachable(result)
    case "getDevices":
      result(deviceMaps())
    case "getAppStatus":
      getAppStatus(call, result)
    // Methods
    case "initialize":
      initialize(call, result)
    case "showDeviceSelection":
      showDeviceSelection(result)
    case "openGarminConnect":
      openGarminConnect(result)
    case "sendMessage":
      sendMessage(call, result)
    case "sendMessageToApplication":
      sendMessageToApplication(call, result)
    // Not implemented
    default:
      result(FlutterMethodNotImplemented)
    }
  }

  public func application(
    _ app: UIApplication,
    open url: URL,
    options: [UIApplication.OpenURLOptionsKey: Any] = [:]
  ) -> Bool {
    // iOS can kill the app while Garmin Connect is open. The reply then starts
    // the app and arrives before Dart calls initialize.
    let isEarlyReply = urlScheme == nil && !Self.isInitialized
    guard let expectedScheme = isEarlyReply ? defaults.string(forKey: Self.urlSchemeKey) : urlScheme,
          url.scheme == expectedScheme else {
      return false
    }
    if isEarlyReply {
      connectIQ.initialize(withUrlScheme: expectedScheme, uiOverrideDelegate: IQUIOverrideDelegateStub())
    }

    let devices = connectIQ.parseDeviceSelectionResponse(from: url) as? [IQDevice]
    guard devices != nil else {
      return false
    }

    defaults.set(devices!.map { $0.uuid.uuidString }, forKey: Self.deviceIdsKey)
    // Only Garmin Connect's reply carries the names, so save them now
    let names = devices!.map { device -> (String, String) in
      let friendlyName = device.friendlyName ?? ""
      return (device.uuid.uuidString, friendlyName.isEmpty ? device.modelName ?? "" : friendlyName)
    }
    defaults.set(Dictionary(names, uniquingKeysWith: { _, last in last }), forKey: Self.deviceNamesKey)
    if isEarlyReply {
      // Registering starts Bluetooth. Dart's initialize does it.
      return true
    }
    registerForEvents()
    methodChannel.invokeMethod("didSelectDevices", arguments: deviceMaps())

    return true
  }

  private func getCachedDevices() -> [IQDevice] {
    return defaults.stringArray(forKey: Self.deviceIdsKey)?.compactMap {
      guard let uuid = UUID(uuidString: $0) else { return nil }
      return IQDevice(id: uuid, modelName: "", friendlyName: "")
    } ?? []
  }

  private func deviceMaps() -> [[String: String]] {
    let names = defaults.dictionary(forKey: Self.deviceNamesKey) as? [String: String] ?? [:]
    return getCachedDevices().map { device in
      let status: String
      switch connectIQ.getDeviceStatus(device) {
      case .connected:
        status = "connected"
      case .bluetoothNotReady:
        status = "bluetoothNotReady"
      default:
        status = "notConnected"
      }
      let id = device.uuid.uuidString
      return ["id": id, "name": names[id] ?? "", "status": status]
    }
  }

  private func createApps(applicationId targetApplicationId: String? = nil) -> [IQApp] {
    let targetIds = targetApplicationId.map { [$0] } ?? applicationIds
    return getCachedDevices().flatMap { device in
      targetIds.map { IQApp(uuid: UUID(uuidString: $0)!, store: UUID(), device: device) }
    }
  }

  private func registerForEvents() {
    connectIQ.unregister(forAllAppMessages: self)
    connectIQ.unregister(forAllDeviceEvents: self)

    let apps = createApps()
    for app in apps {
      connectIQ.register(forDeviceEvents: app.device, delegate: self)
      connectIQ.register(forAppMessages: app, delegate: self)
    }
  }

  private func initialize(_ call: FlutterMethodCall, _ result: FlutterResult) {
    let args = call.arguments as! [String: Any]
    applicationId = args["applicationId"] as? String
    let additionalApplicationIds = args["additionalApplicationIds"] as? [String] ?? []
    applicationIds = [applicationId!]
    for id in additionalApplicationIds where !applicationIds.contains(id) {
      applicationIds.append(id)
    }
    urlScheme = args["urlScheme"] as? String
    defaults.set(urlScheme, forKey: Self.urlSchemeKey)
    Self.isInitialized = true

    let autoUI = args["autoUI"] as? Bool ?? false

    connectIQ.initialize(withUrlScheme: urlScheme, uiOverrideDelegate: autoUI ? nil : IQUIOverrideDelegateStub())

    registerForEvents()

    result(nil)
  }

  private func showDeviceSelection(_ result: FlutterResult) {
    connectIQ.showDeviceSelection()
    result(nil)
  }

  private func isSupported(_ result: FlutterResult) {
    result(UIApplication.shared.canOpenURL(URL(string: "gcm-ciq://stub")!))
  }

  private func isPaired(_ result: FlutterResult) {
    result(getCachedDevices().isEmpty == false)
  }

  private func isReachable(_ result: @escaping FlutterResult) {
    Task { @MainActor in await isReachableAsync(result) }
  }

  @MainActor
  private func isReachableAsync(_ result: FlutterResult) async {
    let apps = createApps(applicationId: applicationId)
    for app in apps {
      let installed = await awaitFirstCallback(timeout: Self.appStatusTimeout, fallback: false) { done in
        connectIQ.getAppStatus(app) { status in
          done(status?.isInstalled == true)
        }
      }
      if installed {
        result(true)
        return
      }
    }

    result(false)
  }

  private func getAppStatus(_ call: FlutterMethodCall, _ result: @escaping FlutterResult) {
    let args = call.arguments as! [String: Any]
    guard let id = args["applicationId"] as? String, UUID(uuidString: id) != nil else {
      result("unknown")
      return
    }

    Task { @MainActor in await getAppStatusAsync(applicationId: id, result) }
  }

  @MainActor
  private func getAppStatusAsync(applicationId targetApplicationId: String, _ result: FlutterResult) async {
    let connectedApps = createApps(applicationId: targetApplicationId).filter { connectIQ.getDeviceStatus($0.device) == .connected }

    var allAnswered = !connectedApps.isEmpty
    for app in connectedApps {
      let installed = await awaitFirstCallback(timeout: Self.appStatusTimeout, fallback: Bool?.none) { done in
        connectIQ.getAppStatus(app) { status in
          done(status?.isInstalled)
        }
      }
      if installed == true {
        result("installed")
        return
      }
      if installed == nil {
        allAnswered = false
      }
    }

    result(allAnswered ? "notInstalled" : "unknown")
  }

  private func openGarminConnect(_ result: @escaping FlutterResult) {
    UIApplication.shared.open(URL(string: "gcm-ciq://")!, options: [:]) { opened in
      result(opened)
    }
  }

  private func sendMessage(_ call: FlutterMethodCall, _ result: @escaping FlutterResult) {
    Task { @MainActor in await sendMessageAsync(applicationId: applicationId, message: call.arguments, result) }
  }

  private func sendMessageToApplication(_ call: FlutterMethodCall, _ result: @escaping FlutterResult) {
    let args = call.arguments as! [String: Any]
    let targetApplicationId = args["applicationId"] as? String
    guard let targetApplicationId, applicationIds.contains(targetApplicationId) else {
      result(FlutterError(code: "Unknown application", message: nil, details: targetApplicationId))
      return
    }

    Task { @MainActor in await sendMessageAsync(applicationId: targetApplicationId, message: args["message"], result) }
  }

  @MainActor
  private func sendMessageAsync(applicationId targetApplicationId: String?, message: Any?, _ result: FlutterResult) async {
    guard let targetApplicationId else {
      result(FlutterError(code: "Not Initialized", message: nil, details: nil))
      return
    }

    let connectedApps = createApps(applicationId: targetApplicationId).filter { connectIQ.getDeviceStatus($0.device) == .connected }

    guard !connectedApps.isEmpty else {
      result(FlutterError(code: "No connected devices", message: nil, details: nil))
      return
    }

    // The SDK queues messages per watch, so all watches can be sent to at the
    // same time and share one time limit.
    let answers = SendAnswers(count: connectedApps.count)
    await awaitFirstCallback(timeout: Self.sendMessageTimeout, fallback: ()) { done in
      for (index, app) in connectedApps.enumerated() {
        connectIQ.sendMessage(message, to: app, progress: { _, _ in }) { result in
          if answers.record(result, at: index) {
            done(())
          }
        }
      }
    }

    var accepted = false
    var errors = [String]()
    for (app, sendResult) in zip(connectedApps, answers.results) {
      if sendResult == .success {
        accepted = true
      } else {
        let error = sendResult.map { "\($0)" } ?? "timeout"
        NSLog("WatchConnectivityGarmin: message not accepted by %@: %@", app.device.uuid.uuidString, error)
        errors.append(error)
      }
    }

    // One watch without the app must not fail the send to the others
    if accepted {
      result(nil)
    } else {
      result(FlutterError(code: "Error sending message", message: errors.joined(separator: ", "), details: nil))
    }
  }

  /// Waits for a Connect IQ completion block and returns its first value.
  ///
  /// The Connect IQ iOS SDK can call a completion block more than once (for example once from its
  /// own timeout and again when the late reply arrives). Resuming a continuation twice is a fatal
  /// error, so later calls are ignored. If the SDK never calls back, `fallback` is returned after
  /// `timeout` seconds. Runs on the main actor because the SDK is not thread-safe.
  @MainActor
  private func awaitFirstCallback<T>(
    timeout: TimeInterval,
    fallback: T,
    _ start: (@escaping (T) -> Void) -> Void
  ) async -> T {
    await withCheckedContinuation { continuation in
      let once = ResumeOnce(continuation)
      DispatchQueue.main.asyncAfter(deadline: .now() + timeout) {
        once.resume(returning: fallback)
      }
      start { value in
        once.resume(returning: value)
      }
    }
  }

  public func deviceStatusChanged(_ device: IQDevice!, status: IQDeviceStatus) {
    deviceConnectionHandler.success(status == .connected)
  }

  public func receivedMessage(_ message: Any!, from app: IQApp!) {
    let sourceApplicationId = app.uuid.uuidString.lowercased()
    if sourceApplicationId == applicationId?.lowercased() {
      messageHandler.success(message)
    }
    applicationMessageHandler.success([
      "applicationId": sourceApplicationId,
      "message": message as Any,
    ])
  }
}

class IQUIOverrideDelegateStub: NSObject, IQUIOverrideDelegate {}

/// Resumes a continuation at most once; later calls are ignored. Thread-safe.
final class ResumeOnce<T> {
  private let lock = NSLock()
  private var continuation: CheckedContinuation<T, Never>?

  init(_ continuation: CheckedContinuation<T, Never>) {
    self.continuation = continuation
  }

  func resume(returning value: T) {
    lock.lock()
    let pending = continuation
    continuation = nil
    lock.unlock()
    pending?.resume(returning: value)
  }
}

/// Collects each watch's first answer to one message; later ones are ignored. Thread-safe.
final class SendAnswers: @unchecked Sendable {
  private let lock = NSLock()
  private var answers: [IQSendMessageResult?]

  init(count: Int) {
    answers = Array(repeating: nil, count: count)
  }

  /// In the order of the watches, nil for one that has not answered.
  var results: [IQSendMessageResult?] {
    lock.lock()
    defer { lock.unlock() }
    return answers
  }

  /// Returns whether every watch has now answered.
  func record(_ result: IQSendMessageResult, at index: Int) -> Bool {
    lock.lock()
    defer { lock.unlock() }
    if answers[index] == nil {
      answers[index] = result
    }
    return !answers.contains { $0 == nil }
  }
}

class StreamHandler: NSObject, FlutterStreamHandler {
  private var sinks: [String: FlutterEventSink] = [:]

  func onListen(withArguments arguments: Any?, eventSink events: @escaping FlutterEventSink) -> FlutterError? {
    sinks[arguments as! String] = events
    return nil
  }

  func onCancel(withArguments arguments: Any?) -> FlutterError? {
    guard let id = arguments as? String else { return nil }
    sinks.removeValue(forKey: id)
    return nil
  }
  
  func success(_ event: Any?) {
    for sink in sinks.values {
      sink(event)
    }
  }
}
