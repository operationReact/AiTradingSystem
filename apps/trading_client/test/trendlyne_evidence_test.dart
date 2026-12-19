import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_trendlyne_research_panel.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_market_repository.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/trendlyne_dashboard_page.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/trendlyne_evidence_card.dart';

class _FakeEvidence implements CustomerTrendlyneEvidenceRepository {
  int refreshes = 0;
  Map<String, dynamic> evidence = {
    'snapshot': {
      'stockCode': 'INFY',
      'metrics': {'tldurabilitymetric': 70, 'absscore': 39.6, 'rsi': 39.53, 'debtcea': 0, 'pitroskif': 7},
      'providerAsOf': '2026-12-18',
      'missingMetrics': ['tlvaluationmetric'],
      'unresolved': false,
      'broker': {'covering': 42, 'avgTarget': 1650.0, 'avgUpsidePercent': 18.5, 'buy1y': 30, 'hold1y': 9, 'sell1y': 3,
          'buySellZone': 'Strong Buy Zone'},
    },
    'verdicts': {
      'INTRADAY': {'effect': 'NEUTRAL', 'reasons': ['No strong Trendlyne signal either way'], 'ageDays': 0},
      'SWING': {'effect': 'CAUTION', 'reasons': ['Low durability 20'], 'ageDays': 0},
    },
  };

  @override
  Future<Map<String, dynamic>> trendlyneEvidence(String symbol) async => evidence;

  @override
  Future<Map<String, dynamic>> refreshTrendlyneEvidence(String symbol) async {
    refreshes++;
    return {'metrics': {'state': 'ALL_FRESH'}, 'broker': 'FRESH', 'evidence': evidence};
  }

  @override
  Future<Map<String, dynamic>> trendlyneMindView(String view) async => view == 'portfolio'
      ? {
          'holdings': 2, 'withEvidence': 1, 'supports': 1, 'caution': 0,
          'rows': [
            {'roomName': 'Intraday', 'roomFocus': 'INTRADAY', 'symbol': 'RELIANCE-EQ', 'stockCode': 'RELIANCE',
              'quantity': 1, 'verdict': {'effect': 'SUPPORTS', 'reasons': ['Momentum 60 and durability 70']}},
            {'roomName': 'Swing Trade', 'roomFocus': 'SWING', 'symbol': 'APLAPOLLO-EQ', 'stockCode': 'APLAPOLLO',
              'quantity': 1, 'verdict': {'effect': 'MISSING', 'reasons': ['No Trendlyne evidence stored']}},
          ],
        }
      : view == 'multibagger'
          ? {
              'stocksWithEvidence': 1, 'supports': 1, 'neutral': 0, 'caution': 0, 'largerCapsExcluded': 60,
              'universe': {'universe': 1621, 'withFundamentals': 40, 'nano': 676, 'micro': 945, 'dueForRefresh': 1581},
              'rows': [
                {'stockCode': 'NANOX', 'sizeClass': 'NANO', 'marketCapCr': 177.6, 'revenueGrowth3y': 42.0,
                  'profitGrowth3y': 55.0, 'verdict': {'effect': 'SUPPORTS', 'reasons': ['nano cap ₹178 Cr']}},
              ],
            }
          : const {};
}

void main() {
  testWidgets('stock detail shows Trendlyne source, age, missing data and effect per horizon', (tester) async {
    final repo = _FakeEvidence();
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
        child: TrendlyneEvidenceCard(repository: repo, symbol: 'INFY')))));
    await tester.pumpAndSettle();
    expect(find.textContaining('Source: Trendlyne · provider date 2026-12-18 · 0 days old · 1 metric missing'), findsOneWidget);
    expect(find.text('Caution'), findsOneWidget);
    expect(find.textContaining('Low durability 20'), findsOneWidget);
    expect(find.textContaining('Strong Buy Zone'), findsOneWidget);
    expect(find.textContaining('Research context only'), findsOneWidget);
    await tester.tap(find.text('Refresh'));
    await tester.pumpAndSettle();
    expect(repo.refreshes, 1);
    expect(find.textContaining('Scores: ALL_FRESH · Brokers: FRESH'), findsOneWidget);
  });

  testWidgets('stock with no stored evidence says so instead of inventing values', (tester) async {
    final repo = _FakeEvidence()
      ..evidence = {
        'snapshot': {'metrics': {}, 'providerAsOf': null, 'missingMetrics': [], 'unresolved': false},
        'verdicts': {'SWING': {'effect': 'MISSING', 'reasons': ['No Trendlyne evidence stored']}},
      };
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
        child: TrendlyneEvidenceCard(repository: repo, symbol: 'INFY')))));
    await tester.pumpAndSettle();
    expect(find.textContaining('nothing stored yet'), findsOneWidget);
    expect(find.text('No evidence'), findsOneWidget);
  });

  testWidgets('Mind panel shows trade effects, swing re-rank and multibagger coverage', (tester) async {
    Future<Object?> load(String view) async => switch (view) {
          'trade-effects' => {
              'summary': [
                {'effect': 'ANNOTATE:SUPPORTS', 'trades': 3, 'closed': 3, 'netInr': 41.5},
                {'effect': 'NOT_RECORDED', 'trades': 29, 'closed': 29, 'netInr': 97.06},
              ],
              'trades': [],
            },
          'swing' => {
              'candidates': 26, 'withEvidence': 20, 'promoted': 5, 'demoted': 4,
              'rows': [
                {'rank': 1, 'originalRank': 7, 'symbol': 'BEL-EQ', 'effectOnRanking': 'PROMOTED',
                  'swing': {'effect': 'SUPPORTS', 'reasons': ['Durability 70, momentum 61']}},
              ],
            },
          _ => {'stocksWithEvidence': 120, 'supports': 9, 'neutral': 30, 'caution': 81, 'rows': []},
        };
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
        child: MindTrendlyneResearchPanel(load: load)))));
    await tester.pumpAndSettle();
    expect(find.text('Supports · 3 trades (3 closed)'), findsOneWidget);
    expect(find.text('+₹41.50'), findsOneWidget);
    expect(find.text('Before Trendlyne · 29 trades (29 closed)'), findsOneWidget);
    expect(find.text('#1 BEL-EQ (was #7)'), findsOneWidget);
    expect(find.text('5 up · 4 down'), findsOneWidget);
    expect(find.text('9 pass · 30 near · 81 fail'), findsOneWidget);
  });

  testWidgets('Mind panel degrades to Unavailable when a view fails', (tester) async {
    Future<Object?> load(String view) async => throw Exception('offline');
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
        child: MindTrendlyneResearchPanel(load: load)))));
    await tester.pumpAndSettle();
    expect(find.text('Unavailable'), findsNWidgets(3));
  });

  testWidgets('dedicated dashboard shows Trendlyne view of paper holdings', (tester) async {
    await tester.pumpWidget(MaterialApp(home: TrendlyneDashboardPage(repository: _FakeEvidence())));
    await tester.pumpAndSettle();
    expect(find.text('My holdings'), findsOneWidget);
    expect(find.text('2 paper holdings · 1 supported · 0 caution · 1 no data yet'), findsOneWidget);
    expect(find.text('RELIANCE'), findsOneWidget);
    expect(find.text('Supports'), findsOneWidget);
    expect(find.text('No data yet'), findsOneWidget);
    await tester.tap(find.text('RELIANCE'));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('trendlyne-evidence-card')), findsOneWidget);
  });

  testWidgets('dashboard multibagger tab lists only micro and nano caps with coverage', (tester) async {
    await tester.pumpWidget(MaterialApp(home: TrendlyneDashboardPage(repository: _FakeEvidence())));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Multibagger'));
    await tester.pumpAndSettle();
    expect(find.text('Micro and nano caps only (market cap up to ₹5,000 Cr)'), findsOneWidget);
    expect(find.textContaining('40 of 1621 NSE micro/nano caps checked'), findsOneWidget);
    expect(find.textContaining('60 larger companies left out'), findsOneWidget);
    expect(find.text('NANOX'), findsOneWidget);
    expect(find.textContaining('Nano cap ₹178 Cr · revenue 3Y 42% · profit 3Y 55%'), findsOneWidget);
  });
}
