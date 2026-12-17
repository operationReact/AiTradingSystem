import '../../../data/authenticated_api_client.dart';

/// Virtual PAPER portfolio across funded rooms (contract `mind.paper-portfolio.v1`).
class MindPaperPosition {
  const MindPaperPosition({required this.roomId, required this.instrumentId, required this.tradingSymbol,
      required this.quantity, required this.costBasisPaise, required this.markState,
      this.markPrice, this.markAt, this.marketValuePaise, this.unrealizedPnlPaise});
  final String roomId;
  final int instrumentId;
  final String tradingSymbol;
  final int quantity;
  final int costBasisPaise;
  final String markState; // FRESH | STALE | MISSING
  final num? markPrice;
  final DateTime? markAt;
  final int? marketValuePaise;
  final int? unrealizedPnlPaise;
}

class MindPaperOptionPosition {
  const MindPaperOptionPosition({required this.roomId, required this.instrumentKey,
    required this.optionType, required this.expiry, required this.quantity,
    required this.costBasisPaise, required this.markState, this.indicativeUnrealizedPnlPaise});
  final String roomId, instrumentKey, optionType, expiry, markState;
  final int quantity, costBasisPaise;
  final int? indicativeUnrealizedPnlPaise;
}

class MindPaperRoomSummary {
  const MindPaperRoomSummary({required this.roomId, required this.name, required this.initialCashPaise,
      required this.availableCashPaise, required this.realizedPnlPaise, required this.paused,
      required this.openPositions});
  final String roomId;
  final String name;
  final int initialCashPaise;
  final int availableCashPaise;
  final int realizedPnlPaise;
  final bool paused;
  final int openPositions;
}

class MindPaperPortfolio {
  const MindPaperPortfolio({required this.generatedAt, required this.fundedRooms,
      required this.initialCashPaise, required this.availableCashPaise, required this.realizedPnlPaise,
      required this.costBasisPaise, required this.staleOrMissingMarks, required this.rooms,
      required this.positions, required this.policy, this.marketValuePaise, this.unrealizedPnlPaise,
      this.grossExposurePercent, this.optionPositions = const [], this.optionsCoverageReported = false,
       this.inventoryComplete = true, this.reservedCashPaise = 0});
  final DateTime generatedAt;
  final int fundedRooms;
  final int initialCashPaise;
  final int availableCashPaise;
  final int realizedPnlPaise;
  final int costBasisPaise;
  final int? marketValuePaise;
  final int? unrealizedPnlPaise;
  final double? grossExposurePercent;
  final int staleOrMissingMarks;
  final List<MindPaperRoomSummary> rooms;
  final List<MindPaperPosition> positions;
  final List<MindPaperOptionPosition> optionPositions;
  final bool optionsCoverageReported, inventoryComplete;
  final int reservedCashPaise;
  int get positionCount => positions.length + optionPositions.length;
  int roomPositionCount(MindPaperRoomSummary room) => room.openPositions +
      optionPositions.where((position) => position.roomId == room.roomId).length;
  /// Ordered label -> enforced value.
  final List<(String, String)> policy;

  /// Virtual equity only when every position has a mark.
  int? get equityPaise => marketValuePaise == null ? null : availableCashPaise + reservedCashPaise + marketValuePaise!;

  factory MindPaperPortfolio.fromJson(Object? raw) {
    if (raw is! Map<String, dynamic> || raw['contractVersion'] != 'mind.paper-portfolio.v1' ||
        raw['liveMoney'] != false) {
      throw const FormatException('Portfolio must be the explicit virtual PAPER contract');
    }
    int req(Object? v) => v is int ? v : throw const FormatException('Invalid portfolio amount');
    final at = DateTime.tryParse('${raw['generatedAt']}');
    final policy = raw['riskPolicy'];
    if (at == null || policy is! Map<String, dynamic>) throw const FormatException('Invalid portfolio');
    const labels = {
      'perTradeRiskBudget': 'Per-trade risk budget',
      'maxSingleOrderExposure': 'Max single-order exposure',
      'maxQuoteAge': 'Quote freshness',
      'maxSignalQuoteDivergence': 'Signal vs quote divergence',
      'sessionGate': 'Session gate',
      'sizing': 'Position sizing',
      'exits': 'Exits',
      'liveTrading': 'LIVE trading',
    };
    final combinedRaw = raw['combinedPaper'];
    if (combinedRaw != null && combinedRaw is! Map<String,dynamic>) {
      throw const FormatException('Invalid combined PAPER inventory');
    }
    final combined = combinedRaw as Map<String,dynamic>?;
    if (combined != null && (combined['inventoryComplete'] is! bool || combined['optionPositions'] is! List)) {
      throw const FormatException('Combined PAPER inventory missing coverage');
    }
    final source = combined ?? raw;
    final optionPositions = <MindPaperOptionPosition>[];
    for (final p in (combined?['optionPositions'] as List? ?? const [])) {
      if (p is! Map<String,dynamic> || p['roomId'] is! String || p['instrumentKey'] is! String ||
          !const {'CE','PE'}.contains(p['optionType']) || p['expiry'] is! String ||
          !const {'FRESH','MISSING'}.contains(p['markState']) ||
          (p['markState'] == 'FRESH' && p['indicativeUnrealizedPnlPaise'] is! int) ||
          (p['markState'] == 'MISSING' && p['indicativeUnrealizedPnlPaise'] != null)) {
        throw const FormatException('Invalid PAPER option position');
      }
      optionPositions.add(MindPaperOptionPosition(roomId:p['roomId'] as String,
        instrumentKey:p['instrumentKey'] as String, optionType:p['optionType'] as String,
        expiry:p['expiry'] as String, quantity:req(p['quantity']), costBasisPaise:req(p['costBasisPaise']),
        markState:p['markState'] as String, indicativeUnrealizedPnlPaise:p['indicativeUnrealizedPnlPaise'] as int?));
    }
    final complete = combined?['inventoryComplete'] != false;
    if (combined != null) {
      final count = (raw['positions'] as List? ?? const []).length + optionPositions.length;
      if (req(combined['positionCount']) != count ||
          ((!complete || req(source['staleOrMissingMarks']) != 0) &&
          (source['marketValuePaise'] != null || source['unrealizedPnlPaise'] != null))) {
        throw const FormatException('Inconsistent combined PAPER totals');
      }
    }
    return MindPaperPortfolio(
      generatedAt: at,
      fundedRooms: req(raw['fundedRooms']),
      initialCashPaise: req(raw['initialCashPaise']),
      availableCashPaise: req(raw['availableCashPaise']),
      realizedPnlPaise: req(raw['realizedPnlPaise']),
      costBasisPaise: req(source['costBasisPaise']),
      marketValuePaise: source['marketValuePaise'] as int?,
      unrealizedPnlPaise: source['unrealizedPnlPaise'] as int?,
      grossExposurePercent: (source['grossExposurePercent'] as num?)?.toDouble(),
      staleOrMissingMarks: req(source['staleOrMissingMarks']),
      optionPositions: optionPositions, optionsCoverageReported: combined != null,
      inventoryComplete: complete, reservedCashPaise: combined == null ? 0 : req(combined['reservedCashPaise']),
      rooms: [
        for (final r in (raw['rooms'] as List? ?? const []))
          if (r is Map<String, dynamic>)
            MindPaperRoomSummary(roomId: '${r['roomId']}', name: '${r['name']}',
                initialCashPaise: req(r['initialCashPaise']), availableCashPaise: req(r['availableCashPaise']),
                realizedPnlPaise: req(r['realizedPnlPaise']), paused: r['paused'] == true,
                openPositions: req(r['openPositions'])),
      ],
      positions: [
        for (final p in (raw['positions'] as List? ?? const []))
          if (p is Map<String, dynamic>)
            MindPaperPosition(roomId: '${p['roomId']}', instrumentId: req(p['instrumentId']),
                tradingSymbol: '${p['tradingSymbol']}', quantity: req(p['quantity']),
                costBasisPaise: req(p['costBasisPaise']),
                markState: const {'FRESH', 'STALE', 'MISSING'}.contains(p['markState'])
                    ? p['markState'] as String : throw const FormatException('Invalid mark state'),
                markPrice: p['markPrice'] as num?,
                markAt: p['markAt'] is String ? DateTime.tryParse(p['markAt'] as String) : null,
                marketValuePaise: p['marketValuePaise'] as int?,
                unrealizedPnlPaise: p['unrealizedPnlPaise'] as int?),
      ],
      policy: [for (final e in labels.entries) if (policy[e.key] is String) (e.value, policy[e.key] as String)],
    );
  }
}

abstract interface class MindPaperPortfolioRepository {
  Future<MindPaperPortfolio> load();
  /// Real PAPER room pause/resume (existing wallet endpoints). Never touches LIVE.
  Future<void> setPaused(String roomId, bool paused);
}

class HttpMindPaperPortfolioRepository implements MindPaperPortfolioRepository {
  HttpMindPaperPortfolioRepository(this.api);
  final AuthenticatedApiClient api;

  @override
  Future<MindPaperPortfolio> load() async =>
      MindPaperPortfolio.fromJson(await api.getJson('/api/customer/mind/v1/paper-portfolio'));

  @override
  Future<void> setPaused(String roomId, bool paused) async {
    if (!RegExp(r'^[0-9a-fA-F-]{36}$').hasMatch(roomId)) throw ArgumentError.value(roomId, 'roomId');
    await api.postJson('/api/customer/trading-rooms/$roomId/paper/${paused ? 'pause' : 'resume'}');
  }
}

String formatPaise(int paise) {
  final negative = paise < 0;
  final abs = paise.abs();
  final rupees = (abs ~/ 100).toString().replaceAllMapped(RegExp(r'\B(?=(\d{3})+(?!\d))'), (_) => ',');
  return '${negative ? '-' : ''}₹$rupees.${(abs % 100).toString().padLeft(2, '0')}';
}
