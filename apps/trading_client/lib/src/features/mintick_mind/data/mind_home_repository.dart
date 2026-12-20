import '../../../data/authenticated_api_client.dart';
import '../presentation/mind_ideas.dart';

/// Owner's PAPER home summary (contract `mind.home.v1`). Read-only; never touches LIVE.
class MindHome {
  const MindHome({required this.generatedAt, required this.marketOpen, required this.nextOpenAt,
    required this.paperAutomated, required this.entriesHalted, required this.record,
    required this.feed, required this.rooms});
  final DateTime generatedAt;
  final bool marketOpen, paperAutomated, entriesHalted;
  final DateTime? nextOpenAt;
  final MindHomeRecord record;
  final List<MindHomeEvent> feed;
  final List<MindHomeRoom> rooms;

  factory MindHome.parse(Object? raw) {
    if (raw is! Map || raw['contractVersion'] != 'mind.home.v1' || raw['liveMoney'] != false) {
      throw const FormatException('Invalid Mind home summary');
    }
    final generated = DateTime.tryParse('${raw['generatedAt']}');
    final rec = raw['record'];
    if (generated == null || rec is! Map) throw const FormatException('Invalid Mind home summary');
    final market = raw['market'] is Map ? raw['market'] as Map : const {};
    final auto = raw['automation'] is Map ? raw['automation'] as Map : const {};
    return MindHome(
      generatedAt: generated,
      marketOpen: market['cashSessionOpen'] == true,
      nextOpenAt: DateTime.tryParse('${market['nextOpenAt']}'),
      paperAutomated: auto['paperAutomated'] == true,
      entriesHalted: auto['newEntriesHalted'] == true,
      record: MindHomeRecord.parse(rec),
      feed: [for (final e in (raw['feed'] is List ? raw['feed'] as List : const [])) MindHomeEvent.tryParse(e)]
          .whereType<MindHomeEvent>().toList(),
      rooms: [for (final r in (raw['rooms'] is List ? raw['rooms'] as List : const [])) MindHomeRoom.tryParse(r)]
          .whereType<MindHomeRoom>().toList(),
    );
  }
}

int? _int(Object? v) => v is num ? v.toInt() : null;
double? _dbl(Object? v) => v is num ? v.toDouble() : null;
String? _str(Object? v) => v is String && v.isNotEmpty ? v : null;

class MindHomeRecord {
  const MindHomeRecord({required this.realizedPaise, required this.openCostPaise, this.openValuePaise,
    this.openPnlPaise, this.totalPnlPaise, this.valueAsOf, required this.openPositions,
    required this.unpricedPositions, required this.closedTrades, required this.wins, this.winRate,
    this.bestPercent, this.worstPercent, this.peakCapitalPaise, this.returnPercent,
    this.lastSessionDate, this.lastSessionPaise, this.lastSessionTrades = 0, this.curve = const [],
    this.averageR, this.rMeasuredTrades = 0});
  final int realizedPaise, openCostPaise, openPositions, unpricedPositions, closedTrades, wins, lastSessionTrades, rMeasuredTrades;
  final int? openValuePaise, openPnlPaise, totalPnlPaise, peakCapitalPaise, lastSessionPaise;
  final double? winRate, bestPercent, worstPercent, returnPercent, averageR;
  final DateTime? valueAsOf, lastSessionDate;
  final List<int> curve;

  factory MindHomeRecord.parse(Map r) {
    final last = r['lastSession'] is Map ? r['lastSession'] as Map : null;
    return MindHomeRecord(
      realizedPaise: _int(r['realizedPnlPaise']) ?? 0,
      openCostPaise: _int(r['openCostPaise']) ?? 0,
      openValuePaise: _int(r['openValuePaise']),
      openPnlPaise: _int(r['openPnlPaise']),
      totalPnlPaise: _int(r['totalPnlPaise']),
      valueAsOf: DateTime.tryParse('${r['valueAsOf']}'),
      openPositions: _int(r['openPositions']) ?? 0,
      unpricedPositions: _int(r['unpricedPositions']) ?? 0,
      closedTrades: _int(r['closedTrades']) ?? 0,
      wins: _int(r['wins']) ?? 0,
      winRate: _dbl(r['winRatePercent']),
      bestPercent: _dbl(r['bestTradePercent']),
      worstPercent: _dbl(r['worstTradePercent']),
      peakCapitalPaise: _int(r['peakCapitalPaise']),
      returnPercent: _dbl(r['returnOnPeakPercent']),
      lastSessionDate: last == null ? null : DateTime.tryParse('${last['date']}'),
      lastSessionPaise: last == null ? null : _int(last['realizedPnlPaise']),
      lastSessionTrades: last == null ? 0 : _int(last['closedTrades']) ?? 0,
      curve: [for (final v in (r['realizedCurvePaise'] is List ? r['realizedCurvePaise'] as List : const [])) if (v is num) v.toInt()],
      averageR: _dbl(r['averageR']),
      rMeasuredTrades: _int(r['rMeasuredTrades']) ?? 0,
    );
  }
}

/// One thing Mind did. Every reason field is what was recorded at the time, or null.
class MindHomeEvent {
  const MindHomeEvent({required this.id, required this.at, required this.kind, required this.symbol,
    this.roomId, this.roomName, this.quantity, this.price, this.amountPaise, this.pnlPaise, this.pnlPercent,
    this.strategyId, this.strategyName, this.strategyExplanation, this.interval, this.signalAt,
    this.signalPrice, this.stopPrice, this.targetPrice, this.exitReason, this.heldMinutes, this.entryPrice,
    this.trendlyneEffect, this.trendlyneReasons, this.regime, this.selectionScore, this.exitProfile,
    this.note, this.mindSignalRecorded = false, this.plannedRiskPaise, this.rMultiple,
    this.evidence = const {}});
  final String id, kind, symbol;
  final DateTime at;
  final String? roomId, roomName, strategyId, strategyName, strategyExplanation, interval, exitReason,
      trendlyneEffect, trendlyneReasons, regime, exitProfile, note;
  final int? quantity, amountPaise, pnlPaise, heldMinutes, selectionScore, plannedRiskPaise;
  final double? price, pnlPercent, signalPrice, stopPrice, targetPrice, entryPrice, rMultiple;
  final DateTime? signalAt;
  final bool mindSignalRecorded;
  /// Recorded evidence: signalReasons (list), signal / entry / exit (maps). Empty when none was recorded.
  final Map<String, Object?> evidence;

  bool get isBuy => kind == 'BUY';
  bool get isSell => kind == 'SELL';
  bool get isBasketOpen => kind == 'BASKET_OPEN';
  bool get isBasketClose => kind == 'BASKET_CLOSE';
  bool get isSkip => kind == 'SKIP';
  Map<String, Object?> section(String key) {
    final v = evidence[key];
    return v is Map ? v.map((k, value) => MapEntry('$k', value)) : const {};
  }
  List<String> get signalReasons {
    final v = evidence['signalReasons'];
    return v is List ? [for (final r in v) if (r is String && r.isNotEmpty) r] : const [];
  }
  String get displaySymbol => symbol.split('|').last.replaceFirst(RegExp(r'-(EQ|BE|SM|ST)$'), '');

  static MindHomeEvent? tryParse(Object? raw) {
    if (raw is! Map) return null;
    final at = DateTime.tryParse('${raw['at']}');
    final kind = raw['kind'], id = raw['id'];
    if (at == null || kind is! String || id is! String) return null;
    if (!const {'BUY', 'SELL', 'BASKET_OPEN', 'BASKET_CLOSE', 'SKIP'}.contains(kind)) return null;
    return MindHomeEvent(
      id: id, at: at, kind: kind, symbol: _str(raw['symbol']) ?? '—',
      roomId: _str(raw['roomId']), roomName: _str(raw['roomName']),
      quantity: _int(raw['quantity']), price: _dbl(raw['price']), amountPaise: _int(raw['amountPaise']),
      pnlPaise: _int(raw['pnlPaise']), pnlPercent: _dbl(raw['pnlPercent']),
      strategyId: _str(raw['strategyId']), strategyName: _str(raw['strategyName']),
      strategyExplanation: _str(raw['strategyExplanation']), interval: _str(raw['interval']),
      signalAt: DateTime.tryParse('${raw['signalAt']}'), signalPrice: _dbl(raw['signalPrice']),
      stopPrice: _dbl(raw['stopPrice']), targetPrice: _dbl(raw['targetPrice']),
      exitReason: _str(raw['exitReason']), heldMinutes: _int(raw['heldMinutes']),
      entryPrice: _dbl(raw['entryPrice']), trendlyneEffect: _str(raw['trendlyneEffect']),
      trendlyneReasons: _str(raw['trendlyneReasons']), regime: _str(raw['regime']),
      selectionScore: _int(raw['selectionScore']), exitProfile: _str(raw['exitProfile']),
      note: _str(raw['note']), mindSignalRecorded: raw['mindSignalRecorded'] == true,
      plannedRiskPaise: _int(raw['plannedRiskPaise']), rMultiple: _dbl(raw['rMultiple']),
      evidence: raw['evidence'] is Map ? (raw['evidence'] as Map).map((k, v) => MapEntry('$k', v)) : const {},
    );
  }
}

class MindHomeRoom {
  const MindHomeRoom({required this.id, required this.name, this.focus, this.engine,
    required this.openPositions, required this.openCostPaise, required this.realizedPaise,
    required this.closedTrades, this.lastActivityAt, this.averageR, this.wins = 0});
  final String id, name;
  final String? focus, engine;
  final int openPositions, openCostPaise, realizedPaise, closedTrades, wins;
  final DateTime? lastActivityAt;
  final double? averageR;

  static MindHomeRoom? tryParse(Object? raw) {
    if (raw is! Map || raw['id'] is! String || raw['name'] is! String) return null;
    return MindHomeRoom(id: raw['id'] as String, name: raw['name'] as String,
      focus: _str(raw['focus']), engine: _str(raw['engine']),
      openPositions: _int(raw['openPositions']) ?? 0, openCostPaise: _int(raw['openCostPaise']) ?? 0,
      realizedPaise: _int(raw['realizedPnlPaise']) ?? 0, closedTrades: _int(raw['closedTrades']) ?? 0,
      lastActivityAt: DateTime.tryParse('${raw['lastActivityAt']}'),
      averageR: _dbl(raw['averageR']), wins: _int(raw['wins']) ?? 0);
  }
}

class MindMultibaggerCoverage {
  const MindMultibaggerCoverage(this.checked, this.universe, this.supports);
  final int checked, universe, supports;
}

abstract interface class MindHomeRepository {
  Future<MindHome> load();
  Future<MindIdeasSnapshot> ideas();
  Future<MindMultibaggerCoverage> multibagger();
}

class HttpMindHomeRepository implements MindHomeRepository {
  HttpMindHomeRepository(this.api);
  final AuthenticatedApiClient api;

  @override
  Future<MindHome> load() async => MindHome.parse(await api.getJson('/api/customer/mind/v1/home'));

  @override
  Future<MindIdeasSnapshot> ideas() async =>
      MindIdeasSnapshot.parse(await api.getJson('/api/customer/mind/v1/analysis/ideas?engine=ALL&limit=3'));

  @override
  Future<MindMultibaggerCoverage> multibagger() async {
    final raw = await api.getJson('/api/customer/mind/v1/trendlyne/multibagger');
    if (raw is! Map) throw const FormatException('Invalid multibagger view');
    final u = raw['universe'] is Map ? raw['universe'] as Map : const {};
    final rows = raw['rows'] is List ? raw['rows'] as List : const [];
    final supports = rows.whereType<Map>().where((r) => r['verdict'] is Map && (r['verdict'] as Map)['effect'] == 'SUPPORTS').length;
    return MindMultibaggerCoverage(_int(u['withFundamentals']) ?? 0, _int(u['universe']) ?? 0, supports);
  }
}
