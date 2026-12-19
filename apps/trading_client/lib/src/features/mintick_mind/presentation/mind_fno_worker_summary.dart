import 'dart:async';
import 'package:flutter/material.dart';
import '../data/mind_fno_auto_paper_repository.dart';
import 'mind_live_command_center.dart' show MindLivePalette;
import 'mind_live_format.dart';

/// Read-only visibility of existing room-scoped PAPER workers.
class MindFnoWorkerSummary extends StatefulWidget {
  const MindFnoWorkerSummary({
    required this.repository, required this.onDetails, super.key,
  });
  final MindFnoAutoPaperRepository repository;
  final VoidCallback onDetails;

  @override
  State<MindFnoWorkerSummary> createState() => _MindFnoWorkerSummaryState();
}

class _MindFnoWorkerSummaryState extends State<MindFnoWorkerSummary>
    with WidgetsBindingObserver {
  List<({FnoPaperRoom room, FnoPaperAutomationState? state})>? _rows;
  Timer? _timer;
  DateTime? _checkedAt;
  bool _visible = true, _loading = false, _truncated = false, _unavailable = false;
  int _generation = 0;
  bool _expanded = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _start();
  }

  void _start() {
    _timer?.cancel();
    unawaited(_refresh());
    _timer = Timer.periodic(const Duration(seconds: 12), (_) {
      if (mounted && _visible && ModalRoute.of(context)?.isCurrent != false) {
        unawaited(_refresh());
      }
    });
  }

  @override
  void didUpdateWidget(covariant MindFnoWorkerSummary oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.repository != widget.repository) {
      _invalidate();
      if (_visible) _start();
    }
  }

  void _invalidate() {
    _generation++;
    _loading = false;
    _rows = null;
    _checkedAt = null;
    _truncated = false;
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible = state == AppLifecycleState.resumed;
    if (_visible) {
      _start();
    } else {
      _timer?.cancel();
      if (mounted) setState(_invalidate);
    }
  }

  Future<void> _refresh() async {
    if (!mounted || !_visible || _loading) return;
    final generation = ++_generation;
    final repo = widget.repository;
    setState(() => _loading = true);
    try {
      final rooms = await repo.rooms().timeout(const Duration(seconds: 7));
      var partial = false;
      final rows = await Future.wait(rooms.take(10).map((room) async {
        FnoPaperAutomationState? state;
        try {
          state = await repo.state(room.id).timeout(const Duration(seconds: 7));
        } catch (_) {
          partial = true;
          for (final previous in _rows ?? <({FnoPaperRoom room, FnoPaperAutomationState? state})>[]) {
            if (previous.room.id == room.id) { state = previous.state; break; }
          }
        }
        return (room: room, state: state);
      }));
      if (!mounted || !_visible || generation != _generation) return;
      setState(() {
        _rows = rows;
        _checkedAt = DateTime.now();
        _truncated = rooms.length > 10;
        _unavailable = partial;
        _loading = false;
      });
    } catch (_) {
      if (!mounted || generation != _generation) return;
      setState(() { _loading = false; _unavailable = true; });
    }
  }

  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  String _human(String? value) => value?.replaceAll('_', ' ') ?? 'Not reported';

  Widget _roomActivity(FnoPaperRoom room, FnoPaperAutomationState? state) {
    final status = state == null ? 'Unavailable' : _human(state.lastStatus);
    final enabled = state == null ? 'Status unknown' : state.enabled ? 'Enabled' : 'Disabled';
    return Padding(
      key: ValueKey('mind-room-activity-${room.id}'),
      padding: const EdgeInsets.symmetric(vertical: 3),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(room.name, maxLines: 2, overflow: TextOverflow.ellipsis,
          style: const TextStyle(color: MindLivePalette.text, fontSize: 13,
            fontWeight: FontWeight.w700)),
        const SizedBox(height: 3),
        Wrap(spacing: 8, runSpacing: 3, children: [
          Text(enabled, style: TextStyle(
            color: state?.enabled == true ? MindLivePalette.mint : MindLivePalette.muted,
            fontSize: 11)),
          Text(status, style: const TextStyle(color: MindLivePalette.amber, fontSize: 11)),
          if (state?.lastRunAt != null)
            Text(mindMarketTime(state!.lastRunAt),
              style: const TextStyle(color: MindLivePalette.muted, fontSize: 11)),
        ]),
        const SizedBox(height: 3),
        Text(state?.lastReason == null ? 'No recent reason' : _human(state!.lastReason),
          maxLines: 3, overflow: TextOverflow.ellipsis,
          style: const TextStyle(color: MindLivePalette.muted, fontSize: 11)),
      ]),
    );
  }

  @override
  Widget build(BuildContext context) {
    final checked = _checkedAt;
    final rows = checked != null &&
        DateTime.now().difference(checked) <= const Duration(seconds: 30)
        ? _rows : null;
    return Material(
      key: const ValueKey('mind-fno-worker-summary'),
      color: MindLivePalette.panel,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16),
        side: const BorderSide(color: MindLivePalette.border)),
      child: Padding(padding: const EdgeInsets.all(12),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          const Expanded(child: Text('Options PAPER scanner',
            style: TextStyle(color: MindLivePalette.text, fontSize: 16,
              fontWeight: FontWeight.w800))),
          TextButton(onPressed: widget.onDetails, child: const Text('Details')),
        ]),
        if (rows == null)
          Text(_loading ? 'Checking room worker status…' : 'Worker status unavailable',
            style: const TextStyle(color: MindLivePalette.amber))
        else if (rows.isEmpty)
          const Text('No eligible funded F&O PAPER rooms reported.',
            style: TextStyle(color: MindLivePalette.muted))
        else ...[
          if (_unavailable) const Text('Last known state · reconnecting',
            style: TextStyle(color: MindLivePalette.amber, fontSize: 12)),
          Text('${rows.where((r) => r.state?.enabled == true).length} enabled · '
            '${rows.where((r) => r.state?.lastStatus == 'NO_TRADE').length} no trade',
            style: const TextStyle(color: MindLivePalette.muted, fontSize: 12)),
          const SizedBox(height: 4),
          Semantics(
            button: true,
            expanded: _expanded,
            child: InkWell(
              key: const ValueKey('mind-room-activity-toggle'),
              borderRadius: BorderRadius.circular(8),
              onTap: () => setState(() => _expanded = !_expanded),
              child: Padding(
                padding: const EdgeInsets.symmetric(vertical: 10),
                child: Row(children: [
                  const Expanded(child: Text('Room activity',
                    style: TextStyle(color: MindLivePalette.text, fontSize: 13))),
                  Icon(_expanded ? Icons.expand_less : Icons.expand_more,
                    size: 20, color: MindLivePalette.muted),
                ]),
              ),
            ),
          ),
          if (_expanded)
            for (final row in rows) ...[
              const Divider(height: 12, color: MindLivePalette.border),
              _roomActivity(row.room, row.state),
            ],
        ],
        if (rows != null && _truncated)
          const Text('Showing the first 10 funded rooms. Open details for more.',
            style: TextStyle(color: MindLivePalette.muted)),
        const SizedBox(height: 4),
        const Text('Enabled is not proof of recent execution. Virtual trading only.',
          style: TextStyle(color: MindLivePalette.muted, fontSize: 11)),
      ])),
    );
  }
}
