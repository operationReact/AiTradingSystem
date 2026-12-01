import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/data/authenticated_api_client.dart';
import 'package:trading_client/src/features/trading_delivery/trading_delivery_progress_page.dart';

Map<String, dynamic> fixture({DateTime? generatedAt}) {
  final rows = <Map<String, dynamic>>[
    for (final entry in const [('INTRADAY','P00-01'),('SWING','SW-00'),
      ('FNO','FO-00'),('LONG_TERM','LT-00'),('SHARED','SH-01')])
      {'id': entry.$2, 'program': entry.$1, 'phase': 'Baseline',
       'title': 'Scope ${entry.$1}', 'acceptance': 'Verified evidence required',
       'notionUrl': 'https://app.notion.com/p/42736a828cb6810c8a8bc5520ac6f530',
       'status': 'BACKLOG', 'dependsOn': <String>[], 'receipt': null},
  ];
  return {'contractVersion': 'trading.delivery.v1',
    'generatedAt': (generatedAt ?? DateTime.now()).toUtc().toIso8601String(),
    'tradingAuthority': false, 'tickets': rows,
    'observations': [{'program':'INTRADAY','ticketId':'P00-01','metric':'HISTORY_WINDOWS_SUCCEEDED',
      'count':3,'source':'OWNER_PRIVATE_HISTORY_CHECKPOINT','state':'OBSERVED',
      'observedAt':DateTime.now().toUtc().toIso8601String()}],
    'programs': [for (final row in rows) {
      'program': row['program'], 'total': 1, 'verified': 0,
      'blocked': 0, 'inProgress': 0,
      'phases': [{'program':row['program'], 'phase':'Baseline',
        'total':1,'verified':0,'blocked':0}],
    }],
  };
}

class _Repo implements TradingDeliveryProgressRepository {
  bool fail = false;
  int calls = 0;
  DateTime? generatedAt;
  Future<DeliverySnapshot>? pending;

  @override
  Future<DeliverySnapshot> load() async {
    calls++;
    if (fail) throw StateError('offline');
    final request = pending;
    if (request != null) return request;
    return DeliverySnapshot.parse(fixture(generatedAt: generatedAt));
  }
}

void main() {
  test('rejects unreviewed acceptance and inconsistent counts', () {
    final data = fixture();
    (data['tickets'] as List).first['status'] = 'VERIFIED';
    expect(() => DeliverySnapshot.parse(data), throwsFormatException);
    final inconsistent = fixture();
    (inconsistent['programs'] as List).first['total'] = 20;
    expect(() => DeliverySnapshot.parse(inconsistent), throwsFormatException);
  });

  test('implementation completion is independently reconciled and does not verify', () {
    final data = fixture();
    final row = (data['tickets'] as List).first as Map<String, dynamic>;
    final receipt = <String, dynamic>{
      'ticketId':'P00-01','sequence':1,'definitionVersion':1,
      'state':'IN_PROGRESS','receiptKind':'CI','reasonCode':'IMPLEMENTATION_COMPLETED',
      'evidenceRef':'https://github.com/operationReact/AiTradingSystem/pull/2221',
      'revision':'abc','observedAt':DateTime.now().toUtc().toIso8601String(),
    };
    row.addAll({'definitionVersion':1,'status':'IN_PROGRESS','receipt':receipt,
      'implementationCompleted':true,'completionReceipt':receipt});
    final program = (data['programs'] as List).first as Map<String, dynamic>;
    program.addAll({'inProgress':1,'completed':1});
    (program['phases'] as List).first['completed'] = 1;
    final parsed = DeliverySnapshot.parse(data);
    expect(parsed.tickets.first.implementationCompleted, isTrue);
    expect(parsed.programs['INTRADAY']!.completed, 1);
    expect(parsed.programs['INTRADAY']!.verified, 0);
    program['completed'] = 0;
    expect(() => DeliverySnapshot.parse(data), throwsFormatException);
  });

  test('stage receipts are visible without accepting a ticket', () {
    final data = fixture();
    final row = (data['tickets'] as List).last as Map<String, dynamic>;
    row['stageEvidence'] = [{
      'kind':'CI','state':'IN_PROGRESS','evidenceRef':'https://github.com/operationReact/AiTradingSystem/pull/2190',
      'revision':'abc','reasonCode':'CI_RECORDED','observedAt':DateTime.now().toUtc().toIso8601String(),
    }];
    final parsed = DeliverySnapshot.parse(data);
    expect(parsed.tickets.last.hasKind('CI'), isTrue);
    expect(parsed.tickets.last.hasEvidence, isTrue);
    expect(parsed.programs['SHARED']!.verified, 0);
    expect(parsed.tickets.last.status, 'BACKLOG');
  });

  testWidgets('shows independent program progress and real source observations', (tester) async {
    final repo = _Repo();
    await tester.pumpWidget(MaterialApp(home: TradingDeliveryProgressPage(repository: repo)));
    await tester.pumpAndSettle();
    expect(find.text('Intraday · delivery acceptance'), findsOneWidget);
    expect(find.text('0/1'), findsOneWidget);
    expect(find.textContaining('HISTORY WINDOWS SUCCEEDED'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('delivery-tab-SWING')));
    await tester.pumpAndSettle();
    expect(find.text('Swing · delivery acceptance'), findsOneWidget);
    expect(find.textContaining('Source evidence has not been captured'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('delivery-tab-LONG_TERM')));
    await tester.pumpAndSettle();
    expect(find.text('Long-term · delivery acceptance'), findsOneWidget);
    repo.fail = true;
    await tester.tap(find.byKey(const ValueKey('delivery-refresh')));
    await tester.pumpAndSettle();
    expect(find.textContaining('Progress could not be verified'), findsOneWidget);
    expect(find.text('0/1'), findsNothing);
    await tester.pumpWidget(const SizedBox.shrink());
  });

  testWidgets('expires the old count during a stalled refresh and recovers', (tester) async {
    final repo = _Repo()
      ..generatedAt = DateTime.now().toUtc().subtract(const Duration(seconds: 110));
    final refresh = find.byKey(const ValueKey('delivery-refresh'));
    await tester.pumpWidget(MaterialApp(home: TradingDeliveryProgressPage(repository: repo)));
    await tester.pumpAndSettle();
    expect(find.text('0/1'), findsOneWidget);

    repo.pending = Completer<DeliverySnapshot>().future;
    await tester.tap(refresh);
    await tester.pump();
    await tester.pump(const Duration(seconds: 11));
    expect(find.text('0/1'), findsNothing);
    expect(find.textContaining('Progress snapshot is stale'), findsOneWidget);
    await tester.pump(const Duration(seconds: 10));
    expect(find.textContaining('Progress refresh timed out'), findsOneWidget);
    expect(tester.widget<IconButton>(refresh).onPressed, isNotNull);

    repo
      ..pending = null
      ..generatedAt = null;
    await tester.tap(refresh);
    await tester.pumpAndSettle();
    expect(find.text('0/1'), findsOneWidget);
    await tester.pumpWidget(const SizedBox.shrink());
  });

  testWidgets('polls automatically and rejects an expired response', (tester) async {
    final repo = _Repo();
    await tester.pumpWidget(MaterialApp(home: TradingDeliveryProgressPage(repository: repo)));
    await tester.pumpAndSettle();
    expect(repo.calls, 1);

    repo.generatedAt = DateTime.now().toUtc().subtract(const Duration(minutes: 3));
    await tester.pump(const Duration(seconds: 30));
    await tester.pumpAndSettle();
    expect(repo.calls, 2);
    expect(find.text('0/1'), findsNothing);
    expect(find.textContaining('Progress snapshot is stale'), findsOneWidget);
    await tester.pumpWidget(const SizedBox.shrink());
  });

  testWidgets('clears the previous data when the owner session expires', (tester) async {
    final repo = _Repo();
    await tester.pumpWidget(MaterialApp(home: TradingDeliveryProgressPage(repository: repo)));
    await tester.pumpAndSettle();
    expect(find.text('0/1'), findsOneWidget);

    final response = Completer<DeliverySnapshot>();
    repo.pending = response.future;
    await tester.tap(find.byKey(const ValueKey('delivery-refresh')));
    await tester.pump();
    response.completeError(const ApiHttpFailure('AUTHENTICATION_REJECTED', null, 401));
    await tester.pumpAndSettle();
    expect(find.text('0/1'), findsNothing);
    expect(find.text('Sign in again to view delivery progress.'), findsOneWidget);
    await tester.pumpWidget(const SizedBox.shrink());
  });
}
