import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_live_command_center.dart';

void main() {
  test('missing counts are unknown and stale snapshots cannot be live', () {
    final now = DateTime.utc(2026,12,14,4);
    final s = MindLiveSnapshot.parse({'state':'STOPPED','asOf':now.toIso8601String()});
    expect(s.count('fresh','feed'),isNull);
    expect(s.streaming,isFalse);
    expect(s.freshAt(now.add(const Duration(seconds:13))),isFalse);
    expect(() => MindLiveSnapshot.parse({'state':'STREAMING'}),throwsFormatException);
  });
  test('automatic research claims require fresh server and worker evidence', () {
    final now = DateTime.utc(2026,12,17,12);
    MindLiveSnapshot snapshot({bool enabled=true, String? state, DateTime? checkedAt}) =>
      MindLiveSnapshot.parse({'state':'STOPPED','asOf':now.toIso8601String(),
        'automaticResearch':{'enabled':enabled,'state':state,
          'checkedAt':checkedAt?.toIso8601String()}});
    expect(snapshot(enabled:false).automaticResearchLabel(now),'Automatic research disabled');
    expect(snapshot().automaticResearchLabel(now),contains('awaiting worker'));
    expect(snapshot(state:'WAITING_FOR_SESSION',checkedAt:now).automaticResearchLabel(now),
      'Automatic research · waiting for market session');
    expect(snapshot(state:'MONITORING',checkedAt:now.subtract(const Duration(seconds:76)))
      .automaticResearchLabel(now),contains('stale'));
    expect(snapshot(state:'MONITORING',checkedAt:now).automaticResearchLabel(
      now.add(const Duration(seconds:13))),isNull);
    expect(snapshot(state:'OWNER_OR_MODE_BLOCKED',checkedAt:now).automaticResearchLabel(now),
      contains('blocked'));
  });
  test('activity must increase in the same runtime instance', () {
    final now=DateTime.utc(2026,12,14,4);
    MindLiveSnapshot s(int frames, DateTime at, String started) => MindLiveSnapshot.parse({
      'state':'STREAMING','asOf':at.toIso8601String(),'startedAt':started,
      'activeDataProvider':'UPSTOX','feed':{'frames':frames,'fresh':500}
    });
    final a=s(10,now,'session-a');
    expect(s(11,now.add(const Duration(seconds:2)),'session-a').increased(a,'frames','feed'),isTrue);
    expect(s(11,now.add(const Duration(seconds:2)),'session-b').increased(a,'frames','feed'),isFalse);
    expect(s(10,now.add(const Duration(seconds:2)),'session-a').increased(a,'frames','feed'),isFalse);
  });
  test('interval rates reject resets, stale windows and non-streaming snapshots', () {
    final now=DateTime.utc(2026,12,16,4);
    MindLiveSnapshot s(int frames, int seconds, {String state='STREAMING',String run='a'}) =>
      MindLiveSnapshot.parse({'state':state,'asOf':now.add(Duration(seconds:seconds)).toIso8601String(),
        'startedAt':run,'activeDataProvider':'UPSTOX','feed':{'frames':frames}});
    final a=s(10,0);
    expect(s(30,2).rateSince(a,'frames','feed'),10);
    expect(s(10,2).rateSince(a,'frames','feed'),0);
    expect(s(9,2).rateSince(a,'frames','feed'),isNull);
    expect(s(30,13).rateSince(a,'frames','feed'),isNull);
    expect(s(30,2,run:'b').rateSince(a,'frames','feed'),isNull);
    expect(s(30,2,state:'STOPPED').rateSince(a,'frames','feed'),isNull);
  });
  testWidgets('compact product navigation prioritises execution and keeps diagnostics accessible',(tester) async {
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindLiveCommandCenter(
      compactNavigation:true,
      loadStocks: () async => {'asOf':DateTime.now().toUtc().toIso8601String(),'stocks':<Object>[]},
      load:()async=>{'state':'STOPPED','asOf':DateTime.now().toUtc().toIso8601String()},
      onNavigate:(_){},onDesignLab:(){},
    ))));
    await tester.pump();
    expect(find.byKey(const ValueKey('mind-live-view-5')),findsOneWidget);
    expect(find.byKey(const ValueKey('mind-live-view-4')),findsOneWidget);
    final scanner = find.byKey(const ValueKey('mind-open-scanner'));
    await tester.ensureVisible(scanner);
    await tester.tap(scanner);
    await tester.pumpAndSettle();
    expect(find.text('Market scanner'),findsOneWidget);
    expect(find.byKey(const ValueKey('mind-live-view-2')),findsNothing);
    final more=find.byKey(const ValueKey('mind-live-more-views'));
    await tester.ensureVisible(more);
    await tester.tap(more);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Coverage').last);
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('mind-live-closed-bar')),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('stopped server displays evidence and no fabricated coverage',(tester) async {
    await tester.pumpWidget(MaterialApp(home:Scaffold(body:MindLiveCommandCenter(
      load:() async=>{'state':'STOPPED','asOf':DateTime.now().toUtc().toIso8601String(),'target':1500,
        'automaticResearch':{'enabled':true,'state':'WAITING_FOR_SESSION',
          'checkedAt':DateTime.now().toUtc().toIso8601String()}},
      onNavigate:(_){},onDesignLab:(){},
    ))));
    await tester.pump();
    expect(find.text('MintTick Mind Live'),findsOneWidget);
    expect(find.text('STOPPED'),findsOneWidget);
    expect(find.text('No recent flow demonstrated'),findsOneWidget);
    expect(find.text('Automatic research · waiting for market session'),findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-live-view-2')));
    await tester.pump();
    expect(find.byKey(const ValueKey('mind-live-closed-bar')),findsOneWidget);
    expect(find.text('— / —'),findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
}
