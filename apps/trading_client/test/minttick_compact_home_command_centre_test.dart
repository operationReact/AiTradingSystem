import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_home_summary_repository.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_home_live_portfolio.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_portfolio_models.dart';
import 'package:trading_client/src/features/trading_rooms/domain/trading_room_draft.dart';
import 'package:trading_client/src/features/trading_rooms/domain/trading_workspace_mode.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_home_command_centre.dart';
import 'package:trading_client/src/theme/app_theme.dart';

class _SummaryRepo implements CustomerHomeSummaryRepository {
  bool fail = false;
  final List<String> requested = [];
  @override
  Future<CustomerHomeSummary> load(String mode) async {
    requested.add(mode);
    if (fail) throw StateError('private authentication failure');
    return CustomerHomeSummary.decode(_summary(mode));
  }
}

class _LivePortfolioRepo implements CustomerHomeLivePortfolioRepository {
  int reads = 0;
  @override
  Future<HomeLivePortfolio> load() async {
    reads++;
    return const HomeLivePortfolio(
      HomeBrokerSnapshot(true, [
        PortfolioInstrument(broker: 'ANGEL_ONE', symbol: 'ABC', quantity: 2,
          position: false, marketValue: 240, averagePrice: 100,
          lastPrice: 120, previousClose: 110),
      ], 50),
      HomeBrokerSnapshot(false, null, null),
    );
  }
}

Map<String, dynamic> _summary(String mode) => {
  'contractVersion': 'customer.home.v1',
  'mode': mode,
  'generatedAt': '2026-11-11T00:00:00Z',
  'liveExecutionEnabled': false,
  'rooms': {
    'count': mode == 'PAPER' ? 1 : 0,
    'drafts': mode == 'PAPER' ? 1 : 0,
    'funded': 0,
    'plannedBudgetInr': mode == 'PAPER' ? 20000 : 0,
    'availablePaperCashPaise': mode == 'PAPER' ? 0 : null,
    'featured': mode == 'PAPER' ? [
      {'id': 'local-1', 'name': 'Long-term Compounding',
       'focus': 'LONG_TERM', 'status': 'DRAFT', 'mode': 'PAPER',
       'plannedBudgetInr': 20000, 'createdAt': '2026-11-11T00:00:00Z'}
    ] : [],
  },
  'brokers': {
    'angelOne': 'NOT_CONNECTED', 'upstox': 'NOT_CONNECTED',
    'connected': 0, 'complete': true,
  },
  'mind': {
    'market': {'status': 'UNAVAILABLE', 'source': null, 'asOf': null},
    'research': {'status': 'UNAVAILABLE', 'source': null, 'asOf': null},
    'executionEnabled': false,
  },
  'activity': null,
  'nextAction': {
    'code': mode == 'PAPER' ? 'COMPLETE_PAPER_ROOM' : 'CONNECT_BROKER',
    'destination': mode == 'PAPER' ? 'ROOM' : 'BROKERS',
    'roomId': mode == 'PAPER' ? 'local-1' : null,
  }
};

final _profile = {
  'role': 'CUSTOMER', 'userId': 'customer-test-1',
  'email': 'home@example.test',
};

void main() {
  test('live holdings total and P&L require verified broker rows', () {
    const angel = HomeBrokerSnapshot(true, [
      PortfolioInstrument(broker: 'ANGEL_ONE', symbol: 'ABC', quantity: 2,
        position: false, marketValue: 240, averagePrice: 100,
        lastPrice: 120, previousClose: 110),
    ], 50);
    const disconnected = HomeBrokerSnapshot(false, null, null);
    const unknown = HomeBrokerSnapshot(null, null, null);
    const complete = HomeLivePortfolio(angel, disconnected);
    expect(complete.value, 240);
    expect(complete.pnl, 40);
    expect(complete.dayMovement, 20);
    expect(complete.cash, 50);
    const partial = HomeLivePortfolio(angel, unknown);
    expect(partial.value, 240);
    expect(partial.complete, isFalse);
    expect(partial.pnl, isNull);
    expect(partial.cash, isNull);
  });

  test('read model rejects unknown balances or order permission', () {
    final raw = _summary('PAPER');
    raw['liveExecutionEnabled'] = true;
    expect(() => CustomerHomeSummary.decode(raw), throwsFormatException);
    final broken = _summary('PAPER');
    (broken['rooms'] as Map<String, dynamic>)['availablePaperCashPaise'] = -1;
    expect(() => CustomerHomeSummary.decode(broken), throwsFormatException);
    final invalidSource = _summary('LIVE');
    ((invalidSource['mind'] as Map<String, dynamic>)['market']
        as Map<String, dynamic>)['source'] = 'UNKNOWN';
    expect(() => CustomerHomeSummary.decode(invalidSource),
        throwsFormatException);
  });

  for (final width in [320.0, 390.0, 412.0]) {
    testWidgets('compact Home fits ${width.toInt()}dp and preserves Paper/Live scope',
        (tester) async {
      tester.view.physicalSize = Size(width, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final mode = TradingWorkspaceMode();
      final drafts = TradingRoomDraftStore()..add(const TradingRoomDraft(
        id: 'local-1', name: 'Long-term Compounding',
        focus: 'Long-term', paperBudget: 20000,
        riskPreference: 'Balanced'));
      addTearDown(mode.dispose);
      addTearDown(drafts.dispose);
      final repo = _SummaryRepo();
      var openedMind = 0;
      await tester.pumpWidget(MaterialApp(
        theme: buildTheme(Brightness.dark),
        home: MintTickHomeCommandCentre(
          loadProfile: () async => _profile,
          summaryRepository: repo, drafts: drafts, mode: mode,
          onOpenRoom: (_) {},
          onCreateRoom: () {}, onRooms: () {},
          onMarkets: () {}, onMind: () => openedMind++,
          onPortfolio: () {}, onActivity: () {},
          onBroker: () {},
          onAccount: () {}, onNotifications: () {},
        ),
      ));
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('home-portfolio-performance')), findsOneWidget);
      expect(find.text('Long-term Compounding'), findsOneWidget);
      // Paper rooms have no budget.
      expect(find.textContaining('20,000 planned'), findsNothing);
      expect(find.textContaining('Mind sizes each trade'), findsWidgets);
      // 320dp ListViews build offscreen rows lazily; scroll before checking.
      await tester.scrollUntilVisible(
        find.byKey(const ValueKey('home-mind-status')),
        150, scrollable: find.byType(Scrollable).first);
      expect(find.byKey(const ValueKey('home-mind-status')), findsOneWidget);
      // The disclaimer is intentionally below the fold. Verify by actually
      // scrolling the same compact viewport a customer uses.
      await tester.scrollUntilVisible(
        find.textContaining('Selecting Live does not enable order execution'),
        180, scrollable: find.byType(Scrollable).first);
      expect(find.textContaining('Selecting Live does not enable order execution'),
          findsWidgets);
      expect(find.text('Paper portfolio'), findsOneWidget);
      expect(tester.takeException(), isNull);

      await tester.scrollUntilVisible(
        find.byKey(const ValueKey('home-mind-status')),
        180, scrollable: find.byType(Scrollable).first);
      await tester.ensureVisible(
        find.byKey(const ValueKey('home-mind-status')));
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const ValueKey('home-mind-status')));
      await tester.pumpAndSettle();
      expect(openedMind, 1);

      mode.select('LIVE');
      await tester.pumpAndSettle();
      expect(repo.requested, containsAllInOrder(['PAPER', 'LIVE']));
      await tester.ensureVisible(find.text('Live'));
      await tester.pumpAndSettle();
      expect(find.textContaining('20,000 planned'), findsNothing);
      expect(find.byKey(const ValueKey('home-portfolio-performance')), findsOneWidget);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('Live Home renders broker values even when the room summary fails', (tester) async {
    final mode = TradingWorkspaceMode();
    final drafts = TradingRoomDraftStore();
    final summary = _SummaryRepo()..fail = true;
    final live = _LivePortfolioRepo();
    addTearDown(mode.dispose);
    addTearDown(drafts.dispose);
    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: MintTickHomeCommandCentre(
        loadProfile: () async => _profile, summaryRepository: summary,
        livePortfolioRepository: live, drafts: drafts, mode: mode,
        onOpenRoom: (_) {}, onCreateRoom: () {}, onRooms: () {},
        onMarkets: () {}, onMind: () {}, onPortfolio: () {}, onActivity: () {},
        onBroker: () {}, onAccount: () {}, onNotifications: () {},
      ),
    ));
    await tester.pumpAndSettle();
    expect(live.reads, 0);
    mode.select('LIVE');
    await tester.pumpAndSettle();
    expect(live.reads, 1);
    expect(find.text('₹240.00'), findsOneWidget);
    expect(find.text('+₹40.00'), findsOneWidget);
    expect(find.text('+₹20.00'), findsOneWidget);
    expect(find.text('₹50.00'), findsOneWidget);
    expect(find.byKey(const ValueKey('home-summary-retry')), findsOneWidget);
    mode.select('PAPER');
    await tester.pumpAndSettle();
    expect(find.text('₹240.00'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('failed secure read never invents a Home balance', (tester) async {
    final mode = TradingWorkspaceMode();
    final drafts = TradingRoomDraftStore();
    final repo = _SummaryRepo()..fail = true;
    addTearDown(mode.dispose);
    addTearDown(drafts.dispose);
    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: MintTickHomeCommandCentre(
        loadProfile: () async => _profile,
        summaryRepository: repo, drafts: drafts, mode: mode,
        onCreateRoom: () {}, onOpenRoom: (_) {}, onRooms: () {},
        onMarkets: () {}, onMind: () {}, onPortfolio: () {},
        onActivity: () {}, onBroker: () {}, onAccount: () {},
        onNotifications: () {},
      ),
    ));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('home-summary-retry')), findsOneWidget);
    expect(find.textContaining('private authentication failure'), findsNothing);
    expect(find.byKey(const ValueKey('home-next-action')), findsNothing);
    expect(tester.takeException(), isNull);
  });
}
