import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_fno_auto_paper_repository.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_fno_auto_paper_panel.dart';

class _FakeRepo implements MindFnoAutoPaperRepository {
  bool enabled=false;
  bool failNextControl=false;
  @override
  Future<List<FnoPaperRoom>> rooms() async => [
    const FnoPaperRoom('12345678-1234-1234-1234-123456789012','F&O Swing PAPER'),
  ];
  @override
  Future<FnoPaperAutomationState> state(String roomId) async =>
    FnoPaperAutomationState(enabled,'NO_TRADE','NO_NEW_DIRECTIONAL_CROSSOVER',
      DateTime.utc(2026,11,20),DateTime.utc(2026,11,20,5));
  @override
  Future<FnoPaperAutomationState> setEnabled(String roomId,bool value) async {
    enabled=value;
    if (failNextControl) {
      failNextControl=false;
      throw StateError('Response lost after server mutation');
    }
    return state(roomId);
  }
  @override
  Future<List<FnoPaperStrategyPerformance>> performance(String roomId) async => const [];
  @override
  Future<List<FnoPaperCycleEvent>> history(String roomId) async => [
    FnoPaperCycleEvent(DateTime.utc(2026,11,20,5),'NO_TRADE',
      'NO_NEW_DIRECTIONAL_CROSSOVER','NONE',null,null,null,null),
  ];
}

void main() {
  test('options intelligence retains missing fields and rejects any LIVE authority',(){
    final market=<String,dynamic>{'liveMoney':false,'evaluatedAt':'2026-12-18T05:00:00Z',
      'status':'OBSERVED','atmIv':14.5,'completeOiStrikes':5,'listedSampleStrikes':7,
      'sampledPcr':1.2,'normalizedIv':{'sessions':200,'rank':64}};
    final raw=<String,dynamic>{'regime':'RANGE','liveMoney':false,'market':market};
    final result=FnoOptionsIntelligence.parse(raw);
    expect(result.atmIv,14.5);expect(result.ivRank,64);
    expect(result.ivPercentile,isNull);expect(result.vix,isNull);
    expect(result.oiRows,5);
    expect(()=>FnoOptionsIntelligence.parse({...raw,'liveMoney':true}),throwsFormatException);
    expect(()=>FnoOptionsIntelligence.parse({...raw,'market':{...market,'liveMoney':true}}),throwsFormatException);
    expect(FnoOptionsIntelligence.parse({'liveMoney':false,'regime':'UNAVAILABLE','market':null}).status,'UNAVAILABLE');
  });

  test('strategy totals retain signed net and reject inconsistent or live results',(){
    final raw=<String,dynamic>{'strategyId':'strategy.STR-183','openCount':1,
      'closedCount':2,'wins':1,'losses':1,'realizedPnlPaise':-300,
      'closedFeesPaise':25,'liveMoney':false};
    expect(FnoPaperStrategyPerformance.parse(raw).realizedPnlPaise,-300);
    expect(()=>FnoPaperStrategyPerformance.parse({...raw,'liveMoney':true}),throwsFormatException);
    expect(()=>FnoPaperStrategyPerformance.parse({...raw,'wins':3}),throwsFormatException);
  });

  test('status parser refuses LIVE authority',(){
    expect(()=>FnoPaperAutomationState.parse({
      'enabled':true,'liveMoney':true,
    }),throwsFormatException);
    expect(FnoPaperAutomationState.parse({
      'enabled':false,'liveMoney':false,
    }).enabled,isFalse);
  });

  test('cycle parser distinguishes logged abstention and filled evidence',(){
    final at='2026-11-20T05:00:00Z';
    final event=FnoPaperCycleEvent.parse({
      'evaluatedAt':at,'liveMoney':false,'status':'NO_TRADE',
      'reasonCode':'NO_NEW_DIRECTIONAL_CROSSOVER','action':'NONE',
    });
    expect(event.action,'NONE');
    expect(()=>FnoPaperCycleEvent.parse({
      'evaluatedAt':at,'liveMoney':false,'status':'FILLED_RECONCILED',
      'reasonCode':'PAPER_FILL_RECONCILED','action':'ENTER',
    }),throwsFormatException);
  });

  test('basket history retains strategy and signed leg quantities',(){
    final event=FnoPaperCycleEvent.parse({
      'evaluatedAt':'2026-11-20T05:00:00Z','liveMoney':false,
      'status':'FILLED_RECONCILED','reasonCode':'BASKET_ATOMIC_EXIT',
      'action':'EXIT','fillId':'basket1','strategyId':'strategy.STR-183',
      'realizedPnlDeltaPaise':1200,'basketLegs':[
        {'instrumentKey':'NSE_FO|A','optionType':'CE','strike':26000,
         'signedQuantity':65,'entryPrice':100.0,'exitPrice':110.0},
        {'instrumentKey':'NSE_FO|B','optionType':'CE','strike':26050,
         'signedQuantity':-65,'entryPrice':90.0,'exitPrice':95.0},
      ],
    });
    expect(event.strategyId,'strategy.STR-183');
    expect(event.basketLegs.last.quantity,-65);
    expect(event.basketLegs.first.exitPrice,110);
  });

  test('all endpoints stay under strict room-scoped PAPER path',(){
    expect(HttpMindFnoAutoPaperRepository.path(
      '12345678-1234-1234-1234-123456789012'),contains('/mind/fno/paper-automation'));
    expect(()=>HttpMindFnoAutoPaperRepository.path('not-a-room'),throwsFormatException);
  });

  testWidgets('opt-in, stop, and audit history do not expose LIVE orders',(tester) async {
    final repo=_FakeRepo();
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:SingleChildScrollView(
      child:MindFnoAutoPaperPanel(repository:repo),
    ))));
    await tester.pumpAndSettle();
    expect(find.textContaining('VIRTUAL ONLY'),findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-fno-auto-room')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('F&O Swing PAPER').last);
    await tester.pumpAndSettle();
    expect(find.text('AUTOMATION STOPPED'),findsOneWidget);
    expect(find.textContaining('NO_NEW_DIRECTIONAL_CROSSOVER'),findsWidgets);
    await tester.tap(find.byKey(const ValueKey('mind-fno-auto-toggle')));
    await tester.pumpAndSettle();
    expect(find.text('AUTOMATION ENABLED'),findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-fno-auto-toggle')));
    await tester.pumpAndSettle();
    expect(find.text('AUTOMATION STOPPED'),findsOneWidget);
    expect(find.text('Place LIVE Order'),findsNothing);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('unknown control outcome disables mutation until fresh server status',(tester) async {
    final repo=_FakeRepo()..failNextControl=true;
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:SingleChildScrollView(
      child:MindFnoAutoPaperPanel(repository:repo),
    ))));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('mind-fno-auto-room')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('F&O Swing PAPER').last);
    await tester.pumpAndSettle();
    final toggle=find.byKey(const ValueKey('mind-fno-auto-toggle'));
    await tester.ensureVisible(toggle);
    await tester.tap(toggle);
    await tester.pumpAndSettle();
    expect(find.text('Control outcome not confirmed. Refresh status before retrying.'),findsOneWidget);
    expect(tester.widget<FilledButton>(toggle).onPressed,isNull);
    final refresh=find.byKey(const ValueKey('mind-fno-auto-refresh'));
    await tester.ensureVisible(refresh);
    await tester.tap(refresh);
    await tester.pumpAndSettle();
    expect(find.text('AUTOMATION ENABLED'),findsOneWidget);
    expect(tester.widget<FilledButton>(toggle).onPressed,isNotNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('selected room automatically reflects a changed server PAPER state',(tester) async {
    final repo=_FakeRepo();
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:SingleChildScrollView(
      child:MindFnoAutoPaperPanel(repository:repo),
    ))));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('mind-fno-auto-room')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('F&O Swing PAPER').last);
    await tester.pumpAndSettle();
    expect(find.text('AUTOMATION STOPPED'),findsOneWidget);
    repo.enabled=true; // another authorized session changed server state
    await tester.pump(const Duration(seconds:13));
    await tester.pumpAndSettle();
    expect(find.text('AUTOMATION ENABLED'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('unknown control outcome disables mutation until fresh server status',(tester) async {
    final repo=_FakeRepo()..failNextControl=true;
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:SingleChildScrollView(
      child:MindFnoAutoPaperPanel(repository:repo),
    ))));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('mind-fno-auto-room')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('F&O Swing PAPER').last);
    await tester.pumpAndSettle();
    final toggle=find.byKey(const ValueKey('mind-fno-auto-toggle'));
    await tester.ensureVisible(toggle);
    await tester.tap(toggle);
    await tester.pumpAndSettle();
    expect(find.text('Control outcome not confirmed. Refresh status before retrying.'),findsOneWidget);
    expect(tester.widget<FilledButton>(toggle).onPressed,isNull);
    final refresh=find.byKey(const ValueKey('mind-fno-auto-refresh'));
    await tester.ensureVisible(refresh);
    await tester.tap(refresh);
    await tester.pumpAndSettle();
    expect(find.text('AUTOMATION ENABLED'),findsOneWidget);
    expect(tester.widget<FilledButton>(toggle).onPressed,isNotNull);
  });
}
