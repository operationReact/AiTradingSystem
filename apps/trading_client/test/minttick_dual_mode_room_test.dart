import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/trading_rooms/domain/trading_room_draft.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_rooms_pages.dart';
import 'package:trading_client/src/theme/app_theme.dart';

class _SavedRoomRepository implements RoomDraftPersistence {
  final rooms = <TradingRoomDraft>[];
  bool failLoad = false;

  @override
  Future<List<TradingRoomDraft>> list() async {
    if (failLoad) throw StateError('Backend unavailable');
    return List.unmodifiable(rooms);
  }

  @override
  Future<TradingRoomDraft> create(TradingRoomDraft room) async {
    final saved = TradingRoomDraft(
      id: 'db-${rooms.length + 1}',
      name: room.name, focus: room.focus,
      paperBudget: room.paperBudget,
      riskPreference: room.riskPreference,
      mode: room.mode,
      marketScope: room.marketScope,
    );
    rooms.add(saved);
    return saved;
  }
}

void main() {
  test('PAPER and LIVE room intents remain independent in persistence store', () async {
    final repository = _SavedRoomRepository();
    final store = TradingRoomDraftStore(repository: repository);
    addTearDown(store.dispose);
    await store.create(const TradingRoomDraft(
      id: 'local', name: 'Intraday',
      focus: 'Intraday', paperBudget: 20000,
      riskPreference: 'Balanced', mode: 'LIVE'));
    await store.create(const TradingRoomDraft(
      id: 'local', name: 'Long-term',
      focus: 'Long-term', paperBudget: 30000,
      riskPreference: 'Cautious', mode: 'PAPER'));
    await store.load();
    expect(store.drafts.map((r) => r.mode), containsAll(['LIVE', 'PAPER']));
    expect(store.drafts.every((room) => room.id.startsWith('db-')), isTrue);
    expect(store.drafts.every((room) => room.paperBudget > 0), isTrue);
    store.clear();
    expect(store.drafts, isEmpty);
    await store.load();
    expect(store.drafts.length, 2);
  });

  test('Room reload does not fabricate an empty room list on API failure', () async {
    final repository = _SavedRoomRepository()..failLoad = true;
    final store = TradingRoomDraftStore(repository: repository);
    addTearDown(store.dispose);
    await store.load();
    expect(store.loaded, isFalse);
    expect(store.lastError, contains('Could not retrieve'));
    expect(store.drafts, isEmpty);
  });

  testWidgets('Room type dropdown has eight explicit instruments and horizons',
      (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(390, 844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: const MintTickRoomCreationPage(),
    ));

    expect(find.text('Choose a strategy focus'), findsNothing);
    expect(find.text('Illustrative risk boundaries'), findsNothing);
    expect(find.text('Example maximum position'), findsNothing);
    expect(find.byKey(const ValueKey('room-draft-acknowledge')), findsNothing);
    expect(find.text('Room risk preference'), findsOneWidget);
    final dropdown = find.byKey(const ValueKey('room-type-dropdown'));
    await tester.ensureVisible(dropdown);
    await tester.pumpAndSettle();
    await tester.tap(dropdown);
    await tester.pumpAndSettle();
    for (final label in [
      'Equity · Intraday', 'Equity · Swing', 'Equity · Positional',
      'Equity · Multibagger', 'Options · Intraday', 'Options · Positional',
      'Futures · Intraday', 'Futures · Positional',
    ]) {
      expect(find.text(label), findsWidgets);
    }
    expect(find.textContaining('Equity + F&O'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Options positional choice maps to FNO Swing with room-level risk',
      (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(390, 844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    TradingRoomDraft? result;

    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: Builder(builder: (context) => Scaffold(
        body: FilledButton(
          onPressed: () async {
            result = await Navigator.of(context).push<TradingRoomDraft>(
              MaterialPageRoute(builder: (_) => const MintTickRoomCreationPage()),
            );
          },
          child: const Text('New Trading Room'),
        ),
      )),
    ));
    await tester.tap(find.text('New Trading Room'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const ValueKey('room-name-input')),
        'NIFTY positional');
    final menu = find.byKey(const ValueKey('room-type-dropdown'));
    await tester.ensureVisible(menu);
    await tester.tap(menu);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Options · Positional').last);
    await tester.pumpAndSettle();
    expect(find.textContaining('PAPER pilot: NIFTY long options'), findsOneWidget);
    await tester.enterText(find.byKey(const ValueKey('room-budget-input')),
        '45000');
    final cautious = find.byKey(const ValueKey('room-risk-cautious'));
    await tester.ensureVisible(cautious);
    await tester.tap(cautious);
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('room-creation-next')));
    await tester.pumpAndSettle();

    expect(result?.name, 'NIFTY positional');
    expect(result?.marketScope, 'FNO');
    expect(result?.roomKind, 'OPTIONS_POSITIONAL');
    expect(result?.focus, 'Swing');
    expect(result?.riskPreference, 'Cautious');
    expect(result?.paperBudget, 45000);
    expect(result?.mode, 'PAPER');
    expect(tester.takeException(), isNull);
  });

  testWidgets('LIVE rooms save compatible Equity Multibagger plan in one screen',
      (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(390, 844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    TradingRoomDraft? result;

    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: Builder(builder: (context) => Scaffold(
        body: FilledButton(
          onPressed: () async {
            result = await Navigator.of(context).push<TradingRoomDraft>(
              MaterialPageRoute(builder: (_) => const MintTickRoomCreationPage()),
            );
          },
          child: const Text('New Trading Room'),
        ),
      )),
    ));
    await tester.tap(find.text('New Trading Room'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Live'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const ValueKey('room-name-input')),
        'Live long term');
    final menu = find.byKey(const ValueKey('room-type-dropdown'));
    await tester.ensureVisible(menu);
    await tester.tap(menu);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Equity · Multibagger').last);
    await tester.pumpAndSettle();
    expect(find.textContaining('LIVE execution requires separate'),
        findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('room-creation-next')));
    await tester.pumpAndSettle();

    expect(result?.mode, 'LIVE');
    expect(result?.name, 'Live long term');
    expect(result?.marketScope, 'EQUITY');
    expect(result?.roomKind, 'EQUITY_MULTIBAGGER');
    expect(result?.focus, 'Long-term');
    expect(result?.riskPreference, 'Balanced');
    expect(result?.paperBudget, 20000);
    expect(tester.takeException(), isNull);
  });
}
