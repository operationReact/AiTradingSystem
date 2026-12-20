import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_home_repository.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_ideas.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_home_summary_repository.dart';
import 'package:trading_client/src/features/trading_rooms/domain/trading_room_draft.dart';
import 'package:trading_client/src/features/trading_rooms/domain/trading_workspace_mode.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/home_mind_sections.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_home_command_centre.dart';
import 'package:trading_client/src/theme/app_theme.dart';

Map<String, dynamic> _home({bool liveMoney = false}) => {
  'contractVersion': 'mind.home.v1',
  'generatedAt': '2026-12-20T13:00:00Z',
  'liveMoney': liveMoney,
  'market': {'cashSessionOpen': false, 'nextOpenAt': '2026-12-21T03:45:00Z'},
  'automation': {'paperAutomated': true, 'newEntriesHalted': false, 'liveOrders': false},
  'record': {
    'realizedPnlPaise': 9789, 'openCostPaise': 431700, 'openValuePaise': 416030, 'openPnlPaise': -15670,
    'totalPnlPaise': -5881, 'valueAsOf': '2026-12-18T09:56:56Z', 'openPositions': 3, 'unpricedPositions': 0,
    'closedTrades': 29, 'wins': 7, 'winRatePercent': 24.1, 'bestTradePercent': 2.27, 'worstTradePercent': -4.82,
    'peakCapitalPaise': 2000000, 'returnOnPeakPercent': -0.29,
    'lastSession': {'date': '2026-12-18', 'realizedPnlPaise': -1702, 'closedTrades': 12},
    'realizedCurvePaise': [100, -50, 300, 9789],
  },
  'feed': [
    {'id': 'sell-1', 'at': '2026-12-18T09:45:19Z', 'kind': 'SELL', 'roomName': 'Equity Intraday',
     'symbol': 'HINDALCO-EQ', 'quantity': 4, 'price': 938.70, 'amountPaise': 375480, 'pnlPaise': -376,
     'pnlPercent': -0.1, 'strategyId': 'STR-066', 'strategyName': 'Opening range breakout',
     'strategyExplanation': 'Price breaks out of the first 15 minutes range.', 'interval': 'FIVE_MINUTE',
     'signalAt': '2026-12-18T04:10:00Z', 'signalPrice': 937.5, 'stopPrice': 934.95, 'targetPrice': 944.70,
     'exitReason': 'STOP_LOSS', 'heldMinutes': 95, 'entryPrice': 938.70, 'mindSignalRecorded': true},
    {'id': 'buy-1', 'at': '2026-12-18T04:10:30Z', 'kind': 'BUY', 'roomName': 'Equity Intraday',
     'symbol': 'HINDALCO-EQ', 'quantity': 4, 'price': 938.70, 'amountPaise': 375480,
     'strategyName': 'Opening range breakout', 'stopPrice': 934.95, 'targetPrice': 944.70,
     'mindSignalRecorded': true},
    {'id': 'bogus', 'at': 'not-a-time', 'kind': 'SELL'},
  ],
  'rooms': [
    {'id': 'room-1', 'name': 'Equity Intraday', 'focus': 'INTRADAY', 'engine': 'EQUITY_INTRADAY',
     'openPositions': 2, 'openCostPaise': 296900, 'realizedPnlPaise': 9789, 'closedTrades': 29,
     'lastActivityAt': '2026-12-18T09:45:19Z'},
  ],
};

class _HomeRepo implements MindHomeRepository {
  int loads = 0;
  @override
  Future<MindHome> load() async { loads++; return MindHome.parse(_home()); }
  @override
  Future<MindIdeasSnapshot> ideas() async => throw StateError('ideas offline');
  @override
  Future<MindMultibaggerCoverage> multibagger() async => const MindMultibaggerCoverage(60, 2120, 4);
}

class _SummaryRepo implements CustomerHomeSummaryRepository {
  @override
  Future<CustomerHomeSummary> load(String mode) async => CustomerHomeSummary.decode({
    'contractVersion': 'customer.home.v1', 'mode': mode, 'generatedAt': '2026-12-20T13:00:00Z',
    'liveExecutionEnabled': false,
    'rooms': {'count': 0, 'drafts': 0, 'funded': 0, 'plannedBudgetInr': 0,
      'availablePaperCashPaise': mode == 'PAPER' ? 0 : null, 'featured': []},
    'brokers': {'angelOne': 'NOT_CONNECTED', 'upstox': 'NOT_CONNECTED', 'connected': 0, 'complete': true},
    'mind': {'market': {'status': 'UNAVAILABLE', 'source': null, 'asOf': null},
      'research': {'status': 'UNAVAILABLE', 'source': null, 'asOf': null}, 'executionEnabled': false},
    'activity': null,
    'nextAction': {'code': 'CONNECT_BROKER', 'destination': 'BROKERS', 'roomId': null},
  });
}

void main() {
  test('home summary parses, drops malformed events and rejects live money', () {
    final home = MindHome.parse(_home());
    expect(home.record.closedTrades, 29);
    expect(home.record.totalPnlPaise, -5881);
    expect(home.feed.length, 2);
    expect(home.feed.first.isSell, isTrue);
    expect(home.feed.first.displaySymbol, 'HINDALCO');
    expect(home.rooms.single.openPositions, 2);
    expect(() => MindHome.parse(_home(liveMoney: true)), throwsFormatException);
    expect(() => MindHome.parse({'contractVersion': 'other'}), throwsFormatException);
  });

  test('rupees use Indian grouping and signs', () {
    expect(homeRupees(9789, signed: true), '+₹97.89');
    expect(homeRupees(-376), '−₹3.76');
    expect(homeRupees(102438000), '₹10,24,380');
    expect(exitReasonText('SESSION_EXIT'), 'Closed at session end');
  });

  for (final width in [320.0, 390.0]) {
    testWidgets('Paper home shows Mind record and opens trade reasons at ${width.toInt()}dp', (tester) async {
      tester.view.physicalSize = Size(width, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final mode = TradingWorkspaceMode();
      final drafts = TradingRoomDraftStore();
      addTearDown(mode.dispose);
      addTearDown(drafts.dispose);
      final repo = _HomeRepo();
      await tester.pumpWidget(MaterialApp(
        theme: buildTheme(Brightness.dark),
        home: MintTickHomeCommandCentre(
          loadProfile: () async => {'role': 'CUSTOMER', 'userId': 'c-1', 'email': 'h@example.test'},
          summaryRepository: _SummaryRepo(), homeRepository: repo, drafts: drafts, mode: mode,
          onOpenRoom: (_) {}, onCreateRoom: () {}, onRooms: () {}, onMarkets: () {}, onMind: () {},
          onPortfolio: () {}, onActivity: () {}, onBroker: () {}, onAccount: () {}, onNotifications: () {},
        ),
      ));
      await tester.pumpAndSettle();
      expect(repo.loads, 1);
      expect(find.byKey(const ValueKey('home-mind-record')), findsOneWidget);
      expect(find.text('−₹58.81'), findsOneWidget);
      expect(find.byKey(const ValueKey('home-record-curve')), findsOneWidget);
      expect(find.byKey(const ValueKey('home-upstox-login')), findsOneWidget);
      expect(find.text('Paper auto: on'), findsOneWidget);
      expect(find.byKey(const ValueKey('home-portfolio-performance')), findsNothing);
      final layout = tester.takeException();
      if (layout != null) {
        for (final ro in tester.allRenderObjects.whereType<RenderFlex>()) {
          if (ro.direction != Axis.horizontal || !ro.hasSize) continue;
          var used = 0.0;
          var child = ro.firstChild;
          while (child != null) { used += child.size.width; child = ro.childAfter(child); }
          if (used > ro.size.width + 1) {
            final creator = ro.debugCreator;
            final chain = creator is DebugCreator
                ? creator.element.debugGetCreatorChain(12) : '$creator';
            debugPrint('HOME-OVERFLOW used=$used width=${ro.size.width} chain=$chain');
          }
        }
      }
      expect(layout, isNull);

      final sell = find.byKey(const ValueKey('home-feed-sell-1'));
      await tester.scrollUntilVisible(sell, 150, scrollable: find.byType(Scrollable).first);
      await tester.tap(sell);
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('mind-trade-detail')), findsOneWidget);
      expect(find.text('WHY MIND SOLD'), findsOneWidget);
      expect(find.textContaining('Stop loss ₹934.95 hit'), findsOneWidget);
      expect(find.text('DID THE BUY REASON HOLD?'), findsOneWidget);
      expect(find.textContaining('Opening range breakout'), findsWidgets);
      expect(tester.takeException(), isNull);
      await tester.pageBack();
      await tester.pumpAndSettle();

      await tester.scrollUntilVisible(find.byKey(const ValueKey('home-multibagger-status')), 150,
        scrollable: find.byType(Scrollable).first);
      expect(find.textContaining('4 pass the checks'), findsOneWidget);
      expect(find.textContaining('Ideas unavailable right now'), findsOneWidget);

      mode.select('LIVE');
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('home-mind-record')), findsNothing);
      expect(find.byKey(const ValueKey('home-portfolio-performance')), findsOneWidget);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('buy detail shows the recorded plan', (tester) async {
    final buy = MindHome.parse(_home()).feed[1];
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark), home: MindTradeDetailPage(event: buy)));
    await tester.pumpAndSettle();
    expect(find.text('WHY MIND BOUGHT'), findsOneWidget);
    expect(find.text('PLAN'), findsOneWidget);
    expect(find.textContaining('₹934.95'), findsOneWidget);
    expect(find.text('Not checked for this trade.'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
