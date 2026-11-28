import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:trading_client/src/data/authenticated_api_client.dart';
import 'package:trading_client/src/data/operator_session.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_news_decision_repository.dart';

Map<String, dynamic> fixture({
  String usageMode = 'NEWS_SURFACED_CANDIDATE',
  bool paperAuthorizes = false,
}) => {
  'contract': 'mind.news-decision.v1',
  'instrumentId': 42,
  'tradingSymbol': 'RELIANCE-EQ',
  'asOf': '2026-11-24T10:00:00Z',
  'usageMode': usageMode,
  'newsStatus': 'INCLUDED_EVIDENCE',
  'impact': 'MATERIAL',
  'direction': 'POSITIVE',
  'netDirection': 0.62,
  'confidenceBand': 'MODERATE',
  'confidencePercent': 58,
  'dataState': 'FRESH',
  'blackout': false,
  'includedCount': 2,
  'excludedCount': 1,
  'freshCount': 2,
  'agingCount': 0,
  'conflictingCount': 0,
  'strategyDirection': usageMode == 'STRATEGY_SELECTED' ? 1 : null,
  'strategyAlignment': usageMode == 'STRATEGY_SELECTED' ? 'AGREES' : null,
  'candidateSide': usageMode == 'NEWS_SURFACED_CANDIDATE' ? 'LONG' : null,
  'paper': {
    'mode': 'PAPER', 'available': true, 'posture': 'SUPPORTS',
    'authorizesOrder': paperAuthorizes, 'conclusion': 'News supports a long view on RELIANCE-EQ.',
  },
  'live': {
    'mode': 'LIVE', 'available': false, 'posture': 'INSUFFICIENT',
    'authorizesOrder': false, 'conclusion': 'LIVE conclusions are not available.',
  },
  'headline': 'Material positive news (MODERATE confidence) surfaces a LONG view on RELIANCE-EQ; evidence is fresh.',
  'confidenceDrivers': ['Mean analyst confidence of 2 included item(s): 75%', 'Capped at 55%: aggregate uncertainty MEDIUM'],
  'evidence': [
    {
      'articleId': 'a1', 'source': 'ECONOMIC_TIMES', 'title': 'Reliance posts record profit',
      'url': 'https://et.example.test/x', 'publishedAt': '2026-11-24T09:00:00Z',
      'included': true, 'status': 'INCLUDED', 'freshness': 'FRESH', 'eventClass': 'CORPORATE',
      'directionScore': 0.7, 'confidence': 0.8, 'materiality': 0.8, 'horizon': 'INTRADAY',
    },
  ],
  'limitations': ['No order is placed, sized, submitted, retried or authorized by this conclusion.'],
};

AuthenticatedApiClient _api(MockClient client) => AuthenticatedApiClient(
  session: OperatorSession()..setOperatorKey('test-operator-key'),
  client: client,
  baseUri: Uri.parse('http://example.test'),
);

void main() {
  test('candidate mode: sends instrumentId and asOf, no strategyDirection; parses conclusion', () async {
    late http.Request request;
    final client = MockClient((captured) async {
      request = captured;
      return http.Response(jsonEncode(fixture()), 200,
          headers: {'content-type': 'application/json'});
    });
    final decision = await HttpMindNewsDecisionRepository(_api(client)).decisionFor(
      instrumentId: 42,
      asOf: DateTime.utc(2026, 11, 24, 10),
    );

    expect(request.method, 'GET');
    expect(request.url.path, '/api/customer/mind/v1/news-decision');
    expect(request.url.queryParameters['instrumentId'], '42');
    expect(request.url.queryParameters.containsKey('strategyDirection'), isFalse);
    expect(decision.isCandidateMode, isTrue);
    expect(decision.candidateSide, 'LONG');
    expect(decision.direction, 'POSITIVE');
    expect(decision.dataState, 'FRESH');
    expect(decision.confidencePercent, 58);
    expect(decision.paper.authorizesOrder, isFalse);
    expect(decision.evidence.single.included, isTrue);
  });

  test('strategy mode: sends strategyDirection sign and parses alignment', () async {
    late http.Request request;
    final client = MockClient((captured) async {
      request = captured;
      return http.Response(jsonEncode(fixture(usageMode: 'STRATEGY_SELECTED')), 200,
          headers: {'content-type': 'application/json'});
    });
    final decision = await HttpMindNewsDecisionRepository(_api(client)).decisionFor(
      instrumentId: 42,
      asOf: DateTime.utc(2026, 11, 24, 10),
      strategyDirection: 5,
    );

    expect(request.url.queryParameters['strategyDirection'], '1');
    expect(decision.isCandidateMode, isFalse);
    expect(decision.strategyAlignment, 'AGREES');
  });

  test('fails closed when a payload claims it can authorize an order', () async {
    final client = MockClient((_) async => http.Response(
        jsonEncode(fixture(paperAuthorizes: true)), 200,
        headers: {'content-type': 'application/json'}));

    expect(
      () => HttpMindNewsDecisionRepository(_api(client)).decisionFor(
        instrumentId: 42, asOf: DateTime.utc(2026, 11, 24, 10)),
      throwsA(isA<FormatException>()),
    );
  });

  test('rejects a wrong contract', () async {
    final client = MockClient((_) async => http.Response(
        jsonEncode({...fixture(), 'contract': 'something.else'}), 200,
        headers: {'content-type': 'application/json'}));

    expect(
      () => HttpMindNewsDecisionRepository(_api(client)).decisionFor(
        instrumentId: 42, asOf: DateTime.utc(2026, 11, 24, 10)),
      throwsA(isA<FormatException>()),
    );
  });

  test('rejects a decision whose instrument does not match the request', () async {
    final client = MockClient((_) async => http.Response(
        jsonEncode({...fixture(), 'instrumentId': 99}), 200,
        headers: {'content-type': 'application/json'}));

    expect(
      () => HttpMindNewsDecisionRepository(_api(client)).decisionFor(
        instrumentId: 42, asOf: DateTime.utc(2026, 11, 24, 10)),
      throwsA(isA<FormatException>()),
    );
  });
}
