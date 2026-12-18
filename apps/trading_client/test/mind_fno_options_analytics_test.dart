import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_fno_auto_paper_repository.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_fno_auto_paper_panel.dart';

Map<String,dynamic> _metric(String id,{String? regime,int closed=3}) => <String,dynamic>{
  'strategyId':id,'closed':closed,'wins':2,'losses':1,'netPnlPaise':-1250,'feesPaise':90,
  'slippagePaise':40,'maxDrawdownPaise':1600,'sampleStatus':'EXPLORING_INSUFFICIENT_SAMPLE',
  'winRate':0.6667,'profitFactor':0.8,'expectancyPaise':-417,'perTradeSharpe':-0.2,
  'regime':regime,'liveMoney':false};

Map<String,dynamic> _analytics() => <String,dynamic>{
  'liveMoney':false,'minimumSample':30,
  'strategies':[_metric('strategy.STR-196')],
  'byRegime':[_metric('strategy.STR-196',regime:'RANGE')],
  'advisoryAllocation':[{'strategyId':'strategy.STR-196','weight':1.0,'basis':'EXPLORATION_FLOOR'}],
  'recentAdjustments':[{'basketId':'b','strategyId':'strategy.STR-195','underlyingKey':'NSE_INDEX|Nifty 50',
    'kind':'DELTA_HEDGE','reason':'NET_DELTA_ABOVE_0_35_LOTS','decidedAt':'2026-12-18T05:00:00Z',
    'deltaBefore':-24.05,'deltaAfter':-6.5,'flowPaise':-65000,'feesPaise':2400,'lockedAfterPaise':900000}],
  'catalog':[{'strategyId':'strategy.STR-188','name':'Covered Call','status':'NOT_EXECUTABLE',
    'reason':'REQUIRES_OWNED_EQUITY_INVENTORY_AND_STOCK_OPTION_EXECUTION'},
    {'strategyId':'strategy.STR-196','name':'Iron Condor','status':'CONNECTED_TO_PAPER_BASKET_WORKER','reason':null}],
};

class _AnalyticsRepo implements MindFnoAutoPaperRepository, MindFnoStrategyAnalyticsRepository {
  @override
  Future<List<FnoPaperRoom>> rooms() async => [const FnoPaperRoom('12345678-1234-1234-1234-123456789012','F&O PAPER')];
  @override
  Future<FnoPaperAutomationState> state(String roomId) async =>
    FnoPaperAutomationState(true,'FILLED_RECONCILED','OPTIONS_DELTA_HEDGE',DateTime.utc(2026,12,18,5),null);
  @override
  Future<FnoPaperAutomationState> setEnabled(String roomId,bool value) async => state(roomId);
  @override
  Future<List<FnoPaperCycleEvent>> history(String roomId) async => [
    FnoPaperCycleEvent.parse(<String,dynamic>{'liveMoney':false,'status':'FILLED_RECONCILED',
      'reasonCode':'OPTIONS_DELTA_HEDGE','action':'ADJUST','evaluatedAt':'2026-12-18T05:00:00Z',
      'fillId':'f1','strategyId':'strategy.STR-195'}),
  ];
  @override
  Future<List<FnoPaperStrategyPerformance>> performance(String roomId) async => const [];
  @override
  Future<FnoStrategyAnalytics> strategyAnalytics(String roomId) async => FnoStrategyAnalytics.parse(_analytics());
}

void main() {
  test('adjustment cycle events are accepted, unknown actions still rejected',(){
    final raw=<String,dynamic>{'liveMoney':false,'status':'FILLED_RECONCILED','reasonCode':'OPTIONS_GAMMA_SCALP',
      'action':'ADJUST','evaluatedAt':'2026-12-18T05:00:00Z','fillId':'f'};
    expect(FnoPaperCycleEvent.parse(raw).action,'ADJUST');
    expect(()=>FnoPaperCycleEvent.parse({...raw,'action':'LIVE_ORDER'}),throwsFormatException);
  });

  test('strategy analytics parse metrics, regimes, weights, adjustments and refuse LIVE',(){
    final a=FnoStrategyAnalytics.parse(_analytics());
    expect(a.strategies.single.netPnlPaise,-1250);
    expect(a.strategies.single.exploring,isTrue);
    expect(a.byRegime.single.regime,'RANGE');
    expect(a.allocation.single.basis,'EXPLORATION_FLOOR');
    expect(a.adjustments.single.kind,'DELTA_HEDGE');
    expect(a.catalog.where((c)=>!c.executable).single.name,'Covered Call');
    expect(()=>FnoStrategyAnalytics.parse({..._analytics(),'liveMoney':true}),throwsFormatException);
    expect(()=>FnoStrategyMetric.parse({..._metric('x'),'wins':9}),throwsFormatException);
  });

  test('intelligence keeps full-chain values separate and missing values null',(){
    final market=<String,dynamic>{'liveMoney':false,'evaluatedAt':'2026-12-18T05:00:00Z','status':'OBSERVED',
      'sampledPcr':1.1,'sampledMaxPain':24000};
    final raw=<String,dynamic>{'regime':'RANGE','liveMoney':false,'market':market,
      'fullChain':{'pcr':0.92,'maxPain':24100,'strikes':120,'strikesWithOi':118,'status':'FULL_CHAIN_COMPLETE'},
      'surface':[{'expiry':'2026-12-22','daysToExpiry':4,'atmIv':14.0,'skew25':6.0},{'expiry':'bad'}],
      'termStructure':'INVERTED','expiryDay':{'daysToExpiry':4,'expiryDay':false,'impliedMovePercent':0.5},
      'liquidity':{'status':'TIGHT','medianSpreadBps':95,'legs':48,'paperEligible':40},
      'volatility':{'realized20dPercent':11.2,'ivPremium':2.8,'ivVersusRealized':'IV_RICH','ivTrend':'STABLE'},
      'events':'UNAVAILABLE_NO_VALIDATED_EVENT_FEED'};
    final v=FnoOptionsIntelligence.parse(raw);
    expect(v.pcr,1.1);expect(v.fullPcr,0.92);expect(v.fullMaxPain,24100);
    expect(v.surface.length,1);expect(v.termStructure,'INVERTED');
    expect(v.impliedMovePercent,0.5);expect(v.expectedLow,isNull);
    expect(v.liquidityStatus,'TIGHT');expect(v.ivVersusRealized,'IV_RICH');
    expect(v.events,'UNAVAILABLE_NO_VALIDATED_EVENT_FEED');
  });

  test('open baskets keep unavailable marks null and refuse LIVE',(){
    final raw=<String,dynamic>{'id':'b1','strategyId':'strategy.STR-195','underlyingKey':'NSE_INDEX|Nifty Bank',
      'expiry':'2026-12-24','lockedPaise':900000,'adjustments':1,'entryRegime':'RANGE','markStatus':'MARKED_TO_EXECUTABLE_QUOTES',
      'unrealizedPaise':-4200,'liveMoney':false,'legs':[
        {'instrumentKey':'NSE_FO|1','type':'CE','strike':52000,'quantity':-30,'entryPrice':210.5,'bid':230,'ask':231,'openedByAdjustment':false},
        {'instrumentKey':'NSE_FO|2','type':'CE','strike':52200,'quantity':30,'entryPrice':150,'bid':null,'ask':null,'openedByAdjustment':true}]};
    final b=FnoOpenBasket.parse(raw);
    expect(b.unrealizedPaise,-4200);expect(b.legs[1].bid,isNull);expect(b.legs[1].adjustment,isTrue);
    expect(FnoOpenBasket.parse({...raw,'unrealizedPaise':null}).unrealizedPaise,isNull);
    expect(()=>FnoOpenBasket.parse({...raw,'liveMoney':true}),throwsFormatException);
  });

  test('attested events are parsed into the intelligence snapshot',(){
    final raw=<String,dynamic>{'regime':'RANGE','liveMoney':false,'market':<String,dynamic>{'liveMoney':false,
      'evaluatedAt':'2026-12-18T05:00:00Z','status':'OBSERVED'},'events':'OPERATOR_ATTESTED_CALENDAR',
      'upcomingEvents':[{'eventDate':'2026-12-19','kind':'RBI_POLICY','title':'RBI MPC','underlyingKey':null},{'kind':'x'}]};
    final v=FnoOptionsIntelligence.parse(raw);
    expect(v.upcomingEvents.single.kind,'RBI_POLICY');
  });

  testWidgets('panel shows strategy analytics, adjustments and non-executable reasons',(tester) async {
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:SingleChildScrollView(
      child:MindFnoAutoPaperPanel(repository:_AnalyticsRepo())))));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('mind-fno-auto-room')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('F&O PAPER').last);
    await tester.pumpAndSettle();
    expect(find.textContaining('STRATEGY ANALYTICS'),findsOneWidget);
    expect(find.byKey(const ValueKey('mind-fno-analytics-strategy.STR-196')),findsOneWidget);
    expect(find.textContaining('HEDGE ADJUSTMENT'),findsWidgets);
    expect(find.textContaining('Covered Call'),findsOneWidget);
    expect(find.textContaining('NOT APPLIED'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
}
