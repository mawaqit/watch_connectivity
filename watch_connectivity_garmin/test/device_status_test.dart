import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:watch_connectivity_garmin/watch_connectivity_garmin.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const methodChannel = MethodChannel('watch_connectivity_garmin/methods');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];
  Object? reply;

  setUp(() {
    calls.clear();
    reply = null;
    messenger.setMockMethodCallHandler(methodChannel, (call) async {
      calls.add(call);
      return reply;
    });
  });

  tearDown(() {
    messenger.setMockMethodCallHandler(methodChannel, null);
    methodChannel.setMethodCallHandler(null);
  });

  // Goes through the channel buffers, which keep a message that has no handler
  // yet, like on a device.
  Future<void> selectFromNative(List<Map<String, String>> devices) async {
    ServicesBinding.instance.channelBuffers.push(
      methodChannel.name,
      methodChannel.codec.encodeMethodCall(
        MethodCall('didSelectDevices', devices),
      ),
      (_) {},
    );
    await Future<void>.delayed(Duration.zero);
  }

  Future<WatchConnectivityGarmin> initializedWatch() async {
    final watch = WatchConnectivityGarmin();
    await watch.initialize(
      const GarminInitializationOptions(
        applicationId: 'primary',
        urlScheme: 'test',
      ),
    );
    return watch;
  }

  test('devices parses id, name and status', () async {
    reply = [
      {'id': 'a', 'name': 'fēnix 8', 'status': 'connected'},
      {'id': 'b', 'name': 'Venu 3', 'status': 'bluetoothNotReady'},
    ];

    final devices = await WatchConnectivityGarmin().devices;

    expect(calls.single.method, 'getDevices');
    expect(devices.first.id, 'a');
    expect(devices.first.name, 'fēnix 8');
    expect(devices.first.status, GarminDeviceStatus.connected);
    expect(devices.last.status, GarminDeviceStatus.bluetoothNotReady);
  });

  test('an unknown status string is notConnected', () {
    final device = GarminDevice.fromMap(const {
      'id': 'a',
      'name': 'fēnix 8',
      'status': 'asleep',
    });

    expect(device.status, GarminDeviceStatus.notConnected);
  });

  test('a missing name is empty', () {
    final device = GarminDevice.fromMap(const {
      'id': 'a',
      'status': 'connected',
    });

    expect(device.name, '');
  });

  test('no native reply means no devices', () async {
    expect(await WatchConnectivityGarmin().devices, isEmpty);
  });

  test('didSelectDevices emits the chosen devices every time', () async {
    final selections = <List<GarminDevice>>[];
    final watch = await initializedWatch();
    final subscription = watch.deviceSelections.listen(selections.add);
    addTearDown(subscription.cancel);
    const chosen = {'id': 'a', 'name': 'fēnix 8', 'status': 'connected'};

    await selectFromNative([chosen]);
    await selectFromNative([chosen]);
    await Future<void>.delayed(Duration.zero);

    expect(selections.map((devices) => devices.single.id), ['a', 'a']);
    expect(selections.first.single.name, 'fēnix 8');
  });

  test('a selection made before anyone listens is not replayed', () async {
    final watch = await initializedWatch();
    await selectFromNative([
      {'id': 'a', 'name': 'fēnix 8', 'status': 'connected'},
    ]);

    final selections = <List<GarminDevice>>[];
    final subscription = watch.deviceSelections.listen(selections.add);
    addTearDown(subscription.cancel);
    await Future<void>.delayed(Duration.zero);

    expect(selections, isEmpty);
  });

  test('selections arrive from the moment initialize is called', () async {
    final selections = <List<GarminDevice>>[];
    final watch = WatchConnectivityGarmin();
    final subscription = watch.deviceSelections.listen(selections.add);
    addTearDown(subscription.cancel);
    messenger.setMockMethodCallHandler(methodChannel, (call) async {
      await selectFromNative([
        {'id': 'a', 'name': 'fēnix 8', 'status': 'connected'},
      ]);
      return null;
    });

    await watch.initialize(
      const GarminInitializationOptions(
        applicationId: 'primary',
        urlScheme: 'test',
      ),
    );

    expect(selections, hasLength(1));
  });

  test('another instance does not take selections from a listener', () async {
    final selections = <List<GarminDevice>>[];
    final watch = await initializedWatch();
    final subscription = watch.deviceSelections.listen(selections.add);
    addTearDown(subscription.cancel);
    (await initializedWatch()).deviceSelections;

    await selectFromNative([
      {'id': 'a', 'name': '', 'status': 'notConnected'},
    ]);
    await Future<void>.delayed(Duration.zero);

    expect(selections, hasLength(1));
  });

  test(
    'appStatus maps installed and notInstalled, everything else is unknown',
    () async {
      final watch = WatchConnectivityGarmin();
      const expected = {
        'installed': GarminAppStatus.installed,
        'notInstalled': GarminAppStatus.notInstalled,
        'unknown': GarminAppStatus.unknown,
        'something else': GarminAppStatus.unknown,
        null: GarminAppStatus.unknown,
      };

      for (final entry in expected.entries) {
        reply = entry.key;
        expect(await watch.appStatus('data-field'), entry.value);
      }

      expect(calls.first.method, 'getAppStatus');
      expect(calls.first.arguments, {'applicationId': 'data-field'});
    },
  );

  test('openGarminConnect returns whether it opened', () async {
    final watch = WatchConnectivityGarmin();

    reply = true;
    expect(await watch.openGarminConnect(), isTrue);
    reply = null;
    expect(await watch.openGarminConnect(), isFalse);
    expect(calls.first.method, 'openGarminConnect');
  });
}
