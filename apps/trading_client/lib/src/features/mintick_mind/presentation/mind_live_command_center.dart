import 'dart:async';
import 'mind_widgets.dart';
import 'dart:math' as math;
import 'package:flutter/material.dart';
import 'mind_live_stock_scanner.dart';
import 'mind_trendlyne_panel.dart';
import 'mind_research_runtime_evidence_panel.dart';
import 'mind_history_ingestion_panel.dart';
import 'mind_live_execution_views.dart';
import 'mind_paper_runtime_evidence_panel.dart';
import 'mind_trendlyne_research_panel.dart';
import '../../trading_rooms/data/customer_market_repository.dart' show HttpCustomerMarketRepository;
import '../../trading_rooms/presentation/trendlyne_dashboard_page.dart';
import 'mind_live_format.dart';
import 'mind_fno_worker_summary.dart';
import '../data/mind_fno_auto_paper_repository.dart';
import '../data/mind_broker_preference_repository.dart';
import '../data/mind_paper_portfolio_repository.dart';
import '../data/mind_paper_journal_repository.dart';

/// Operational palette, scoped to the new live workspace only.
abstract final class MindLivePalette {
  static const background = MindPalette.background;
  static const panel = MindPalette.card;
  static const border = MindPalette.border;
  static const mint = MindPalette.mint;
  static const cyan = MindPalette.mint;
  static const violet = MindPalette.mint;
  static const text = MindPalette.text;
  static const muted = MindPalette.muted;
  static const amber = MindPalette.yellow;
  static const red = MindPalette.red;
}

/// Server evidence only. Missing fields remain null, not zero.
class MindLiveSnapshot {
  MindLiveSnapshot._(this.raw, this.asOf);
  final Map<String, dynamic> raw;
  final DateTime asOf;

  factory MindLiveSnapshot.parse(Object? input) {
    if (input is! Map<String, dynamic> || input['state'] is! String ||
        input['asOf'] is! String) {
      throw const FormatException('Invalid Mind runtime status');
    }
    final at = DateTime.tryParse(input['asOf'] as String);
    if (at == null) throw const FormatException('Invalid runtime timestamp');
    return MindLiveSnapshot._(Map.unmodifiable(input), at.toUtc());
  }

  String get state => raw['state'] as String;
  /// Automatic startup is separate from measured data flow and order eligibility.
  String? automaticResearchLabel(DateTime now) {
    if (!freshAt(now)) return null;
    final automation = raw['automaticResearch'];
    if (automation is! Map || automation['enabled'] is! bool) return null;
    if (automation['enabled'] == false) return 'Automatic research disabled';
    final checkedAt = automation['checkedAt'];
    final at = checkedAt is String ? DateTime.tryParse(checkedAt) : null;
    if (at == null) return 'Automatic research enabled · awaiting worker';
    final age = now.toUtc().difference(at.toUtc());
    if (age < const Duration(seconds: -5) || age > const Duration(seconds: 75)) {
      return 'Automatic research · worker status stale';
    }
    return switch (automation['state']) {
      'WAITING_FOR_SESSION' => 'Automatic research · waiting for market session',
      'RUNTIME_DISABLED' => 'Automatic research blocked · runtime disabled',
      'OWNER_OR_MODE_BLOCKED' => 'Automatic research blocked · account or PAPER mode',
      'MONITORING' => 'Automatic research worker monitoring · PAPER only',
      'WORKER_BLOCKED' => 'Automatic research blocked · worker will recheck',
      _ => 'Automatic research · status unverified',
    };
  }

  String? get provider => raw['activeDataProvider'] is String
      ? raw['activeDataProvider'] as String : null;
  Object? field(String group, String name) {
    final part = raw[group];
    return part is Map<String, dynamic> ? part[name] : null;
  }
  num? count(String name, [String? group]) {
    final v = group == null ? raw[name] : field(group, name);
    return v is num && v.isFinite && v >= 0 ? v : null;
  }
  bool freshAt(DateTime now) {
    final age = now.toUtc().difference(asOf);
    return age >= const Duration(seconds: -5) && age <= const Duration(seconds: 12);
  }

  double? rateSince(MindLiveSnapshot? previous,String name,[String? group]) {
    if(previous==null||!sameRun(previous)||!streaming||!previous.streaming)return null;
    final a=count(name,group),b=previous.count(name,group);
    final elapsed=asOf.difference(previous.asOf).inMilliseconds;
    if(a==null||b==null||a<b||elapsed<=0||elapsed>12000)return null;
    return (a-b)*1000/elapsed;
  }

  bool get streaming => state == 'STREAMING' && provider != null;
  bool sameRun(MindLiveSnapshot previous) => provider == previous.provider &&
      raw['startedAt'] is String && raw['startedAt'] == previous.raw['startedAt'] &&
      asOf.isAfter(previous.asOf);
  bool increased(MindLiveSnapshot? previous, String name, [String? group]) {
    if (previous == null || !sameRun(previous)) return false;
    final a = count(name, group), b = previous.count(name, group);
    return a != null && b != null && a > b;
  }

  String? configured(String capability, String role) {
    final routes = raw['capabilityPolicy'];
    if (routes is! List) return null;
    for (final route in routes) {
      if (route is Map && route['capability'] == capability && route[role] is String) {
        return route[role] as String;
      }
    }
    return null;
  }
}

class MindLiveCommandCenter extends StatefulWidget {
  const MindLiveCommandCenter({required this.load, required this.onNavigate,
    required this.onDesignLab, this.loadStocks, this.loadStockResearch, this.broker, this.portfolio, this.journal, this.ingestionEvents, this.startIngestion, this.loadResearchResult,
    this.loadTrendlyneStatus, this.verifyTrendlyne, this.loadResearchEvidence,
    this.fnoAutomation,
    this.refreshInterval = const Duration(seconds: 2), this.compactNavigation = false, this.diagnosticsOnly = false, this.showLegacyPreview = true,
    super.key});
  final Future<Object?> Function() load;
  final ValueChanged<String> onNavigate;
  final VoidCallback onDesignLab;
  final Future<Object?> Function()? loadStocks;
  final Future<Object?> Function()? loadTrendlyneStatus;
  final Future<Object?> Function()? loadResearchEvidence;
  final Future<Object?> Function()? verifyTrendlyne;
  final Future<Object?> Function(int)? loadStockResearch;
  final HttpMindBrokerPreferenceRepository? broker;
  final MindFnoAutoPaperRepository? fnoAutomation;
  final MindPaperPortfolioRepository? portfolio;
  final MindPaperJournalRepository? journal;
  final Duration refreshInterval;
  final bool compactNavigation, diagnosticsOnly, showLegacyPreview;
  final Stream<Map<String, dynamic>> Function()? ingestionEvents;
  final Future<Object?> Function()? startIngestion;
  final Future<Object?> Function(int)? loadResearchResult;

  @override
  State<MindLiveCommandCenter> createState() => _MindLiveCommandCenterState();
}

class _MindLiveCommandCenterState extends State<MindLiveCommandCenter>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  MindLiveSnapshot? _current, _previous;
  Timer? _timer;
  bool _loading = false, _error = false, _visible = true;
  int _view = 0;
  late final AnimationController _motion = AnimationController(vsync: this,
      duration: const Duration(milliseconds: 1450));

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    if (widget.diagnosticsOnly) _view = 3;
    _start();
  }

  void _start() {
    _timer?.cancel();
    unawaited(_refresh());
    _timer = Timer.periodic(widget.refreshInterval, (_) {
      // A hanging network request must not leave the last pulse running.
      if (mounted && _current != null && !_fresh) _motion.stop();
      if (mounted && ModalRoute.of(context)?.isCurrent!=false) unawaited(_refresh());
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible = state == AppLifecycleState.resumed;
    if (_visible) {
      if (_view != 8) _start();
    } else {
      _timer?.cancel();
      _motion.stop();
      if (mounted) setState(() { _previous = null; });
    }
  }

  bool get _fresh => !_error && _current?.freshAt(DateTime.now()) == true;
  bool get _flowing => _visible && _fresh && _current?.streaming == true &&
      _current?.increased(_previous, 'frames', 'feed') == true &&
      (_current?.count('fresh', 'feed') ?? 0) > 0;

  Future<void> _refresh() async {
    if (!mounted || !_visible || _loading || _view == 8) return;
    _loading = true;
    try {
      final next = MindLiveSnapshot.parse(await widget.load().timeout(const Duration(seconds: 8)));
      if (!mounted || !_visible) return;
      setState(() {
        _previous = _current;
        _current = next;
        _error = false;
      });
    } catch (_) {
      if (!mounted || !_visible) return;
      setState(() { _previous = null; _error = true; });
    } finally {
      _loading = false;
      if (mounted) {
        if (_flowing && !MediaQuery.disableAnimationsOf(context)) {
          if (!_motion.isAnimating) _motion.repeat();
        } else {
          _motion.stop();
        }
      }
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _timer?.cancel();
    _motion.dispose();
    super.dispose();
  }

  String _number(num? value, {int decimals = 0}) =>
      value == null ? '—' : value.toStringAsFixed(decimals);
  num? _count(String name, [String? group]) => _fresh ? _current?.count(name, group) : null;
  String _n(String name, [String? group]) => _number(_count(name, group));
  String _latency(String group, String name) {
    final raw = _fresh ? _current?.field(group, name) : null;
    if (raw is! Map || raw['samples'] is! num || (raw['samples'] as num) <= 0) return '—';
    final bound = raw['p99UpperBoundMs'];
    return bound is num && bound.isFinite && bound >= 0 ? '≤${bound.toStringAsFixed(0)} ms' : '—';
  }
  String _broker(String? name) => switch (name) {
    'UPSTOX' => 'Upstox', 'ANGEL_ONE' => 'Angel One', 'FLATTRADE' => 'Flattrade', _ => 'Not reported',
  };
  bool _changed(String name, [String? group]) => _fresh &&
      _current?.streaming == true && _current?.increased(_previous, name, group) == true;

  Widget _panel(Widget child, {Color? accent, VoidCallback? onTap}) => Material(
    color: MindLivePalette.panel,
    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16),
        side: BorderSide(color: accent?.withValues(alpha: .65) ?? MindLivePalette.border)),
    clipBehavior: Clip.antiAlias,
    child: InkWell(onTap: onTap, child: Padding(padding: const EdgeInsets.all(14), child: child)),
  );

  Widget _label(String s) => Text(s, style: const TextStyle(color: MindLivePalette.muted, fontSize: 12));
  Widget _heading(String s) => Text(s, style: const TextStyle(color: MindLivePalette.text,
      fontSize: 16, fontWeight: FontWeight.w800));
  Widget _metric(String label, String value, {Color color = MindLivePalette.text}) => _panel(
      Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _label(label), const SizedBox(height: 6),
        Text(value, style: TextStyle(color: color, fontSize: 23, fontWeight: FontWeight.w800,
            fontFeatures: const [FontFeature.tabularFigures()])),
      ]));
  Widget _metrics(List<Widget> items) => LayoutBuilder(builder: (context, c) {
    final cols = c.maxWidth >= 760 ? 4 : 2;
    final w = (c.maxWidth - (cols - 1) * 8) / cols;
    return Wrap(spacing: 8, runSpacing: 8, children: [
      for (final item in items) SizedBox(width: w, child: item),
    ]);
  });

  Widget _node(String title, String detail, IconData icon, bool active, {Color? color}) {
    final c = active ? (color ?? MindLivePalette.mint) : MindLivePalette.muted;
    return _panel(Row(children: [
      Icon(icon, color: c, size: 25), const SizedBox(width: 12),
      Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _heading(title), const SizedBox(height: 4), _label(detail),
      ])),
      Icon(active ? Icons.radio_button_checked : Icons.radio_button_unchecked, color: c, size: 15),
    ]), accent: active ? c : null);
  }

  Widget _connector(bool active) => SizedBox(height: 25, width: double.infinity,
    child: AnimatedBuilder(animation: _motion, builder: (context, _) => CustomPaint(
      painter: _FlowPainter(active && _motion.isAnimating, _motion.value,
          active ? MindLivePalette.cyan : MindLivePalette.border),
    )));

  Widget _pipeline() {
    final s = _current;
    final primary = _broker(s?.configured('LIVE_EQUITY', 'primary'));
    final fallback = _broker(s?.configured('LIVE_EQUITY', 'fallback'));
    final candles = _changed('received', 'candles');
    final evaluation = _changed('completed', 'processing');
    final signals = _changed('persistedSignals');
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      _heading('Live processing pipeline'), const SizedBox(height: 10),
      Row(children: [
        Expanded(child: _node(primary, 'Configured primary', Icons.sensors, _flowing && s?.provider == s?.configured('LIVE_EQUITY','primary'), color: MindLivePalette.cyan)),
        const SizedBox(width: 8),
        Expanded(child: _node(fallback, 'Configured fallback', Icons.swap_horiz, _flowing && s?.provider == s?.configured('LIVE_EQUITY','fallback'), color: MindLivePalette.cyan)),
      ]),
      _connector(_flowing),
      _node('Market data gateway', 'Observed stocks ${_n('observed', 'feed')} · frames ${_n('frames', 'feed')}', Icons.hub_outlined, _flowing, color: MindLivePalette.cyan),
      _connector(candles),
      _node('Candle engine', 'Received minutes ${_n('received', 'candles')} · missing ${_n('missing', 'candles')}', Icons.candlestick_chart_outlined, candles),
      _connector(evaluation),
      _panel(Column(children: [
        SizedBox(height: 126, width: double.infinity, child: AnimatedBuilder(
          animation: _motion, builder: (context, _) => CustomPaint(
            painter: _CorePainter(_motion.value, evaluation && _motion.isAnimating)))),
        const Text('MintTick Mind', style: TextStyle(color: MindLivePalette.text,
            fontSize: 24, fontWeight: FontWeight.w800)),
        const SizedBox(height: 5),
        _label('Rule evaluations ${_n('evaluatedRules')} · observations ${_n('researchObservations')}'),
      ]), accent: evaluation ? MindLivePalette.violet : null),
      _connector(signals),
      _node('Research signal ledger', 'Persisted ${_n('persistedSignals')} · withheld ${_n('withheldSignals')}', Icons.storage_outlined, signals),
      _connector(false),
      _node('Risk & execution qualification', 'Automated research-to-order integration not verified', Icons.shield_outlined, false),
      _connector(false),
      _node('PAPER execution', 'Virtual trading · real-money dispatch not enabled by this view', Icons.account_balance_wallet_outlined, false),
    ]);
  }

  Widget _coverage() {
    final target = _count('target');
    final fresh = _count('fresh', 'feed');
    final latest = _count('completed','latestClosedBarCoverage');
    final roster = _count('rosterSize','latestClosedBarCoverage');
    final fraction = latest != null && roster != null && roster > 0
        ? (latest / roster).clamp(0.0, 1.0).toDouble() : null;
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      _heading('Stock coverage'), const SizedBox(height: 10),
      _metrics([
        _metric('Requested', _n('subscriptions','feed')),
        _metric('Receiving prices', '${_number(fresh)} / ${_number(target)}'),
        _metric('Observed', _n('observed','feed')),
        _metric('Evaluated this run', _n('instrumentsEvaluated','processing')),
      ]),
      const SizedBox(height: 10),
      _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _heading('Latest closed-bar coverage'), const SizedBox(height: 12),
        Text('${_number(latest)} / ${_number(roster)}', key: const ValueKey('mind-live-closed-bar'),
            style: const TextStyle(color: MindLivePalette.text,fontSize: 28,fontWeight: FontWeight.w800)),
        const SizedBox(height: 10),
        if (fraction != null) LinearProgressIndicator(value: fraction, color: MindLivePalette.mint,
            backgroundColor: MindLivePalette.border),
        const SizedBox(height: 8),
        _label('Per-bar totals from the server. Open Scanner for individual stock receipts.'),
      ])),
      const SizedBox(height: 10),
      _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _heading('500-stock milestone · 1,500 roadmap'),
        _label('Capacity targets are not proof of live coverage.'),
      ])),
      const SizedBox(height: 10),
      if (widget.loadStocks != null) TextButton.icon(onPressed: () => setState(() => _view=4),
        icon: const Icon(Icons.grid_view), label: const Text('Open market scanner')),
      _link('Chart Intelligence', 'Existing research view', 'charts', Icons.show_chart),
    ]);
  }

  Widget _processing() => Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
    _heading('Processing monitor'), const SizedBox(height: 10),
    _metrics([
      _metric('Frames received', _n('frames','feed')),
      _metric('Frames/sec · interval', _number(_fresh ? _current?.rateSince(_previous,'frames','feed') : null,decimals:1)),
      _metric('Bars/sec · interval', _number(_fresh ? _current?.rateSince(_previous,'completed','processing') : null,decimals:1)),
      _metric('Completed bars', _n('completed','processing')),
      _metric('Queue pending', _n('pending','processing')),
      _metric('P99 compute bound', '${_n('p99UpperBoundMs','performance')} ms'),
      _metric('P99 trade → receipt', _latency('candles','tradeToReceipt')),
      _metric('P99 receipt → Mind', _latency('candles','receiptToMind')),
      _metric('P99 minute close → receipt', _latency('candles','minuteCloseToReceipt')),
      _metric('P99 queue wait', _latency('performance','queueWait')),
      _metric('P99 bar close → completion', _latency('performance','closedBarToCompletion')),
      _metric('Bars/sec · lifetime', _number(_count('completedPerSecond','performance'),decimals:2)),
      _metric('Rule evaluations', _n('evaluatedRules')),
      _metric('Failed evaluations', _n('failed','processing'),color: MindLivePalette.amber),
      _metric('Overloaded', _n('overloaded','processing')),
    ]),
    const SizedBox(height: 12),
    _heading('Storage & research'), const SizedBox(height: 10),
    _metrics([
      _metric('Candles inserted', _n('canonicalCandlesInserted')),
      _metric('Storage errors', _n('canonicalStorageErrors')),
      _metric('Signals persisted', _n('persistedSignals')),
      _metric('Signal errors', _n('signalPersistenceFailures')),
    ]),
    const SizedBox(height: 12),
    _link('Decision Explorer', 'Existing evidence and decision history', 'decisions', Icons.track_changes),
  ]);

  Widget _health() => Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
    _heading('Provider & system health'), const SizedBox(height: 10),
    _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      _heading('Active source: ${_broker(_fresh ? _current?.provider : null)}'),
      _label('Configured routes are not failover certification.'),
      const SizedBox(height: 10),
      _label('Runtime state: ${_fresh ? _current!.state : 'Not verified'}'),
      _label('Installed adapters: ${_fresh && _current!.raw['installedLiveAdapters'] is List ? (_current!.raw['installedLiveAdapters'] as List).whereType<String>().map(_broker).join(', ') : 'Not reported'}'),
    ])),
    const SizedBox(height: 10),
    _metrics([
      _metric('Reconnects', _n('reconnects','feed')),
      _metric('Rejected ticks', _n('rejected','feed')),
      _metric('Missing minutes', _n('missing','candles')),
      _metric('Session recoveries', _n('sessionRecoveries','candles')),
      _metric('JVM CPU %', _number(_count('processCpuPercent','performance'),decimals:1)),
      _metric('Heap MiB', _number(_count('heapUsedBytes','performance') == null ? null : _count('heapUsedBytes','performance')! / 1048576,decimals:1)),
    ]),
    const SizedBox(height: 10),
    _link('Data & implementation coverage','Audited feature readiness','coverage',Icons.fact_check_outlined),
  ]);

  Widget _link(String title, String subtitle, String route, IconData icon) => Padding(
    padding: const EdgeInsets.only(bottom: 8), child: _panel(
      Row(children: [Icon(icon,color:MindLivePalette.cyan), const SizedBox(width: 10),
        Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          _heading(title), _label(subtitle),
        ])), const Icon(Icons.chevron_right,color:MindLivePalette.muted)]),
      onTap: () => widget.onNavigate(route)));

  Widget _overview() => Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
    _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Row(children: [
        Expanded(child: _heading('Equity scanner')),
        TextButton.icon(
          key: const ValueKey('mind-open-scanner'),
          onPressed: () => _selectView(4),
          icon: const Icon(Icons.grid_view), label: const Text('Open scanner')),
      ]),
      _label(_flowing ? 'Receiving verified market data' : 'No recent equity feed activity demonstrated'),
      _label('Provider: ${_fresh ? _broker(_current?.provider) : 'Not verified'}'),
      _label('Receiving prices ${_n('fresh','feed')} · rule evaluations ${_n('evaluatedRules')}'),
    ])),
    if (widget.broker != null) ...[
      const SizedBox(height: 10),
      // Today's automatic PAPER trades, visible on the Live tab (same evidence as Execution).
      MindPaperRuntimeEvidencePanel(
        key: const ValueKey('mind-live-automatic-paper-trades'),
        load: (room) => widget.broker!.api.getJson('/api/customer/mind/v1/paper-runtime-evidence',
          query: room == null ? const <String,String>{} : {'roomId':room}),
      ),
      const SizedBox(height: 10),
      MindTrendlyneResearchPanel(
        load: (view) => widget.broker!.api.getJson('/api/customer/mind/v1/trendlyne/$view'),
        onOpenDashboard: () => TrendlyneDashboardPage.open(context, HttpCustomerMarketRepository(widget.broker!.api)),
      ),
    ],
    if (widget.fnoAutomation != null) ...[
      const SizedBox(height: 10),
      MindFnoWorkerSummary(repository: widget.fnoAutomation!,
        onDetails: () => widget.onNavigate('derivatives')),
    ],
    const SizedBox(height: 10),
    _metrics([
      _metric('Receiving prices', '${_n('fresh','feed')} / ${_n('target')}',color: MindLivePalette.cyan),
      _metric('Evaluated on latest 5-min bar', '${_n('completed','latestClosedBarCoverage')} / ${_n('rosterSize','latestClosedBarCoverage')}'),
      _metric('Rule evaluations', _n('evaluatedRules'),color: MindLivePalette.violet),
      _metric('Persisted signals', _n('persistedSignals')),
    ]),
    const SizedBox(height: 12),
    _panel(ExpansionTile(
      tilePadding: EdgeInsets.zero, childrenPadding: EdgeInsets.zero,
      iconColor: MindLivePalette.mint, collapsedIconColor: MindLivePalette.muted,
      title: _heading('Live data flow'),
      subtitle: _label('Feed → candles → rules → signals → PAPER qualification'),
      children: [_pipeline()],
    )),
    if (widget.loadTrendlyneStatus != null) ...[
      const SizedBox(height: 16),
      MindTrendlynePanel(load: widget.loadTrendlyneStatus!, verify: widget.verifyTrendlyne),
    ],
    const SizedBox(height: 12), _heading('Explore'), const SizedBox(height: 8),
    _link('Strategies & models','Audited strategy inventory','strategies',Icons.layers_outlined),
    _link('News intelligence','Existing news analysis','news-analyzer',Icons.newspaper),
    _link('Decisions','Evidence and decision history','decisions',Icons.track_changes),
    _link('Execution account','Existing broker preferences','settings',Icons.settings_outlined),
    _link('Trading rooms','Existing virtual trading rooms','trading-rooms',Icons.meeting_room_outlined),
    _link('Risk center','Existing risk controls','risk',Icons.shield_outlined),
    _link('Portfolio','Existing account portfolio','portfolio',Icons.account_balance_wallet_outlined),
    _link('Performance','Existing outcome views','performance',Icons.insights_outlined),
    _link('Decision journal','Existing journal and audit','journal',Icons.history),
  ]);

  void _selectView(int index) {
    setState(() => _view=index);
    if (index == 8) {
      _timer?.cancel();
      _motion.stop();
    } else {
      _start();
    }
  }

  Widget _navigation() {
    final labels=['Live','Processing','Coverage','Health','Scanner','Execution','Risk','Audit',
      if(widget.ingestionEvents!=null) 'Data Ingestion', if(widget.ingestionEvents!=null) 'Research & AI'];
    const primary=[0,4,5,6,7];
    return SingleChildScrollView(scrollDirection:Axis.horizontal,child:Row(children:[
      for(final (index,label) in labels.indexed)
        if(widget.diagnosticsOnly ? const [1,2,3,8,9].contains(index) : !widget.compactNavigation || primary.contains(index))
          Padding(padding:const EdgeInsets.only(right:8),child:ChoiceChip(
            key:ValueKey('mind-live-view-$index'),label:Text(label),selected:_view==index,
            labelStyle:TextStyle(color:_view==index?MindLivePalette.background:MindLivePalette.text),
            selectedColor:MindLivePalette.mint,backgroundColor:MindLivePalette.panel,
            onSelected:(_)=>_selectView(index))),
      if(widget.compactNavigation && !widget.diagnosticsOnly)
        PopupMenuButton<int>(
          key:const ValueKey('mind-live-more-views'),tooltip:'Research and system diagnostics',
          color:MindLivePalette.panel,onSelected:_selectView,
          itemBuilder:(_)=>[for(final (index,label) in labels.indexed)
            if(!primary.contains(index)) PopupMenuItem(value:index,child:Text(label,
              style:const TextStyle(color:MindLivePalette.text)))],
          child:Chip(label:Text(primary.contains(_view)?'Details':labels[_view],
            style:const TextStyle(color:MindLivePalette.text)),avatar:const Icon(Icons.expand_more,color:MindLivePalette.cyan),
            backgroundColor:MindLivePalette.panel),
        ),
    ]));
  }

  @override
  Widget build(BuildContext context) {
    final automatic = _fresh ? _current?.automaticResearchLabel(DateTime.now()) : null;
    final state = _error ? 'Runtime unavailable' : !_fresh
        ? (_current == null ? 'Waiting for server evidence' : 'Stale server snapshot')
        : _current!.state.replaceAll('_', ' ');
    return ColoredBox(color: MindLivePalette.background, child: Center(child: ConstrainedBox(
      constraints: const BoxConstraints(maxWidth: 1200),
      child: ListView(key: const ValueKey('mind-live-command-center'),
        padding: const EdgeInsets.fromLTRB(14,16,14,28), children: [
        Row(children: [
          const Icon(Icons.psychology_outlined,color:MindLivePalette.mint,size:25),
          const SizedBox(width:8),
          const Expanded(child: Text('Mind Live', style: TextStyle(
              color:MindLivePalette.text,fontSize:22,fontWeight:FontWeight.w800,letterSpacing:-.7))),
          if (_view != 8) Text(_fresh ? '● LIVE' : '● WAITING',
            style: TextStyle(color:_fresh ? MindLivePalette.mint : MindLivePalette.amber,
              fontSize:11,fontWeight:FontWeight.w800)),
        ]),
        const SizedBox(height:8),
        if (_view != 8) _panel(Row(children: [
          Icon(_flowing ? Icons.sensors : Icons.pause_circle_outline,
              color: _flowing ? MindLivePalette.mint : MindLivePalette.amber),
          const SizedBox(width:10),
          Expanded(child: Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Text(state,key:const ValueKey('mind-live-state'),style:TextStyle(
                color:_flowing?MindLivePalette.mint:MindLivePalette.amber,fontWeight:FontWeight.w800)),
            _label(_flowing ? 'Market feed updating' : 'Awaiting verified market activity'),
            if (automatic != null)
              Text(automatic, key: const ValueKey('mind-auto-research-state'),
                style: const TextStyle(color:MindLivePalette.text,fontSize:12)),
            if(_current != null) _label('Last server receipt ${mindMarketTime(_current!.asOf)}'),
          ])),
        ])),
        const SizedBox(height:12),
        _navigation(),
        const SizedBox(height:14),
        switch(_view) {
          1 => _processing(), 2 => Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
            _coverage(),
            if(widget.loadResearchEvidence!=null) MindResearchRuntimeEvidencePanel(load:widget.loadResearchEvidence!),
          ]), 3 => _health(),
          4 => widget.loadStocks == null
              ? _panel(_label('Stock telemetry source not connected'))
              : MindLiveStockScanner(load: widget.loadStocks!, loadResearch: widget.loadStockResearch, onNavigate: widget.onNavigate),
          5 || 6 || 7 => MindLiveExecutionViews(
            key: ValueKey('mind-operational-view-$_view'),
            view: switch(_view) {
              5 => MindLiveOperationalView.execution,
              6 => MindLiveOperationalView.risk,
              _ => MindLiveOperationalView.audit,
            },
            broker: widget.broker, portfolio: widget.portfolio, journal: widget.journal,
            onNavigate: widget.onNavigate, onEquityEvidence: widget.loadResearchEvidence==null?null:()=>_selectView(2)),
          8 => MindHistoryIngestionPanel(key: const ValueKey('ingestion'), events: widget.ingestionEvents!, start: widget.startIngestion),
          9 => MindHistoryIngestionPanel(key: const ValueKey('research-live'), events: widget.ingestionEvents!,
              researchOnly: true, loadResearchResult: widget.loadResearchResult),
          _ => _overview(),
        },
        const SizedBox(height:12),
        if (_view != 8 && widget.showLegacyPreview) TextButton.icon(onPressed:widget.onDesignLab,icon:const Icon(Icons.science_outlined),
            label:const Text('Open legacy research preview (mock-labelled)')),
      ]),
    )));
  }
}

class _FlowPainter extends CustomPainter {
  const _FlowPainter(this.active,this.phase,this.color);
  final bool active;
  final double phase;
  final Color color;
  @override
  void paint(Canvas canvas,Size size) {
    final x=size.width/2;
    canvas.drawLine(Offset(x,0),Offset(x,size.height),Paint()..color=color..strokeWidth=1.5);
    if (active) {
      for(var i=0;i<3;i++){
        final y=((phase+i/3)%1)*size.height;
        canvas.drawCircle(Offset(x,y),2.6,Paint()..color=MindLivePalette.cyan);
      }
    }
  }
  @override
  bool shouldRepaint(covariant _FlowPainter old) => old.active!=active||old.phase!=phase||old.color!=color;
}

class _CorePainter extends CustomPainter {
  const _CorePainter(this.phase,this.active);
  final double phase;
  final bool active;
  @override
  void paint(Canvas canvas,Size size){
    final center=Offset(size.width/2,size.height/2);
    final color=active?MindLivePalette.violet:MindLivePalette.border;
    for(var i=0;i<3;i++){
      canvas.drawCircle(center,32+i*10,Paint()..color=color.withValues(alpha:.8-i*.18)
          ..style=PaintingStyle.stroke..strokeWidth=1.5);
    }
    for(var i=0;i<16;i++){
      final a=i*math.pi/8+(active?phase*math.pi*2:0);
      final p=center+Offset(math.cos(a)*59,math.sin(a)*59);
      canvas.drawCircle(p,1.8,Paint()..color=color);
    }
    final p=Paint()..color=color..strokeWidth=1.2;
    for(var i=0;i<7;i++){
      final y=15+i*16.0;
      canvas.drawLine(Offset(0,y),center+Offset(-52,0),p);
      canvas.drawLine(center+Offset(52,0),Offset(size.width,y),p);
    }
    canvas.drawCircle(center,17,Paint()..color=color);
  }
  @override
  bool shouldRepaint(covariant _CorePainter old)=>old.phase!=phase||old.active!=active;
}
