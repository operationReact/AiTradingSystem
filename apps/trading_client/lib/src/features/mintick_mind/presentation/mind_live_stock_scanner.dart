import 'dart:async';
import 'package:flutter/material.dart';

enum MindStockBarState {
  completed('COMPLETED', 'Completed', Color(0xFF00E5A0)),
  pending('PENDING', 'Pending', Color(0xFF00CFFF)),
  failed('FAILED', 'Failed', Color(0xFFFF5268)),
  notObserved('NOT_OBSERVED', 'Not observed', Color(0xFF8EA7B8)),
  noClosedBar('NO_CLOSED_BAR', 'No closed bar', Color(0xFF8EA7B8));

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
  static const _panel = Color(0xFF102330), _text = Color(0xFFEAF4F8),
      _muted = Color(0xFF8EA7B8), _cyan = Color(0xFF00CFFF);
  static const _pageSize = 100;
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
      if (mounted && _snapshot != null && !_snapshot!.freshAt(DateTime.now())) {
        setState(() => _snapshot = null);
      }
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
        setState(() { _snapshot = null; _unavailable = true; });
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
      if (mounted) setState(() { _snapshot = null; _selected = null; });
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
  String _at(DateTime? at) => at?.toIso8601String() ?? 'Not reported';
  Widget _surface(Widget child) => Container(
    padding: const EdgeInsets.all(12),
    decoration: BoxDecoration(color: _panel, borderRadius: BorderRadius.circular(12)),
    child: child,
  );

  @override
  Widget build(BuildContext context) {
    final snapshot = _snapshot;
    if (snapshot == null || !snapshot.freshAt(DateTime.now())) {
      return _surface(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('Market scanner', style: TextStyle(color: _text, fontSize: 18)),
        const SizedBox(height: 8),
        Text(_unavailable ? 'Stock telemetry unavailable' : 'Waiting for fresh stock telemetry',
          style: const TextStyle(color: _muted)),
        TextButton(onPressed: () => unawaited(_refresh()), child: const Text('Retry')),
      ]));
    }
    final stocks = snapshot.stocks;
    final filtered = stocks.where((s) =>
      (_filter == null || s.state == _filter) &&
      (s.symbol.toUpperCase().contains(_query) || s.id.toString().contains(_query)),
    ).toList()..sort((a,b) => a.symbol.compareTo(b.symbol));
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
      const Text('Market scanner', style: TextStyle(color: _text, fontSize: 18, fontWeight: FontWeight.w800)),
      const SizedBox(height: 8),
      _surface(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _line('Verified roster', '${stocks.length}'),
        _line('Latest closed bar (UTC)', _at(snapshot.bar)),
        _line('Server snapshot (UTC)', _at(snapshot.asOf)),
        const Text('Completion is a processing receipt, not a trade signal.',
          style: TextStyle(color: _muted, fontSize: 12)),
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
          _line('Last accepted (UTC)', _at(selected.accepted)),
          _line('Last completed (UTC)', _at(selected.completed)),
          _line('Last failed (UTC)', _at(selected.failed)),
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
      else
        LayoutBuilder(builder: (context, constraints) => GridView.builder(
          shrinkWrap: true, physics: const NeverScrollableScrollPhysics(),
          gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
            crossAxisCount: constraints.maxWidth >= 800 ? 8 : constraints.maxWidth >= 500 ? 5 : 3,
            childAspectRatio: 2.5, crossAxisSpacing: 5, mainAxisSpacing: 5),
          itemCount: visible.length,
          itemBuilder: (context, index) {
            final stock = visible[index];
            return Semantics(button: true, label: '${stock.symbol}, ${stock.state.label}',
              child: Material(color: _panel, shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(6), side: BorderSide(color: stock.state.color)),
                child: InkWell(key: ValueKey('mind-stock-${stock.id}'),
                  onTap: () => setState(() => _selected = stock.id),
                  child: Padding(padding: const EdgeInsets.all(4),
                    child: Center(child: Text(stock.symbol, overflow: TextOverflow.ellipsis,
                      maxLines: 1, style: TextStyle(color: stock.state.color, fontSize: 11,
                        fontWeight: FontWeight.w700)))))));
          },
        )),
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
  @override
  void initState() { super.initState(); _refresh(); }
  void _refresh() { _receipt = widget.load(widget.id).timeout(const Duration(seconds:8)); }

  @override
  Widget build(BuildContext context) => Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
    Row(children: [
      const Expanded(child: Text('Strategy research receipts', style: TextStyle(color: Color(0xFFEAF4F8), fontWeight: FontWeight.w700))),
      IconButton(onPressed: () => setState(_refresh), tooltip: 'Refresh strategy receipts',
        icon: const Icon(Icons.refresh, color: Color(0xFF00CFFF))),
    ]),
    FutureBuilder<Object?>(future: _receipt, builder: (context, snapshot) {
      const style = TextStyle(color: Color(0xFF8EA7B8));
      if (snapshot.connectionState != ConnectionState.done) return const Text('Loading strategy evidence', style: style);
      final raw = snapshot.data;
      if (snapshot.hasError || raw is! Map || raw['instrumentId'] != widget.id) {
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
        return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text(at == widget.expectedBar ? 'Latest closed-bar research' : 'Research for a different bar', style: style),
          Text('Bar (UTC): ${at.toIso8601String()}', style: style),
          for (final rule in rules)
            ListTile(dense: true, contentPadding: EdgeInsets.zero,
              title: Text('${rule['strategyId']} · ${rule['direction']}', style: const TextStyle(color: Color(0xFFEAF4F8))),
              subtitle: Text('${rule['outcome']}', style: style)),
        ]);
      } catch (_) {
        return const Text('Invalid strategy evidence', style: style);
      }
    }),
  ]);
}
