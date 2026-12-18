import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_live_stock_scanner.dart';

Map<String,dynamic> fixture({DateTime? now, bool empty = false}) {
  final at = (now ?? DateTime.now()).toUtc();
  final bar = DateTime.utc(2026,12,14,4);
  return {
    'asOf': at.toIso8601String(),
    'startedAt': empty ? null : bar.subtract(const Duration(minutes:5)).toIso8601String(),
    'latestClosedBarAt': empty ? null : bar.toIso8601String(),
    'stocks': empty ? [] : [
      {'instrumentId':1,'symbol':'ALPHA','latestBarState':'COMPLETED',
        'lastAcceptedAt':bar.toIso8601String(),'lastCompletedAt':bar.toIso8601String()},
      {'instrumentId':2,'symbol':'BETA','latestBarState':'FAILED',
        'lastAcceptedAt':bar.toIso8601String(),'lastFailedAt':bar.toIso8601String()},
      {'instrumentId':3,'symbol':'GAMMA','latestBarState':'NOT_OBSERVED'},
    ],
  };
}

void main() {
  test('stock receipts reject fabricated completion and duplicate identities', () {
    final raw = fixture();
    final snapshot = MindStockActivitySnapshot.parse(raw);
    expect(snapshot.stocks.first.state, MindStockBarState.completed);
    expect(snapshot.freshAt(snapshot.asOf.add(const Duration(seconds:13))), isFalse);
    final rows = raw['stocks'] as List;
    rows[0].remove('lastCompletedAt');
    expect(() => MindStockActivitySnapshot.parse(raw), throwsFormatException);
    final duplicate = fixture();
    final duplicateRows = duplicate['stocks'] as List;
    duplicateRows.add(duplicateRows.first);
    expect(() => MindStockActivitySnapshot.parse(duplicate), throwsFormatException);
    expect(MindStockActivitySnapshot.parse(fixture(empty:true)).stocks, isEmpty);
  });

  testWidgets('scanner displays real symbols, filter and drill down', (tester) async {
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
      child: MindLiveStockScanner(load: () async => fixture(), onNavigate: (_) {}),
    ))));
    await tester.pump();
    expect(find.text('ALPHA'), findsOneWidget);
    expect(find.text('BETA'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-stock-1')));
    await tester.pump();
    expect(find.text('Stock intelligence · ALPHA'), findsOneWidget);
    await tester.tap(find.text('Failed 1'));
    await tester.pump();
    expect(find.text('ALPHA'), findsNothing);
    expect(find.text('BETA'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('selected stock renders actual strategy outcome', (tester) async {
    final raw = fixture();
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
      child: MindLiveStockScanner(load: () async => raw, onNavigate: (_) {},
        loadResearch: (id) async => {
          'instrumentId': id, 'startedAt': raw['startedAt'],
          'asOf': raw['asOf'], 'latestClosedBarAt': raw['latestClosedBarAt'],
          'latestResearch': {'candleAt': raw['latestClosedBarAt'], 'rules': [
            {'strategyId': 'STR-002', 'direction': 'LONG', 'outcome': 'WARMING_UP'},
          ]},
        }),
    ))));
    await tester.pump();
    await tester.tap(find.byKey(const ValueKey('mind-stock-1')));
    await tester.pump();
    await tester.pump();
    await tester.tap(find.text('0 observations · 1 warming up'));
    await tester.pumpAndSettle();
    expect(find.text('STR-002 · LONG'), findsOneWidget);
    expect(find.text('WARMING_UP'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('unavailable endpoint does not fabricate a roster', (tester) async {
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: MindLiveStockScanner(
      load: () async => throw StateError('not deployed'), onNavigate: (_) {},
    ))));
    await tester.pump();
    expect(find.text('Stock telemetry unavailable'), findsOneWidget);
    expect(find.byKey(const ValueKey('mind-stock-1')), findsNothing);
    await tester.pumpWidget(const SizedBox());
  });
}
