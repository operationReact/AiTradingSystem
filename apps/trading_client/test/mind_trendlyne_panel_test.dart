import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_trendlyne_panel.dart';

void main() {
  Widget host(Future<Object?> Function() load) => MaterialApp(
    home: Scaffold(body: MindTrendlynePanel(load: load)),
  );

  testWidgets('renders only local quota evidence, not verified connectivity', (tester) async {
    await tester.pumpWidget(host(() async => <String, dynamic>{
      'plan': 'PRO', 'state': 'CONNECTIVITY_UNVERIFIED',
      'usageScope': 'MINTTICK_LOCAL_ROLLING', 'reserved24h': 3,
      'reserved31d': 20, 'dailyAllocation': 10, 'monthlyAllocation': 100,
      'remainingLocalCalls': 7, 'providerConnectivityVerified': false,
    }));
    await tester.pumpAndSettle();
    expect(find.text('3 / 10'), findsOneWidget);
    expect(find.text('20 / 100'), findsOneWidget);
    expect(find.text('Provider connectivity not verified'), findsOneWidget);
    expect(find.text('MintTick-local rolling reservations, not the provider account balance.'), findsOneWidget);
  });

  testWidgets('explicit verification consumes a single action and refreshes status', (tester) async {
    int calls = 0;
    int loads = 0;
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: MindTrendlynePanel(
      load: () async {
        loads++;
        return <String, dynamic>{
          'enabled': true, 'plan': 'PRO', 'usageScope': 'MINTTICK_LOCAL_ROLLING',
          'state': calls == 0 ? 'CONNECTIVITY_UNVERIFIED' : 'CONNECTIVITY_VERIFIED',
          'providerConnectivityVerified': calls > 0, 'remainingLocalCalls': 7,
        };
      },
      verify: () async {
        calls++;
        return <String, dynamic>{'state': 'NUMERIC_RESPONSE_VERIFIED', 'numericResponseVerified': true};
      },
    ))));
    await tester.pumpAndSettle();
    expect(calls, 0);
    await tester.tap(find.text('Verify provider (up to 1 call)'));
    await tester.pumpAndSettle();
    expect(calls, 1);
    expect(loads, 2);
    expect(find.text('Provider numeric response verified'), findsOneWidget);
  });

  testWidgets('failed owner read does not invent quota or connection', (tester) async {
    await tester.pumpWidget(host(() async => throw StateError('synthetic')));
    await tester.pumpAndSettle();
    expect(find.text('Status unavailable'), findsOneWidget);
    expect(find.text('Remaining local calls'), findsNothing);
  });

  testWidgets('shows verified only with real response evidence flag', (tester) async {
    await tester.pumpWidget(host(() async => <String, dynamic>{
      'plan': 'PRO', 'state': 'CONNECTIVITY_VERIFIED',
      'usageScope': 'MINTTICK_LOCAL_ROLLING', 'reserved24h': 1,
      'reserved31d': 1, 'dailyAllocation': 10, 'monthlyAllocation': 100,
      'remainingLocalCalls': 9, 'providerConnectivityVerified': true,
    }));
    await tester.pumpAndSettle();
    expect(find.text('Recent response verified'), findsOneWidget);
    expect(find.text('Recent numeric provider response verified (not data freshness)'), findsOneWidget);
    expect(find.text('Provider connectivity not verified'), findsNothing);
  });
}
