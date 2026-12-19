import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_intelligence_workspace.dart';

Map<String,Object?> receipt({bool live=false})=> {
  'contractVersion':'mind.equity-forward-receipts.v1','liveMoney':live,
  'orderDispatchAuthorized':false,'truncated':false,'asOf':'2026-12-18T10:00:00Z',
  'receipts':[
    {'signalId':'receipt-1','symbol':'TEST-EQ','strategy':'STR-007',
      'direction':'LONG','provider':'UPSTOX','evaluatorRevision':'v1',
      'signalAt':'2026-12-18T05:00:00Z','expiresAt':'2026-12-18T05:05:00Z',
      'entryAt':'2026-12-18T05:01:00Z','exitAt':'2026-12-18T06:00:00Z',
      'exitReason':'TARGET','netPnl':12.5}
  ],
};

void main(){
  test('forward simulation entry and exit are separate non-wallet receipts',(){
    final rows=mindForwardDecisions(receipt());
    expect(rows.length,2);
    expect(rows.first.engine,MindTradingEngine.equityIntraday);
    expect(rows.first.reason,contains('not retained'));
    expect(rows.last.reason,'TARGET');
    expect(rows.last.net,'₹12.50');
  });
  test('refuses live authority and missing receipt fields',(){
    expect(()=>mindForwardDecisions(receipt(live:true)),throwsFormatException);
    final broken=receipt();
    broken['receipts']=[{'symbol':'TEST-EQ'}];
    expect(()=>mindForwardDecisions(broken),throwsFormatException);
  });
  test('option room horizon comes from metadata, not names',(){
    expect(MindTradingEngine.forFocus('Intraday'),MindTradingEngine.optionsIntraday);
    expect(MindTradingEngine.forFocus('Swing'),MindTradingEngine.optionsPositional);
    expect(MindTradingEngine.forFocus('Unknown'),isNull);
  });
  testWidgets('compact decisions expose recorded exit and evidence at 320dp',(tester)async{
    tester.view.devicePixelRatio=1;
    tester.view.physicalSize=const Size(320,844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindIntelligenceWorkspace(
      route:'decisions-hub',load:(path)async=>path=='equity-forward-receipts'?receipt():null,
      options:null,portfolio:null,journal:null,progress:null,onNavigate:(_){}))));
    await tester.pumpAndSettle();
    expect(find.text('SIMULATED EXIT'),findsOneWidget);
    await tester.tap(find.text('SIMULATED EXIT'));
    await tester.pumpAndSettle();
    expect(find.text('Why this decision?'),findsOneWidget);
    expect(find.text('TARGET'),findsWidgets);
    expect(tester.takeException(),isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
