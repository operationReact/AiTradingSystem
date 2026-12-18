import 'dart:async';
import 'mind_widgets.dart';
import 'package:flutter/material.dart';
import 'mind_live_format.dart';

enum MindStockBarState {
  completed('COMPLETED', 'Completed', MindPalette.mint),
  pending('PENDING', 'Pending', MindPalette.mint),
  failed('FAILED', 'Failed', MindPalette.red),
  notObserved('NOT_OBSERVED', 'Not observed', MindPalette.muted),
  noClosedBar('NO_CLOSED_BAR', 'No closed bar', MindPalette.muted);

  const MindStockBarState(this.code, this.label, this.color);
  final String code, label;
  final Color color;
  static MindStockBarState parse(Object? raw) => values.firstWhere(
    (v) => v.code == raw,
    orElse: () => throw const FormatException('Unknown stock activity state'),
  );
}

DateTime? _timestamp(Object? raw) {
  if (raw == null) return null;
  if (raw is! String) throw const FormatException('Invalid timestamp');
  final parsed = DateTime.tryParse(raw);
  if (parsed == null) throw const FormatException('Invalid timestamp');
  return parsed.toUtc();
}

class MindStockActivity {
  const MindStockActivity(this.id, this.symbol, this.state, this.accepted,
      this.completed, this.failed);
  final int id;
  final String symbol;
  final MindStockBarState state;
  final DateTime? accepted, completed, failed;

  factory MindStockActivity.parse(Object? raw) {
    if (raw is! Map || raw['instrumentId'] is! int ||
        (raw['instrumentId'] as int) < 1 || raw['symbol'] is! String ||
        (raw['symbol'] as String).trim().isEmpty) {
      throw const FormatException('Invalid stock identity');
    }
    return MindStockActivity(raw['instrumentId'] as int, raw['symbol'] as String,
        MindStockBarState.parse(raw['latestBarState']),
        _timestamp(raw['lastAcceptedAt']), _timestamp(raw['lastCompletedAt']),
        _timestamp(raw['lastFailedAt']));
  }
}

class MindStockActivitySnapshot {
  const MindStockActivitySnapshot(this.asOf, this.startedAt, this.bar, this.stocks);
  final DateTime asOf;
  final DateTime? startedAt, bar;
  final List<MindStockActivity> stocks;

  factory MindStockActivitySnapshot.parse(Object? raw) {
    if (raw is! Map || raw['stocks'] is! List) {
      throw const FormatException('Invalid scanner snapshot');
    }
    final at = _timestamp(raw['asOf']);
    final run = _timestamp(raw['startedAt']);
    final bar = _timestamp(raw['latestClosedBarAt']);
    final rows = raw['stocks'] as List;
    if (at == null || rows.length > 1500 || (run == null && rows.isNotEmpty)) {
      throw const FormatException('Invalid scanner roster');
    }
    final stocks = rows.map(MindStockActivity.parse).toList();
    if (stocks.map((s) => s.id).toSet().length != stocks.length) {
      throw const FormatException('Duplicate stock identity');
    }
    for (final stock in stocks) {
      final valid = switch (stock.state) {
        MindStockBarState.completed => bar != null && stock.completed == bar,
        MindStockBarState.failed => bar != null && stock.failed == bar,
        MindStockBarState.pending => bar != null && stock.accepted == bar &&
            stock.completed != bar && stock.failed != bar,
        MindStockBarState.noClosedBar => bar == null,
        MindStockBarState.notObserved => bar != null && stock.accepted != bar &&
            stock.completed != bar && stock.failed != bar,
      };
      if (!valid) throw const FormatException('Unverified stock receipt');
    }
    return MindStockActivitySnapshot(at, run, bar, List.unmodifiable(stocks));
  }

  bool freshAt(DateTime now) {
    final age = now.toUtc().difference(asOf);
    return age >= const Duration(seconds: -5) && age <= const Duration(seconds: 12);
  }
}

/// Displays only the verified roster and latest-bar receipts, never a mock market.
class MindLiveStockScanner extends StatefulWidget {
  const MindLiveStockScanner({required this.load, required this.onNavigate,
    this.loadResearch, this.refreshInterval = const Duration(seconds: 4), super.key});
  final Future<Object?> Function() load;
  final Future<Object?> Function(int)? loadResearch;
  final ValueChanged<String> onNavigate;
  final Duration refreshInterval;
  @override
  State<MindLiveStockScanner> createState() => _MindLiveStockScannerState();
}

class _MindLiveStockScannerState extends State<MindLiveStockScanner>
    with WidgetsBindingObserver {
  static const _panel = MindPalette.card, _text = MindPalette.text,
      _muted = MindPalette.muted, _cyan = MindPalette.mint;
  static const _pageSize = 20;
  MindStockActivitySnapshot? _snapshot;
  Timer? _timer;
  bool _loading = false, _unavailable = false, _visible = true;
  int _generation = 0, _page = 0;
  int? _selected;
  String _query = '';
  MindStockBarState? _filter;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _start();
  }

  void _start() {
    _timer?.cancel();
    unawaited(_refresh());
    _timer = Timer.periodic(widget.refreshInterval, (_) {
      unawaited(_refresh());
    });
  }

  Future<void> _refresh() async {
    if (!mounted || !_visible || _loading) return;
    _loading = true;
    final generation = _generation;
    try {
      final next = MindStockActivitySnapshot.parse(
        await widget.load().timeout(const Duration(seconds: 8)),
      );
      if (!mounted || !_visible || generation != _generation) return;
      setState(() {
        if (_snapshot?.startedAt != next.startedAt) {
          _selected = null;
          _page = 0;
        }
        _snapshot = next;
        _unavailable = false;
      });
    } catch (_) {
      if (mounted && _visible && generation == _generation) {
        setState(() { _unavailable = true; });
      }
    } finally {
      if (generation == _generation) _loading = false;
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible = state == AppLifecycleState.resumed;
    if (_visible) {
      _start();
    } else {
      _generation++;
      _timer?.cancel();
      _loading = false;
      if (mounted) setState(() {});
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _timer?.cancel();
    super.dispose();
  }

  Widget _line(String label, String value) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 4),
    child: Row(children: [
      Expanded(child: Text(label, style: const TextStyle(color: _muted))),
      Flexible(child: Text(value, textAlign: TextAlign.end,
        style: const TextStyle(color: _text))),
    ]),
  );
  String _at(DateTime? at) => mindMarketTime(at);
  Widget _surface(Widget child) => Material(
    color: _panel, borderRadius: BorderRadius.circular(12),
    child: Padding(padding: const EdgeInsets.all(12), child: child),
  );

  @override
  Widget build(BuildContext context) {
    final snapshot = _snapshot;
    if (snapshot == null) {
      return _surface(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('Market scanner', style: TextStyle(color: _text, fontSize: 18)),
        const SizedBox(height: 8),
        Text(_unavailable ? 'Stock telemetry unavailable' : 'Waiting for fresh stock telemetry',
          style: const TextStyle(color: _muted)),
        const Text('Updates resume automatically', style: TextStyle(color: _muted)),
      ]));
    }
    final stocks = snapshot.stocks;
    final filtered = stocks.where((s) =>
      (_filter == null || s.state == _filter) &&
      (s.symbol.toUpperCase().contains(_query) || s.id.toString().contains(_query)),
    ).toList()..sort((a,b) {
      // Active stocks first (completed, pending, failed), quiet ones last; then by symbol.
      final byState = a.state.index.compareTo(b.state.index);
      return byState != 0 ? byState : a.symbol.compareTo(b.symbol);
    });
    final maxPage = filtered.isEmpty ? 0 : (filtered.length - 1) ~/ _pageSize;
    final page = _page.clamp(0, maxPage).toInt();
    final visible = filtered.skip(page * _pageSize).take(_pageSize).toList();
    MindStockActivity? selected;
    for (final stock in stocks) {
      if (stock.id == _selected) { selected = stock; break; }
    }
    final counts = <MindStockBarState,int>{for (final state in MindStockBarState.values) state: 0};
    for (final stock in stocks) { counts[stock.state] = counts[stock.state]! + 1; }

    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      const Text('Market scanner', style: TextStyle(color: _text, fontSize: 17, fontWeight: FontWeight.w800)),
      const SizedBox(height: 8),
      _surface(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Expanded(child: Text('${counts[MindStockBarState.completed]} evaluated on latest 5-min bar · ${stocks.length} tracked',
            style: const TextStyle(color: _text, fontWeight: FontWeight.w700))),
          Text(snapshot.freshAt(DateTime.now()) && !_unavailable ? '● LIVE' : '● STALE',
            style: TextStyle(color: snapshot.freshAt(DateTime.now()) && !_unavailable
              ? mindLiveMint : MindPalette.yellow, fontSize: 11)),
        ]),
        Text('Bar ${_at(snapshot.bar)} · updated ${_at(snapshot.asOf)}',
          style: const TextStyle(color: _muted, fontSize: 12)),
        const SizedBox(height: 10),
        Wrap(spacing: 6, runSpacing: 6, children: [
          ChoiceChip(label: Text('All ${stocks.length}'), selected: _filter == null,
            onSelected: (_) => setState(() { _filter = null; _page = 0; })),
          for (final state in MindStockBarState.values)
            ChoiceChip(label: Text('${state.label} ${counts[state]}'),
              avatar: Icon(Icons.circle, size: 10, color: state.color),
              selected: _filter == state,
              onSelected: (_) => setState(() { _filter = state; _page = 0; })),
        ]),
      ])),
      const SizedBox(height: 10),
      TextField(onChanged: (value) => setState(() { _query = value.trim().toUpperCase(); _page = 0; }),
        style: const TextStyle(color: _text),
        decoration: const InputDecoration(prefixIcon: Icon(Icons.search, color: _cyan),
          hintText: 'Search symbol or instrument ID', hintStyle: TextStyle(color: _muted))),
      const SizedBox(height: 8),
      if (selected != null) ...[
        const SizedBox(height: 12),
        _surface(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('Stock intelligence · ${selected.symbol}', key: const ValueKey('mind-stock-detail'),
            style: const TextStyle(color: _text, fontWeight: FontWeight.w800, fontSize: 17)),
          _line('Instrument ID', '${selected.id}'),
          _line('Latest bar', selected.state.label),
          _line('Accepted', _at(selected.accepted)),
          _line('Completed', _at(selected.completed)),
          if (selected.failed != null) _line('Failed', _at(selected.failed)),
          if (widget.loadResearch != null)
            _StockRuleReceipts(
              key: ValueKey('research-${selected.id}-${snapshot.startedAt}-${snapshot.bar}-${selected.state.code}'),
              load: widget.loadResearch!, id: selected.id, startedAt: snapshot.startedAt,
              expectedBar: snapshot.bar),
          const Text('Research observations do not establish order qualification or execution.',
            style: TextStyle(color: _muted)),
          TextButton(onPressed: () => widget.onNavigate('decisions'),
            child: const Text('Open decision history')),
          TextButton(onPressed: () => widget.onNavigate('charts'),
            child: const Text('Open chart workspace')),
        ])),
      ],
      const SizedBox(height: 8),
      if (stocks.isEmpty)
        _surface(const Text('No active verified roster reported.', style: TextStyle(color: _muted)))
      else if (visible.isEmpty)
        _surface(const Text('No matching stocks.', style: TextStyle(color: _muted)))
      else _surface(Column(children: [
        for (final stock in visible)
          Material(color: Colors.transparent, child: ListTile(dense: true, visualDensity: VisualDensity.compact,
            key: ValueKey('mind-stock-${stock.id}'),
            onTap: () => setState(() => _selected = stock.id),
            contentPadding: EdgeInsets.zero,
            leading: Icon(Icons.circle, size: 9, color: stock.state.color),
            title: Text(stock.symbol, style: const TextStyle(color: _text, fontWeight: FontWeight.w600)),
            trailing: Text(stock.state.label, style: TextStyle(color: stock.state.color, fontSize: 12)))),
      ])),
      if (maxPage > 0) Row(mainAxisAlignment: MainAxisAlignment.spaceBetween, children: [
        TextButton(onPressed: page == 0 ? null : () => setState(() => _page = page - 1),
          child: const Text('Previous')),
        Text('${page + 1} / ${maxPage + 1}', style: const TextStyle(color: _muted)),
        TextButton(onPressed: page == maxPage ? null : () => setState(() => _page = page + 1),
          child: const Text('Next')),
      ]),

    ]);
  }
}

class _StockRuleReceipts extends StatefulWidget {
  const _StockRuleReceipts({required this.load, required this.id, required this.startedAt,
    required this.expectedBar, super.key});
  final Future<Object?> Function(int) load;
  final int id;
  final DateTime? startedAt, expectedBar;
  @override
  State<_StockRuleReceipts> createState() => _StockRuleReceiptsState();
}

class _StockRuleReceiptsState extends State<_StockRuleReceipts> {
  late Future<Object?> _receipt;
  Timer? _timer;
  Object? _last;
  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 10), (_) {
      if (mounted && ModalRoute.of(context)?.isCurrent != false) setState(_refresh);
    });
  }
  @override
  void dispose() { _timer?.cancel(); super.dispose(); }
  void _refresh() { _receipt = widget.load(widget.id).timeout(const Duration(seconds:8)); }

  @override
  Widget build(BuildContext context) => Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
    const Text('Strategy research', style: TextStyle(color: MindPalette.text, fontWeight: FontWeight.w700)),
    FutureBuilder<Object?>(future: _receipt, builder: (context, snapshot) {
      const style = TextStyle(color: MindPalette.muted);
      if (snapshot.hasData) _last = snapshot.data;
      final raw = _last;
      if (raw == null) return const Text('Waiting for strategy evidence', style: style);
      if (raw is! Map || raw['instrumentId'] != widget.id) {
        return const Text('Strategy evidence unavailable', style: style);
      }
      try {
        if (_timestamp(raw['startedAt']) != widget.startedAt ||
            _timestamp(raw['latestClosedBarAt']) != widget.expectedBar ||
            _timestamp(raw['asOf']) == null) {
          return const Text('Runtime changed; refresh strategy evidence', style: style);
        }
        final batch = raw['latestResearch'];
        if (batch == null) return const Text('No research batch reported', style: style);
        if (batch is! Map || batch['rules'] is! List) throw const FormatException('Invalid research receipt');
        final at = _timestamp(batch['candleAt']);
        final rules = batch['rules'] as List;
        if (at == null || rules.any((r) => r is! Map || r['strategyId'] is! String ||
            !const ['LONG','SHORT'].contains(r['direction']) ||
            !const ['WARMING_UP','NO_OBSERVATION','OBSERVATION'].contains(r['outcome']))) {
          throw const FormatException('Invalid research rules');
        }
        final observed = rules.where((r) => (r as Map)['outcome'] == 'OBSERVATION').toList();
        final warming = rules.where((r) => (r as Map)['outcome'] == 'WARMING_UP').length;
        return ExpansionTile(
          tilePadding: EdgeInsets.zero, childrenPadding: EdgeInsets.zero,
          title: Text('${observed.length} observations · $warming warming up',
            style: const TextStyle(color: MindPalette.text, fontSize: 13)),
          subtitle: Text(mindMarketTime(at), style: style),
          children: [
            for (final rule in rules)
              ListTile(dense: true, visualDensity: VisualDensity.compact, contentPadding: EdgeInsets.zero,
                title: Text('${rule['strategyId']} · ${rule['direction']}',
                  style: const TextStyle(color: MindPalette.text, fontSize: 12)),
                trailing: Text('${rule['outcome']}', style: style)),
          ],
        );
      } catch (_) {
        return const Text('Invalid strategy evidence', style: style);
      }
    }),
  ]);
}
