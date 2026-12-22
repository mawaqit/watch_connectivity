import 'package:meta/meta.dart';

/// Connection state of a Garmin device
enum GarminDeviceStatus {
  /// Connected and ready to communicate
  connected,

  /// Known but not connected
  notConnected,

  /// The phone's Bluetooth is off or resetting
  ///
  /// iOS only
  bluetoothNotReady,
}

/// Whether a Connect IQ application is on the connected watches
enum GarminAppStatus {
  /// At least one connected watch has the application
  installed,

  /// Every connected watch answered that it does not have the application
  notInstalled,

  /// No watch is connected, or one did not answer
  unknown,
}

/// A Garmin device known to the Connect IQ SDK
@immutable
class GarminDevice {
  /// Platform specific device identifier
  final String id;

  /// Name of the watch, empty when not known
  final String name;

  /// Connection state
  final GarminDeviceStatus status;

  /// Constructor
  const GarminDevice({
    required this.id,
    required this.name,
    required this.status,
  });

  /// Create a device from the platform channel map.
  factory GarminDevice.fromMap(Map<dynamic, dynamic> map) {
    return GarminDevice(
      id: map['id'] as String,
      name: map['name'] as String? ?? '',
      status: GarminDeviceStatus.values.asNameMap()[map['status']] ??
          GarminDeviceStatus.notConnected,
    );
  }
}
