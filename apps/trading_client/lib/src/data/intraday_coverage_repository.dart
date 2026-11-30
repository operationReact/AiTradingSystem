import 'authenticated_api_client.dart';

/// P01-05: PostgreSQL-backed intraday historical coverage, consumed by the Implementation Control
/// Center drilldown. Every count comes from the owner backend's derived ledger; the client computes
/// no coverage of its own and never substitutes mock data or a host-exported JSON snapshot.
abstract interface class IntradayCoverageRepository {
  Future<IntradayCoverageReport> load({String? fromDate, String? toDate});
}

class HttpIntradayCoverageRepository implements IntradayCoverageRepository {
  const HttpIntradayCoverageRepository(this.api);
  final AuthenticatedApiClient api;

  @override
  Future<IntradayCoverageReport> load({String? fromDate, String? toDate}) async {
    final query = <String, String>{};
    if (fromDate != null) query['fromDate'] = fromDate;
    if (toDate != null) query['toDate'] = toDate;
    final raw = await api.getJson('/api/customer/owner-history/v1/intraday-coverage',
        query: query, timeout: const Duration(seconds: 12));
    return IntradayCoverageReport.parse(raw);
  }
}

class IntradayCoverageReport {
  const IntradayCoverageReport({
    required this.fromDate,
    required this.toDate,
    required this.generatedAt,
    required this.targetInstrumentCount,
    required this.resolvedInstrumentCount,
    required this.unresolvedSymbols,
    required this.fullyCoveredInstruments,
    required this.partiallyCoveredInstruments,
    required this.missingInstruments,
    required this.requestedSessions,
    required this.completeSessions,
    required this.eligibleSessions,
    required this.eligibleSnapshotId,
    required this.instruments,
  });

  final String fromDate;
  final String toDate;
  final DateTime generatedAt;
  final int targetInstrumentCount;
  final int resolvedInstrumentCount;
  final List<String> unresolvedSymbols;
  final int fullyCoveredInstruments;
  final int partiallyCoveredInstruments;
  final int missingInstruments;
  final int requestedSessions;
  final int completeSessions;
  final int eligibleSessions;
  final String eligibleSnapshotId;
  final List<InstrumentCoverage> instruments;

  /// Session-weighted eligible coverage percentage derived from the backend's own session counts.
  double get eligibleSessionPercent =>
      requestedSessions == 0 ? 0 : (eligibleSessions * 10000 ~/ requestedSessions) / 100;

  static IntradayCoverageReport parse(Object? raw) {
    if (raw is! Map<String, dynamic> ||
        raw['schema'] != 'minttick.intraday.coverage.v1') {
      throw const FormatException('Invalid intraday coverage payload');
    }
    final instrumentsRaw = raw['instruments'];
    final unresolvedRaw = raw['unresolvedSymbols'];
    if (instrumentsRaw is! List || unresolvedRaw is! List) {
      throw const FormatException('Invalid coverage collections');
    }
    final instruments = instrumentsRaw.map(InstrumentCoverage.parse).toList(growable: false);
    final resolved = _int(raw, 'resolvedInstrumentCount');
    final target = _int(raw, 'targetInstrumentCount');
    final fully = _int(raw, 'fullyCoveredInstruments');
    final partial = _int(raw, 'partiallyCoveredInstruments');
    final missing = _int(raw, 'missingInstruments');
    // The three resolved-coverage buckets can never exceed the resolved instrument count.
    if (resolved > target || fully + partial + missing > resolved) {
      throw const FormatException('Coverage instrument counts are inconsistent');
    }
    return IntradayCoverageReport(
      fromDate: _str(raw, 'fromDate'),
      toDate: _str(raw, 'toDate'),
      generatedAt: DateTime.parse(_str(raw, 'generatedAt')),
      targetInstrumentCount: target,
      resolvedInstrumentCount: resolved,
      unresolvedSymbols: List<String>.unmodifiable(unresolvedRaw.map((s) => s.toString())),
      fullyCoveredInstruments: fully,
      partiallyCoveredInstruments: partial,
      missingInstruments: missing,
      requestedSessions: _int(raw, 'requestedSessions'),
      completeSessions: _int(raw, 'completeSessions'),
      eligibleSessions: _int(raw, 'eligibleSessions'),
      eligibleSnapshotId: _str(raw, 'eligibleSnapshotId'),
      instruments: List.unmodifiable(instruments),
    );
  }
}

class InstrumentCoverage {
  const InstrumentCoverage({
    required this.symbol,
    required this.token,
    required this.resolution,
    required this.intervals,
    required this.retryStateByInterval,
    required this.lastCandleTime,
    required this.recentFailures,
  });

  final String symbol;
  final String? token;
  final String resolution; // RESOLVED | UNRESOLVED
  final List<IntervalCoverage> intervals;
  final Map<String, String> retryStateByInterval;
  final DateTime? lastCandleTime;
  final List<CoverageFailure> recentFailures;

  bool get resolved => resolution == 'RESOLVED';

  static InstrumentCoverage parse(Object? value) {
    if (value is! Map<String, dynamic>) {
      throw const FormatException('Invalid instrument coverage');
    }
    final resolution = _str(value, 'resolution');
    if (resolution != 'RESOLVED' && resolution != 'UNRESOLVED') {
      throw const FormatException('Invalid coverage resolution');
    }
    final intervalsRaw = value['intervals'];
    final failuresRaw = value['recentFailures'];
    final retryRaw = value['retryStateByInterval'];
    if (intervalsRaw is! List || failuresRaw is! List ||
        (retryRaw != null && retryRaw is! Map)) {
      throw const FormatException('Invalid instrument coverage shape');
    }
    final last = value['lastCandleTime'];
    return InstrumentCoverage(
      symbol: _str(value, 'symbol'),
      token: value['token'] as String?,
      resolution: resolution,
      intervals: List.unmodifiable(intervalsRaw.map(IntervalCoverage.parse)),
      retryStateByInterval: retryRaw == null
          ? const {}
          : Map<String, String>.unmodifiable(
              (retryRaw as Map).map((k, v) => MapEntry(k.toString(), v.toString()))),
      lastCandleTime: last is String && last.isNotEmpty ? DateTime.parse(last) : null,
      recentFailures: List.unmodifiable(failuresRaw.map(CoverageFailure.parse)),
    );
  }
}

class IntervalCoverage {
  const IntervalCoverage({
    required this.interval,
    required this.requestedSessions,
    required this.completeSessions,
    required this.eligibleSessions,
    required this.anomalousSessions,
    required this.expectedTotal,
    required this.presentTotal,
    required this.missingTotal,
    required this.coveragePercent,
    required this.sessions,
  });

  final String interval;
  final int requestedSessions;
  final int completeSessions;
  final int eligibleSessions;
  final int anomalousSessions;
  final int expectedTotal;
  final int presentTotal;
  final int missingTotal;
  final double coveragePercent;
  final List<SessionCoverage> sessions;

  static IntervalCoverage parse(Object? value) {
    if (value is! Map<String, dynamic>) {
      throw const FormatException('Invalid interval coverage');
    }
    final sessionsRaw = value['sessions'];
    if (sessionsRaw is! List) {
      throw const FormatException('Invalid interval sessions');
    }
    return IntervalCoverage(
      interval: _str(value, 'interval'),
      requestedSessions: _int(value, 'requestedSessions'),
      completeSessions: _int(value, 'completeSessions'),
      eligibleSessions: _int(value, 'eligibleSessions'),
      anomalousSessions: _int(value, 'anomalousSessions'),
      expectedTotal: _int(value, 'expectedTotal'),
      presentTotal: _int(value, 'presentTotal'),
      missingTotal: _int(value, 'missingTotal'),
      coveragePercent: _double(value, 'coveragePercent'),
      sessions: List.unmodifiable(sessionsRaw.map(SessionCoverage.parse)),
    );
  }
}

class SessionCoverage {
  const SessionCoverage({
    required this.date,
    required this.expected,
    required this.present,
    required this.missing,
    required this.duplicate,
    required this.complete,
    required this.eligible,
    required this.anomalous,
    this.offCalendar = 0,
    this.zeroVolume = 0,
  });

  final String date;
  final int expected;
  final int present;
  final int missing;
  final int duplicate;
  final bool complete;
  final bool eligible;
  final bool anomalous;
  final int offCalendar;
  final int zeroVolume;

  static SessionCoverage parse(Object? value) {
    if (value is! Map<String, dynamic>) {
      throw const FormatException('Invalid session coverage');
    }
    return SessionCoverage(
      date: _str(value, 'date'),
      expected: _int(value, 'expected'),
      present: _int(value, 'present'),
      missing: _int(value, 'missing'),
      duplicate: _int(value, 'duplicate'),
      complete: value['complete'] == true,
      eligible: value['eligible'] == true,
      anomalous: value['anomalous'] == true,
      offCalendar: value.containsKey('offCalendar') ? _int(value, 'offCalendar') : 0,
      zeroVolume: value.containsKey('zeroVolume') ? _int(value, 'zeroVolume') : 0,
    );
  }
}

class CoverageFailure {
  const CoverageFailure({
    required this.interval,
    required this.dateFrom,
    required this.dateThrough,
    required this.status,
    required this.errorCode,
  });

  final String interval;
  final String dateFrom;
  final String dateThrough;
  final String status;
  final String? errorCode;

  static CoverageFailure parse(Object? value) {
    if (value is! Map<String, dynamic>) {
      throw const FormatException('Invalid coverage failure');
    }
    return CoverageFailure(
      interval: _str(value, 'interval'),
      dateFrom: _str(value, 'dateFrom'),
      dateThrough: _str(value, 'dateThrough'),
      status: _str(value, 'status'),
      errorCode: value['errorCode'] as String?,
    );
  }
}

String _str(Map<String, dynamic> map, String key) {
  final value = map[key];
  if (value is! String || value.isEmpty) {
    throw FormatException('Missing text field: $key');
  }
  return value;
}

int _int(Map<String, dynamic> map, String key) {
  final value = map[key];
  if (value is! num) throw FormatException('Missing numeric field: $key');
  return value.toInt();
}

double _double(Map<String, dynamic> map, String key) {
  final value = map[key];
  if (value is! num) throw FormatException('Missing numeric field: $key');
  return value.toDouble();
}
