import '../../../data/authenticated_api_client.dart';

/// Read-only MintTick Mind conclusion about analyzed news for one instrument at one cutoff.
///
/// This is the client model for `GET /api/customer/mind/v1/news-decision`. It is advisory research
/// context. It never places, sizes, submits, retries or authorizes an order in PAPER or LIVE, and
/// the parser rejects any payload that claims otherwise.
class MindNewsDecision {
  const MindNewsDecision({
    required this.instrumentId,
    required this.tradingSymbol,
    required this.asOf,
    required this.usageMode,
    required this.newsStatus,
    required this.impact,
    required this.direction,
    required this.netDirection,
    required this.confidenceBand,
    required this.confidencePercent,
    required this.dataState,
    required this.blackout,
    required this.includedCount,
    required this.excludedCount,
    required this.freshCount,
    required this.agingCount,
    required this.conflictingCount,
    required this.strategyDirection,
    required this.strategyAlignment,
    required this.candidateSide,
    required this.paper,
    required this.live,
    required this.headline,
    required this.confidenceDrivers,
    required this.evidence,
    required this.limitations,
  });

  static const contract = 'mind.news-decision.v1';
  static const modeCandidate = 'NEWS_SURFACED_CANDIDATE';
  static const modeStrategy = 'STRATEGY_SELECTED';
  static const dataStates = {
    'FRESH', 'AGING', 'STALE', 'CONFLICTING', 'UNCERTAIN', 'NO_COVERAGE', 'UNAVAILABLE',
  };

  final int instrumentId;
  final String tradingSymbol;
  final DateTime asOf;
  final String usageMode;
  final String newsStatus;
  final String impact; // MATERIAL | MINOR | NONE
  final String direction; // POSITIVE | NEGATIVE | NEUTRAL | UNCERTAIN
  final double? netDirection;
  final String confidenceBand; // NONE | LOW | MODERATE | HIGH
  final int confidencePercent;
  final String dataState;
  final bool blackout;
  final int includedCount;
  final int excludedCount;
  final int freshCount;
  final int agingCount;
  final int conflictingCount;
  final int? strategyDirection;
  final String? strategyAlignment; // AGREES | CONFLICTS | NEUTRAL | INSUFFICIENT_EVIDENCE
  final String? candidateSide; // LONG | SHORT | NONE
  final MindNewsModeConclusion paper;
  final MindNewsModeConclusion live;
  final String headline;
  final List<String> confidenceDrivers;
  final List<MindNewsDecisionEvidence> evidence;
  final List<String> limitations;

  bool get isCandidateMode => usageMode == modeCandidate;

  factory MindNewsDecision.fromJson(Object? raw) {
    if (raw is! Map<String, dynamic> || raw['contract'] != contract) {
      throw const FormatException('Invalid news-decision contract');
    }
    final instrumentId = raw['instrumentId'];
    final symbol = raw['tradingSymbol'];
    final asOf = DateTime.tryParse('${raw['asOf'] ?? ''}')?.toUtc();
    final mode = raw['usageMode'];
    final impact = raw['impact'];
    final direction = raw['direction'];
    final dataState = raw['dataState'];
    final confidencePercent = raw['confidencePercent'];
    final paper = raw['paper'];
    final live = raw['live'];
    if (instrumentId is! int || instrumentId < 1 ||
        symbol is! String || symbol.trim().isEmpty ||
        asOf == null ||
        mode is! String || (mode != modeCandidate && mode != modeStrategy) ||
        impact is! String || !{'MATERIAL', 'MINOR', 'NONE'}.contains(impact) ||
        direction is! String ||
        !{'POSITIVE', 'NEGATIVE', 'NEUTRAL', 'UNCERTAIN'}.contains(direction) ||
        dataState is! String || !dataStates.contains(dataState) ||
        confidencePercent is! int || confidencePercent < 0 || confidencePercent > 100) {
      throw const FormatException('Untrustworthy news-decision payload');
    }
    final paperConclusion = MindNewsModeConclusion.fromJson(paper);
    final liveConclusion = MindNewsModeConclusion.fromJson(live);
    // Fail closed: neither mode may ever claim it can authorize an order.
    if (paperConclusion.authorizesOrder || liveConclusion.authorizesOrder) {
      throw const FormatException('News decision must never authorize an order');
    }
    final evidenceRaw = raw['evidence'];
    final evidence = evidenceRaw is List
        ? evidenceRaw
            .map(MindNewsDecisionEvidence.tryFromJson)
            .whereType<MindNewsDecisionEvidence>()
            .toList(growable: false)
        : const <MindNewsDecisionEvidence>[];
    return MindNewsDecision(
      instrumentId: instrumentId,
      tradingSymbol: symbol.trim(),
      asOf: asOf,
      usageMode: mode,
      newsStatus: '${raw['newsStatus'] ?? 'UNAVAILABLE'}',
      impact: impact,
      direction: direction,
      netDirection: _toDouble(raw['netDirection']),
      confidenceBand: '${raw['confidenceBand'] ?? 'NONE'}',
      confidencePercent: confidencePercent,
      dataState: dataState,
      blackout: raw['blackout'] == true,
      includedCount: _toInt(raw['includedCount']),
      excludedCount: _toInt(raw['excludedCount']),
      freshCount: _toInt(raw['freshCount']),
      agingCount: _toInt(raw['agingCount']),
      conflictingCount: _toInt(raw['conflictingCount']),
      strategyDirection: raw['strategyDirection'] is int ? raw['strategyDirection'] as int : null,
      strategyAlignment: raw['strategyAlignment'] is String ? raw['strategyAlignment'] as String : null,
      candidateSide: raw['candidateSide'] is String ? raw['candidateSide'] as String : null,
      paper: paperConclusion,
      live: liveConclusion,
      headline: '${raw['headline'] ?? ''}',
      confidenceDrivers: _stringList(raw['confidenceDrivers']),
      evidence: evidence,
      limitations: _stringList(raw['limitations']),
    );
  }
}

/// What Mind concludes for one execution mode. authorizesOrder is always false.
class MindNewsModeConclusion {
  const MindNewsModeConclusion({
    required this.mode,
    required this.available,
    required this.posture,
    required this.authorizesOrder,
    required this.conclusion,
  });

  final String mode;
  final bool available;
  final String posture; // SUPPORTS | CONFLICTS | NEUTRAL | INSUFFICIENT
  final bool authorizesOrder;
  final String conclusion;

  factory MindNewsModeConclusion.fromJson(Object? raw) {
    if (raw is! Map<String, dynamic>) throw const FormatException('Invalid mode conclusion');
    return MindNewsModeConclusion(
      mode: '${raw['mode'] ?? ''}',
      available: raw['available'] == true,
      posture: '${raw['posture'] ?? 'INSUFFICIENT'}',
      authorizesOrder: raw['authorizesOrder'] == true,
      conclusion: '${raw['conclusion'] ?? ''}',
    );
  }
}

/// One analyzed article behind the conclusion, with its as-of freshness and inclusion state.
class MindNewsDecisionEvidence {
  const MindNewsDecisionEvidence({
    required this.source,
    required this.title,
    required this.url,
    required this.publishedAt,
    required this.included,
    required this.status,
    required this.freshness,
    required this.eventClass,
    this.directionScore,
    this.confidence,
    this.materiality,
    this.horizon,
  });

  final String source;
  final String title;
  final Uri? url;
  final DateTime? publishedAt;
  final bool included;
  final String status;
  final String freshness; // FRESH | AGING | UNKNOWN
  final String eventClass;
  final double? directionScore;
  final double? confidence;
  final double? materiality;
  final String? horizon;

  static MindNewsDecisionEvidence? tryFromJson(Object? raw) {
    if (raw is! Map<String, dynamic>) return null;
    final rawUrl = raw['url'];
    final uri = rawUrl is String ? Uri.tryParse(rawUrl) : null;
    return MindNewsDecisionEvidence(
      source: '${raw['source'] ?? 'Unknown source'}',
      title: '${raw['title'] ?? ''}',
      url: uri != null && uri.scheme == 'https' && uri.host.isNotEmpty && uri.userInfo.isEmpty ? uri : null,
      publishedAt: DateTime.tryParse('${raw['publishedAt'] ?? ''}')?.toUtc(),
      included: raw['included'] == true,
      status: '${raw['status'] ?? ''}',
      freshness: '${raw['freshness'] ?? 'UNKNOWN'}',
      eventClass: '${raw['eventClass'] ?? ''}',
      directionScore: _toDouble(raw['directionScore']),
      confidence: _toDouble(raw['confidence']),
      materiality: _toDouble(raw['materiality']),
      horizon: raw['horizon'] is String ? raw['horizon'] as String : null,
    );
  }
}

double? _toDouble(Object? v) => v is num ? v.toDouble() : (v is String ? double.tryParse(v) : null);
int _toInt(Object? v) => v is int ? v : (v is num ? v.toInt() : 0);
List<String> _stringList(Object? v) =>
    v is List ? v.whereType<String>().toList(growable: false) : const <String>[];

abstract interface class MindNewsDecisionRepository {
  /// [strategyDirection] = null asks "does news alone surface this stock?" (candidate mode);
  /// +1/-1 asks "how does news inform a stock the strategy already selected?" (strategy mode).
  Future<MindNewsDecision> decisionFor({
    required int instrumentId,
    required DateTime asOf,
    int? strategyDirection,
  });
}

class HttpMindNewsDecisionRepository implements MindNewsDecisionRepository {
  const HttpMindNewsDecisionRepository(this.api);
  final AuthenticatedApiClient api;

  @override
  Future<MindNewsDecision> decisionFor({
    required int instrumentId,
    required DateTime asOf,
    int? strategyDirection,
  }) async {
    if (instrumentId < 1 || asOf.toUtc().isAfter(DateTime.now().toUtc())) {
      throw ArgumentError('Invalid decision cutoff or instrument ID');
    }
    final query = <String, String?>{
      'instrumentId': '$instrumentId',
      'asOf': asOf.toUtc().toIso8601String(),
    };
    if (strategyDirection != null) {
      query['strategyDirection'] = '${strategyDirection.sign}';
    }
    final decision = MindNewsDecision.fromJson(
      await api.getJson('/api/customer/mind/v1/news-decision', query: query),
    );
    if (decision.instrumentId != instrumentId || decision.asOf != asOf.toUtc()) {
      throw const FormatException('News decision does not match the requested instrument/cutoff');
    }
    return decision;
  }
}
