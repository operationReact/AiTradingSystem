import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_news_decision_repository.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_news_decision_panel.dart';

MindNewsDecision _decision({
  required String usageMode,
  String dataState = 'FRESH',
  String direction = 'POSITIVE',
}) => MindNewsDecision(
  instrumentId: 42,
  tradingSymbol: 'RELIANCE-EQ',
  asOf: DateTime.utc(2026, 11, 24, 10),
  usageMode: usageMode,
  newsStatus: 'INCLUDED_EVIDENCE',
  impact: 'MATERIAL',
  direction: direction,
  netDirection: 0.62,
  confidenceBand: 'MODERATE',
  confidencePercent: 58,
  dataState: dataState,
  blackout: false,
  includedCount: 2,
  excludedCount: 1,
  freshCount: 2,
  agingCount: 0,
  conflictingCount: 0,
  strategyDirection: usageMode == MindNewsDecision.modeStrategy ? 1 : null,
  strategyAlignment: usageMode == MindNewsDecision.modeStrategy ? 'AGREES' : null,
  candidateSide: usageMode == MindNewsDecision.modeCandidate ? 'LONG' : null,
  paper: const MindNewsModeConclusion(
    mode: 'PAPER', available: true, posture: 'SUPPORTS',
    authorizesOrder: false, conclusion: 'News supports a long view in PAPER.'),
  live: const MindNewsModeConclusion(
    mode: 'LIVE', available: false, posture: 'INSUFFICIENT',
    authorizesOrder: false, conclusion: 'LIVE conclusions are not available.'),
  headline: 'Material positive news surfaces a LONG view on RELIANCE-EQ; evidence is fresh.',
  confidenceDrivers: const ['Mean analyst confidence of 2 included item(s): 75%'],
  evidence: const [],
  limitations: const ['No order is placed, sized, submitted, retried or authorized by this conclusion.'],
);

class _FakeRepository implements MindNewsDecisionRepository {
  final List<int?> requestedDirections = [];

  @override
  Future<MindNewsDecision> decisionFor({
    required int instrumentId,
    required DateTime asOf,
    int? strategyDirection,
  }) async {
    requestedDirections.add(strategyDirection);
    return _decision(
      usageMode: strategyDirection == null
          ? MindNewsDecision.modeCandidate
          : MindNewsDecision.modeStrategy,
    );
  }
}

void main() {
  Future<void> pump(WidgetTester tester, _FakeRepository repo) async {
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: SingleChildScrollView(
          child: MindNewsDecisionPanel(
            instrumentId: 42,
            asOf: DateTime.utc(2026, 11, 24, 10),
            repository: repo,
          ),
        ),
      ),
    ));
    await tester.pumpAndSettle();
  }

  testWidgets('renders candidate conclusion with headline, data-state and both mode cards',
      (tester) async {
    final repo = _FakeRepository();
    await pump(tester, repo);

    expect(find.byKey(const ValueKey('mind-news-decision-body')), findsOneWidget);
    expect(find.textContaining('surfaces a LONG view'), findsOneWidget);
    expect(find.byKey(const ValueKey('mind-news-decision-state-FRESH')), findsOneWidget);
    expect(find.byKey(const ValueKey('mind-news-decision-mode-card-paper')), findsOneWidget);
    expect(find.byKey(const ValueKey('mind-news-decision-mode-card-live')), findsOneWidget);
    expect(repo.requestedDirections, [null]); // opened in candidate mode
  });

  testWidgets('switching to "If strategy is long" reloads in strategy mode', (tester) async {
    final repo = _FakeRepository();
    await pump(tester, repo);

    await tester.tap(find.byKey(const ValueKey('mind-news-decision-mode-1')));
    await tester.pumpAndSettle();

    expect(repo.requestedDirections, [null, 1]);
  });

  testWidgets('confidence reasoning is revealed on demand', (tester) async {
    final repo = _FakeRepository();
    await pump(tester, repo);

    expect(find.textContaining('Mean analyst confidence'), findsNothing);
    await tester.tap(find.byKey(const ValueKey('mind-news-decision-drivers-toggle')));
    await tester.pumpAndSettle();
    expect(find.textContaining('Mean analyst confidence'), findsOneWidget);
  });
}
