import 'dart:convert';

import 'package:flutter/material.dart';

import '../data/customer_market_repository.dart';

/// Owner-only Trendlyne research for one stock. Each tab is fetched only when opened,
/// because every uncached request uses the Trendlyne daily quota.
class TrendlyneResearchSection extends StatefulWidget {
  const TrendlyneResearchSection({required this.repository, required this.symbol, super.key});

  final CustomerTrendlyneResearchRepository repository;
  final String symbol;

  @override
  State<TrendlyneResearchSection> createState() => _TrendlyneResearchSectionState();
}

class _TrendlyneResearchSectionState extends State<TrendlyneResearchSection> {
  static const _tabs = <(String, String)>[
    ('OVERVIEW', 'Overview'),
    ('TECHNICAL', 'Technical'),
    ('NEWS', 'News'),
    ('EVENTS', 'Events'),
    ('SHAREHOLDING', 'Holdings'),
    ('INSIDER', 'Insider'),
    ('BULK_BLOCK', 'Bulk/Block'),
    ('DOCUMENTS', 'Documents'),
  ];
  String? _selected;
  final Map<String, CustomerTrendlyneResearch> _results = {};
  final Set<String> _loading = {};
  final Map<String, String> _errors = {};

  Future<void> _open(String category) async {
    setState(() => _selected = category);
    if (_results.containsKey(category) || _loading.contains(category)) return;
    setState(() { _loading.add(category); _errors.remove(category); });
    try {
      final result = await widget.repository.trendlyneResearch(category, widget.symbol);
      if (!mounted) return;
      setState(() => _results[category] = result);
    } catch (_) {
      if (!mounted) return;
      setState(() => _errors[category] = 'Trendlyne data unavailable (quota, plan or connection)');
    } finally {
      if (mounted) setState(() => _loading.remove(category));
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final selected = _selected;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('Trendlyne research', style: theme.textTheme.titleMedium),
          const SizedBox(height: 8),
          Wrap(spacing: 6, runSpacing: 6, children: [
            for (final (key, label) in _tabs)
              ChoiceChip(label: Text(label), selected: selected == key, onSelected: (_) => _open(key)),
          ]),
          if (selected == null)
            const Padding(padding: EdgeInsets.only(top: 8),
                child: Text('Pick a view. Each new view uses one Trendlyne request.'))
          else
            Padding(padding: const EdgeInsets.only(top: 10), child: _body(theme, selected)),
        ]),
      ),
    );
  }

  Widget _body(ThemeData theme, String category) {
    if (_loading.contains(category)) return const LinearProgressIndicator();
    final error = _errors[category];
    if (error != null) {
      return Row(children: [
        Expanded(child: Text(error)),
        TextButton(onPressed: () => _open(category), child: const Text('Retry')),
      ]);
    }
    final result = _results[category];
    if (result == null) return const SizedBox.shrink();
    final children = <Widget>[
      Text('${result.state}${result.partial ? ' · partial' : ''}${result.cached ? ' · cached' : ''}'
          '${result.acquiredAt == null ? '' : ' · ${result.acquiredAt!.toLocal()}'}',
          style: theme.textTheme.bodySmall),
    ];
    for (final e in result.sections.entries) {
      children..add(const SizedBox(height: 8))
        ..add(Text(e.key, style: theme.textTheme.labelLarge))
        ..add(SelectableText(e.value));
    }
    for (final e in result.tables.entries) {
      children..add(const SizedBox(height: 8))
        ..add(Text(e.key, style: theme.textTheme.labelLarge))
        ..add(_table(e.value));
    }
    if (result.sections.isEmpty && result.tables.isEmpty) children.add(const Text('No data returned'));
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: children);
  }

  Widget _table(Object? value) {
    if (value is List && value.isNotEmpty && value.first is Map) {
      final rows = value.whereType<Map>().take(25).toList();
      final columns = <String>{for (final r in rows) ...r.keys.map((k) => '$k')}.take(8).toList();
      return SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        child: DataTable(columnSpacing: 16, headingRowHeight: 32, dataRowMinHeight: 28, dataRowMaxHeight: 48,
          columns: [for (final c in columns) DataColumn(label: Text(c))],
          rows: [for (final r in rows) DataRow(cells: [for (final c in columns) DataCell(Text('${r[c] ?? ''}'))])],
        ),
      );
    }
    return SelectableText(const JsonEncoder.withIndent('  ').convert(value));
  }
}
