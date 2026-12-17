import 'dart:async';
import 'package:flutter/material.dart';
import '../data/mind_fno_auto_paper_repository.dart';
import 'mind_live_command_center.dart' show MindLivePalette;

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
  bool _visible = true, _loading = false, _truncated = false;
  int _generation = 0;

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
      final rows = await Future.wait(rooms.take(10).map((room) async {
        FnoPaperAutomationState? state;
        try {
          state = await repo.state(room.id).timeout(const Duration(seconds: 7));
        } catch (_) {
          // A failed room stays explicitly unverified, not disabled.
        }
        return (room: room, state: state);
      }));
      if (!mounted || !_visible || generation != _generation) return;
      setState(() {
        _rows = rows;
        _checkedAt = DateTime.now();
        _truncated = rooms.length > 10;
        _loading = false;
      });
    } catch (_) {
      if (!mounted || generation != _generation) return;
      setState(_invalidate);
    }
  }

  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  String _human(String? value) => value?.replaceAll('_', ' ') ?? 'Not reported';

  @override
  Widget build(BuildContext context) {
    final checked = _checkedAt;
    final rows = checked != null &&
        DateTime.now().difference(checked) <= const Duration(seconds: 30)
        ? _rows : null;
    return Container(
      key: const ValueKey('mind-fno-worker-summary'),
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: MindLivePalette.panel,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: MindLivePalette.border),
      ),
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
        else for (final row in rows) ...[
          const Divider(color: MindLivePalette.border),
          Text(row.room.name, style: const TextStyle(color: MindLivePalette.text,
            fontWeight: FontWeight.w700)),
          Text(row.state == null ? 'Status unverified' :
            row.state!.enabled ? 'Enabled · ${_human(row.state!.lastStatus)}' : 'Stopped',
            style: const TextStyle(color: MindLivePalette.amber)),
          if (row.state?.lastRunAt != null)
            Text('Last cycle: ${row.state!.lastRunAt!.toLocal().toString().split('.').first}',
              style: const TextStyle(color: MindLivePalette.muted, fontSize: 12)),
          if (row.state?.lastReason != null)
            Text(_human(row.state!.lastReason), style: const TextStyle(
              color: MindLivePalette.muted, fontSize: 12)),
        ],
        if (rows != null && _truncated)
          const Text('Showing the first 10 funded rooms. Open details for more.',
            style: TextStyle(color: MindLivePalette.muted)),
        const SizedBox(height: 4),
        const Text('Enabled is not proof of recent execution. Virtual trading only.',
          style: TextStyle(color: MindLivePalette.muted, fontSize: 11)),
      ]),
    );
  }
}
