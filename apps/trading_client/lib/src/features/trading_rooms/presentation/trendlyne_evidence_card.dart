import 'package:flutter/material.dart';

import '../data/customer_market_repository.dart';

/// Stored Trendlyne evidence for one stock and its effect on each Mind horizon.
/// Shows source, provider date, age and missing metrics. Trendlyne is research
/// context only: it never sets a trading price or places an order.
class TrendlyneEvidenceCard extends StatefulWidget {
  const TrendlyneEvidenceCard({required this.repository, required this.symbol, super.key});

  final CustomerTrendlyneEvidenceRepository repository;
  final String symbol;

  @override
  State<TrendlyneEvidenceCard> createState() => _TrendlyneEvidenceCardState();
}

class _TrendlyneEvidenceCardState extends State<TrendlyneEvidenceCard> {
  Map<String, dynamic>? _evidence;
  String? _error;
  String? _refreshState;
  bool _busy = false;

  static const _labels = <String, String>{
    'tldurabilitymetric': 'Durability',
    'tlvaluationmetric': 'Valuation',
    'absscore': 'Momentum',
    'pitroskif': 'Piotroski',
    'pettm': 'PE TTM',
    'roea': 'ROE %',
    'roeaave3': 'ROE 3Y avg %',
    'debtcea': 'Debt/Equity',
    'rsi': 'RSI (day)',
    'sma50': 'SMA 50',
    'sma200': 'SMA 200',
    'yearchangep': '1Y change %',
    'pricepeavg5y': 'Fair price (5Y PE)',
    'priceupcurpevspeavg5yp': 'Fair price upside %',
  };

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      final data = await widget.repository.trendlyneEvidence(widget.symbol);
      if (mounted) setState(() { _evidence = data; _error = null; });
    } catch (_) {
      if (mounted) setState(() => _error = 'Trendlyne evidence unavailable');
    }
  }

  Future<void> _refresh() async {
    setState(() { _busy = true; _refreshState = null; });
    try {
      final data = await widget.repository.refreshTrendlyneEvidence(widget.symbol);
      final metrics = data['metrics'];
      final evidence = data['evidence'];
      if (!mounted) return;
      setState(() {
        if (evidence is Map<String, dynamic>) _evidence = evidence;
        _refreshState = 'Scores: ${metrics is Map ? metrics['state'] : '—'} · Brokers: ${data['broker'] ?? '—'}';
      });
    } catch (_) {
      if (mounted) setState(() => _refreshState = 'Refresh failed (quota, plan or connection)');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  static String _num(Object? v) {
    if (v is num) return v == v.roundToDouble() && v.abs() < 1e6 ? v.toStringAsFixed(0) : v.toStringAsFixed(2);
    return '—';
  }

  static Color _effectColor(String effect, ColorScheme scheme) => switch (effect) {
        'SUPPORTS' => const Color(0xFF2EC27E),
        'CAUTION' => const Color(0xFFFFB547),
        'MISSING' => scheme.onSurfaceVariant,
        _ => scheme.onSurface,
      };

  static String _effectText(String effect) => switch (effect) {
        'SUPPORTS' => 'Supports',
        'CAUTION' => 'Caution',
        'MISSING' => 'No evidence',
        _ => 'Neutral',
      };

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final ev = _evidence;
    final snap = ev?['snapshot'] is Map ? ev!['snapshot'] as Map : const {};
    final metrics = snap['metrics'] is Map ? snap['metrics'] as Map : const {};
    final verdicts = ev?['verdicts'] is Map ? ev!['verdicts'] as Map : const {};
    final broker = snap['broker'] is Map ? snap['broker'] as Map : null;
    final missing = snap['missingMetrics'] is List ? (snap['missingMetrics'] as List).length : 0;
    final asOf = snap['providerAsOf'];
    final verdictMaps = verdicts.values.whereType<Map>().toList();
    final firstVerdict = verdictMaps.isEmpty ? null : verdictMaps.first;
    final age = firstVerdict?['ageDays'];
    return Card(
      key: const ValueKey('trendlyne-evidence-card'),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Expanded(child: Text('Trendlyne evidence', style: theme.textTheme.titleMedium)),
            TextButton.icon(
              onPressed: _busy ? null : _refresh,
              icon: _busy
                  ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2))
                  : const Icon(Icons.refresh_rounded, size: 18),
              label: const Text('Refresh'),
            ),
          ]),
          Text(
            asOf == null
                ? 'Source: Trendlyne · nothing stored yet. Refresh uses up to 2 requests.'
                : 'Source: Trendlyne · provider date $asOf${age is num ? ' · ${age.toInt()} day${age == 1 ? '' : 's'} old' : ''}'
                    '${missing > 0 ? ' · $missing metric${missing == 1 ? '' : 's'} missing' : ''}',
            style: theme.textTheme.bodySmall?.copyWith(color: scheme.onSurfaceVariant),
          ),
          if (snap['unresolved'] == true)
            Text('Trendlyne could not match this symbol.', style: theme.textTheme.bodySmall),
          if (_error != null) Text(_error!, style: theme.textTheme.bodySmall),
          if (_refreshState != null) Text(_refreshState!, style: theme.textTheme.bodySmall),
          if (verdicts.isNotEmpty) ...[
            const SizedBox(height: 10),
            Text('Effect on Mind decisions', style: theme.textTheme.labelLarge),
            for (final entry in verdicts.entries)
              if (entry.value is Map)
                Padding(
                  padding: const EdgeInsets.only(top: 6),
                  child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    SizedBox(width: 96, child: Text('${entry.key}'.toLowerCase().replaceFirstMapped(
                        RegExp(r'^.'), (m) => m[0]!.toUpperCase()), style: theme.textTheme.bodySmall)),
                    SizedBox(width: 82, child: Text(_effectText('${(entry.value as Map)['effect']}'),
                        style: theme.textTheme.bodySmall?.copyWith(fontWeight: FontWeight.w700,
                            color: _effectColor('${(entry.value as Map)['effect']}', scheme)))),
                    Expanded(child: Text(((entry.value as Map)['reasons'] as List? ?? const []).join(' · '),
                        style: theme.textTheme.bodySmall)),
                  ]),
                ),
          ],
          if (metrics.isNotEmpty) ...[
            const SizedBox(height: 10),
            Wrap(spacing: 14, runSpacing: 8, children: [
              for (final e in _labels.entries)
                if (metrics.containsKey(e.key))
                  Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
                    Text(e.value, style: theme.textTheme.labelSmall?.copyWith(color: scheme.onSurfaceVariant)),
                    Text(_num(metrics[e.key]), style: theme.textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w600)),
                  ]),
            ]),
          ],
          if (broker != null) ...[
            const SizedBox(height: 10),
            Text(
              'Brokers: ${broker['covering'] ?? '—'} covering · avg target ${_num(broker['avgTarget'])}'
              ' (${_num(broker['avgUpsidePercent'])}% upside) · buy ${broker['buy1y'] ?? '—'}'
              ' / hold ${broker['hold1y'] ?? '—'} / sell ${broker['sell1y'] ?? '—'}'
              '${broker['buySellZone'] != null ? ' · ${broker['buySellZone']}' : ''}',
              style: theme.textTheme.bodySmall,
            ),
          ],
          const SizedBox(height: 8),
          Text('Research context only. Trading prices come from live exchange quotes.',
              style: theme.textTheme.labelSmall?.copyWith(color: scheme.onSurfaceVariant)),
        ]),
      ),
    );
  }
}
