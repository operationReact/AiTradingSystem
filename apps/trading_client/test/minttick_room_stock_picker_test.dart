import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/data/instrument_repository.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_execution_repository.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_market_repository.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_paper_trading_repository.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_room_repository.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_room_stock_picker.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_room_order_sheet.dart';
import 'package:trading_client/src/theme/app_theme.dart';

const _id = '11111111-1111-1111-1111-111111111111';

const _reliance = InstrumentRecord(
  id: 101, exchange: 'NSE', exchangeSegment: 'NSE_CM',
  symbolToken: '2885', tradingSymbol: 'RELIANCE-EQ',
  name: 'Reliance Industries', instrumentType: 'EQ',
  expiry: null, strike: null, lotSize: 1, tickSize: .05,
);
const _sbin = InstrumentRecord(
  id: 202, exchange: 'NSE', exchangeSegment: 'NSE_CM',
  symbolToken: '3045', tradingSymbol: 'SBIN-EQ',
  name: 'State Bank of India', instrumentType: 'EQ',
  expiry: null, strike: null, lotSize: 1, tickSize: .05,
);
const _derivative = InstrumentRecord(
  id: 303, exchange: 'NFO', exchangeSegment: 'NFO',
  symbolToken: '20', tradingSymbol: 'RELIANCE25NOVFUT',
  name: 'Reliance Futures', instrumentType: 'FUTSTK',
  expiry: null, strike: null, lotSize: 75, tickSize: .05,
);

class _FakeMarket extends Fake implements HttpCustomerMarketRepository {
  final queries = <String>[];
  bool fail = false;
  bool closed = false;
  bool noTick = false;
  List<InstrumentRecord> results = const [_reliance, _sbin, _derivative];

  @override
  Future<InstrumentSearchPage> searchPage({
    String? query, String? exchange, required int page,
  }) async {
    queries.add(query ?? '');
    if (fail) throw StateError('Backend unavailable');
    final text = (query ?? '').toUpperCase();
    final hits = results.where((item) =>
      item.tradingSymbol.toUpperCase().contains(text) ||
      item.name.toUpperCase().contains(text)).toList();
    return InstrumentSearchPage(
      content: hits, page: page, size: 20,
      totalElements: hits.length,
      totalPages: hits.isEmpty ? 0 : 1, hasNext: false,
      catalogueVersion: 'test-active',
      activatedAt: DateTime.utc(2026, 11, 12),
    );
  }

  @override
  Future<CustomerCandlePage> candles({required int instrumentId, required String interval,
      required String fromDate, required String toDate}) async => CustomerCandlePage(
    instrumentId: instrumentId, interval: interval, hasNext: false,
    items: [CustomerCandle(candleTime: DateTime.utc(2026,11,27,9,45),
      open: 242, high: 246, low: 240, close: 245, volume: 1000,
      source: 'STORED_TEST', fetchedAt: DateTime.utc(2026,11,27,10))]);

  @override
  Future<CustomerLiveQuote> liveQuote(int instrumentId) async {
    final symbol = instrumentId == _sbin.id ? _sbin : _reliance;
    if (noTick) {
      return CustomerLiveQuote(instrumentId: instrumentId,
        exchange: symbol.exchange, tradingSymbol: symbol.tradingSymbol, status: 'MARKET_CLOSED');
    }
    return CustomerLiveQuote(
      instrumentId: instrumentId, exchange: 'NSE',
      tradingSymbol: symbol.tradingSymbol,
      status: closed ? 'LAST_CLOSE' : 'LIVE', ltp: 250.0, exchangeAt: DateTime.now(),
      source: closed ? 'STORED_LAST_LIVE_TICK' : 'ANGEL_ONE_SMARTAPI_WS_V2',
    );
  }
}

class _FakeExecution extends Fake implements HttpCustomerExecutionRepository {
  @override
  Future<List<LiveEquityOrder>> liveOrders(String roomId) async => const [];

  int submits = 0;
  bool insufficientFunds = false;
  @override
  Future<Object?> preflight({
    required String roomId,
    required int instrumentId,
    required String side,
    required int quantity,
    required num limitPrice,
  }) async => {
    'roomId': roomId, 'mode': 'LIVE', 'instrumentId': instrumentId,
    'executable': !insufficientFunds,
    'blockers': insufficientFunds ? <String>['INSUFFICIENT_BROKER_AVAILABLE_FUNDS'] : <String>[],
    'brokerCashVerified': true, 'availableBrokerFunds': insufficientFunds ? -76.34 : 20000,
    'roomBudget': 20000,
  };

  @override
  Future<LiveEquityOrder> submitLiveOrder({
    required String roomId,
    required String idempotencyKey,
    required int instrumentId,
    required String side,
    required int quantity,
    required num limitPrice,
  }) async {
    submits++;
    return LiveEquityOrder(
      id: 'live-order-1', roomId: roomId, broker: 'UPSTOX',
      instrumentId: instrumentId, tradingSymbol: 'RELIANCE-EQ',
      side: side, quantity: quantity, limitPrice: limitPrice,
      state: 'ACKNOWLEDGED', filledQuantity: 0,
    );
  }
}

const _liveReady = LiveEquityCapability(
  roomId: _id, selectedBroker: 'UPSTOX', brokerConnected: true,
  orderRouteImplemented: true, executionEnabled: true, blockers: [],
);

const _liveBlocked = LiveEquityCapability(
  roomId: _id, selectedBroker: 'UPSTOX', brokerConnected: true,
  orderRouteImplemented: true, executionEnabled: false,
  blockers: ['EXECUTION_DISABLED'],
);

class _FakePaper extends Fake implements HttpCustomerPaperTradingRepository {
  int submits = 0;
  String? symbolSide;
  int? quantitySubmitted;
  @override
  Future<CustomerPaperOrder> submit({
    required String roomId,
    required String idempotencyKey,
    required int instrumentId,
    required String side,
    required int quantity,
    required String limitPrice,
  }) async {
    submits++;
    symbolSide = side;
    quantitySubmitted = quantity;
    return CustomerPaperOrder(
      id: 'fill', roomId: roomId, instrumentId: instrumentId,
      tradingSymbol: instrumentId == 202 ? 'SBIN-EQ' : 'RELIANCE-EQ',
      exchange: 'NSE', side: side, quantity: quantity,
      fillPrice: 250, limitPrice: num.parse(limitPrice),
      notionalPaise: 25000 * quantity, feesPaise: 100,
      cashAfterPaise: 1000000, exchangeAt: DateTime.now(),
    );
  }
}

CustomerPaperWallet _wallet() => CustomerPaperWallet(
  roomId: _id, roomStatus: 'PAPER_FUNDED',
  initialCashPaise: 2000000, availableCashPaise: 2000000,
  reservedCashPaise: 0, realizedPnlPaise: 0, halted: false,
  executionEnabled: false, updatedAt: DateTime.now(),
);

void main() {
  test('stock picker rejects derivatives and invalid NSE rows', () {
    expect(MintTickRoomStockPicker.cashEquity(_reliance), isTrue);
    expect(MintTickRoomStockPicker.cashEquity(_derivative), isFalse);
    expect(MintTickRoomStockPicker.cashEquity(const InstrumentRecord(
      id: 9, exchange: 'NSE', exchangeSegment: 'NFO',
      symbolToken: '9', tradingSymbol: 'NOT-EQ',
      name: 'Wrong Segment', instrumentType: 'EQ',
      expiry: null, strike: null, lotSize: 1, tickSize: .05,
    )), isFalse);
  });

  testWidgets('searching as user types returns selectable verified equity',
      (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final market = _FakeMarket();
    InstrumentRecord? chosen;
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark),
      home: Scaffold(body: Builder(builder: (context) => FilledButton(
        onPressed: () async {
          chosen = await showModalBottomSheet<InstrumentRecord>(
            context: context, isScrollControlled: true,
            builder: (_) => MintTickRoomStockPicker(market: market));
        },
        child: const Text('Pick stock')))),
    ));
    await tester.tap(find.text('Pick stock'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const ValueKey('room-symbol-search')), 'rel');
    await tester.pump(const Duration(milliseconds: 320));
    await tester.pumpAndSettle();
    expect(market.queries, contains('rel'));
    expect(find.text('RELIANCE-EQ'), findsOneWidget);
    expect(find.text('RELIANCE25NOVFUT'), findsNothing);
    await tester.tap(find.byKey(const ValueKey('room-stock-result-101')));
    await tester.pumpAndSettle();
    expect(chosen?.id, 101);
  });

  testWidgets('empty search and service errors are explicitly visible',
      (tester) async {
    final market = _FakeMarket();
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark),
      home: Scaffold(body: Builder(builder: (context) => FilledButton(
        onPressed: () => showModalBottomSheet<void>(
          context: context, isScrollControlled: true,
          builder: (_) => MintTickRoomStockPicker(market: market)),
        child: const Text('Pick')))),
    ));
    await tester.tap(find.text('Pick'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const ValueKey('room-symbol-search')), 'no-stock');
    await tester.pump(const Duration(milliseconds: 320));
    await tester.pumpAndSettle();
    expect(find.textContaining('No matching cash equities'), findsOneWidget);
    market.fail = true;
    await tester.enterText(find.byKey(const ValueKey('room-symbol-search')), 'sbi');
    await tester.pump(const Duration(milliseconds: 320));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('room-stock-search-error')), findsOneWidget);
    expect(find.text('Retry'), findsOneWidget);
  });

  testWidgets('LIVE ticket submits once only after capability, preflight and confirmation',
      (tester) async {
    final market = _FakeMarket();
    final execution = _FakeExecution();
    var refreshCalls = 0;
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark),
      home: Scaffold(body: Builder(builder: (context) => FilledButton(
        onPressed: () => showModalBottomSheet<void>(
          context: context, isScrollControlled: true,
          builder: (_) => MintTickRoomOrderSheet(
            roomId: _id, mode: 'LIVE', side: 'BUY',
            initialInstrument: _reliance, market: market,
            execution: execution, liveEquityCapability: _liveReady,
            onChanged: () async { refreshCalls++; },
          )),
        child: const Text('Open LIVE ticket')))),
    ));
    await tester.tap(find.text('Open LIVE ticket'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const ValueKey('room-ticket-quantity')), '2');
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.byKey(const ValueKey('room-ticket-review')));
    await tester.tap(find.byKey(const ValueKey('room-ticket-review')));
    await tester.pumpAndSettle();
    expect(find.textContaining('real-money order'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('room-order-final-confirm')));
    await tester.pumpAndSettle();
    expect(execution.submits, 1);
    expect(refreshCalls, 1);
    expect(find.textContaining('LIVE order recorded: ACKNOWLEDGED'), findsOneWidget);
  });

  testWidgets('blocked LIVE capability shows blocker and never submits',
      (tester) async {
    final market = _FakeMarket();
    final execution = _FakeExecution();
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark),
      home: Scaffold(body: Builder(builder: (context) => FilledButton(
        onPressed: () => showModalBottomSheet<void>(
          context: context, isScrollControlled: true,
          builder: (_) => MintTickRoomOrderSheet(
            roomId: _id, mode: 'LIVE', side: 'BUY',
            initialInstrument: _reliance, market: market,
            execution: execution, liveEquityCapability: _liveBlocked,
            onChanged: () async {},
          )),
        child: const Text('Open blocked LIVE ticket')))),
    ));
    await tester.tap(find.text('Open blocked LIVE ticket'));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.byKey(const ValueKey('room-ticket-review')));
    await tester.tap(find.byKey(const ValueKey('room-ticket-review')));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('room-order-error')), findsOneWidget);
    expect(execution.submits, 0);
    expect(find.byKey(const ValueKey('room-order-final-confirm')), findsNothing);
  });

  testWidgets('ticket stock selection prepares and submits one virtual Paper fill',
      (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final market = _FakeMarket();
    final orders = _FakePaper();
    var refreshCalls = 0;
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark),
      home: Scaffold(body: Builder(builder: (context) => FilledButton(
        onPressed: () => showModalBottomSheet<void>(
          context: context, isScrollControlled: true,
          builder: (_) => MintTickRoomOrderSheet(
            roomId: _id, mode: 'PAPER', side: 'BUY',
            market: market, paper: orders, wallet: _wallet(),
            onChanged: () async {refreshCalls++;},
          )),
        child: const Text('Open ticket')))),
    ));
    await tester.tap(find.text('Open ticket'));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('room-ticket-stock')));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const ValueKey('room-symbol-search')), 'sbi');
    await tester.pump(const Duration(milliseconds: 320));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('room-stock-result-202')));
    await tester.pumpAndSettle();
    expect(find.text('SBIN-EQ'), findsOneWidget);
    expect(find.textContaining('LIVE ·'), findsWidgets);
    await tester.enterText(find.byKey(const ValueKey('room-ticket-quantity')), '2');
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.byKey(const ValueKey('room-ticket-review')));
    await tester.tap(find.byKey(const ValueKey('room-ticket-review')));
    await tester.pumpAndSettle();
    expect(find.textContaining('Paper only, no real money.'), findsWidgets);
    await tester.tap(find.byKey(const ValueKey('room-order-final-confirm')));
    await tester.pumpAndSettle();
    expect(orders.submits, 1);
    expect(orders.symbolSide, 'BUY');
    expect(orders.quantitySubmitted, 2);
    expect(refreshCalls, 1);
  });
  testWidgets('read-only funds check preserves negative cash and blocked preflight',
      (tester) async {
    final market = _FakeMarket();
    final execution = _FakeExecution()..insufficientFunds = true;
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark),
      home: Scaffold(body: MintTickRoomOrderSheet(
        roomId: _id, mode: 'LIVE', side: 'BUY', initialInstrument: _reliance,
        market: market, execution: execution, liveEquityCapability: _liveReady,
        onChanged: () async {},
      ))));
    await tester.pumpAndSettle();
    final check = find.byKey(const ValueKey('room-ticket-check-preflight'));
    await tester.ensureVisible(check);
    await tester.tap(check);
    await tester.pumpAndSettle();
    expect(find.text('₹-76.34'), findsOneWidget);
    expect(find.byKey(const ValueKey('preflight-INSUFFICIENT_BROKER_AVAILABLE_FUNDS')), findsOneWidget);
    expect(execution.submits, 0);
  });

  testWidgets('last recorded price is visible but does not authorize a review',
      (tester) async {
    final market = _FakeMarket()..closed = true;
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark),
      home: Scaffold(body: MintTickRoomOrderSheet(
        roomId: _id, mode: 'LIVE', side: 'BUY', initialInstrument: _reliance,
        market: market, execution: _FakeExecution(), liveEquityCapability: _liveReady,
        onChanged: () async {},
      ))));
    await tester.pumpAndSettle();
    expect(find.textContaining('LAST RECORDED'), findsOneWidget);
    expect(find.byKey(const ValueKey('room-ticket-exchange')), findsOneWidget);
    expect(tester.widget<TextField>(find.byKey(const ValueKey('room-ticket-limit'))).controller!.text, isEmpty);
    expect(tester.widget<FilledButton>(find.byKey(const ValueKey('room-ticket-review'))).onPressed, isNull);
  });
  testWidgets('stored bar fallback in ticket remains display-only',
      (tester) async {
    final market = _FakeMarket()..noTick = true;
    await tester.pumpWidget(MaterialApp(theme: buildTheme(Brightness.dark),
      home: Scaffold(body: MintTickRoomOrderSheet(
        roomId: _id, mode: 'LIVE', side: 'BUY', initialInstrument: _reliance,
        market: market, execution: _FakeExecution(), liveEquityCapability: _liveReady,
        onChanged: () async {},
      ))));
    await tester.pumpAndSettle();
    expect(find.text('Last stored 5m close'), findsOneWidget);
    expect(find.text('₹245.00'), findsOneWidget);
    expect(tester.widget<TextField>(find.byKey(const ValueKey('room-ticket-limit'))).controller!.text, isEmpty);
    expect(tester.widget<FilledButton>(find.byKey(const ValueKey('room-ticket-review'))).onPressed, isNull);
  });
}
