import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/data/authenticated_api_client.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_flattrade_repository.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_flattrade_page.dart';

class _Repository implements HttpCustomerFlattradeRepository {
  bool connected = true;
  bool failHoldings = false;
  bool failStatus = false;
  final reads = <String>[];
  @override
  AuthenticatedApiClient get api => throw UnimplementedError();
  @override
  Future<FlattradeStatus> status() async {
    if (failStatus) throw StateError('private error');
    return FlattradeStatus(true, connected, connected ? DateTime.utc(2099) : null);
  }
  @override
  Future<Uri> start() async => Uri.parse('https://api.minttick.com');
  @override
  Future<void> disconnect() async { connected = false; }
  @override
  Future<Object?> read(String section) async {
    reads.add(section);
    if (section == 'holdings') {
      if (failHoldings) throw StateError('private error');
      return [
        {'exch_tsym': [{'exch': 'NSE', 'tsym': 'TEST-EQ'}],
          'quantity': '2', 'lp': '120', 'average_price': '100',
          'holdingvalue': '240'},
      ];
    }
    if (section == 'funds') return {'cash': '241.78'};
    return <Object>[];
  }
}

void main() {
  testWidgets('connected dashboard loads holdings and verified totals by default', (tester) async {
    final repo = _Repository();
    await tester.pumpWidget(MaterialApp(home: MintTickFlattradePage(repository: repo)));
    await tester.pumpAndSettle();
    expect(find.text('CONNECTED'), findsOneWidget);
    expect(find.text('My holdings'), findsOneWidget);
    expect(find.text('TEST-EQ'), findsOneWidget);
    expect(find.text('₹240.00'), findsWidgets);
    expect(find.text('₹200.00'), findsOneWidget);
    expect(find.text('₹40.00'), findsOneWidget);
    expect(repo.reads, ['holdings']);
    await tester.tap(find.byKey(const ValueKey('flattrade-tab-positions')));
    await tester.pumpAndSettle();
    expect(find.text('No positions reported by Flattrade.'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('flattrade-tab-funds')));
    await tester.pumpAndSettle();
    expect(find.text('₹241.78'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('failed holdings never become zero balance and stale connection clears', (tester) async {
    final repo = _Repository()..failHoldings = true;
    await tester.pumpWidget(MaterialApp(home: MintTickFlattradePage(repository: repo)));
    await tester.pumpAndSettle();
    expect(find.text('Holdings data unavailable — not ₹0'), findsOneWidget);
    expect(find.text('Broker data temporarily unavailable. Refresh to retry.'), findsOneWidget);
    expect(find.text('private error'), findsNothing);
    repo.failStatus = true;
    await tester.tap(find.byKey(const ValueKey('flattrade-refresh-status')));
    await tester.pumpAndSettle();
    expect(find.text('CONNECTED'), findsNothing);
    expect(find.text('NOT CONNECTED'), findsOneWidget);
    expect(find.byKey(const ValueKey('flattrade-portfolio-value')), findsNothing);
    expect(tester.takeException(), isNull);
  });
}
