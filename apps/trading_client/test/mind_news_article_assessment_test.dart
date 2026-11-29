import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_news_article_repository.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_news_decision_repository.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_article_assessment_page.dart';

const _articleId = '11111111-1111-4111-8111-111111111111';

Map<String, dynamic> _resolutionJson({
  List<Map<String, dynamic>>? symbols,
  bool within = true,
  String analysisStatus = 'ANALYZED',
  String articleId = _articleId,
}) => {
  'contract': 'mind.news-article-resolution.v1',
  'articleId': articleId,
  'source': 'ECONOMIC_TIMES',
  'title': 'Reliance posts record profit',
  'url': 'https://et.example.test/a',
  'publishedAt': '2026-11-24T09:00:00Z',
  'ingestedAt': '2026-11-24T09:02:00Z',
  'analyzedAt': analysisStatus == 'ANALYZED' ? '2026-11-24T09:05:00Z' : null,
  'analysisStatus': analysisStatus,
  'horizon': 'INTRADAY',
  'sentiment': 'POSITIVE',
  'category': 'EARNINGS',
  'asOf': '2026-11-24T10:00:00Z',
  'validUntil': '2026-11-25T09:00:00Z',
  'withinValidityAtAsOf': within,
  'impactedSymbols': ['RELIANCE', 'NIFTY', 'ABC'],
  'symbols': symbols ?? [
    {'symbol': 'RELIANCE', 'status': 'RESOLVED', 'instrumentId': 42,
      'tradingSymbol': 'RELIANCE-EQ', 'exchange': 'NSE', 'matchCount': 1},
    {'symbol': 'NIFTY', 'status': 'NOT_FOUND', 'matchCount': 0},
    {'symbol': 'ABC', 'status': 'AMBIGUOUS', 'matchCount': 2},
  ],
  'limitations': ['Research context only.'],
};

class _FakeResolutions implements MindNewsArticleRepository {
  _FakeResolutions(this.json);
  final Map<String, dynamic> json;

  @override
  Future<MindNewsArticleResolution> resolutionFor({required String articleId}) async =>
      MindNewsArticleResolution.fromJson(json, expectedArticleId: articleId);
}

class _FakeDecisions implements MindNewsDecisionRepository {
  final List<int> requestedIds = [];

  @override
  Future<MindNewsDecision> decisionFor({
    required int instrumentId,
    required DateTime asOf,
    int? strategyDirection,
  }) async {
    requestedIds.add(instrumentId);
    throw StateError('decision loading is not under test here');
  }
}

void main() {
  group('MindNewsArticleResolution parsing', () {
    test('parses timing, statuses and symbol matches', () {
      final r = MindNewsArticleResolution.fromJson(_resolutionJson(), expectedArticleId: _articleId);

      expect(r.analyzed, isTrue);
      expect(r.publishedAt, DateTime.utc(2026, 11, 24, 9));
      expect(r.ingestedAt, DateTime.utc(2026, 11, 24, 9, 2));
      expect(r.analyzedAt, DateTime.utc(2026, 11, 24, 9, 5));
      expect(r.asOf, DateTime.utc(2026, 11, 24, 10));
      expect(r.withinValidityAtAsOf, isTrue);
      expect(r.symbols.map((s) => s.status), ['RESOLVED', 'NOT_FOUND', 'AMBIGUOUS']);
      expect(r.symbols.first.instrumentId, 42);
      expect(r.symbols.first.tradingSymbol, 'RELIANCE-EQ');
    });

    test('rejects a resolution for a different article', () {
      expect(
        () => MindNewsArticleResolution.fromJson(
          _resolutionJson(articleId: '22222222-2222-4222-8222-222222222222'),
          expectedArticleId: _articleId),
        throwsA(isA<FormatException>()),
      );
    });

    test('rejects a RESOLVED symbol without an instrument id', () {
      expect(
        () => MindNewsArticleResolution.fromJson(_resolutionJson(symbols: [
          {'symbol': 'RELIANCE', 'status': 'RESOLVED', 'matchCount': 1},
        ]), expectedArticleId: _articleId),
        throwsA(isA<FormatException>()),
      );
    });

    test('rejects an unknown symbol status', () {
      expect(
        () => MindNewsArticleResolution.fromJson(_resolutionJson(symbols: [
          {'symbol': 'RELIANCE', 'status': 'GUESSED', 'matchCount': 1, 'instrumentId': 42},
        ]), expectedArticleId: _articleId),
        throwsA(isA<FormatException>()),
      );
    });

    test('rejects a wrong contract', () {
      expect(
        () => MindNewsArticleResolution.fromJson(
          {..._resolutionJson(), 'contract': 'other.v1'},
          expectedArticleId: _articleId),
        throwsA(isA<FormatException>()),
      );
    });
  });

  group('MindArticleAssessmentPage', () {
    Future<void> pump(WidgetTester tester, Map<String, dynamic> json, _FakeDecisions decisions) async {
      await tester.pumpWidget(MaterialApp(
        home: MindArticleAssessmentPage(
          articleId: _articleId,
          resolutionRepository: _FakeResolutions(json),
          decisionRepository: decisions,
        ),
      ));
      await tester.pump();
      await tester.pump();
    }

    testWidgets('shows timing, each symbol status, and no decision for unmatched names', (tester) async {
      final decisions = _FakeDecisions();
      await pump(tester, _resolutionJson(), decisions);
      // The decision panel loads asynchronously and fails in this fake, which is expected: the
      // resolved stock is the only one that may request a decision.
      await tester.pump(const Duration(milliseconds: 50));

      expect(find.byKey(const ValueKey('mind-article-assessment')), findsOneWidget);
      expect(find.byKey(const ValueKey('mind-article-timing')), findsOneWidget);
      expect(find.textContaining('Inside its validity window'), findsOneWidget);
      expect(find.byKey(const ValueKey('mind-article-symbol-NIFTY')), findsOneWidget);
      expect(find.textContaining('No active NSE cash-equity match'), findsOneWidget);
      expect(find.textContaining('Mind will not choose one'), findsOneWidget);
      expect(decisions.requestedIds, [42]);
      expect(decisions.requestedIds, isNot(contains(0)));
    });

    testWidgets('marks an article outside its validity window as not current', (tester) async {
      await pump(tester, _resolutionJson(within: false), _FakeDecisions());
      await tester.pump(const Duration(milliseconds: 50));

      expect(find.textContaining('Mind will not treat it as current'), findsOneWidget);
    });

    testWidgets('an unanalyzed article assesses no stock', (tester) async {
      final decisions = _FakeDecisions();
      await pump(tester, _resolutionJson(analysisStatus: 'FAILED', symbols: const []), decisions);
      await tester.pump(const Duration(milliseconds: 50));

      expect(find.textContaining('did not complete'), findsOneWidget);
      expect(decisions.requestedIds, isEmpty);
    });

    testWidgets('an unavailable article shows a fail-closed state', (tester) async {
      await tester.pumpWidget(MaterialApp(
        home: MindArticleAssessmentPage(
          articleId: _articleId,
          resolutionRepository: _ThrowingResolutions(),
          decisionRepository: _FakeDecisions(),
        ),
      ));
      await tester.pump();
      await tester.pump();

      expect(find.byKey(const ValueKey('mind-article-assessment-unavailable')), findsOneWidget);
      expect(find.textContaining('Nothing is inferred'), findsOneWidget);
    });
  });
}

class _ThrowingResolutions implements MindNewsArticleRepository {
  @override
  Future<MindNewsArticleResolution> resolutionFor({required String articleId}) async =>
      throw const FormatException('not permitted');
}
