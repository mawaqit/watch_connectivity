# Mawaqit fork

* Register multiple Connect IQ application IDs.
* Add targeted application sends and source-aware application messages.
* Add a Garmin device connection stream.
* Fix an Android crash ("Reply already submitted") when Garmin Connect restarts after `initialize`.
* Fix Android crashes when Garmin Connect's service is unavailable during `initialize`, `isReachable` or a send.
* Fix iOS crashes when the Connect IQ SDK calls an `isReachable` or send completion more than once; SDK calls now run on the main thread and time out if the SDK never answers.
* Android: refresh watch app message registration on every `isReachable`, so watch-to-phone messages keep arriving when a "device connected" broadcast was missed.
* Add `devices`, `appStatus`, `openGarminConnect` and `deviceSelections` (iOS) to report each watch's name, connection and whether an application is installed.
* A send now succeeds when at least one connected watch accepted it, instead of failing when any watch did not. The watches that failed are logged.
* iOS: keep the chosen watch when iOS closed the app while Garmin Connect was open.
* `deviceSelections` no longer repeats a selection that was made before anyone listened.
* Android: `isReachable`, `initialize` and sends no longer wait forever. They end after 10 seconds per watch, 15 seconds and 60 seconds.
* iOS: send to all watches at the same time, so that a send ends after 60 seconds instead of 60 seconds per watch.
* Android: `initialize` can be called again after an error or a hot restart.
* Android: `appStatus` first waits a moment for an older question to be answered, before it asks its own.
* Android: `isPaired` and sends report an error when Garmin Connect's service is down.
* Android: read the watches off the main thread, and send messages in the order they were made.
* Android: closing one Flutter engine no longer shuts down the SDK another engine started.

## 0.1.12

- Supports SwiftPM

## 0.1.11

- Upgrades `watch_connectivity_platform_interface` to version 0.4.0

## 0.1.10

- Fixes NPE on hot reload

## 0.1.9

- Upgrades `watch_connectivity_platform_interface` to version 0.3.0

## 0.1.8

- Android compileSdkVersion 36

## 0.1.7

- Upgrades ConnectIQ to version 1.7.0

## 0.1.6

- Upgrades `watch_connectivity_platform_interface`

## 0.1.5

- Updates ConnectIQ to version 2.0.3
- The ConnectIQ pod no longer needs to be manually added to the Podspec
- Adds `connectType` and `adbPort` parameters to the `initialize` method to allow using the Garmin emulator

## 0.1.4

- Fix folder structure

## 0.1.3

- Adds namespace to `build.gradle` to support Gradle 8
- Changes Android package name from `com.example...` to `dev.rexios...`

## 0.1.2

- Fixes Android build issue

## 0.1.1

- Makes some Podfile changes unnecessary

## 0.1.0

- Initial release
