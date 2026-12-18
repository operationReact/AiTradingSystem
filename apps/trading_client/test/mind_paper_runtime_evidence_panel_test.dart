import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_paper_runtime_evidence_panel.dart';

void main() {
  Map<String, dynamic> snapshot({String? selected}) => {
    'contractVersion':'mind.paper-runtime-evidence.v1',
    'asOf':'2026-12-16T10:00:00Z',
    'liveMoney':false,'orderDispatchAuthorized':false,'roomsTruncated':false,
    'selectedRoomId':selected,
    'rooms':[{'roomId':'room-a','name':'Intraday room','paused':true,
      'availablePaise':10000,'reservedPaise':0,'openTrades':0,'closedTrades':0}],
    'risk':{'policyVersion':1,'approval':null,'reservedPaise':0,
      'markedGrossInr':null,'blockers':['OWNER_POLICY_APPROVAL_REQUIRED']},
    'lifecycle':selected==null?null:{'walletCashAndPnlMatched':true,
      'totalTrades':0,'truncated':false,'receipts':[]},
  };
  testWidgets('unknown risk stays unknown and actual zero trade count is displayed', (tester) async {
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:SingleChildScrollView(
      child:MindPaperRuntimeEvidencePanel(load:(room) async=>snapshot(selected:room)),
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Automated PAPER evidence'),findsOneWidget);
    await tester.tap(find.text('Risk, rooms & receipts'));
    await tester.pumpAndSettle();
    expect(find.text('Not recorded'),findsOneWidget);
    expect(find.text('Not reported'),findsOneWidget);
    expect(find.text('0 / 0'),findsOneWidget);
    expect(find.text('OWNER_POLICY_APPROVAL_REQUIRED'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('rejects payload that claims dispatch authority', (tester) async {
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindPaperRuntimeEvidencePanel(
      load:(_) async=>{...snapshot(),'orderDispatchAuthorized':true},
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Automated PAPER evidence unavailable'),findsOneWidget);
    expect(find.text('0 / 0'),findsNothing);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('open evidence refreshes persisted totals without manual interaction',(tester) async {
    var reads=0;
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:SingleChildScrollView(
      child:MindPaperRuntimeEvidencePanel(load:(_) async { reads++; return snapshot(); }),
    ))));
    await tester.pumpAndSettle();
    expect(reads,1);
    await tester.pump(const Duration(seconds:16));
    await tester.pumpAndSettle();
    expect(reads,greaterThanOrEqualTo(2));
    await tester.pumpWidget(const SizedBox());
  });
}
