import 'package:flutter/material.dart';
import 'mind_live_command_center.dart' show MindLivePalette;

/// Live checkpoint projection and on-demand persisted research results.
/// Missing telemetry is deliberately not represented as zero or running.
class MindResearchLivePanel extends StatefulWidget {
  const MindResearchLivePanel({required this.snapshot, required this.connected,
    this.loadResult, super.key});
  final Map<String, dynamic>? snapshot;
  final bool connected;
  final Future<Object?> Function(int)? loadResult;

  @override
  State<MindResearchLivePanel> createState() => _MindResearchLivePanelState();
}

class _MindResearchLivePanelState extends State<MindResearchLivePanel> {
  String _query = '', _filter = 'ALL', _strategyQuery = '';
  int _limit = 12, _strategyLimit = 12, _request = 0;
  int? _selected;
  Map<String, dynamic>? _result;
  bool _loading = false, _error = false;

  Map<String, dynamic> _map(Object? value) =>
      value is Map ? Map<String, dynamic>.from(value) : {};
  List<Map<String, dynamic>> _rows(Object? value) =>
      value is List ? value.whereType<Map>().map(_map).toList() : [];
  String _value(Object? value) => value?.toString() ?? '—';
  String _decimal(Object? value) => value is num ? value.toStringAsFixed(2) : '—';
  String _human(Object? value) => _value(value).replaceAll('_', ' ');
  Color _status(Object? value) => switch (value) {
    'RUNNING' => MindLivePalette.cyan,
    'COMPLETE_UNCERTIFIED' || 'EVIDENCE_AVAILABLE' || 'CONSISTENT_UNCERTIFIED' =>
        MindLivePalette.mint,
    'FAILED' || 'INCOMPLETE_DATA' || 'PARTIAL' || 'UNSTABLE_HOLDOUT' =>
        MindLivePalette.amber,
    _ => MindLivePalette.muted,
  };
  Color _net(Object? value) => value is num
      ? (value > 0 ? MindLivePalette.mint : value < 0 ? MindLivePalette.amber : MindLivePalette.muted)
      : MindLivePalette.muted;
  Widget _panel(Widget child) => Container(
    padding: const EdgeInsets.all(12),
    decoration: BoxDecoration(color: MindLivePalette.panel,
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: MindLivePalette.border)),
    child: child,
  );
  Widget _label(String value) => Text(value,
    style: const TextStyle(color: MindLivePalette.muted, fontSize: 12));
  Widget _heading(String value) => Text(value,
    style: const TextStyle(color: MindLivePalette.text, fontWeight: FontWeight.w800, fontSize: 17));
  Widget _metric(String label, Object? value, Color color) => _panel(Column(
    crossAxisAlignment: CrossAxisAlignment.start, children: [
      _label(label), const SizedBox(height: 5),
      Text(_value(value), style: TextStyle(color: color, fontSize: 20, fontWeight: FontWeight.w800)),
    ]));
  Widget _grid(List<Widget> children) => LayoutBuilder(builder: (_, c) {
    final cols = c.maxWidth >= 720 ? 4 : 2;
    final width = (c.maxWidth - (cols - 1) * 8) / cols;
    return Wrap(spacing: 8, runSpacing: 8, children: [
      for (final child in children) SizedBox(width: width, child: child),
    ]);
  });
  Future<void> _open(int id) async {
    final load = widget.loadResult;
    if (load == null) return;
    final request = ++_request;
    setState(() {
      _selected = id; _result = null; _loading = true; _error = false;
      _strategyLimit = 12; _strategyQuery = '';
    });
    try {
      final data = _map(await load(id));
      if (!mounted || request != _request) return;
      if (data['evaluations'] is! List) throw StateError('Result unavailable');
      setState(() => _result = data);
    } catch (_) {
      if (mounted && request == _request) setState(() => _error = true);
    } finally {
      if (mounted && request == _request) setState(() => _loading = false);
    }
  }

  Widget _evaluation(Map<String, dynamic> e) {
    final dev = _map(e['development']), hold = _map(e['holdout']);
    final diag = _map(e['holdoutDiagnostics']), chronology = _map(e['chronologicalValidation']);
    final folds = _rows(chronology['folds']);
    final buckets = _map(_map(diag['entryRegimes'])['buckets']);
    return _panel(ExpansionTile(
      tilePadding: EdgeInsets.zero, childrenPadding: EdgeInsets.zero,
      title: Text('${e['strategyId']} · ${e['direction']}',
          style: const TextStyle(color: MindLivePalette.text, fontWeight: FontWeight.w700)),
      subtitle: Text('Holdout: ${_decimal(diag['meanNetBps'])} bps · ${_value(hold['trades'])} trades',
          style: TextStyle(color: _net(diag['meanNetBps']), fontSize: 12)),
      children: [
        _label('Development / holdout · net per share, not portfolio returns'),
        _label('Trades: ${_value(dev['trades'])} / ${_value(hold['trades'])}'),
        _label('Win rate: ${_decimal(dev['winRatePercent'])}% / ${_decimal(hold['winRatePercent'])}%'),
        _label('Net per share: ${_decimal(dev['netPnlPerShare'])} / ${_decimal(hold['netPnlPerShare'])}'),
        _label('Profit factor: ${_decimal(dev['profitFactor'])} / ${_decimal(hold['profitFactor'])}'),
        _label('Holdout fees per share: ${_decimal(hold['feesPerShare'])}'),
        _label('Holdout drawdown per share: ${_decimal(hold['maxRealizedDrawdownPerShare'])}'),
        _label('Fees erased ${_value(diag['feeErasedTrades'])} gross-positive trades'),
        const SizedBox(height: 8),
        Text(_human(chronology['assessment']), style: TextStyle(
            color: _status(chronology['assessment']), fontWeight: FontWeight.w700)),
        _label('Positive validation cycles: ${_value(chronology['positiveHoldoutFolds'])} / ${folds.length}'),
        for (final f in folds) _returnRow('Cycle ${f['number']} · ${_value(f['holdoutFrom'])}',
            _map(f['holdout'])['meanNetBps'], _map(f['holdout'])['trades']),
        const SizedBox(height: 8),
        _heading('Holdout market regimes'),
        if (buckets.isEmpty) _label('No regime buckets reported'),
        for (final b in buckets.entries) _returnRow(_human(b.key),
            _map(b.value)['meanNetBps'], _map(b.value)['trades']),
      ],
    ));
  }

  Widget _returnRow(String name, Object? net, Object? count) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 4), child: Column(
      crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Expanded(child: _label(name)),
          Text('${_decimal(net)} bps · ${_value(count)}', style: TextStyle(color: _net(net), fontSize: 12)),
        ]),
        if (net is num) LinearProgressIndicator(
          value: (net.abs() / 100).clamp(0.0, 1.0).toDouble(),
          color: _net(net), backgroundColor: MindLivePalette.border),
      ],
    ));

  Widget _modelReceipt(Map<String, dynamic> model) {
    final score = model['holdoutBrier'];
    final baseline = model['baselineBrier'];
    final comparable = score is num && baseline is num;
    return _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      _heading(_human(model['key'])),
      _label(_human(model['status'])),
      const SizedBox(height: 8),
      _grid([
        _metric('Development trades', model['trainingTrades'], MindLivePalette.cyan),
        _metric('Holdout trades', model['holdoutTrades'], MindLivePalette.violet),
        _metric('Regime parameters', model['regimeParameters'], MindLivePalette.mint),
        _metric('Fallback parameters', model['fallbackParameters'], MindLivePalette.text),
      ]),
      const SizedBox(height: 8),
      _label('Probability error (Brier score; lower is better)'),
      _label('Model: ${score is num ? score.toStringAsFixed(5) : '—'}'),
      _label('Baseline: ${baseline is num ? baseline.toStringAsFixed(5) : '—'}'),
      if (comparable) Text(score < baseline ? 'Below baseline error' :
          score == baseline ? 'Matches baseline error' : 'Above baseline error',
          style: TextStyle(color: score < baseline ? MindLivePalette.mint : MindLivePalette.amber)),
      _label('${_value(model['instruments'])} instruments · ${_value(model['createdAt'])}'),
      if (model['holdoutPreviouslyObserved'] == true)
        _label('Previously observed holdout: exploratory evidence, not independent validation.'),
      _label('Artifact SHA-256: ${_value(model['fingerprint'])}'),
      _label('No model promotion or trading authority.'),
    ]));
  }

  @override
  Widget build(BuildContext context) {
    final research = _map(widget.snapshot?['extendedResearch']);
    final stocks = _rows(research['stocks']);
    final stages = _rows(research['stages']);
    final models = _rows(research['models']);
    final evaluations = research['evaluations'] as num?;
    final target = research['targetEvaluations'] as num?;
    final fraction = target != null && target > 0 && evaluations != null
        ? (evaluations / target).clamp(0.0, 1.0).toDouble() : null;
    final filtered = stocks.where((s) => _value(s['symbol']).toUpperCase().contains(_query.toUpperCase()) &&
        (_filter == 'ALL' || s['state'] == _filter)).toList();
    final result = _result;
    final rules = _rows(result?['evaluations']).where((e) =>
        '${e['strategyId']} ${e['direction']}'.toUpperCase().contains(_strategyQuery.toUpperCase())).toList();
    final candidates = _rows(_map(result?['regimeShortlist'])['candidates']);
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      Row(children: [
        const Icon(Icons.psychology_outlined, color: MindLivePalette.cyan, size: 28),
        const SizedBox(width: 8),
        Expanded(child: _heading('Research & AI Live')),
        Text(widget.connected ? 'LIVE STREAM' : 'DISCONNECTED', style: TextStyle(
            color: widget.connected ? MindLivePalette.mint : MindLivePalette.amber, fontSize: 11)),
      ]),
      _label('Evidence-driven intelligence · no simulated metrics'),
      if (!widget.connected) _label('Last received values may be stale. Reconnecting…'),
      if (widget.snapshot != null) _label('As of ${widget.snapshot!['asOf']}'),
      if (research.isEmpty) _panel(_label('Extended research telemetry not available from server.')),
      if (research.isNotEmpty) ...[
        const SizedBox(height: 10),
        _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          _heading('200-session replay'),
          _label('${_value(research['from'])} → ${_value(research['through'])}'),
          _label('${research['developmentSessions']} development · ${research['holdoutSessions']} holdout'),
          const SizedBox(height: 8),
          Text('${_value(evaluations)} / ${_value(target)} evaluations',
            style: const TextStyle(color: MindLivePalette.cyan, fontWeight: FontWeight.w800, fontSize: 23)),
          const SizedBox(height: 7),
          if (fraction != null) TweenAnimationBuilder<double>(
            tween: Tween<double>(begin: 0, end: fraction),
            duration: MediaQuery.disableAnimationsOf(context)
                ? Duration.zero : const Duration(milliseconds: 450),
            builder: (_, progress, _) => LinearProgressIndicator(value: progress,
                color: MindLivePalette.mint, backgroundColor: MindLivePalette.border),
          ),
          _label('100 direction combinations per instrument · incomplete data remains excluded'),
        ])),
        const SizedBox(height: 8),
        _grid([
          _metric('Completed instruments', research['completed'], MindLivePalette.mint),
          _metric('Running', research['running'], MindLivePalette.cyan),
          _metric('Queued', research['queued'], MindLivePalette.text),
          _metric('Incomplete / failed',
              (research['incomplete'] as num? ?? 0) + (research['failed'] as num? ?? 0), MindLivePalette.amber),
        ]),
        const SizedBox(height: 12),
        _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          _heading('Intelligence pipeline'),
          for (final stage in stages) Padding(padding: const EdgeInsets.symmetric(vertical: 5),
            child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Icon(stage['state'] == 'RUNNING' && widget.connected ? Icons.sync : Icons.hub_outlined,
                  color: _status(stage['state']), size: 18),
              const SizedBox(width: 8),
              Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Text(_human(stage['key']), style: const TextStyle(color: MindLivePalette.text, fontWeight: FontWeight.w700)),
                _label(_value(stage['evidence'])),
                Text(_human(stage['state']), style: TextStyle(color: _status(stage['state']), fontSize: 11)),
              ])),
            ])),
        ])),
        const SizedBox(height: 12),
        _heading('Mathematical learning history'),
        if (models.isEmpty) _label('No persisted statistical model receipt yet.'),
        for (final model in models) _modelReceipt(model),
        const SizedBox(height: 12),
        _heading('Live instrument checkpoints'),
        TextField(onChanged: (s) => setState(() { _query = s; _limit = 12; }),
          style: const TextStyle(color: MindLivePalette.text),
          decoration: const InputDecoration(hintText: 'Search instruments', prefixIcon: Icon(Icons.search))),
        Wrap(spacing: 6, children: [
          for (final state in ['ALL', 'RUNNING', 'COMPLETE_UNCERTIFIED', 'QUEUED', 'INCOMPLETE_DATA', 'FAILED'])
            ChoiceChip(label: Text(_human(state)), selected: _filter == state,
              onSelected: (_) => setState(() { _filter = state; _limit = 12; })),
        ]),
        if (filtered.isEmpty) _label('No matching checkpoints'),
        for (final stock in filtered.take(_limit)) _panel(Column(
          crossAxisAlignment: CrossAxisAlignment.start, children: [
            Row(children: [
              Expanded(child: Text(_value(stock['symbol']), style: const TextStyle(
                color: MindLivePalette.text, fontWeight: FontWeight.w700))),
              Text(_human(stock['state']), style: TextStyle(color: _status(stock['state']), fontSize: 10)),
            ]),
            _label('${_value(stock['evaluations'])} evaluations · ${_value(stock['strategies'])} strategies'),
            _label('Updated ${_value(stock['updatedAt'])}'),
            if (stock['reason'] != null) _label(_human(stock['reason'])),
            if (stock['state'] == 'COMPLETE_UNCERTIFIED' && stock['instrumentId'] is int && widget.loadResult != null)
              TextButton(onPressed: () => _open(stock['instrumentId'] as int),
                  child: Text(_selected == stock['instrumentId'] ? 'Reload results' : 'View all strategy results')),
          ])),
        if (filtered.length > _limit) TextButton(onPressed: () => setState(() => _limit += 12),
            child: const Text('Show more instruments')),
        if (_loading) const LinearProgressIndicator(),
        if (_error) _label('Result unavailable; select the instrument again.'),
        if (result != null) ...[
          const SizedBox(height: 12),
          _heading('${_value(result['symbol'])} · persisted strategy results'),
          _label('${_value(result['from'])} → ${_value(result['to'])} · ${_human(result['status'])}'),
          _label('Bars show absolute mean net bps on a 100 bps scale; color shows sign.'),
          TextField(onChanged: (s) => setState(() { _strategyQuery = s; _strategyLimit = 12; }),
              style: const TextStyle(color: MindLivePalette.text),
              decoration: const InputDecoration(hintText: 'Search strategy ID or direction', prefixIcon: Icon(Icons.search))),
          for (final rule in rules.take(_strategyLimit)) _evaluation(rule),
          if (rules.length > _strategyLimit) TextButton(onPressed: () => setState(() => _strategyLimit += 12),
              child: const Text('Show more strategies')),
          _heading('Development-ranked regime candidates'),
          _label('Holdout outcomes do not change the ranking. Research only.'),
          if (candidates.isEmpty) _label('No preliminary regime candidate reported'),
          for (final candidate in candidates) _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            _label('${candidate['strategyId']} · ${candidate['direction']} · ${_human(candidate['regime'])}'),
            _returnRow('Holdout · ${_human(candidate['holdoutStatus'])}',
              _map(candidate['holdout'])['meanNetBps'], _map(candidate['holdout'])['trades']),
          ])),
        ],
      ],
      const SizedBox(height: 8),
      _label('Owner-private research. No live order authority. Model stages without persisted telemetry are explicitly unavailable.'),
    ]);
  }
}
