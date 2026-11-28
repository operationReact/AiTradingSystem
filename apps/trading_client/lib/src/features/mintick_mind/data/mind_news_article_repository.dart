import '../../../data/authenticated_api_client.dart';

/// Resolution of one displayable news article's analyzer symbols to canonical instruments.
///
/// Client model for `GET /api/customer/mind/v1/news-articles/{articleId}/resolution`. It carries no
/// decision and never authorizes an order. A RESOLVED symbol is assessed separately through the
/// existing news-decision endpoint at [asOf].
class MindNewsArticleResolution {
  const MindNewsArticleResolution({
    required this.articleId,
    required this.source,
    required this.title,
    required this.url,
    required this.publishedAt,
    required this.ingestedAt,
    required this.analysisStatus,
    required this.asOf,
    required this.validUntil,
    required this.withinValidityAtAsOf,
    required this.impactedSymbols,
    required this.symbols,
    required this.limitations,
    this.analyzedAt,
    this.horizon,
    this.sentiment,
    this.category,
  });

  static const contract = 'mind.news-article-resolution.v1';
  static const symbolStatuses = {'RESOLVED', 'AMBIGUOUS', 'NOT_FOUND', 'INVALID_SYMBOL'};

  final String articleId;
  final String source;
  final String title;
  final Uri? url;
  final DateTime publishedAt;
  final DateTime ingestedAt;
  final DateTime? analyzedAt;
  final String analysisStatus;
  final String? horizon;
  final String? sentiment;
  final String? category;
  final DateTime asOf;
  final DateTime validUntil;
  final bool withinValidityAtAsOf;
  final List<String> impactedSymbols;
  final List<MindNewsSymbolResolution> symbols;
  final List<String> limitations;

  bool get analyzed => analysisStatus == 'ANALYZED';

  factory MindNewsArticleResolution.fromJson(Object? raw, {required String expectedArticleId}) {
    if (raw is! Map<String, dynamic> || raw['contract'] != contract) {
      throw const FormatException('Invalid news-article resolution contract');
    }
    final id = raw['articleId'];
    final publishedAt = _time(raw['publishedAt']);
    final ingestedAt = _time(raw['ingestedAt']);
    final asOf = _time(raw['asOf']);
    final validUntil = _time(raw['validUntil']);
    final analysisStatus = raw['analysisStatus'];
    final within = raw['withinValidityAtAsOf'];
    final symbolsRaw = raw['symbols'];
    final impactedRaw = raw['impactedSymbols'];
    final title = raw['title'];
    final source = raw['source'];
    if (id is! String || id != expectedArticleId ||
        publishedAt == null || ingestedAt == null || asOf == null || validUntil == null ||
        analysisStatus is! String || within is! bool ||
        symbolsRaw is! List || impactedRaw is! List ||
        title is! String || title.trim().isEmpty ||
        source is! String || source.trim().isEmpty) {
      throw const FormatException('Untrustworthy news-article resolution');
    }
    final symbols = symbolsRaw
        .map((s) => MindNewsSymbolResolution.fromJson(s))
        .toList(growable: false);
    // The resolution never invents an instrument: a RESOLVED symbol must carry a numeric id.
    for (final s in symbols) {
      if (s.status == 'RESOLVED' && s.instrumentId == null) {
        throw const FormatException('Resolved symbol without an instrument id');
      }
    }
    final urlRaw = raw['url'];
    final uri = urlRaw is String ? Uri.tryParse(urlRaw) : null;
    final analyzedAt = _time(raw['analyzedAt']);
    return MindNewsArticleResolution(
      articleId: id,
      source: source.trim(),
      title: title.trim(),
      url: uri != null && uri.scheme == 'https' && uri.host.isNotEmpty && uri.userInfo.isEmpty ? uri : null,
      publishedAt: publishedAt,
      ingestedAt: ingestedAt,
      analyzedAt: analyzedAt,
      analysisStatus: analysisStatus,
      horizon: raw['horizon'] is String ? raw['horizon'] as String : null,
      sentiment: raw['sentiment'] is String ? raw['sentiment'] as String : null,
      category: raw['category'] is String ? raw['category'] as String : null,
      asOf: asOf,
      validUntil: validUntil,
      withinValidityAtAsOf: within,
      impactedSymbols: impactedRaw.whereType<String>().toList(growable: false),
      symbols: List.unmodifiable(symbols),
      limitations: (raw['limitations'] as List?)?.whereType<String>().toList(growable: false) ?? const [],
    );
  }

  static DateTime? _time(Object? v) => v == null ? null : DateTime.tryParse('$v')?.toUtc();
}

class MindNewsSymbolResolution {
  const MindNewsSymbolResolution({
    required this.symbol,
    required this.status,
    required this.matchCount,
    this.instrumentId,
    this.tradingSymbol,
    this.exchange,
  });

  final String symbol;
  final String status; // RESOLVED | AMBIGUOUS | NOT_FOUND | INVALID_SYMBOL
  final int matchCount;
  final int? instrumentId;
  final String? tradingSymbol;
  final String? exchange;

  static MindNewsSymbolResolution fromJson(Object? raw) {
    if (raw is! Map<String, dynamic>) throw const FormatException('Invalid symbol resolution');
    final symbol = raw['symbol'];
    final status = raw['status'];
    final id = raw['instrumentId'];
    final count = raw['matchCount'];
    if (symbol is! String || symbol.trim().isEmpty ||
        status is! String || !MindNewsArticleResolution.symbolStatuses.contains(status) ||
        (id != null && (id is! int || id < 1)) ||
        count is! int || count < 0) {
      throw const FormatException('Untrustworthy symbol resolution');
    }
    return MindNewsSymbolResolution(
      symbol: symbol.trim(),
      status: status,
      matchCount: count,
      instrumentId: id as int?,
      tradingSymbol: raw['tradingSymbol'] is String ? raw['tradingSymbol'] as String : null,
      exchange: raw['exchange'] is String ? raw['exchange'] as String : null,
    );
  }
}

abstract interface class MindNewsArticleRepository {
  Future<MindNewsArticleResolution> resolutionFor({required String articleId});
}

class HttpMindNewsArticleRepository implements MindNewsArticleRepository {
  const HttpMindNewsArticleRepository(this.api);
  final AuthenticatedApiClient api;

  static final _uuid = RegExp(
      r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$');

  @override
  Future<MindNewsArticleResolution> resolutionFor({required String articleId}) async {
    if (!_uuid.hasMatch(articleId)) {
      throw ArgumentError('Invalid news article id');
    }
    final result = MindNewsArticleResolution.fromJson(
      await api.getJson('/api/customer/mind/v1/news-articles/$articleId/resolution'),
      expectedArticleId: articleId,
    );
    if (result.asOf.isAfter(DateTime.now().toUtc())) {
      throw const FormatException('News-article resolution cutoff is in the future');
    }
    return result;
  }
}
