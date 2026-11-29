import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/data/authenticated_api_client.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_angel_one_repository.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_broker_auto_restore.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_upstox_repository.dart';

class _Angel extends Fake implements HttpCustomerAngelOneRepository {
  bool owner = true;
  bool connected = false;
  String expiry = 'NOT_CONNECTED';
  int transientStatusFailures = 0;
  Object? connectError;
  int statusCalls = 0;
  int connectCalls = 0;
  Duration connectLatency = Duration.zero;

  @override
  Future<CustomerAngelOneConnection> status() async {
    statusCalls++;
    if (transientStatusFailures > 0) {
      transientStatusFailures--;
      throw const ApiTransportFailure('NETWORK_UNAVAILABLE', null);
    }
    return _connection(connected);
  }

  @override
  Future<CustomerAngelOneDiagnostics> diagnostics() async =>
      CustomerAngelOneDiagnostics(
        connected: connected,
        expiryStatus: expiry,
        lastFailureCode: null,
        configuredLoginAvailable: owner,
      );

  @override
  Future<bool> configuredLoginAvailable() async => owner;

  @override
  Future<CustomerAngelOneConnection> connectConfigured() async {
    connectCalls++;
    if (connectLatency > Duration.zero) await Future<void>.delayed(connectLatency);
    final error = connectError;
    if (error != null) throw error;
    connected = true;
    return _connection(true);
  }

  static CustomerAngelOneConnection _connection(bool connected) =>
      CustomerAngelOneConnection(
        connected: connected,
        clientCodeMasked: connected ? '***234' : null,
        expiresAt: null,
        orderExecutionEnabled: false,
      );
}

class _NoUpstox extends Fake implements HttpCustomerUpstoxRepository {
  @override
  Future<CustomerUpstoxStatus> status() async => const CustomerUpstoxStatus(
        available: false,
        connected: false,
        accountMasked: null,
        expiresAt: null,
        orderExecutionEnabled: false,
      );
}

CustomerBrokerAutoRestore _restore(_Angel angel) => CustomerBrokerAutoRestore(
      angelOne: angel,
      upstox: _NoUpstox(),
      // Deterministic: retries happen immediately in tests.
      retryDelays: const [Duration.zero, Duration.zero],
      wait: (_) async {},
    );

void main() {
  test('transient status failures retry with bounded backoff, then connect', () async {
    final angel = _Angel()..transientStatusFailures = 2;
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.connected);
    expect(result.angelOneConnected, isTrue);
    expect(angel.statusCalls, 3);
  });

  test('transient failures that never clear end as FAILED with a sanitized code', () async {
    final angel = _Angel()..transientStatusFailures = 10;
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.failed);
    expect(result.angelOneConnected, isFalse);
    expect(result.angelOneFailureCode, 'NETWORK_UNAVAILABLE');
    expect(angel.statusCalls, 3, reason: 'one attempt plus two bounded retries');
  });

  test('a broker 5xx during configured login retries, then reports FAILED', () async {
    final angel = _Angel()
      ..connectError = const ApiHttpFailure('UNAVAILABLE', null, 503);
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.failed);
    expect(result.angelOneFailureCode, 'UNAVAILABLE');
    expect(angel.connectCalls, 3);
  });

  test('a 401 from configured login is never retried and asks the owner to reconnect', () async {
    final angel = _Angel()
      ..connectError = const ApiHttpFailure('AUTH_REJECTED', null, 401);
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.reconnectRequired);
    expect(result.angelOneFailureCode, 'AUTH_REJECTED');
    expect(angel.connectCalls, 1);
  });

  test('a rejected broker login (502) requires reauthorization, not a retry loop', () async {
    final angel = _Angel()
      ..connectError = const ApiHttpFailure('PROFILE_MISMATCH', null, 502);
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.reconnectRequired);
    expect(angel.connectCalls, 1);
  });

  test('a non-owner customer is asked to reconnect and never reaches configured login', () async {
    final angel = _Angel()..owner = false;
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.reconnectRequired);
    expect(result.angelOneConnected, isFalse);
    expect(angel.connectCalls, 0);
  });

  test('an expired session for a non-owner is reported as EXPIRED', () async {
    final angel = _Angel()
      ..owner = false
      ..expiry = 'EXPIRED';
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.expired);
    expect(angel.connectCalls, 0);
  });

  test('an expired owner session is restored through configured login', () async {
    final angel = _Angel()..expiry = 'EXPIRED';
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.connected);
    expect(angel.connectCalls, 1);
  });

  test('an authorization failure from status is reported, not thrown', () async {
    final angel = _Angel();
    final failing = _FailingStatus();
    final result = await CustomerBrokerAutoRestore(
      angelOne: failing,
      upstox: _NoUpstox(),
      retryDelays: const [Duration.zero],
      wait: (_) async {},
    ).restore();
    expect(result.angelOneState, BrokerRestoreState.reconnectRequired);
    expect(result.angelOneConnected, isFalse);
    expect(angel.connectCalls, 0);
  });

  test('an unexpected error becomes FAILED without leaking its message', () async {
    final angel = _Angel()..connectError = StateError('secret-ish internal detail');
    final result = await _restore(angel).restore();
    expect(result.angelOneState, BrokerRestoreState.failed);
    expect(result.angelOneFailureCode, 'RESTORE_UNAVAILABLE');
    expect(result.angelOneFailureCode, isNot(contains('secret')));
  });

  test('overlapping sign-in restores share one broker login', () async {
    final angel = _Angel()..connectLatency = const Duration(milliseconds: 20);
    final first = _restore(angel);
    final second = _restore(angel);
    final results = await Future.wait([first.restore(), second.restore()]);
    expect(angel.connectCalls, 1);
    expect(results[0].angelOneState, BrokerRestoreState.connected);
    expect(results[1].angelOneState, BrokerRestoreState.connected);
  });

  test('a later sign-in starts a fresh restore after the previous one finished', () async {
    final angel = _Angel();
    await _restore(angel).restore();
    angel.connected = false;
    await _restore(angel).restore();
    expect(angel.connectCalls, 2);
  });
}

class _FailingStatus extends _Angel {
  @override
  Future<CustomerAngelOneConnection> status() async {
    statusCalls++;
    throw const ApiAuthenticationRequired();
  }
}
