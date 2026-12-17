import 'dart:async';
import 'package:flutter/material.dart';
import '../data/mind_broker_preference_repository.dart';
import '../data/mind_paper_portfolio_repository.dart';
import '../data/mind_paper_journal_repository.dart';
import 'mind_live_qualification_panel.dart';
import 'mind_paper_runtime_evidence_panel.dart';

enum MindLiveOperationalView { execution, risk, audit }

/// Existing customer PAPER contracts only. No automatic order action or
/// authorization is inferred from a configured broker or research receipt.
class MindLiveExecutionViews extends StatefulWidget {
  const MindLiveExecutionViews({required this.view, required this.onNavigate,
    this.broker, this.portfolio, this.journal, this.onEquityEvidence, super.key});
  final MindLiveOperationalView view;
  final HttpMindBrokerPreferenceRepository? broker;
  final MindPaperPortfolioRepository? portfolio;
  final MindPaperJournalRepository? journal;
  final ValueChanged<String> onNavigate;
  final VoidCallback? onEquityEvidence;
  @override
  State<MindLiveExecutionViews> createState() => _MindLiveExecutionViewsState();
}

class _MindLiveExecutionViewsState extends State<MindLiveExecutionViews> with WidgetsBindingObserver {
  static const _panel = Color(0xFF102330), _text = Color(0xFFEAF4F8),
      _muted = Color(0xFF8EA7B8), _amber = Color(0xFFFFB547);
  Future<MindExecutionRouting>? _routing;
  Future<MindPaperPortfolio>? _portfolio;
  Future<MindPaperJournal>? _journal;
  Timer? _timer;
  bool _visible=true, _loading=false;
  int _generation=0;
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load();
    _timer=Timer.periodic(const Duration(seconds:15), (_) {
      if(mounted && _visible && !_loading && ModalRoute.of(context)?.isCurrent!=false) setState(_load);
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible=state==AppLifecycleState.resumed;
    if(mounted) setState(() { if(_visible && !_loading) _load(); });
  }

  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didUpdateWidget(covariant MindLiveExecutionViews oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.view != widget.view || oldWidget.broker != widget.broker ||
        oldWidget.portfolio != widget.portfolio || oldWidget.journal != widget.journal) {
      _loading=false;
      _load();
    }
  }

  void _load() {
    if(!_visible || _loading) return;
    _loading=true;
    final generation=++_generation;
    _routing = widget.view == MindLiveOperationalView.execution
        ? widget.broker?.routing().timeout(const Duration(seconds: 10)) : null;
    _portfolio = widget.portfolio?.load().timeout(const Duration(seconds: 10));
    _journal = widget.view == MindLiveOperationalView.audit
        ? widget.journal?.load().timeout(const Duration(seconds: 10)) : null;
    final reads=<Future<Object?>>[?_routing, ?_portfolio, ?_journal];
    unawaited(Future.wait<void>(reads.map((future)=>future.then<void>((_) {},onError:(Object _, StackTrace _) {}))).then((_) {
      if(mounted && generation==_generation) _loading=false;
    }));
  }
  Widget _line(String label, String value) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 5),
    child: Row(children: [
      Expanded(child: Text(label, style: const TextStyle(color: _muted))),
      Flexible(child: Text(value, textAlign: TextAlign.end, style: const TextStyle(color: _text))),
    ]),
  );
  Widget _section(String title, List<Widget> rows) => Container(
    margin: const EdgeInsets.only(bottom: 10), padding: const EdgeInsets.all(14),
    decoration: BoxDecoration(color: _panel, borderRadius: BorderRadius.circular(12)),
    child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      Text(title, style: const TextStyle(color: _text, fontSize: 16, fontWeight: FontWeight.w800)),
      const SizedBox(height: 8), ...rows,
    ]),
  );

  Widget _loadSection<T>(String title, Future<T>? future, List<Widget> Function(T) rows) {
    if (future == null) {
      return _section(title, const [
        Text('Data source not connected', style: TextStyle(color: _amber)),
      ]);
    }
    return FutureBuilder<T>(future: future, builder: (context, snapshot) {
      if (!_visible) return _section(title, const [Text('Evidence paused while app is inactive', style: TextStyle(color: _muted))]);
      if (snapshot.connectionState != ConnectionState.done && snapshot.data == null) {
        return _section(title, const [Text('Loading server evidence', style: TextStyle(color: _muted))]);
      }
      final data = snapshot.data;
      if (snapshot.hasError || data == null) {
        return _section(title, const [
          Text('Server evidence unavailable', style: TextStyle(color: _amber)),
        ]);
      }
      return _section(title, [
        if(snapshot.connectionState != ConnectionState.done)
          const Text('Refreshing previous server evidence…',style:TextStyle(color:_amber)),
        ...rows(data),
      ]);
    });
  }

  @override
  Widget build(BuildContext context) {
    final name = switch (widget.view) {
      MindLiveOperationalView.execution => 'Execution Center',
      MindLiveOperationalView.risk => 'Risk Center',
      MindLiveOperationalView.audit => 'Performance & Audit',
    };
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      Row(children: [
        Expanded(child: Text(name, style: const TextStyle(color: _text, fontSize: 19, fontWeight: FontWeight.w800))),
        IconButton(onPressed: () => setState(_load), tooltip: 'Refresh PAPER evidence',
          icon: const Icon(Icons.refresh, color: _text)),
      ]),
      const Text('Virtual PAPER records only. Automated research-to-order dispatch is not certified by this view.',
        style: TextStyle(color: _amber)),
      const SizedBox(height: 12),
      if(widget.view == MindLiveOperationalView.execution) ...[
        TextButton.icon(onPressed: () => widget.onNavigate('derivatives'),
          icon: const Icon(Icons.autorenew), label: const Text('Options PAPER automation')),
        if(widget.onEquityEvidence!=null) TextButton.icon(onPressed: widget.onEquityEvidence,
          icon:const Icon(Icons.insights_outlined),label:const Text('Equity experimental PAPER results')),
        const Text('Positional (Swing) rooms hold across sessions until target, stop or expiry day.',style:TextStyle(color:_amber)),
      ],
      if (widget.broker != null) MindPaperRuntimeEvidencePanel(
        key: const ValueKey('mind-automatic-paper-evidence'),
        load: (room) => widget.broker!.api.getJson('/api/customer/mind/v1/paper-runtime-evidence',
          query: room == null ? const <String,String>{} : {'roomId':room}),
      ),
      if (widget.view == MindLiveOperationalView.execution) ...[
        TextButton.icon(onPressed: () => widget.onNavigate('derivatives'),
          icon: const Icon(Icons.autorenew), label: const Text('Options PAPER automation')),
        _loadSection<MindExecutionRouting>('Server execution routing', _routing, (r) => [
          _line('Selected broker', r.selectedBroker),
          _line('Trading mode', r.tradingMode),
          _line('Execution mode', r.executionMode),
          _line('Destination', r.destination),
          _line('Funded intraday PAPER rooms', '${r.fundedIntradayPaperRooms}'),
          _line('Order dispatch authorized', 'No (server contract)'),
          TextButton(onPressed: () => widget.onNavigate('settings'), child: const Text('Manage broker preferences')),
          TextButton(onPressed: () => widget.onNavigate('trading-rooms'), child: const Text('Open trading rooms')),
        ]),
        _loadSection<MindPaperPortfolio>('Virtual execution rooms', _portfolio, (p) => [
          _line('As of (UTC)', p.generatedAt.toUtc().toIso8601String()),
          _line('Funded rooms', '${p.fundedRooms}'),
          if (p.rooms.isEmpty) const Text('No funded PAPER rooms reported', style: TextStyle(color: _muted)),
          for (final room in p.rooms) ...[
            _line(room.name, room.paused ? 'PAUSED' : 'NOT PAUSED'),
            _line('Available virtual cash', formatPaise(room.availableCashPaise)),
            _line('Open positions', '${p.roomPositionCount(room)}'),
          ],
        ]),
        if (widget.broker != null)
          _loadSection<MindPaperPortfolio>('Decision qualification', _portfolio, (p) => [
            MindLiveQualificationPanel(
              rooms: p.rooms,
              loadDecisions: () => widget.broker!.api.getJson('/api/customer/mind/v1/live-decisions', query: {'limit':'50'}),
              qualify: (signal,room) => widget.broker!.api.getJson('/api/customer/mind/v1/live-decisions/$signal/qualification', query: {'roomId':room}),
            ),
          ]),
      ] else if (widget.view == MindLiveOperationalView.risk) ...[
        _loadSection<MindPaperPortfolio>('Cash-equity PAPER risk policy', _portfolio, (p) => [
          _line('As of (UTC)', p.generatedAt.toUtc().toIso8601String()),
          if (p.policy.isEmpty) const Text('Risk policy values not reported', style: TextStyle(color: _amber)),
          for (final (label,value) in p.policy) _line(label,value),
          TextButton(onPressed: () => widget.onNavigate('derivatives'), child: const Text('Options PAPER controls and risk evidence')),
          _line('Stale or missing marks', '${p.staleOrMissingMarks}'),
          _line('Gross exposure', p.grossExposurePercent == null ? 'Not reported' : '${p.grossExposurePercent!.toStringAsFixed(2)}%'),
          TextButton(onPressed: () => widget.onNavigate('risk'), child: const Text('Open existing risk controls')),
        ]),
      ] else ...[
        _loadSection<MindPaperPortfolio>('Virtual positions and P&L', _portfolio, (p) => [
          _line('As of (UTC)', p.generatedAt.toUtc().toIso8601String()),
          _line('Available cash', formatPaise(p.availableCashPaise)),
          _line('Realized P&L', formatPaise(p.realizedPnlPaise)),
          _line('Unrealized P&L', p.unrealizedPnlPaise == null ? 'Not reported' : formatPaise(p.unrealizedPnlPaise!)),
          _line('Positions', '${p.positionCount}'),
           if (!p.optionsCoverageReported) const Text('Equity inventory only; option coverage not reported.', style: TextStyle(color: _amber)),
           if (!p.inventoryComplete) const Text('Inventory incomplete; valuation withheld.', style: TextStyle(color: _amber)),
          for (final position in p.positions.take(20))
            _line(position.tradingSymbol, '${position.quantity} · ${position.markState}'),
           for (final position in p.optionPositions.take(20))
             _line('${position.instrumentKey} ${position.optionType}', '${position.quantity} · ${position.markState}'),
          TextButton(onPressed: () => widget.onNavigate('portfolio'), child: const Text('Open full portfolio')),
        ]),
        _loadSection<MindPaperJournal>('Cash-equity decision and execution receipts', _journal, (j) => [
          _line('As of (UTC)', j.generatedAt.toUtc().toIso8601String()),
          TextButton(onPressed: () => widget.onNavigate('derivatives'), child: const Text('Options worker and fill receipts')),
          _line('Cycles', '${j.performance.cycles}'),
          _line('Fills', '${j.performance.fills}'),
          _line('Closed trades', '${j.performance.closedTrades}'),
          _line('Rejected or blocked', '${j.performance.blocked}'),
          if (j.performance.sampleTooSmall)
            Text('Insufficient sample: minimum ${j.performance.minimumMeaningfulSample} closed trades',
              style: const TextStyle(color: _amber)),
          for (final cycle in j.cycles.take(10))
            _line('${cycle.tradingSymbol} · ${cycle.strategyCode}', cycle.outcome.label),
          TextButton(onPressed: () => widget.onNavigate('journal'), child: const Text('Open full decision journal')),
          TextButton(onPressed: () => widget.onNavigate('performance'), child: const Text('Open performance')),
        ]),
      ],
    ]);
  }
}
