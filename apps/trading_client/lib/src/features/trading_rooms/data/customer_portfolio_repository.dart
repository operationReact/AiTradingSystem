import '../../../data/authenticated_api_client.dart';

/// Normalized source records from the authenticated private account backend.
/// Existing provider adapters remain a bounded fallback during rollout.
class HttpCustomerPortfolioRepository {
  HttpCustomerPortfolioRepository(this.api);
  final AuthenticatedApiClient api;

  Future<PortfolioHistory> history(String scope, {bool observe = false}) async {
    if (!const {'PAPER', 'ANGEL_ONE', 'UPSTOX'}.contains(scope)) {
      throw const FormatException('Invalid portfolio history scope');
    }
    final path = '/api/customer/portfolio/history?scope=$scope';
    final raw = observe ? await api.postJson(path) : await api.getJson(path);
    return PortfolioHistory.decode(raw, scope);
  }

  Future<Object?> records(String broker, {required bool positions}) async {
    if (broker != 'ANGEL_ONE' && broker != 'UPSTOX') {
      throw const FormatException('Unknown Portfolio broker');
    }
    final kind = positions ? 'POSITIONS' : 'HOLDINGS';
    final raw = await api.getJson(
      '/api/customer/portfolio/records?broker=$broker&kind=$kind',
    );
    if (raw is! Map || raw['broker'] != broker ||
        raw['kind'] != kind ||
        raw['attribution'] != 'BROKER_REPORTED_UNATTRIBUTED' ||
        raw['truncated'] != false ||
        raw['rows'] is! List) {
      // Never silently show truncated source data as a complete portfolio.
      throw const FormatException('Portfolio read model unavailable');
    }
    return {'rows': raw['rows']};
  }
}

class PortfolioHistoryPoint {
  const PortfolioHistoryPoint(this.date, this.observedAt, this.value);
  final DateTime date, observedAt;
  final num value;
}

class PortfolioHistory {
  const PortfolioHistory(this.captured, this.points);
  final bool captured;
  final List<PortfolioHistoryPoint> points;

  factory PortfolioHistory.decode(Object? raw, String scope) {
    if (raw is! Map || raw['scope'] != scope || raw['captured'] is! bool ||
        raw['points'] is! List || (raw['points'] as List).length > 90) {
      throw const FormatException('Invalid portfolio history');
    }
    final points = <PortfolioHistoryPoint>[];
    for (final row in raw['points'] as List) {
      if (row is! Map) throw const FormatException('Invalid history point');
      final day = DateTime.tryParse('${row['date'] ?? ''}');
      final time = DateTime.tryParse('${row['observedAt'] ?? ''}');
      final value = row['valueInr'];
      if (day == null || time == null || value is! num ||
          !value.isFinite || value < 0 ||
          (points.isNotEmpty && !day.isAfter(points.last.date))) {
        throw const FormatException('Unverified portfolio history point');
      }
      points.add(PortfolioHistoryPoint(day, time, value));
    }
    return PortfolioHistory(raw['captured'] as bool, List.unmodifiable(points));
  }
}
