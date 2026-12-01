import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:trading_client/src/data/authenticated_api_client.dart';
import 'package:trading_client/src/data/operator_session.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_room_repository.dart';
import 'package:trading_client/src/features/trading_rooms/domain/trading_room_draft.dart';
import 'package:trading_client/src/features/trading_rooms/domain/trading_workspace_mode.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_rooms_pages.dart';
import 'package:trading_client/src/theme/app_theme.dart';

class _RenamingPersistence implements RoomDraftPersistence, RoomDraftRenaming {
  TradingRoomDraft room = const TradingRoomDraft(
    id: 'p1', name: 'Old Swing', focus: 'Swing',
    paperBudget: 10000, riskPreference: 'Balanced',
    mode: 'PAPER', status: 'PAPER_FUNDED',
  );
  bool conflict = false;
  int writes = 0;

  @override
  Future<List<TradingRoomDraft>> list() async => [room];

  @override
  Future<TradingRoomDraft> create(TradingRoomDraft draft) =>
      throw UnimplementedError();

  @override
  Future<TradingRoomDraft> rename(String roomId, String name) async {
    if (roomId != room.id) throw StateError('Wrong room');
    writes++;
    if (conflict) throw const ApiHttpFailure('CONFLICT', null, 409);
    room = TradingRoomDraft(
      id: room.id, name: name, focus: room.focus,
      paperBudget: room.paperBudget, riskPreference: room.riskPreference,
      mode: room.mode, status: room.status,
    );
    return room;
  }
}

class _DeletingPersistence implements RoomDraftPersistence, RoomDraftDeletion {
  final rooms = <TradingRoomDraft>[
    const TradingRoomDraft(id: 'draft', name: 'Draft room', focus: 'Swing',
      paperBudget: 10000, riskPreference: 'Balanced'),
    const TradingRoomDraft(id: 'funded', name: 'Funded room', focus: 'Swing',
      paperBudget: 10000, riskPreference: 'Balanced', status: 'PAPER_FUNDED'),
  ];
  bool configured = true;
  int deletes = 0;

  @override
  Future<List<TradingRoomDraft>> list() async => List.of(rooms);

  @override
  Future<TradingRoomDraft> create(TradingRoomDraft draft) => throw UnimplementedError();

  @override
  Future<void> deleteDraft(String roomId) async {
    deletes++;
    if (configured) throw const ApiHttpFailure('CONFLICT', null, 409);
    rooms.removeWhere((room) => room.id == roomId);
  }
}

void main() => roomLifecycleTests();

// Native integration tests retain the actual device viewport and dismiss the
// real keyboard before tapping the dialog action. Widget tests use a fixed phone size.
Future<void> _submitName(WidgetTester tester) async {
  FocusManager.instance.primaryFocus?.unfocus();
  for (var i = 0; i < 40 && tester.view.viewInsets.bottom > 0; i++) {
    await tester.pump(const Duration(milliseconds: 125));
  }
  await tester.pumpAndSettle();
  final save = find.byKey(const ValueKey('room-rename-confirm'));
  for (var i = 0; i < 40 && tester.widget<FilledButton>(save).onPressed == null; i++) {
    await tester.pump(const Duration(milliseconds: 125));
  }
  final input = tester.widget<TextField>(
      find.byKey(const ValueKey('room-rename-input')));
  expect(tester.widget<FilledButton>(save).onPressed, isNotNull,
      reason: 'Rename Save stayed disabled for input "${input.controller?.text}".');
  await tester.ensureVisible(save);
  await tester.tap(save);
  await tester.pumpAndSettle();
}

void roomLifecycleTests({bool native = false}) {
  testWidgets('draft deletion requires confirmation and preserves funded or configured rooms',
      (tester) async {
    final persistence = _DeletingPersistence();
    final store = TradingRoomDraftStore(repository: persistence);
    final mode = TradingWorkspaceMode();
    addTearDown(store.dispose);
    addTearDown(mode.dispose);
    await store.load();
    await tester.pumpWidget(MaterialApp(home: Scaffold(
      body: MintTickTradingRoomsPage(
        store: store, mode: mode, onCreate: () {}, onOpen: (_) {}),
    )));
    await tester.pumpAndSettle();
    final draft = find.byKey(const ValueKey('room-delete-draft'));
    expect(find.byKey(const ValueKey('room-delete-funded')), findsNothing);
    await tester.ensureVisible(draft);
    await tester.tap(draft);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();
    expect(persistence.deletes, 0);

    await tester.tap(draft);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Delete draft'));
    await tester.pumpAndSettle();
    expect(find.text('This room has saved configuration or retained records.'), findsOneWidget);
    expect(store.drafts.map((room) => room.id), ['draft', 'funded']);

    persistence.configured = false;
    await tester.tap(draft);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Delete draft'));
    await tester.pumpAndSettle();
    expect(draft, findsNothing);
    expect(store.drafts.single.id, 'funded');
  });

  testWidgets('room list rename keeps a funded Paper room and stable ID',
      (tester) async {
    if (!native) {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
    }
    final persistence = _RenamingPersistence();
    final store = TradingRoomDraftStore(repository: persistence);
    final mode = TradingWorkspaceMode();
    addTearDown(store.dispose);
    addTearDown(mode.dispose);
    await store.load();

    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: Scaffold(body: MintTickTradingRoomsPage(
        store: store, mode: mode, onCreate: () {}, onOpen: (_) {})),
    ));
    await tester.pumpAndSettle();
    expect(find.text('Old Swing'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('room-rename-p1')));
    await tester.pumpAndSettle();
    expect(find.text('Rename room'), findsOneWidget);
    expect(find.text('Old Swing'), findsWidgets);

    await tester.enterText(find.byKey(const ValueKey('room-rename-input')),
        '  Swing   Alpha   ');
    await tester.pumpAndSettle();
    await _submitName(tester);

    expect(persistence.writes, 1);
    expect(find.text('Swing Alpha'), findsOneWidget);
    expect(store.drafts.single.id, 'p1');
    expect(store.drafts.single.status, 'PAPER_FUNDED');
    expect(store.drafts.single.paperBudget, 10000);
    expect(tester.takeException(), isNull);
  });

  testWidgets('rename conflict keeps existing title and allows retry',
      (tester) async {
    if (!native) {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
    }
    final persistence = _RenamingPersistence()..conflict = true;
    final store = TradingRoomDraftStore(repository: persistence);
    final mode = TradingWorkspaceMode();
    addTearDown(store.dispose);
    addTearDown(mode.dispose);
    await store.load();
    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: Scaffold(body: MintTickTradingRoomsPage(
        store: store, mode: mode, onCreate: () {}, onOpen: (_) {})),
    ));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('room-rename-p1')));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const ValueKey('room-rename-input')),
      'Duplicate');
    await tester.pumpAndSettle();
    await _submitName(tester);
    expect(find.textContaining('already uses this name'), findsOneWidget);
    expect(store.drafts.single.name, 'Old Swing');

    persistence.conflict = false;
    final renameInput = find.byKey(const ValueKey('room-rename-input'));
    // The failed save dismissed the native keyboard. Bring the field into
    // view and refocus it before entering a retry, as on a real device.
    await tester.ensureVisible(renameInput);
    await tester.tap(renameInput);
    await tester.pumpAndSettle();
    await tester.enterText(renameInput, 'Unique Swing');
    await tester.pumpAndSettle();
    expect(tester.widget<TextField>(renameInput).controller!.text, 'Unique Swing');
    await _submitName(tester);
    expect(store.drafts.single.name, 'Unique Swing');
    expect(persistence.writes, 2);
    expect(tester.takeException(), isNull);
  });

  testWidgets('LIVE room can be renamed from header without changing room ID',
      (tester) async {
    if (!native) {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
    }
    const id = 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee';
    var renameCount = 0;
    final api = AuthenticatedApiClient(
      session: OperatorSession()..setOperatorKey('test-operator'),
      baseUri: Uri.parse('http://mock.invalid'),
      client: MockClient((request) async {
        if (request.method == 'PUT' &&
            request.url.path == '/api/customer/trading-rooms/$id/name') {
          renameCount++;
          final body = jsonDecode(request.body) as Map<String, dynamic>;
          return http.Response(jsonEncode({
            'id': id,
            'name': body['name'],
            'focus': 'SWING',
            'plannedBudgetInr': 20000,
            'riskPreference': 'BALANCED',
            'mode': 'LIVE',
            'status': 'DRAFT',
          }), 200);
        }
        return http.Response('{"code":"UNEXPECTED"}', 404);
      }),
    );
    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: MintTickRoomDetailPage(
        room: const TradingRoomDraft(
          id: id, name: 'Live Old', focus: 'Swing', paperBudget: 20000,
          riskPreference: 'Balanced', mode: 'LIVE'),
        repository: HttpCustomerRoomRepository(api),
        onRoomChanged: () async {},
      ),
    ));
    await tester.pumpAndSettle();
    expect(find.text('Live Old'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('room-action-menu')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Rename room'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const ValueKey('room-rename-input')),
      'Live New');
    await tester.pumpAndSettle();
    await _submitName(tester);
    expect(renameCount, 1);
    expect(find.text('Live New'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
