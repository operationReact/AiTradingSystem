import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_fno_auto_paper_repository.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_auto_options_screen.dart';

class _Repo implements MindFnoAutoPaperRepository, MindFnoIntelligenceRepository,
    MindFnoStrategyAnalyticsRepository, MindFnoOpenBasketRepository {
  bool enabled=true;
  int controls=0;
  bool failOpen=false;
  @override
  Future<List<FnoPaperRoom>> rooms() async => const [FnoPaperRoom('12345678-1234-1234-1234-123456789012','F&O Swing PAPER')];
  @override
  Future<FnoPaperAutomationState> state(String roomId) async =>
    FnoPaperAutomationState(enabled,'FILLED_RECONCILED','OPTIONS_DELTA_HEDGE',DateTime.now(),null);
  @override
  Future<FnoPaperAutomationState> setEnabled(String roomId,bool value) async {controls++;enabled=value;return state(roomId);}
  @override
  Future<List<FnoPaperCycleEvent>> history(String roomId) async {
    final now=DateTime.now().toUtc();
    return [
      FnoPaperCycleEvent(now,'FILLED_RECONCILED','OPTIONS_DELTA_HEDGE','ADJUST',null,'f2',0,null,strategyId:'strategy.STR-195'),
      FnoPaperCycleEvent(now.subtract(const Duration(minutes:5)),'FILLED_RECONCILED','OPTIONS_TRAILING_EXIT','EXIT',null,'f1',218000,null,strategyId:'strategy.STR-192'),
      FnoPaperCycleEvent(now.subtract(const Duration(minutes:9)),'NO_TRADE','OPTIONS_EVENT_RISK_WINDOW','NONE',null,null,null,null,strategyId:'strategy.STR-194'),
    ];
  }
  @override
  Future<List<FnoPaperStrategyPerformance>> performance(String roomId) async => const [];
  @override
  Future<FnoOptionsIntelligence> intelligence() async => FnoOptionsIntelligence(regime:'RANGE',status:'OBSERVED',
    at:DateTime.now(),atmIv:14.2,vix:13.8,daysToExpiry:4,ivVersusRealized:'IV_RICH',expectedLow:23880,expectedHigh:24120,
    upcomingEvents:const [FnoMarketEvent('2026-12-20','RBI_POLICY','RBI MPC decision',null)]);
  @override
  Future<FnoStrategyAnalytics> strategyAnalytics(String roomId) async => const FnoStrategyAnalytics(
    strategies:[FnoStrategyMetric('strategy.STR-196',12,8,4,684000,9000,3000,211000,'EXPLORING_INSUFFICIENT_SAMPLE',winRate:0.67,profitFactor:1.9)],
    catalog:[FnoCatalogEntry('strategy.STR-188','Covered Call','NOT_EXECUTABLE','REQUIRES_OWNED_EQUITY_INVENTORY_AND_STOCK_OPTION_EXECUTION')]);
  @override
  Future<List<FnoOpenBasket>> openBaskets(String roomId) async {
    if(failOpen)throw StateError('offline');
    return const [FnoOpenBasket('b1','strategy.STR-196','NSE_INDEX|Nifty 50','2026-12-23',900000,0,[
      FnoOpenLeg('NSE_FO|1','PE',23800,65,18.4,9.1,9.2,false),
      FnoOpenLeg('NSE_FO|2','PE',24000,-65,52,27.3,27.35,false),
      FnoOpenLeg('NSE_FO|3','CE',24300,-65,48.5,31.1,31.2,false),
      FnoOpenLeg('NSE_FO|4','CE',24500,65,14.2,8.05,8.1,false)],124050,'MARKED_TO_EXECUTABLE_QUOTES',regime:'RANGE')];
  }
}

Future<void> _pump(WidgetTester tester,_Repo repo) async {
  tester.view.physicalSize=const Size(390*3,844*3);tester.view.devicePixelRatio=3;
  addTearDown(tester.view.reset);
  await tester.pumpWidget(MaterialApp(home:MindAutoOptionsScreen(repository:repo,refreshEvery:const Duration(hours:1))));
  await tester.pumpAndSettle();
}

void main() {
  test('rupees use Indian grouping and a true minus sign',(){
    expect(formatRupeesForTest(342050,sign:true),'+₹3,420.50');
    expect(formatRupeesForTest(-12345678),'−₹1,23,456.78');
    expect(formatRupeesForTest(0,sign:true),'₹0.00');
  });

  test('cycles are described in plain language, unknown codes humanised',(){
    final skip=FnoPaperCycleEvent(DateTime.utc(2026),'NO_TRADE','OPTIONS_EVENT_RISK_WINDOW','NONE',null,null,null,null,strategyId:'strategy.STR-195');
    expect(describeCycle(skip),'Skipped Short Strangle: a scheduled event falls before expiry.');
    final unknown=FnoPaperCycleEvent(DateTime.utc(2026),'BLOCKED','SOME_NEW_REASON','NONE',null,null,null,null);
    expect(describeCycle(unknown),'Some new reason.');
  });

  testWidgets('home shows backend P&L, context, event and plain-language log',(tester) async {
    final repo=_Repo();
    await _pump(tester,repo);
    expect(find.text('Automation ON'),findsOneWidget);
    expect(find.text('+₹3,420.50'),findsOneWidget);
    expect(find.text('Range'),findsOneWidget);
    expect(find.textContaining('RBI policy'),findsOneWidget);
    expect(find.text('Iron Condor'),findsOneWidget);
    // The log sits below the fold of the lazily built list: scroll to it first.
    await tester.scrollUntilVisible(find.text('Closed Long Straddle at the trailing stop.'),300,
      scrollable:find.byType(Scrollable).first);
    expect(find.text('Closed Long Straddle at the trailing stop.'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('positions expand into legs; strategies and activity tabs render',(tester) async {
    await _pump(tester,_Repo());
    await tester.tap(find.byKey(const ValueKey('mind-auto-options-tab-positions')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('mind-auto-options-basket-b1')));
    await tester.pumpAndSettle();
    expect(find.text('65 × 24000 PE'),findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-auto-options-tab-strategies')));
    await tester.pumpAndSettle();
    expect(find.text('Exploring 12/30'),findsOneWidget);
    expect(find.textContaining('Covered Call'),findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-auto-options-tab-activity')));
    await tester.pumpAndSettle();
    expect(find.text('HEDGE'),findsOneWidget);
    expect(find.text('Hedged Short Strangle to bring delta back toward zero.'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('stopping requires confirmation and calls the backend once',(tester) async {
    final repo=_Repo();
    await _pump(tester,repo);
    await tester.scrollUntilVisible(find.byKey(const ValueKey('mind-auto-options-toggle')),300,
      scrollable:find.byType(Scrollable).first);
    await tester.ensureVisible(find.byKey(const ValueKey('mind-auto-options-toggle')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('mind-auto-options-toggle')));
    await tester.pumpAndSettle();
    expect(find.text('Stop PAPER automation?'),findsOneWidget);
    expect(repo.controls,0);
    await tester.tap(find.byKey(const ValueKey('mind-auto-options-confirm')));
    await tester.pumpAndSettle();
    expect(repo.controls,1);
    expect(find.text('Automation STOPPED'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('missing open-basket marks never show a fake zero',(tester) async {
    await _pump(tester,_Repo()..failOpen=true);
    expect(find.text('Open baskets not verified yet.'),findsOneWidget);
    expect(find.text('—'),findsWidgets);
    expect(find.text('+₹0.00'),findsNothing);
    await tester.pumpWidget(const SizedBox());
  });
}
