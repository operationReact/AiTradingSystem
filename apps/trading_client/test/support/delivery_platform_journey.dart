import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:trading_client/src/auth/customer_identity.dart';
import 'package:trading_client/src/data/authenticated_api_client.dart';
import 'package:trading_client/src/data/operator_session.dart';
import 'package:trading_client/src/features/trading_delivery/trading_delivery_progress_page.dart';

class _FixtureIdentity extends UnavailableCustomerIdentity {
  const _FixtureIdentity();
  @override
  bool get isConfigured => true;
  @override
  Future<String?> accessToken() async => 'isolated-fixture-owner-token';
}

// Native live-frame bindings may settle before asynchronous repository work
// completes. Wait for the actual UI contract, not the absence of animation.
Future<void> _awaitVisible(WidgetTester tester, Finder target) async {
  for (var i = 0; i < 120 && target.evaluate().isEmpty; i++) {
    await tester.pump(const Duration(milliseconds: 250));
  }
  expect(target, findsOneWidget, reason: 'Dashboard did not reach the expected state');
  await tester.ensureVisible(target);
  await tester.pump();
}

/// Platform rendering and client authorization contract, not a live Cognito login.
/// The positive payload comes from the real PostgreSQL + Spring owner HTTP IT.
void deliveryPlatformJourney() {
  testWidgets('renders DB-backed delivery snapshot and clears it on owner rejection', (tester) async {
    const encoded = String.fromEnvironment('DELIVERY_ACCEPTANCE_FIXTURE');
    expect(encoded, isNotEmpty, reason: 'DB-backed acceptance fixture is required');
    final raw = jsonDecode(utf8.decode(base64Decode(encoded))) as Map<String, dynamic>;
    final original = DeliverySnapshot.parse(raw);
    expect(original.tickets.length, 93);
    expect(original.programs['SHARED']!.total, 9);
    expect(original.observations.any((o) =>
      o.metric == 'REGISTERED_TICKET_DEFINITIONS' && o.count == 93), isTrue);
    final previousIdentity = MintTickIdentity.current;
    MintTickIdentity.current = const _FixtureIdentity();
    final session = OperatorSession()..markCustomerAuthenticated();
    var rejected = false;
    var calls = 0;
    final requests = <http.Request>[];
    final client = MockClient((request) async {
      // Assert request details outside the repository's broad error handler.
      requests.add(request);
      calls++;
      if (rejected) return http.Response('{}', 403);
      // The recorded fixture must not expire in transit between CI runners.
      // Update only the display clock; preserve source observations and receipt timestamps.
      final payload = {...raw, 'generatedAt': DateTime.now().toUtc().toIso8601String()};
      return http.Response(jsonEncode(payload), 200, headers: {'content-type':'application/json'});
    });
    addTearDown(() async {
      await tester.pumpWidget(const SizedBox.shrink());
      await tester.pump();
      client.close();
      MintTickIdentity.current = previousIdentity;
    });
    final api = AuthenticatedApiClient(session: session, client: client,
      baseUri: Uri.parse('https://delivery-acceptance.invalid'));
    await tester.pumpWidget(MaterialApp(home: TradingDeliveryProgressPage(
      repository: HttpTradingDeliveryProgressRepository(api))));
    final sharedTab = find.byKey(const ValueKey('delivery-tab-SHARED'));
    await _awaitVisible(tester, sharedTab);
    await tester.tap(sharedTab);
    await _awaitVisible(tester, find.text('Shared · delivery acceptance'));
    await _awaitVisible(tester, find.text('${original.programs['SHARED']!.completed}/9'));
    await _awaitVisible(tester, find.textContaining('Evidence recorded'));
    final firstCalls = calls;
    final refresh = find.byKey(const ValueKey('delivery-refresh'));
    await _awaitVisible(tester, refresh);
    await tester.tap(refresh);
    for (var i = 0; i < 120 &&
        (calls <= firstCalls || tester.widget<IconButton>(refresh).onPressed == null); i++) {
      await tester.pump(const Duration(milliseconds: 250));
    }
    expect(calls, greaterThan(firstCalls));
    expect(tester.widget<IconButton>(refresh).onPressed, isNotNull);
    rejected = true;
    await tester.tap(refresh);
    await _awaitVisible(tester, find.text('This progress board is available only to the configured owner.'));
    for (final request in requests) {
      expect(request.method, 'GET');
      expect(request.url.path, '/api/customer/mind/v1/delivery-progress');
      final headers = {for (final entry in request.headers.entries)
        entry.key.toLowerCase(): entry.value};
      expect(headers['authorization'], 'Bearer isolated-fixture-owner-token');
      expect(headers.containsKey('x-api-key'), isFalse);
    }
    expect(find.text('Shared · delivery acceptance'), findsNothing);
    expect(find.textContaining('isolated-fixture-owner-token'), findsNothing);
  });
}
