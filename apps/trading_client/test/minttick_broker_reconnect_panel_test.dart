import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_broker_reconnect_panel.dart';

Widget _host(MintTickBrokerReconnectPanel panel) =>
    MaterialApp(home: Scaffold(body: panel));

void main() {
  testWidgets('Angel One room shows a reconnect message and opens its authorization',
      (tester) async {
    String? opened;
    await tester.pumpWidget(_host(MintTickBrokerReconnectPanel(
      selectedBroker: 'ANGEL_ONE',
      onReconnect: (broker) async { opened = broker; },
      onRefresh: () async {},
    )));

    expect(find.text('Reconnect Angel One to enable live orders'), findsOneWidget);
    expect(find.textContaining('No order is placed'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('broker-reconnect-action')));
    expect(opened, 'ANGEL_ONE');
    expect(find.text('Reconnect Angel One'), findsOneWidget);
  });

  testWidgets('Upstox room offers authorization for Upstox, not Angel One',
      (tester) async {
    String? opened;
    await tester.pumpWidget(_host(MintTickBrokerReconnectPanel(
      selectedBroker: 'UPSTOX',
      onReconnect: (broker) async { opened = broker; },
      onRefresh: () async {},
    )));

    expect(find.text('Reconnect Upstox to enable live orders'), findsOneWidget);
    expect(find.text('Authorize Upstox'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('broker-reconnect-action')));
    expect(opened, 'UPSTOX');
  });

  testWidgets('a room without an assigned broker shows no authorization action',
      (tester) async {
    await tester.pumpWidget(_host(MintTickBrokerReconnectPanel(
      selectedBroker: null,
      onReconnect: (_) async {},
      onRefresh: () async {},
    )));

    expect(find.text('Choose a broker for this room to enable live orders'),
        findsOneWidget);
    expect(find.byKey(const ValueKey('broker-reconnect-action')), findsNothing);
  });

  testWidgets('the refresh action reloads status after reconnecting', (tester) async {
    var refreshed = 0;
    await tester.pumpWidget(_host(MintTickBrokerReconnectPanel(
      selectedBroker: 'ANGEL_ONE',
      onReconnect: (_) async {},
      onRefresh: () async => refreshed++,
    )));

    await tester.tap(find.byKey(const ValueKey('broker-refresh-action')));
    await tester.pump();
    expect(refreshed, 1);
  });
}
