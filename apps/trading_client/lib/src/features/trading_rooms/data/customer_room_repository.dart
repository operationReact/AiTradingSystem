import 'package:flutter/foundation.dart';
import '../../../data/authenticated_api_client.dart';
import '../domain/trading_room_draft.dart';

/// Authenticated, customer-owned Trading Room plans.
/// No order-placement, broker authorization, or account balances are implied.
class HttpCustomerRoomRepository implements RoomDraftPersistence, RoomDraftRenaming, RoomDraftDeletion {
  HttpCustomerRoomRepository(this.api);
  final AuthenticatedApiClient api;

  static const _path = '/api/customer/trading-rooms';

  @override
  Future<List<TradingRoomDraft>> list() async {
    final json = await api.getJson(_path);
    if (json is! List) throw const FormatException('Invalid room list');
    return json.map(_decode).toList(growable: false);
  }

  @override
  Future<TradingRoomDraft> create(TradingRoomDraft draft) async {
    final data = await api.postJson(_path, body: {
      'name': draft.name,
      'focus': _focusToWire(draft.focus),
      // Paper rooms have no budget; only a LIVE plan sends its capital limit.
      'plannedBudgetInr': draft.mode == 'LIVE' ? draft.paperBudget : null,
      'riskPreference': draft.riskPreference.toUpperCase(),
      'mode': draft.mode,
      'marketScope': draft.marketScope,
    });
    final saved = _decode(data);
    if (saved.marketScope != draft.marketScope ||
        saved.focus != draft.focus ||
        saved.riskPreference != draft.riskPreference ||
        saved.mode != draft.mode ||
        (draft.mode == 'LIVE' && saved.paperBudget != draft.paperBudget)) {
      throw const FormatException('Server did not persist selected room configuration');
    }
    return saved;
  }

  @override
  Future<TradingRoomDraft> rename(String roomId, String name) async {
    if (!RegExp(r'^[0-9a-fA-F-]{36}$').hasMatch(roomId)) {
      throw const FormatException('Invalid room identifier');
    }
    final normalized = name.trim().replaceAll(RegExp(r'\s+'), ' ');
    if (normalized.isEmpty || normalized.length > 80 ||
        normalized.runes.any((point) => point < 32 || point == 127)) {
      throw const FormatException('Room name must be 1–80 printable characters');
    }
    final stored = _decode(await api.putJson(
      '$_path/$roomId/name',
      body: {'name': normalized},
    ));
    if (stored.id != roomId || stored.name != normalized) {
      throw const FormatException('Unverified room rename result');
    }
    return stored;
  }

  @override
  Future<void> deleteDraft(String roomId) async {
    _validateRoomId(roomId);
    await api.deleteJson('$_path/$roomId');
  }

  Future<CustomerRoomThesis> thesis(String roomId) async {
    _validateRoomId(roomId);
    final value = CustomerRoomThesis.decode(
      await api.getJson('$_path/$roomId/thesis'), expectedRoomId: roomId);
    return value;
  }

  /// Saves owner-authored planning text with optimistic concurrency. A 409 is
  /// surfaced to the editor so a stale draft can never overwrite newer notes.
  Future<CustomerRoomThesis> saveThesis({
    required String roomId,
    required String content,
    required int expectedRevision,
  }) async {
    _validateRoomId(roomId);
    final normalized = content.replaceAll('\r\n', '\n').replaceAll('\r', '\n');
    if (normalized.length > CustomerRoomThesis.maxContentLength ||
        normalized.runes.any((point) =>
            (point < 32 && point != 9 && point != 10) || point == 127) ||
        expectedRevision < 0) {
      throw const FormatException('Invalid room thesis content or revision');
    }
    final value = CustomerRoomThesis.decode(await api.putJson(
      '$_path/$roomId/thesis',
      body: {'content': normalized, 'expectedRevision': expectedRevision},
    ), expectedRoomId: roomId);
    if (value.content != normalized || value.revision != expectedRevision + 1 ||
        value.updatedAt == null) {
      throw const FormatException('Unverified room thesis save response');
    }
    return value;
  }

  static void _validateRoomId(String roomId) {
    if (!RegExp(r'^[0-9a-fA-F-]{36}$').hasMatch(roomId)) {
      throw const FormatException('Invalid room identifier');
    }
  }

  Future<List<CustomerRoomSession>> sessions(String roomId) async {
    _validateRoomId(roomId);
    final raw = await api.getJson('$_path/$roomId/sessions');
    if (raw is! List) throw const FormatException('Invalid room sessions');
    return raw.map(CustomerRoomSession.decode).toList(growable: false);
  }

  /// Read-only aggregate for compact tiles. Never treats planned LIVE capital
  /// as available brokerage cash. Server scopes every metric by customer.
  Future<List<CustomerRoomMetric>> dashboard() async {
    final raw = await api.getJson('$_path/dashboard');
    if (raw is! List) throw const FormatException('Invalid room dashboard');
    return raw.map(CustomerRoomMetric.decode).toList(growable: false);
  }

  /// Only PAPER rooms can initialize virtual funding; LIVE is never touched.
  Future<CustomerPaperWallet> activatePaper(String roomId) async =>
      CustomerPaperWallet.decode(await api.postJson(
        '$_path/$roomId/paper/activate',
      ));

  Future<CustomerPaperWallet> paperAccount(String roomId) async =>
      CustomerPaperWallet.decode(await api.getJson(
        '$_path/$roomId/paper/account',
      ));

  Future<List<CustomerPaperCashEvent>> paperLedger(String roomId) async {
    final response = await api.getJson('$_path/$roomId/paper/ledger');
    if (response is! List) throw const FormatException('Invalid Paper ledger');
    return response.map(CustomerPaperCashEvent.decode).toList(growable: false);
  }

  static String _focusToWire(String focus) => switch (focus) {
    'Intraday' => 'INTRADAY',
    'Swing' => 'SWING',
    'Long-term' => 'LONG_TERM',
    'Help me choose' => 'HELP_ME_CHOOSE',
    _ => throw const FormatException('Unknown room focus'),
  };

  static TradingRoomDraft _decode(Object? data) {
    if (data is! Map<String, dynamic>) throw const FormatException('Invalid room');
    final id = data['id'];
    final name = data['name'];
    final mode = data['mode'];
    final focus = data['focus'];
    final budget = data['plannedBudgetInr'];
    final risk = data['riskPreference'];
    final status = data['status'];
    // Legacy responses/fixtures are equity-only. F&O or ALL is trusted only
    // after the authenticated server returns the persisted scope.
    final scope = data['marketScope'] ?? 'EQUITY';
    if (id is! String || id.isEmpty || name is! String || name.isEmpty ||
        !(mode == 'PAPER' || mode == 'LIVE') ||
        !(scope == 'EQUITY' || scope == 'FNO' || scope == 'ALL') ||
        budget is! int || budget < 1000 ||
        risk is! String ||
        !(status == 'DRAFT' ||
          (mode == 'PAPER' && status == 'PAPER_FUNDED'))) {
      throw const FormatException('Unrecognized room data');
    }
    return TradingRoomDraft(
      id: id, name: name,
      focus: switch (focus) {
        'INTRADAY' => 'Intraday',
        'SWING' => 'Swing',
        'LONG_TERM' => 'Long-term',
        'HELP_ME_CHOOSE' => 'Help me choose',
        _ => throw const FormatException('Unrecognized room focus'),
      },
      paperBudget: budget,
      riskPreference: switch (risk) {
        'CAUTIOUS' => 'Cautious',
        'BALANCED' => 'Balanced',
        'AGGRESSIVE' => 'Aggressive',
        _ => throw const FormatException('Unrecognized risk preference'),
      },
      mode: mode,
      marketScope: scope as String,
      status: status as String,
      mindEngine: data['mindEngine'] as String?,
      archivedAt: data['archivedAt'] == null ? null : DateTime.parse(data['archivedAt'] as String),
    );
  }
}

@immutable
class CustomerRoomThesis {
  const CustomerRoomThesis({
    required this.roomId,
    required this.content,
    required this.revision,
    required this.updatedAt,
  });

  static const maxContentLength = 5000;
  final String roomId;
  final String content;
  final int revision;
  final DateTime? updatedAt;

  factory CustomerRoomThesis.decode(Object? raw, {required String expectedRoomId}) {
    if (raw is! Map<String, dynamic>) {
      throw const FormatException('Invalid room thesis');
    }
    final roomId = raw['roomId'];
    final content = raw['content'];
    final revision = raw['revision'];
    final updatedRaw = raw['updatedAt'];
    final updatedAt = updatedRaw == null
        ? null : DateTime.tryParse(updatedRaw is String ? updatedRaw : '');
    if (roomId != expectedRoomId || content is! String ||
        content.length > maxContentLength || revision is! int || revision < 0 ||
        (updatedRaw != null && updatedAt == null) ||
        (revision == 0 && (content.isNotEmpty || updatedAt != null)) ||
        (revision > 0 && updatedAt == null)) {
      throw const FormatException('Unverified room thesis response');
    }
    return CustomerRoomThesis(
      roomId: roomId as String,
      content: content,
      revision: revision,
      updatedAt: updatedAt,
    );
  }
}

class CustomerPaperWallet {
  const CustomerPaperWallet({
    required this.roomId,
    required this.roomStatus,
    required this.initialCashPaise,
    required this.availableCashPaise,
    required this.reservedCashPaise,
    required this.realizedPnlPaise,
    required this.halted,
    required this.executionEnabled,
    required this.updatedAt,
    this.optionDebtPaise=0,
  });

  final String roomId;
  final String roomStatus;
  final int initialCashPaise;
  final int availableCashPaise;
  final int reservedCashPaise;
  final int realizedPnlPaise;
  final int optionDebtPaise;
  final bool halted;
  final bool executionEnabled;
  final DateTime updatedAt;

  static CustomerPaperWallet decode(Object? raw) {
    if (raw is! Map<String, dynamic> ||
        raw['roomId'] is! String ||
        raw['mode'] != 'PAPER' ||
        raw['roomStatus'] != 'PAPER_FUNDED' ||
        raw['initialCashPaise'] is! int ||
        raw['availableCashPaise'] is! int ||
        raw['reservedCashPaise'] is! int ||
        raw['realizedPnlPaise'] is! int ||
        raw['halted'] is! bool ||
        raw['executionEnabled'] is! bool ||
        raw['updatedAt'] is! String ||
        (raw['optionDebtPaise']!=null && raw['optionDebtPaise'] is! int)) {
      throw const FormatException('Unrecognized Paper account');
    }
    final updated = DateTime.tryParse(raw['updatedAt'] as String);
    if (updated == null ||
        (raw['availableCashPaise'] as int) < 0 ||
        (raw['initialCashPaise'] as int) < 100000 ||
        (raw['optionDebtPaise'] as int? ?? 0)<0 ||
        ((raw['optionDebtPaise'] as int? ?? 0)>0 && (raw['halted']!=true || raw['executionEnabled']!=false))) {
      throw const FormatException('Invalid Paper account values');
    }
    return CustomerPaperWallet(
      roomId: raw['roomId'] as String,
      roomStatus: raw['roomStatus'] as String,
      initialCashPaise: raw['initialCashPaise'] as int,
      availableCashPaise: raw['availableCashPaise'] as int,
      reservedCashPaise: raw['reservedCashPaise'] as int,
      realizedPnlPaise: raw['realizedPnlPaise'] as int,
      halted: raw['halted'] as bool,
      executionEnabled: raw['executionEnabled'] as bool,
      updatedAt: updated,
      optionDebtPaise:raw['optionDebtPaise'] as int? ?? 0,
    );
  }
}

class CustomerPaperCashEvent {
  const CustomerPaperCashEvent({
    required this.id,
    required this.eventKind,
    required this.cashDeltaPaise,
    required this.cashAfterPaise,
    required this.createdAt,
  });
  final String id;
  final String eventKind;
  final int cashDeltaPaise;
  final int cashAfterPaise;
  final DateTime createdAt;

  static CustomerPaperCashEvent decode(Object? raw) {
    if (raw is! Map<String, dynamic> ||
        raw['id'] is! String ||
        raw['eventKind'] != 'INITIAL_PAPER_ALLOCATION' ||
        raw['cashDeltaPaise'] is! int ||
        raw['cashAfterPaise'] is! int ||
        raw['createdAt'] is! String) {
      throw const FormatException('Unrecognized Paper cash event');
    }
    final time = DateTime.tryParse(raw['createdAt'] as String);
    if (time == null) throw const FormatException('Invalid cash event time');
    return CustomerPaperCashEvent(
      id: raw['id'] as String,
      eventKind: raw['eventKind'] as String,
      cashDeltaPaise: raw['cashDeltaPaise'] as int,
      cashAfterPaise: raw['cashAfterPaise'] as int,
      createdAt: time,
    );
  }
}

@immutable
class CustomerRoomMetric {
  const CustomerRoomMetric({
    required this.roomId, required this.mode, required this.status,
    required this.plannedBudgetInr, this.availableCashPaise,
    this.paperHalted, required this.positionCount,
    required this.paperFillCount, required this.blockedIntentCount,
    this.fnoAutomationEnabled, this.fnoLastStatus, this.fnoLastReason, this.fnoLastRunAt,
  });
  final String roomId, mode, status;
  final int plannedBudgetInr;
  final int? availableCashPaise;
  final bool? paperHalted;
  final int positionCount, paperFillCount, blockedIntentCount;
  final bool? fnoAutomationEnabled;
  final String? fnoLastStatus,fnoLastReason;
  final DateTime? fnoLastRunAt;

  static CustomerRoomMetric decode(Object? raw) {
    if (raw is! Map<String, dynamic> ||
        raw['roomId'] is! String || raw['status'] is! String ||
        !(raw['mode'] == 'PAPER' || raw['mode'] == 'LIVE') ||
        raw['plannedBudgetInr'] is! int ||
        raw['positionCount'] is! int || raw['paperFillCount'] is! int ||
        raw['blockedIntentCount'] is! int ||
        (raw['availableCashPaise'] != null && raw['availableCashPaise'] is! int) ||
        (raw['paperHalted'] != null && raw['paperHalted'] is! bool) ||
        (raw['fnoAutomationEnabled'] != null && raw['fnoAutomationEnabled'] is! bool) ||
        (raw['fnoLastStatus'] != null && raw['fnoLastStatus'] is! String) ||
        (raw['fnoLastReason'] != null && raw['fnoLastReason'] is! String) ||
        (raw['fnoLastRunAt'] != null && (raw['fnoLastRunAt'] is! String || DateTime.tryParse('${raw['fnoLastRunAt']}')==null))) {
      throw const FormatException('Invalid room metrics');
    }
    if (raw['mode'] == 'LIVE' &&
        (raw['availableCashPaise'] != null || raw['paperHalted'] != null ||
        raw['positionCount'] != 0 || raw['paperFillCount'] != 0 || raw['fnoAutomationEnabled'] != null ||
          raw['fnoLastStatus'] != null || raw['fnoLastReason'] != null || raw['fnoLastRunAt'] != null)) {
      throw const FormatException('LIVE/PAPER metric isolation breached');
    }
    return CustomerRoomMetric(
      roomId: raw['roomId'] as String, mode: raw['mode'] as String,
      status: raw['status'] as String,
      plannedBudgetInr: raw['plannedBudgetInr'] as int,
      availableCashPaise: raw['availableCashPaise'] as int?,
      paperHalted: raw['paperHalted'] as bool?,
      positionCount: raw['positionCount'] as int,
      paperFillCount: raw['paperFillCount'] as int,
      blockedIntentCount: raw['blockedIntentCount'] as int,
      fnoAutomationEnabled:raw['fnoAutomationEnabled'] as bool?, fnoLastStatus:raw['fnoLastStatus'] as String?,
      fnoLastReason:raw['fnoLastReason'] as String?,
      fnoLastRunAt:raw['fnoLastRunAt']==null?null:DateTime.parse(raw['fnoLastRunAt'] as String),
    );
  }
}

@immutable
class CustomerRoomSession {
  const CustomerRoomSession(this.date,this.attempts,this.entries,this.exits,this.investedPaise,this.realizedPnlPaise);
  final String date;
  final int attempts,entries,exits,investedPaise,realizedPnlPaise;
  factory CustomerRoomSession.decode(Object? raw) {
    if (raw is! Map<String,dynamic> || raw['date'] is! String ||
        DateTime.tryParse(raw['date'] as String)==null ||
        ['attempts','entries','exits','investedPaise','realizedPnlPaise'].any((k)=>raw[k] is! int)) {
      throw const FormatException('Invalid trading session');
    }
    return CustomerRoomSession(raw['date'] as String,raw['attempts'] as int,raw['entries'] as int,
      raw['exits'] as int,raw['investedPaise'] as int,raw['realizedPnlPaise'] as int);
  }
}
