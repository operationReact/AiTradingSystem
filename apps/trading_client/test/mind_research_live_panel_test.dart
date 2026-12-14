import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_research_live_panel.dart';

void main() {
  Map<String, dynamic> event(String state, int completed) => {
    'asOf': '2026-12-14T06:00:00Z',
    'extendedResearch': {
      'from': '2025-10-07', 'through': '2026-07-31',
      'developmentSessions': 100, 'holdoutSessions': 100,
      'evaluations': completed * 100, 'targetEvaluations': 100,
      'completed': completed, 'queued': 0, 'running': 1 - completed,
      'incomplete': 0, 'failed': 0,
      'stages': [
        {'key': 'ML_TRAINING', 'state': 'NO_RUNTIME_TELEMETRY',
          'evidence': 'No persisted model-run receipt connected'},
      ],
      'stocks': [
        {'instrumentId': 1, 'symbol': 'ABB-EQ', 'state': state,
          'evaluations': completed * 100, 'strategies': completed * 75},
      ],
    },
  };

  Widget view(Map<String, dynamic>? snapshot, {bool connected = true}) =>
    MaterialApp(home: Scaffold(body: SingleChildScrollView(child:
      MindResearchLivePanel(snapshot: snapshot, connected: connected))));

  testWidgets('does not display invented progress without server telemetry', (tester) async {
    await tester.pumpWidget(view(null, connected: false));
    expect(find.text('Extended research telemetry not available from server.'), findsOneWidget);
    expect(find.text('DISCONNECTED'), findsOneWidget);
    expect(find.textContaining(' / 100 evaluations'), findsNothing);
  });

  testWidgets('updates evaluation counts and shows unavailable model telemetry', (tester) async {
    await tester.pumpWidget(view(event('RUNNING', 0)));
    expect(find.text('0 / 100 evaluations'), findsOneWidget);
    await tester.pumpWidget(view(event('COMPLETE_UNCERTIFIED', 1)));
    await tester.pump();
    expect(find.text('100 / 100 evaluations'), findsOneWidget);
    expect(find.text('NO RUNTIME TELEMETRY'), findsOneWidget);
  });
}
