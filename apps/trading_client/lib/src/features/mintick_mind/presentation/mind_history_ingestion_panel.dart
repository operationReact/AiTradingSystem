import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/material.dart';
import 'mind_live_command_center.dart' show MindLivePalette;

class MindHistoryIngestionPanel extends StatefulWidget {
  const MindHistoryIngestionPanel({required this.events, this.start, super.key});
  final Stream<Map<String, dynamic>> Function() events;
  final Future<Object?> Function()? start;
  @override
  State<MindHistoryIngestionPanel> createState() => _MindHistoryIngestionPanelState();
}
class _MindHistoryIngestionPanelState extends State<MindHistoryIngestionPanel>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  StreamSubscription<Map<String, dynamic>>? _subscription;
  Timer? _reconnect, _pulseExpiry;
  Map<String, dynamic>? _snapshot;
  final List<double> _rates = [];
  bool _connected = false, _starting = false, _visible = true;
  int _generation = 0;
  String? _actionError;
  late final AnimationController _motion = AnimationController(vsync: this,
      duration: const Duration(milliseconds: 1800));
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _connect();
  }
  void _connect() {
    if (!mounted || !_visible) return;
    final generation = ++_generation;
    unawaited(_subscription?.cancel() ?? Future<void>.value());
    _reconnect?.cancel();
    _subscription = widget.events().listen((event) {
      if (!mounted || !_visible || generation != _generation) return;
      if (event['state'] is! String || event['asOf'] is! String || event['stocks'] is! List) {
        _lost(generation);
        return;
      }
      final previous = _snapshot;
      final actual = event['state'] == 'RUNNING' &&
          (previous?['requests'] != event['requests'] ||
           previous?['storedCandles'] != event['storedCandles'] ||
           previous?['completedWindows'] != event['completedWindows']);
      setState(() {
        _connected = true;
        _snapshot = event;
        final rate = event['requestsLastMinute'];
        if (rate is num) {
          _rates.add(rate.toDouble());
          if (_rates.length > 30) _rates.removeAt(0);
        }
      });
      if (actual && previous != null && !MediaQuery.disableAnimationsOf(context)) {
        if (!_motion.isAnimating) _motion.repeat();
        _pulseExpiry?.cancel();
        _pulseExpiry = Timer(const Duration(seconds: 3), _motion.stop);
      } else if (event['state'] != 'RUNNING') {
        _motion.stop();
      }
    }, onError: (Object _) => _lost(generation),
      onDone: () => _lost(generation), cancelOnError: true);
  }
  void _lost(int generation) {
    if (!mounted || generation != _generation) return;
    _motion.stop();
    setState(() => _connected = false);
    _reconnect?.cancel();
    _reconnect = Timer(const Duration(seconds: 3), _connect);
  }
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible = state == AppLifecycleState.resumed;
    if (_visible) {
      _connect();
    } else {
      ++_generation;
      _reconnect?.cancel();
      unawaited(_subscription?.cancel() ?? Future<void>.value());
      _motion.stop();
      if (mounted) setState(() => _connected = false);
    }
  }
  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    ++_generation;
    _reconnect?.cancel();
    _pulseExpiry?.cancel();
    unawaited(_subscription?.cancel() ?? Future<void>.value());
    _motion.dispose();
    super.dispose();
  }
  Future<void> _start() async {
    if (_starting || widget.start == null) return;
    setState(() { _starting = true; _actionError = null; });
    try {
      await widget.start!();
    } catch (_) {
      if (mounted) setState(() => _actionError = 'Start request rejected or unavailable.');
    } finally {
      if (mounted) setState(() => _starting = false);
    }
  }
  num? _n(String key) => _snapshot?[key] is num ? _snapshot![key] as num : null;
  String _v(String key) => _n(key)?.toString() ?? '—';
  String get _state => _snapshot?['state'] as String? ?? 'WAITING';
  Color _stageColor(String state) => switch (state) {
    'STORED' || 'COMPLETE' => MindLivePalette.mint,
    'VALIDATING' || 'STORING' => MindLivePalette.violet,
    'DOWNLOADING' || 'RUNNING' => MindLivePalette.cyan,
    'INCOMPLETE' || 'FAILED' || 'RETRY' || 'PARTIAL' => MindLivePalette.amber,
    _ => MindLivePalette.muted,
  };
  Widget _panel(Widget child, {Color color = MindLivePalette.border}) => Container(
    padding: const EdgeInsets.all(12),
    decoration: BoxDecoration(color: MindLivePalette.panel, borderRadius: BorderRadius.circular(14),
        border: Border.all(color: color.withValues(alpha: .7))),
    child: child);
  Widget _label(String value) => Text(value, style: const TextStyle(color: MindLivePalette.muted, fontSize: 12));
  Widget _metric(String label, String value, IconData icon, Color color) => _panel(
    Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Row(children: [Icon(icon, size: 16, color: color), const SizedBox(width: 6),
        Expanded(child: _label(label))]),
      const SizedBox(height: 7),
      Text(value, style: TextStyle(color: color, fontWeight: FontWeight.w800, fontSize: 20)),
    ]));
  Widget _metrics(List<Widget> items) => LayoutBuilder(builder: (_, constraints) {
    final cols = constraints.maxWidth >= 720 ? 4 : 2;
    final width = (constraints.maxWidth - (cols - 1) * 8) / cols;
    return Wrap(spacing: 8, runSpacing: 8, children: [
      for (final item in items) SizedBox(width: width, child: item),
    ]);
  });
  @override
  Widget build(BuildContext context) {
    final stocks = (_snapshot?['stocks'] as List? ?? const []).whereType<Map<String, dynamic>>().toList();
    final total = _n('totalWindows') ?? 0;
    final completed = _n('completedWindows') ?? 0;
    final fraction = total > 0 ? (completed / total).clamp(0.0, 1.0).toDouble() : 0.0;
    final expected = _n('expectedSessions') ?? 0;
    final quality = expected > 0 ? '${((_n('storedSessions') ?? 0) / expected * 100).toStringAsFixed(1)}%' : '—';
    final rate = _n('requestsLastMinute') ?? 0;
    final remaining = rate > 0 && total > 0 ? '${((total-completed)/rate).ceil()} min*' : '—';
    final activeStocks = stocks.where((s) => ['DOWNLOADING','VALIDATING','STORING'].contains(s['stage'])).length;
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      Row(children: [
        const Icon(Icons.hub_outlined, color: MindLivePalette.cyan, size: 28),
        const SizedBox(width: 8),
        const Expanded(child: Text('Data Ingestion Live', style: TextStyle(color: MindLivePalette.text,
          fontSize: 24, fontWeight: FontWeight.w800))),
        Icon(Icons.circle, size: 11, color: _connected ? MindLivePalette.mint : MindLivePalette.amber),
        const SizedBox(width: 6),
        Text(_connected ? 'LIVE STREAM' : 'DISCONNECTED', style: TextStyle(
          color: _connected ? MindLivePalette.mint : MindLivePalette.amber, fontSize: 10, fontWeight: FontWeight.w700)),
      ]),
      _label('100-stock historical download and validation pipeline'),
      if (!_connected) _label('Reconnecting to server events. Displayed values may be stale.'),
      if (_snapshot != null) _label('Run: $_state · ${_snapshot!['asOf']}'),
      const SizedBox(height: 12),
      _panel(Column(children: [
        SizedBox(height: 135, width: double.infinity,
          child: AnimatedBuilder(animation: _motion, builder: (_, _) => CustomPaint(
              painter: _NeuralFlow(_motion.value, _connected && _motion.isAnimating)))),
        LayoutBuilder(builder: (_, constraints) {
          final cols = constraints.maxWidth >= 660 ? 6 : 3;
          final width = (constraints.maxWidth - (cols-1)*6)/cols;
          final nodes = <(String, IconData, Color)>[
            ('Upstox API', Icons.cloud_download_outlined, MindLivePalette.cyan),
            ('Rate limiter', Icons.filter_alt_outlined, MindLivePalette.cyan),
            ('8 workers', Icons.layers_outlined, MindLivePalette.mint),
            ('Data quality', Icons.verified_user_outlined, MindLivePalette.cyan),
            ('PostgreSQL', Icons.storage_outlined, MindLivePalette.cyan),
            ('Backtest queue', Icons.bar_chart, MindLivePalette.violet),
          ];
          return Wrap(spacing: 6, runSpacing: 6, children: [
            for (final (i,node) in nodes.indexed) SizedBox(width: width,
              child: Container(height: 80, padding: const EdgeInsets.all(5), decoration: BoxDecoration(
                color: MindLivePalette.background, borderRadius: BorderRadius.circular(11),
                border: Border.all(color: node.$3.withValues(alpha: i==5 ? .35 : .8))),
                child: Column(mainAxisAlignment: MainAxisAlignment.center, children: [
                  Icon(node.$2, color: node.$3, size: 22), const SizedBox(height: 6),
                  Text(node.$1, textAlign: TextAlign.center, style: const TextStyle(color: MindLivePalette.text, fontSize: 11)),
                ]))),
          ]);
        }),
        const SizedBox(height: 8),
        _label('Pulses follow observed requests and committed progress, not simulated activity.'),
      ])),
      const SizedBox(height: 10),
      if (widget.start != null && _connected && ['IDLE','INITIALIZATION_FAILED'].contains(_state))
        FilledButton.icon(onPressed: _starting ? null : _start,
          icon: const Icon(Icons.play_arrow), label: Text(_starting ? 'Starting…' : 'Start 100-stock ingestion')),
      if (_actionError != null) Text(_actionError!, style: const TextStyle(color: MindLivePalette.amber)),
      _metrics([
        _metric('Active stocks', '$activeStocks / ${_v('target')}', Icons.layers, MindLivePalette.mint),
        _metric('Coverage target', '${_v('months')} months · 5m', Icons.calendar_today, MindLivePalette.text),
        _metric('API requests', _v('requests'), Icons.swap_horiz, MindLivePalette.cyan),
        _metric('Validated stored candles', _v('storedCandles'), Icons.candlestick_chart, MindLivePalette.mint),
        _metric('Current throughput', '${_v('requestsLastMinute')} req/min', Icons.speed, MindLivePalette.cyan),
        _metric('Worker threads', '${_v('workersActive')} / ${_v('workerLimit')}', Icons.memory, MindLivePalette.mint),
        _metric('Checked session coverage', quality, Icons.verified_outlined, MindLivePalette.mint),
        _metric('Estimated remaining', remaining, Icons.schedule, MindLivePalette.violet),
        _metric('Completed windows', '${_v('completedWindows')} / ${_v('totalWindows')}', Icons.check_circle_outline, MindLivePalette.cyan),
        _metric('Incomplete / failed', _v('failedWindows'), Icons.warning_amber, MindLivePalette.amber),
      ]),
      _label('*Indicative only; excludes retries, validation, existing data and source interruptions.'),
      const SizedBox(height: 12),
      _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('Stock Flow', style: TextStyle(color: MindLivePalette.text, fontSize: 18, fontWeight: FontWeight.w800)),
        _label('${stocks.length} verified roster entries · monthly windows'),
        if (stocks.isEmpty) _label('No stock checkpoints reported.'),
        for (final stock in stocks) Padding(padding: const EdgeInsets.symmetric(vertical: 7),
          child: Row(children: [
            Expanded(flex: 3, child: Text('${stock['symbol']}', style: const TextStyle(color: MindLivePalette.text, fontWeight: FontWeight.w700, fontSize: 12))),
            Expanded(flex: 3, child: Text('${stock['stage']}', style: TextStyle(color: _stageColor('${stock['stage']}'), fontSize: 11))),
            Expanded(flex: 3, child: LinearProgressIndicator(
              value: ((stock['completed'] as num? ?? 0) / math.max(1, stock['windows'] as num? ?? 1)).clamp(0.0, 1.0).toDouble(),
              color: _stageColor('${stock['stage']}'), backgroundColor: MindLivePalette.border, borderRadius: BorderRadius.circular(8))),
            const SizedBox(width: 8),
            Text('${stock['completed']}/${stock['windows']}', style: const TextStyle(color: MindLivePalette.muted, fontSize: 11)),
          ])),
      ])),
      const SizedBox(height: 12),
      _panel(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('Ingestion Throughput', style: TextStyle(color: MindLivePalette.text, fontWeight: FontWeight.w800)),
        SizedBox(height: 95, width: double.infinity, child: CustomPaint(painter: _RatePainter(List.of(_rates)))),
        Row(children: [
          SizedBox(width: 80, height: 80, child: Stack(alignment: Alignment.center, children: [
            SizedBox.expand(child: CircularProgressIndicator(value: fraction, strokeWidth: 7,
                color: MindLivePalette.mint, backgroundColor: MindLivePalette.border)),
            Text('${(fraction*100).round()}%', style: const TextStyle(color: MindLivePalette.text, fontWeight: FontWeight.w800)),
          ])),
          const SizedBox(width: 14),
          Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            _label('Complete monthly windows'),
            Text('${_v('completedWindows')} / ${_v('totalWindows')}', style: const TextStyle(color: MindLivePalette.cyan, fontWeight: FontWeight.w800)),
            _label('Backtests: ${_v('backtestCompleted')} complete · ${_v('backtestRunning')} running'),
            _label('${_v('backtestWaiting')} waiting for data · ${_v('backtestFailed')} failed'),
          ])),
        ]),
      ])),
      const SizedBox(height: 8),
      _label('Owner-private research. No trading or certification authority.'),
    ]);
  }
}

class _NeuralFlow extends CustomPainter {
  const _NeuralFlow(this.phase,this.active);
  final double phase;
  final bool active;
  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width*.72,size.height*.37);
    final rx = size.width*.20, ry = size.height*.31;
    final nodes = <Offset>[];
    for (var i=0;i<32;i++) {
      final a = i * math.pi * 2 / 32;
      final r = i % 3 == 0 ? .52 : .92;
      nodes.add(center + Offset(math.cos(a)*rx*r,math.sin(a)*ry*r));
    }
    final ink = Paint()..color=MindLivePalette.cyan.withValues(alpha: .22)..strokeWidth=.8;
    for (var i=0;i<nodes.length;i++) {
      canvas.drawLine(nodes[i],nodes[(i+3)%nodes.length],ink);
      canvas.drawLine(nodes[i],nodes[(i+7)%nodes.length],ink);
      canvas.drawCircle(nodes[i],1.8,Paint()..color=MindLivePalette.cyan.withValues(alpha:.75));
    }
    for(var i=0;i<6;i++){
      final from=Offset(size.width*(i+.5)/6,size.height);
      final to=nodes[(i*5+3)%nodes.length];
      final path=Path()..moveTo(from.dx,from.dy)..cubicTo(from.dx,size.height*.72,to.dx,size.height*.85,to.dx,to.dy);
      final color=i==5?MindLivePalette.violet:MindLivePalette.cyan;
      canvas.drawPath(path,Paint()..style=PaintingStyle.stroke..strokeWidth=1.5..color=color.withValues(alpha:.55));
      if(active&&i!=5){
        for(final metric in path.computeMetrics()) {
          for(var p=0;p<3;p++){
            final point=metric.getTangentForOffset(((phase+p/3)%1)*metric.length)?.position;
            if(point!=null){
              canvas.drawCircle(point,5,Paint()..color=color.withValues(alpha:.25)..maskFilter=const MaskFilter.blur(BlurStyle.normal,5));
              canvas.drawCircle(point,2.6,Paint()..color=color);
            }
          }
        }
      }
    }
  }
  @override
  bool shouldRepaint(covariant _NeuralFlow oldDelegate) => oldDelegate.phase!=phase||oldDelegate.active!=active;
}
class _RatePainter extends CustomPainter {
  const _RatePainter(this.rates);
  final List<double> rates;
  @override
  void paint(Canvas canvas,Size size){
    for(var i=1;i<5;i++) {
      final y=size.height*i/5;
      canvas.drawLine(Offset(0,y),Offset(size.width,y),Paint()..color=MindLivePalette.border..strokeWidth=.7);
    }
    if(rates.length<2)return;
    final maxRate=math.max(50.0,rates.reduce(math.max));
    final path=Path();
    for(var i=0;i<rates.length;i++){
      final x=size.width*i/(rates.length-1),y=size.height*(1-(rates[i]/maxRate).clamp(0.0,1.0));
      if(i==0){path.moveTo(x,y);}else{path.lineTo(x,y);}
    }
    canvas.drawPath(path,Paint()..color=MindLivePalette.cyan..style=PaintingStyle.stroke..strokeWidth=2);
  }
  @override
  bool shouldRepaint(covariant _RatePainter oldDelegate)=>true;
}
