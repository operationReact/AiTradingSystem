import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/data/intraday_coverage_repository.dart';

Map<String, dynamic> session(String date, int expected, int present) => {
  'date': date, 'expected': expected, 'present': present,
  'missing': (expected - present) < 0 ? 0 : expected - present,
  'duplicate': 0,
  'complete': present == expected && expected > 0,
  'eligible': present == expected && expected > 0,
  'anomalous': present > expected,
};

Map<String, dynamic> interval(String name, List<Map<String, dynamic>> sessions) {
  final expectedTotal = sessions.fold<int>(0, (s, x) => s + (x['expected'] as int));
  final presentTotal = sessions.fold<int>(0, (s, x) {
    final e = x['expected'] as int;
    final p = x['present'] as int;
    return s + (p > e ? e : p);
  });
  final eligible = sessions.where((x) => x['eligible'] == true).length;
  return {
    'interval': name,
    'requestedSessions': sessions.where((x) => (x['expected'] as int) > 0).length,
    'completeSessions': sessions.where((x) => x['complete'] == true).length,
    'eligibleSessions': eligible,
    'anomalousSessions': sessions.where((x) => x['anomalous'] == true).length,
    'expectedTotal': expectedTotal,
    'presentTotal': presentTotal,
    'missingTotal': expectedTotal - presentTotal,
    'coveragePercent': expectedTotal == 0 ? 0.0 : (presentTotal * 10000 ~/ expectedTotal) / 100,
    'sessions': sessions,
  };
}

Map<String, dynamic> report() => {
  'schema': 'minttick.intraday.coverage.v1',
  'fromDate': '2026-11-16',
  'toDate': '2026-11-17',
  'generatedAt': '2026-11-18T10:00:00Z',
  'targetInstrumentCount': 2,
  'resolvedInstrumentCount': 1,
  'unresolvedSymbols': ['FAKE-EQ'],
  'fullyCoveredInstruments': 0,
  'partiallyCoveredInstruments': 1,
  'missingInstruments': 0,
  'requestedSessions': 4,
  'completeSessions': 3,
  'eligibleSessions': 3,
  'eligibleSnapshotId': 'a' * 64,
  'instruments': [
    {
      'instrumentId': 7,
      'symbol': 'RELIANCE-EQ',
      'token': '2885',
      'resolution': 'RESOLVED',
      'retryStateByInterval': {'FIVE_MINUTE': 'SUCCEEDED'},
      'lastCandleTime': '2026-11-17T10:00:00Z',
      'recentFailures': [
        {'interval': 'FIVE_MINUTE', 'dateFrom': '2026-11-17', 'dateThrough': '2026-11-17',
         'status': 'INCOMPLETE', 'errorCode': 'HTTP_429'},
      ],
      'intervals': [
        interval('FIVE_MINUTE', [session('2026-11-16', 75, 75), session('2026-11-17', 75, 70)]),
        interval('ONE_HOUR', [session('2026-11-16', 7, 7), session('2026-11-17', 7, 7)]),
      ],
    },
    {
      'symbol': 'FAKE-EQ',
      'token': null,
      'resolution': 'UNRESOLVED',
      'retryStateByInterval': {},
      'lastCandleTime': null,
      'recentFailures': [],
      'intervals': [],
    },
  ],
};

void main() {
  test('parses coverage report, derived counts and session detail', () {
    final parsed = IntradayCoverageReport.parse(report());
    expect(parsed.targetInstrumentCount, 2);
    expect(parsed.resolvedInstrumentCount, 1);
    expect(parsed.unresolvedSymbols, ['FAKE-EQ']);
    expect(parsed.eligibleSessionPercent, 75.0); // 3 of 4
    expect(parsed.instruments, hasLength(2));

    final reliance = parsed.instruments.firstWhere((i) => i.symbol == 'RELIANCE-EQ');
    expect(reliance.resolved, isTrue);
    expect(reliance.lastCandleTime, isNotNull);
    expect(reliance.recentFailures.single.errorCode, 'HTTP_429');
    final five = reliance.intervals.firstWhere((iv) => iv.interval == 'FIVE_MINUTE');
    expect(five.missingTotal, 5);
    expect(five.sessions, hasLength(2));
    expect(five.sessions.last.missing, 5);
    expect(five.sessions.last.complete, isFalse);

    final fake = parsed.instruments.firstWhere((i) => i.symbol == 'FAKE-EQ');
    expect(fake.resolved, isFalse);
    expect(fake.intervals, isEmpty);
  });

  test('rejects wrong schema and inconsistent bucket counts', () {
    final wrongSchema = report()..['schema'] = 'nope';
    expect(() => IntradayCoverageReport.parse(wrongSchema), throwsFormatException);

    final inconsistent = report();
    inconsistent['resolvedInstrumentCount'] = 1;
    inconsistent['fullyCoveredInstruments'] = 5; // 5 > resolved(1)
    expect(() => IntradayCoverageReport.parse(inconsistent), throwsFormatException);
  });
}
