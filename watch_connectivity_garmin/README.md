A wrapper for the ConnectIQ SDK to communicate with Garmin watches

## Multiple Connect IQ applications

Keep the existing `applicationId` as the primary target and register other
application IDs during initialization:

```dart
await watch.initialize(const GarminInitializationOptions(
  applicationId: watchAppId,
  additionalApplicationIds: [dataFieldId],
  urlScheme: 'example',
));
```

`sendMessage()` and `messageStream` retain their original behavior. Use
`sendMessageToApplication()` for a specific target and
`applicationMessageStream` when the source application ID is required.

A send succeeds when at least one connected watch accepted the message. It
throws when none did, or when no watch is connected.

Listen to `deviceConnectionStream` when cached data should be replayed after a
Garmin device reconnects. It emits `true` for connected status changes and
`false` for disconnected status changes.

## Watch status

`devices` lists the watches with their name and connection state.
`appStatus(applicationId)` tells whether an application is installed on the
connected watches; `unknown` means no watch is connected or one did not answer.
`openGarminConnect()` opens Garmin Connect.

Before `initialize`, `devices` and `appStatus` throw a `PlatformException` on
Android. `devices` also throws there when Garmin Connect's service is down. iOS
returns the saved watches and `unknown` instead.

On iOS, `deviceSelections` emits the chosen watches each time Garmin Connect
returns from `showDeviceSelection()`. Watches chosen with an older version have
an empty name until they are chosen again. The status in this event can still
read `notConnected` for a connected watch, so read `devices` again.

## NOTE

By using this plugin, you accept the [ConnectIQ license agreement](https://developer.garmin.com/connect-iq/sdk/).

## Getting Started

iOS podfile changes:
```ruby
platform :ios, '13.0'
```

iOS Info.plist changes:
```xml
<key>CFBundleDisplayName</key>
<string>${PRODUCT_NAME}</string>
<key>CFBundleURLTypes</key>
<array>
    <dict>
        <key>CFBundleTypeRole</key>
        <string>None</string>
        <key>CFBundleURLName</key>
        <string>{your.bundle.identifier}</string>
        <key>CFBundleURLSchemes</key>
        <array>
            <string>{your-unique-string}</string>
        </array>
    </dict>
</array>
<key>LSApplicationQueriesSchemes</key>
<array>
    <string>gcm-ciq</string>
</array>
<key>NSBluetoothPeripheralUsageDescription</key>
<string>Used to connect to wearable devices</string>
<key>NSBluetoothAlwaysUsageDescription</key>
<string>Used to connect to wearable devices</string>
<key>UIBackgroundModes</key>
<array>
    <string>bluetooth-central</string>
</array>
```

## Usage

<!-- embedme readme/usage.dart -->
```dart
import 'dart:io';

import 'package:watch_connectivity_garmin/watch_connectivity_garmin.dart';

void example() {
  final watch = WatchConnectivityGarmin();

  // Must be called before any other methods
  watch.initialize(
    const GarminInitializationOptions(
      applicationId: 'your-application-id',
      urlScheme: 'your-url-scheme',
    ),
  );

  if (Platform.isIOS) {
    // On iOS, the Garmin Connect app must be launched to retrieve a list of
    // paired devices. This should be user-initiated, as the process will
    // suspend your app.
    watch.showDeviceSelection();
  }

  // Use as you would WatchConnectivity
}

```

## Unsupported Features

The following features are not supported by Garmin watches:
- Application context

Attempted usage of these features will throw an UnsupportedError

## Additional Information

See [watch_connectivity](https://pub.dev/packages/watch_connectivity) for more detailed documentation
