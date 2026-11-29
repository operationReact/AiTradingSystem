import 'dart:convert';

import 'package:flutter/services.dart';

import '../../../data/authenticated_api_client.dart';

class MarketIngestionTarget {
  const MarketIngestionTarget({
    required this.category,
    required this.companyName,
    required this.industry,
    required this.symbol,
    required this.series,
    required this.isin,
  });

  final String category;
  final String companyName;
  final String industry;
  final String symbol;
  final String series;
  final String isin;

  String get tradingSymbol => '$symbol-$series';

  Map<String, String> toRequestJson() => {
        'category': category,
        'symbol': symbol,
        'series': series,
        'companyName': companyName,
        'isin': isin,
      };

  factory MarketIngestionTarget.fromJson(Map<String, dynamic> json) =>
      MarketIngestionTarget(
        category: _string(json, 'category'),
        companyName: _string(json, 'companyName'),
        industry: _string(json, 'industry'),
        symbol: _string(json, 'symbol'),
        series: _string(json, 'series'),
        isin: _string(json, 'isin'),
      );
}

class MarketIngestionItem {
  const MarketIngestionItem({
    required this.target,
    required this.instrumentMapped,
    required this.storedCandles,
    required this.firstStoredDate,
    required this.lastStoredDate,
    required this.succeededAttempts,
    required this.failedAttempts,
    required this.runningAttempts,
    required this.latestRunStatus,
    required this.latestRunFromDate,
    required this.latestRunThroughDate,
    required this.latestRunUpdatedAt,
    required this.latestErrorCode,
  });

  final MarketIngestionTarget target;
  final bool instrumentMapped;
  final int storedCandles;
  final DateTime? firstStoredDate;
  final DateTime? lastStoredDate;
  final int succeededAttempts;
  final int failedAttempts;
  final int runningAttempts;
  final String? latestRunStatus;
  final DateTime? latestRunFromDate;
  final DateTime? latestRunThroughDate;
  final DateTime? latestRunUpdatedAt;
  final String? latestErrorCode;

  factory MarketIngestionItem.fromJson(
    Map<String, dynamic> json,
    Map<String, MarketIngestionTarget> targets,
  ) {
    final symbol = _string(json, 'symbol');
    final series = _string(json, 'series');
    final target = targets['$symbol-$series'];
    if (target == null) throw const FormatException('Unexpected ingestion symbol');
    final status = json['latestRunStatus'] as String?;
    if (status != null && !{'RUNNING', 'PARTIAL', 'SUCCEEDED', 'FAILED'}.contains(status)) {
      throw const FormatException('Invalid ingestion run state');
    }
    return MarketIngestionItem(
      target: target,
      instrumentMapped: json['instrumentMapped'] == true,
      storedCandles: _integer(json, 'storedCandles'),
      firstStoredDate: _date(json['firstStoredDate']),
      lastStoredDate: _date(json['lastStoredDate']),
      succeededAttempts: _integer(json, 'succeededAttempts'),
      failedAttempts: _integer(json, 'failedAttempts'),
      runningAttempts: _integer(json, 'runningAttempts'),
      latestRunStatus: status,
      latestRunFromDate: _date(json['latestRunFromDate']),
      latestRunThroughDate: _date(json['latestRunThroughDate']),
      latestRunUpdatedAt: _dateTime(json['latestRunUpdatedAt']),
      latestErrorCode: json['latestErrorCode'] as String?,
    );
  }
}

class MarketIngestionSnapshot {
  const MarketIngestionSnapshot({
    required this.generatedAt,
    required this.snapshotId,
    required this.fromDate,
    required this.throughDate,
    required this.targetStocks,
    required this.mappedStocks,
    required this.stocksWithCandles,
    required this.stocksWithSuccessfulRuns,
    required this.storedCandles,
    required this.succeededAttempts,
    required this.failedAttempts,
    required this.runningAttempts,
    required this.publishedRows,
    required this.excludedReitRows,
    required this.items,
  });

  final DateTime generatedAt;
  final String snapshotId;
  final DateTime fromDate;
  final DateTime throughDate;
  final int targetStocks;
  final int mappedStocks;
  final int stocksWithCandles;
  final int stocksWithSuccessfulRuns;
  final int storedCandles;
  final int succeededAttempts;
  final int failedAttempts;
  final int runningAttempts;
  final int publishedRows;
  final int excludedReitRows;
  final List<MarketIngestionItem> items;

  factory MarketIngestionSnapshot.fromJson(
    Map<String, dynamic> json,
    Map<String, MarketIngestionTarget> targets,
  ) {
    if (json['snapshotId'] != 'nifty-cap-2026-11-29') {
      throw const FormatException('Unexpected universe snapshot');
    }
    final rawItems = json['items'];
    if (rawItems is! List || rawItems.length != targets.length) {
      throw const FormatException('Ingestion universe response is incomplete');
    }
    final items = rawItems
        .whereType<Map<String, dynamic>>()
        .map((item) => MarketIngestionItem.fromJson(item, targets))
        .toList(growable: false);
    if (items.length != targets.length ||
        items.map((item) => item.target.tradingSymbol).toSet().length != targets.length) {
      throw const FormatException('Ingestion universe response has duplicate symbols');
    }
    return MarketIngestionSnapshot(
      generatedAt: DateTime.parse(_string(json, 'generatedAt')),
      snapshotId: _string(json, 'snapshotId'),
      fromDate: DateTime.parse(_string(json, 'fromDate')),
      throughDate: DateTime.parse(_string(json, 'throughDate')),
      targetStocks: _integer(json, 'targetStocks'),
      mappedStocks: _integer(json, 'mappedStocks'),
      stocksWithCandles: _integer(json, 'stocksWithCandles'),
      stocksWithSuccessfulRuns: _integer(json, 'stocksWithSuccessfulRuns'),
      storedCandles: _integer(json, 'storedCandles'),
      succeededAttempts: _integer(json, 'succeededAttempts'),
      failedAttempts: _integer(json, 'failedAttempts'),
      runningAttempts: _integer(json, 'runningAttempts'),
      publishedRows: _integer(json, 'publishedRows'),
      excludedReitRows: _integer(json, 'excludedReitRows'),
      items: List.unmodifiable(items),
    );
  }
}

abstract interface class MarketIngestionRepository {
  Future<MarketIngestionSnapshot> load();
}

class HttpMarketIngestionRepository implements MarketIngestionRepository {
  const HttpMarketIngestionRepository(this.api);
  final AuthenticatedApiClient api;

  @override
  Future<MarketIngestionSnapshot> load() async {
    final rawUniverse = jsonDecode(await rootBundle.loadString(
      'assets/data/nifty_cap_universe_2026-11-29.json',
    )) as Map<String, dynamic>;
    if (rawUniverse['schema'] != 'minttick.nifty-cap-universe.snapshot.v1' ||
        rawUniverse['snapshotDate'] != '2026-11-29') {
      throw const FormatException('Unsupported official universe snapshot');
    }
    final allRows = (rawUniverse['items'] as List<dynamic>)
        .whereType<Map<String, dynamic>>()
        .map(MarketIngestionTarget.fromJson)
        .toList(growable: false);
    final targets = allRows.where((item) => item.series == 'EQ' || item.series == 'BE').toList();
    if (targets.length != 498 ||
        allRows.length != 501 ||
        allRows.where((item) => item.series == 'RR').length != 3) {
      throw const FormatException('Official constituent counts do not reconcile');
    }
    final targetMap = {for (final item in targets) item.tradingSymbol: item};
    if (targetMap.length != targets.length) {
      throw const FormatException('Official universe contains duplicate stock series');
    }
    final raw = await api.postJson('/api/market-data/ingestion/progress', body: {
      'snapshotId': 'nifty-cap-2026-11-29',
      'fromDate': '2024-10-01',
      'throughDate': '2026-11-27',
      'targets': targets.map((item) => item.toRequestJson()).toList(growable: false),
    }, timeout: const Duration(seconds: 20));
    if (raw is! Map<String, dynamic>) {
      throw const FormatException('Invalid market ingestion progress response');
    }
    return MarketIngestionSnapshot.fromJson(raw, targetMap);
  }
}

String _string(Map<String, dynamic> json, String key) {
  final value = json[key];
  if (value is! String || value.isEmpty || value.length > 200) {
    throw FormatException('Invalid $key');
  }
  return value;
}

int _integer(Map<String, dynamic> json, String key) {
  final value = json[key];
  if (value is! int || value < 0 || value > 1000000000) {
    throw FormatException('Invalid $key');
  }
  return value;
}

DateTime? _date(Object? raw) => raw is String ? DateTime.tryParse(raw) : null;
DateTime? _dateTime(Object? raw) => raw is String ? DateTime.tryParse(raw) : null;
