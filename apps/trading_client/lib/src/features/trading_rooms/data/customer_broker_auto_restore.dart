import 'dart:async';

import '../../../data/authenticated_api_client.dart';
import 'customer_angel_one_repository.dart';
import 'customer_upstox_repository.dart';
import 'customer_flattrade_repository.dart';

/// Explicit restoration state for one broker. Every value is derived from the
/// server's answer; nothing here is cached connection state from a previous session.
enum BrokerRestoreState {
  /// Not attempted yet.
  idle,

  /// A verified status or configured-login request is in flight.
  restoring,

  /// The backend reports a live broker session.
  connected,

  /// A transient or unexpected failure; the customer may retry from the broker page.
  failed,

  /// The previous session reached its expiry; automatic restore was not possible.
  expired,

  /// Only the customer can authorize again (not an eligible owner, or the broker rejected the login).
  reconnectRequired,
}

/// A best-effort, nonblocking session restoration after a verified MintTick
/// CUSTOMER login. The backend is the sole authority for the configured owner
/// identity and for reading Angel One SSM credentials.
///
/// Restoration never blocks sign-in, never starts browser OAuth and never sends
/// broker credentials from the device. Concurrent callers share one in-flight run,
/// so a sign-in cannot trigger duplicate broker logins.
class CustomerBrokerAutoRestore {
  CustomerBrokerAutoRestore({
    required this.angelOne,
    required this.upstox,
    this.flattrade,
    this.useRestoreEndpoint = false,
    this.retryDelays = const [Duration(milliseconds: 400), Duration(milliseconds: 1200)],
    Future<void> Function(Duration delay)? wait,
  }) : _wait = wait ?? Future<void>.delayed;

  final HttpCustomerAngelOneRepository angelOne;
  final HttpCustomerUpstoxRepository upstox;
  final HttpCustomerFlattradeRepository? flattrade;
  final bool useRestoreEndpoint;

  /// Backoff before each retry of a transient failure. Total attempts = length + 1.
  final List<Duration> retryDelays;
  final Future<void> Function(Duration delay) _wait;

  /// Shared by every instance on this device, so overlapping sign-in events cannot
  /// start two broker logins for the same customer.
  static Future<BrokerRestoreResult>? _inFlight;

  Future<BrokerRestoreResult> restore() {
    final running = _inFlight;
    if (running != null) return running;
    final future = _restoreOnce();
    _inFlight = future;
    unawaited(future.whenComplete(() {
      if (identical(_inFlight, future)) _inFlight = null;
    }));
    return future;
  }

  Future<BrokerRestoreResult> _restoreOnce() async {
    final flattradeResult = _restoreFlattrade();
    final upstoxResult = await _restoreUpstox();
    final angel = await _restoreAngelOne();
    return BrokerRestoreResult(
      angelOneConnected: angel.state == BrokerRestoreState.connected,
      angelOneState: angel.state,
      angelOneFailureCode: angel.failureCode,
      upstoxConnected: upstoxResult.connected,
      upstoxAuthorizationRequired: upstoxResult.authorizationRequired,
      flattradeState: await flattradeResult,
    );
  }

  Future<BrokerRestoreState> _restoreFlattrade() async {
    final repository = flattrade;
    if (repository == null) return BrokerRestoreState.idle;
    try {
      // Owner-authenticated status also restores a securely persisted session
      // on the server. Never launch a browser or generate a replacement token.
      final status = await _withRetry(repository.status);
      if (status.connected && status.expiresAt != null &&
          status.expiresAt!.isAfter(DateTime.now())) {
        return BrokerRestoreState.connected;
      }
      return status.configured
          ? BrokerRestoreState.reconnectRequired
          : BrokerRestoreState.idle;
    } on ApiFailure catch (failure) {
      return _requiresCustomerAction(failure)
          ? BrokerRestoreState.reconnectRequired
          : BrokerRestoreState.failed;
    } catch (_) {
      return BrokerRestoreState.failed;
    }
  }

  Future<_UpstoxOutcome> _restoreUpstox() async {
    // Reuse valid broker sessions to avoid revoking Upstox's previous token.
    // Only the explicitly bound Cognito owner can use an optional approved
    // individual-app PIN + TOTP flow; backend verifies the owner again.
    // Other customers stay on the normal Upstox-hosted OAuth login.
    try {
      var status = await upstox.status();
      var connected = status.connected;
      if (!connected && status.available) {
        try {
          if (await upstox.configuredLoginAvailable()) {
            status = await (useRestoreEndpoint ? upstox.restoreConfigured() : upstox.connectConfigured());
            connected = status.connected;
          }
        } catch (_) {
          // Unsupported app type, unavailable secrets, broker denial or 404
          // from an older backend: keep normal Upstox OAuth available.
        }
      }
      return _UpstoxOutcome(
        connected: connected,
        authorizationRequired: status.available && !connected,
      );
    } catch (_) {
      // A network failure is not evidence of an expired broker grant.
      return const _UpstoxOutcome(connected: false, authorizationRequired: false);
    }
  }

  Future<_AngelOutcome> _restoreAngelOne() async {
    try {
      // Verify the live status first: reconnecting a live session needlessly can
      // invalidate streaming tokens and hit provider limits.
      final status = await _withRetry(angelOne.status);
      if (status.connected) {
        return const _AngelOutcome(BrokerRestoreState.connected);
      }

      final expired = await _diagnosticsExpired();
      // Server verifies the exact Cognito subject, then securely uses SSM.
      // This API does not accept client-supplied broker credentials.
      final eligible = await _withRetry(angelOne.configuredLoginAvailable);
      if (!eligible) {
        return _AngelOutcome(expired
            ? BrokerRestoreState.expired
            : BrokerRestoreState.reconnectRequired);
      }

      final connected = await _withRetry(useRestoreEndpoint
          ? angelOne.restoreConfigured : angelOne.connectConfigured);
      if (connected.connected) {
        return const _AngelOutcome(BrokerRestoreState.connected);
      }
      return const _AngelOutcome(BrokerRestoreState.failed, failureCode: 'NOT_CONNECTED');
    } on ApiFailure catch (failure) {
      if (_requiresCustomerAction(failure)) {
        return _AngelOutcome(BrokerRestoreState.reconnectRequired,
            failureCode: failure.code);
      }
      return _AngelOutcome(BrokerRestoreState.failed, failureCode: failure.code);
    } catch (_) {
      // Configuration or parsing errors never block sign-in; the broker page
      // shows the actual server status and offers a manual reconnect.
      return const _AngelOutcome(BrokerRestoreState.failed, failureCode: 'RESTORE_UNAVAILABLE');
    }
  }

  Future<bool> _diagnosticsExpired() async {
    try {
      final diagnostics = await _withRetry(angelOne.diagnostics);
      return diagnostics.expiryStatus == 'EXPIRED';
    } catch (_) {
      // Diagnostics are informational; restore continues from the owner check.
      return false;
    }
  }

  /// Retries only transient failures (transport, 429, 5xx) with bounded backoff.
  /// Authorization, validation and parsing failures are never retried.
  Future<T> _withRetry<T>(Future<T> Function() action) async {
    for (var attempt = 0;; attempt++) {
      try {
        return await action();
      } on ApiFailure catch (failure) {
        if (!_isTransient(failure) || attempt >= retryDelays.length) rethrow;
        await _wait(retryDelays[attempt]);
      }
    }
  }

  static bool _isTransient(ApiFailure failure) {
    if (failure is ApiTransportFailure) return true;
    final status = failure.statusCode;
    if (status == null) return false;
    if (_requiresCustomerAction(failure)) return false;
    return status == 429 || status >= 500;
  }

  /// The broker rejected the owner's login or the session is not authorized.
  /// Automatic retries cannot fix this; the owner must reauthorize.
  static bool _requiresCustomerAction(ApiFailure failure) {
    if (failure is ApiAuthenticationRequired) return true;
    final status = failure.statusCode;
    return status == 401 || status == 403 || status == 502;
  }
}

class _UpstoxOutcome {
  const _UpstoxOutcome({required this.connected, required this.authorizationRequired});
  final bool connected;
  final bool authorizationRequired;
}

class _AngelOutcome {
  const _AngelOutcome(this.state, {this.failureCode});
  final BrokerRestoreState state;
  final String? failureCode;
}

class BrokerRestoreResult {
  const BrokerRestoreResult({
    required this.angelOneConnected,
    required this.upstoxConnected,
    required this.upstoxAuthorizationRequired,
    this.angelOneState = BrokerRestoreState.idle,
    this.angelOneFailureCode,
    this.flattradeState = BrokerRestoreState.idle,
  });

  final bool angelOneConnected;
  final BrokerRestoreState angelOneState;

  /// Sanitized, stable failure code only. Never a provider message or secret.
  final String? angelOneFailureCode;
  final bool upstoxConnected;
  final bool upstoxAuthorizationRequired;
  final BrokerRestoreState flattradeState;
  bool get flattradeConnected => flattradeState == BrokerRestoreState.connected;
}
