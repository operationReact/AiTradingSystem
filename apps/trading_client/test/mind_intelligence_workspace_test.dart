import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_intelligence_workspace.dart';

Map<String,Object?> snapshot()=> {
  'contractVersion':'mind.analysis.v1','readOnly':true,'asOf':'2026-12-18T10:00:00Z',
  'decisions':[{'engine':'OPTIONS_INTRADAY','evaluatedAt':'2026-12-18T05:00:00Z',
    'symbol':'NIFTY','strategy':'STR-007','status':'NO_TRADE','signal':'NO_TRADE',
    'reason':'NO_NEW_DIRECTIONAL_CROSSOVER','source':'UPSTOX'}],
  'latestOptions':[],'strategies':[],'periods':[],'latestEngines':[],'enginePeriods':[],
};
void main(){
  test('accepts independent observations and rejects incorrect contracts',(){
    expect(MindAnalysisSnapshot.parse(snapshot()).decisions.single['symbol'],'NIFTY');
    expect(()=>MindAnalysisSnapshot.parse({...snapshot(),'readOnly':false}),throwsFormatException);
    expect(()=>MindAnalysisSnapshot.parse({...snapshot(),'decisions':[{'symbol':'NIFTY'}]}),throwsFormatException);
  });
  testWidgets('decisions and explanation at 320dp require no trading-account repository',(tester)async{
    tester.view.devicePixelRatio=1;
    tester.view.physicalSize=const Size(320,844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final paths=<String>[];
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindIntelligenceWorkspace(
      route:'decisions-hub',load:(path)async{paths.add(path);return path=='analysis'?snapshot():null;},onNavigate:(_){}))));
    await tester.pumpAndSettle();
    expect(find.text('NO TRADE'),findsWidgets);
    await tester.tap(find.text('NIFTY · STR-007'));
    await tester.pumpAndSettle();
    expect(find.text('Why this decision?'),findsOneWidget);
    expect(find.text('No new directional crossover was detected.'),findsWidgets);
    expect(paths.toSet(),{'analysis','live-processing','analysis/intelligence','fno-intelligence','trendlyne/swing','trendlyne/multibagger'});
    expect(tester.takeException(),isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
