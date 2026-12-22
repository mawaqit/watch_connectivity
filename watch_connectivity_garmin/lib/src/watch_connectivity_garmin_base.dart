import 'dart:async';

import 'package:flutter/services.dart';
import 'package:meta/meta.dart';
import 'package:watch_connectivity_garmin/watch_connectivity_garmin.dart';

/// A Garmin message together with the Connect IQ application that sent it.
@immutable
class GarminApplicationMessage {
  /// Source Connect IQ application id
  final String applicationId;

  /// Message payload
  final Map<String, dynamic> message;

  /// Constructor
  const GarminApplicationMessage({
    required this.applicationId,
    required this.message,
  });

  /// Create an event from the platform channel envelope.
  factory GarminApplicationMessage.fromMap(Map<dynamic, dynamic> value) {
    return GarminApplicationMessage(
      applicationId: value['applicationId'] as String,
      message: Map<String, dynamic>.from(value['message'] as Map),
    );
  }
}

/// Plugin to communicate with Garmin watches
class WatchConnectivityGarmin extends WatchConnectivityBase {
  final _applicationMessageChannel = const EventChannel(
    'watch_connectivity_garmin/application_messages',
  );
  final _deviceConnectionChannel = const EventChannel(
    'watch_connectivity_garmin/device_connections',
  );

  // Static because every instance shares the method channel, which only keeps
  // the most recently set handler.
  static final _deviceSelectionController =
      StreamController<List<GarminDevice>>.broadcast();

  @override
  Stream<Map<String, dynamic>> get contextStream =>
      throw UnsupportedError('Unsupported by Garmin watches');

  /// Constructor
  WatchConnectivityGarmin() : super(pluginName: 'watch_connectivity_garmin');

  /// Messages received from any registered Connect IQ application.
  late final Stream<GarminApplicationMessage> applicationMessageStream =
      _applicationMessageChannel
          .receiveBroadcastStream(
            'applicationMessages-${identityHashCode(this)}',
          )
          .map((event) => GarminApplicationMessage.fromMap(event as Map));

  /// Connection changes for Garmin devices known to the Connect IQ SDK.
  ///
  /// Emits `true` when a device connects and `false` when it disconnects.
  late final Stream<bool> deviceConnectionStream = _deviceConnectionChannel
      .receiveBroadcastStream(
        'deviceConnections-${identityHashCode(this)}',
      )
      .map((event) => event as bool);

  /// The devices returned by Garmin Connect after [showDeviceSelection].
  ///
  /// Emits on every reply, even when the same watch is chosen again. A choice
  /// made while nobody listens is not repeated later. The status can still be
  /// [GarminDeviceStatus.notConnected] for a connected watch, so read [devices]
  /// again for the current one.
  ///
  /// iOS only
  Stream<List<GarminDevice>> get deviceSelections =>
      _deviceSelectionController.stream;

  /// The watches known to the Connect IQ SDK.
  ///
  /// On Android this throws a [PlatformException] before [initialize] and when
  /// Garmin Connect's service is down.
  ///
  /// On iOS these are the watches chosen with [showDeviceSelection]. A watch
  /// chosen with an older version of this plugin has an empty name.
  Future<List<GarminDevice>> get devices async {
    final devices = await methodChannel.invokeListMethod<Map>('getDevices');
    return _toDevices(devices ?? const []);
  }

  /// Whether [applicationId] is installed on the connected watches.
  ///
  /// On Android this throws a [PlatformException] before [initialize].
  Future<GarminAppStatus> appStatus(String applicationId) async {
    final status = await methodChannel.invokeMethod<String>('getAppStatus', {
      'applicationId': applicationId,
    });
    return GarminAppStatus.values.asNameMap()[status] ??
        GarminAppStatus.unknown;
  }

  /// Open the Garmin Connect app.
  ///
  /// Returns whether it was opened.
  Future<bool> openGarminConnect() async {
    final opened = await methodChannel.invokeMethod<bool>('openGarminConnect');
    return opened ?? false;
  }

  List<GarminDevice> _toDevices(List<dynamic> devices) =>
      devices.map((e) => GarminDevice.fromMap(e as Map)).toList();

  /// Initialize the platform SDK
  Future<void> initialize(GarminInitializationOptions options) {
    // Set before the first selection can come. Without a handler Flutter keeps
    // the message, and would deliver it late.
    methodChannel.setMethodCallHandler((call) async {
      if (call.method == 'didSelectDevices') {
        _deviceSelectionController.add(_toDevices(call.arguments as List));
      }
    });
    return methodChannel.invokeMethod('initialize', options.toJson());
  }

  /// Send [message] to all connected watches.
  ///
  /// Completes when every watch has answered, or after 60 seconds. Succeeds when
  /// at least one watch accepted the message; the others are only logged. Throws
  /// a [PlatformException] when none accepted it or none is connected.
  @override
  Future<void> sendMessage(Map<String, dynamic> message) =>
      super.sendMessage(message);

  /// Send [message] to a specific registered Connect IQ application.
  ///
  /// Succeeds and fails like [sendMessage].
  Future<void> sendMessageToApplication(
    String applicationId,
    Map<String, dynamic> message,
  ) {
    return methodChannel.invokeMethod('sendMessageToApplication', {
      'applicationId': applicationId,
      'message': message,
    });
  }

  /// Launches Garmin Connect Mobile for the purpose of retrieving a list of
  /// ConnectIQ-compatible devices. Note that by launching GCM, this method
  /// causes the companion app to go into the background, possibly resulting in
  /// the app being suspended. The companion app should expect to be suspended
  /// when calling this method.
  ///
  /// Returned devices are cached natively in UserDefaults
  ///
  /// iOS only
  Future<void> showDeviceSelection() {
    return methodChannel.invokeMethod('showDeviceSelection');
  }

  /// If the Garmin Connect app is installed
  @override
  Future<bool> get isSupported => super.isSupported;

  /// If the companion app is installed on any accessible watches
  @override
  Future<bool> get isReachable => super.isReachable;

  @override
  Future<Map<String, dynamic>> get applicationContext =>
      throw UnsupportedError('Unsupported by Garmin watches');

  @override
  Future<List<Map<String, dynamic>>> get receivedApplicationContexts =>
      throw UnsupportedError('Unsupported by Garmin watches');

  @override
  Future<void> updateApplicationContext(Map<String, dynamic> context) =>
      throw UnsupportedError('Unsupported by Garmin watches');
}
