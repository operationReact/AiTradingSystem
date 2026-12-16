import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_research_runtime_evidence_panel.dart';

void main(){
  Map<String,dynamic> snapshot(DateTime at)=> {
    'contractVersion':'mind.research-runtime-evidence.v1',
    'asOf':at.toUtc().toIso8601String(),'orderDispatchAuthorized':false,
    'strategies':[], 'signals':{'observations':0,'distinctInstruments':0,'distinctStrategies':0,'unexpired':0},
    'activePaperContracts':0,'delivery':{'definitions':80,'mmDefinitions':0},
    'reuse':null,'enrichment':null,
  };
  testWidgets('registry gap and unknown provider counters remain explicit',(tester) async{
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:SingleChildScrollView(
      child:MindResearchRuntimeEvidencePanel(load:()async=>snapshot(DateTime.now())),
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Research & delivery evidence'),findsOneWidget);
    expect(find.text('MM roadmap is not yet mapped into the delivery registry; no completion percentage inferred.'),findsOneWidget);
    expect(find.text('—'),findsWidgets);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('stale evidence and dispatch claims fail closed',(tester) async{
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindResearchRuntimeEvidencePanel(
      load:()async=>snapshot(DateTime.now().subtract(const Duration(minutes:10))),
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Research evidence stale'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindResearchRuntimeEvidencePanel(
      load:()async=>{...snapshot(DateTime.now()),'orderDispatchAuthorized':true},
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Research evidence unavailable'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
}
