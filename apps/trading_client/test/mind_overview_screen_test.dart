import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_ideas.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_intelligence_workspace.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_overview_screen.dart';

Map<String,dynamic> fixture() => {
  'contractVersion':'mind.overview.v1','readOnly':true,
  'asOf':DateTime.now().toUtc().toIso8601String(),'analystState':'DISPLAY_UNVERIFIED',
  'engines':[
    for(final engine in MindTradingEngine.values)
      {'engine':engine.code,'candidates':0,'abstentions':0,'blocked':0},
  ],
  'opportunities':<Map<String,dynamic>>[],
  'analysts':<Map<String,dynamic>>[],
};

Map<String,dynamic> ideas({List<Map<String,dynamic>> rows=const []}) => {
  'contractVersion':'mind.ideas.v1','readOnly':true,'asOf':DateTime.now().toUtc().toIso8601String(),
  'engine':'ALL','totalStocks':rows.length,'ideas':rows,
  'engines':[if(rows.isNotEmpty){'engine':'EQUITY_SWING','activeStocks':331,'expiredStocks':0,'signals':680,'latestAt':DateTime.now().toUtc().toIso8601String()}],
};

Map<String,dynamic> ivc() => {
  'engine':'EQUITY_SWING','symbol':'IVC-EQ','direction':'LONG_RESEARCH','score':74,'status':'READY',
  'headline':'3 strategies agree on an upmove','evaluatedAt':DateTime.now().toUtc().toIso8601String(),
  'price':7.97,'priceLabel':'Entry','plan':{'entry':7.97,'stop':7.4,'target':8.9},
  'strategies':[
    {'code':'SWING_STOCHASTIC_MOMENTUM_V1','name':'Stochastic momentum','plain':'Stochastic crossed up from below 20.'},
    {'code':'STR-038','name':'Bollinger band reversion','plain':'Price closed back inside the lower band.'},
  ],
  'trendlyne':null,'next':'At the next market open Mind checks the live price before any paper trade.',
};

void main(){
  test('invalid and incomplete contracts fail closed',(){
    final valid=fixture();
    expect(MindOverviewSnapshot.parse(valid).engines,hasLength(8));
    expect(()=>MindOverviewSnapshot.parse({...valid,'readOnly':false}),throwsFormatException);
    expect(()=>MindOverviewSnapshot.parse({...valid,'engines':[]}),throwsFormatException);
    expect(()=>MindIdeasSnapshot.parse({...ideas(),'readOnly':false}),throwsFormatException);
    final parsed=MindIdeasSnapshot.parse(ideas(rows:[ivc()]));
    expect(parsed.ideas.single.displaySymbol,'IVC');
    expect(parsed.engines['EQUITY_SWING']!.activeStocks,331);
  });

  testWidgets('options closed-session state shows on engine cards and no fake ideas',(tester)async{
    tester.view.devicePixelRatio=1;
    tester.view.physicalSize=const Size(390,1800);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final data=fixture();
    for(final row in (data['engines'] as List).where((r)=>r['engine'].toString().startsWith('OPTIONS_'))){
      row['runtimeState']='MARKET_CLOSED';
    }
    data['optionPreparation']=[{'underlying':'NSE_INDEX|Nifty 50','regime':'RANGE','state':'WATCHLIST_ONLY','hypotheses':3}];
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindOverviewScreen(
      load:(path)async=>path.startsWith('analysis/ideas')?ideas():data,loadMarket:()async=>throw StateError('Unavailable'),onNavigate:(_){},
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Market closed · awaiting session'),findsNWidgets(2));
    expect(find.textContaining('No live ideas right now'),findsOneWidget);
    expect(MindOverviewSnapshot.parse(data).optionPreparation,hasLength(1));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('ranked ideas use plain strategy names and open the reasoning',(tester)async{
    tester.view.devicePixelRatio=1;
    tester.view.physicalSize=const Size(390,1800);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindOverviewScreen(
      load:(path)async=>path.startsWith('analysis/ideas')?ideas(rows:[ivc()]):fixture(),
      loadMarket:()async=>throw StateError('Unavailable'),onNavigate:(_){},
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Best ideas right now'),findsOneWidget);
    expect(find.text('IVC'),findsOneWidget);
    expect(find.text('74'),findsOneWidget);
    expect(find.textContaining('Bollinger band reversion'),findsOneWidget);
    expect(find.text('331'),findsOneWidget);
    await tester.tap(find.text('IVC'));
    await tester.pumpAndSettle();
    expect(find.text('Why Mind flagged it'),findsOneWidget);
    expect(find.text('Price closed back inside the lower band.'),findsOneWidget);
    expect(find.text('What Mind does next'),findsOneWidget);
    expect(tester.takeException(),isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('engine page ranks one card per stock with filters',(tester)async{
    tester.view.devicePixelRatio=1;
    tester.view.physicalSize=const Size(390,1200);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final watching={...ivc(),'symbol':'SSDL-EQ','score':50,'status':'WATCHING','price':61.84};
    await tester.pumpWidget(MaterialApp(home:MindEngineIdeasPage(engine:MindTradingEngine.equitySwing,
      load:(path)async=>ideas(rows:[ivc(),watching]))));
    await tester.pumpAndSettle();
    expect(find.text('IVC'),findsOneWidget);
    expect(find.text('SSDL'),findsNothing);
    await tester.tap(find.text('Watching 1'));
    await tester.pumpAndSettle();
    expect(find.text('SSDL'),findsOneWidget);
    expect(find.text('#1'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('refresh failure keeps previous evidence at compact width',(tester)async{
    tester.view.devicePixelRatio=1;
    tester.view.physicalSize=const Size(320,844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    var calls=0;
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindOverviewScreen(
      load:(path) async {
        if(path.startsWith('analysis/ideas'))return ideas(rows:[ivc()]);
        if(++calls>1)throw StateError('Unavailable');return fixture();
      },
      loadMarket:()async=>throw StateError('Unavailable'),
      onNavigate:(_){},
    ))));
    await tester.pumpAndSettle();
    expect(find.text('IVC'),findsOneWidget);
    await tester.tap(find.byTooltip('Refresh overview'));
    await tester.pumpAndSettle();
    expect(calls,2);
    expect(find.text('IVC'),findsOneWidget);
    expect(find.textContaining('Last recorded ·'),findsOneWidget);
    expect(tester.takeException(),isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
