import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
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

void main(){
  test('invalid and incomplete contracts fail closed',(){
    final valid=fixture();
    expect(MindOverviewSnapshot.parse(valid).engines,hasLength(8));
    expect(()=>MindOverviewSnapshot.parse({...valid,'readOnly':false}),throwsFormatException);
    expect(()=>MindOverviewSnapshot.parse({...valid,'engines':[]}),throwsFormatException);
  });
  testWidgets('options closed-session state and preparation are not opportunities',(tester)async{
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
      load:(_)async=>data,loadMarket:()async=>throw StateError('Unavailable'),onNavigate:(_){},
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Market closed · awaiting session'),findsNWidgets(2));
    expect(find.textContaining('No qualifying setup'),findsOneWidget);
    expect(MindOverviewSnapshot.parse(data).optionPreparation,hasLength(1));
    expect(MindOverviewSnapshot.parse(data).opportunities,isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('refresh failure keeps previous evidence at compact width',(tester)async{
    tester.view.devicePixelRatio=1;
    tester.view.physicalSize=const Size(320,844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    var calls=0;
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindOverviewScreen(
      load:(path) async {if(++calls>1)throw StateError('Unavailable');return fixture();},
      loadMarket:()async=>throw StateError('Unavailable'),
      onNavigate:(_){},
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Candidates'),findsOneWidget);
    await tester.tap(find.byTooltip('Refresh overview'));
    await tester.pumpAndSettle();
    expect(calls,2);
    expect(find.text('Candidates'),findsOneWidget);
    expect(find.textContaining('Last recorded ·'),findsOneWidget);
    expect(tester.takeException(),isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
