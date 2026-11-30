import 'dart:async';

import 'package:flutter/material.dart';

import '../data/intraday_coverage_repository.dart';

/// P01-05 drilldown: owner-only intraday historical coverage from the PostgreSQL-backed ledger.
///
/// Shows target vs resolved instruments, fully/partially/missing coverage, requested/complete/eligible
/// sessions, per-interval coverage and per-session expected-vs-present detail, failures and retry state.
/// Every number is the backend's derived truth; the view never fabricates or hardcodes a percentage.
class IntradayCoveragePage extends StatefulWidget {
  const IntradayCoveragePage({required this.repository, super.key});

  final IntradayCoverageRepository repository;

  @override
  State<IntradayCoveragePage> createState() => _IntradayCoveragePageState();
}

class _IntradayCoveragePageState extends State<IntradayCoveragePage> {
  IntradayCoverageReport? _data;
  bool _loading = true;
  String? _error;
  int _generation = 0;

  @override
  void initState() {
    super.initState();
    _refresh();
  }

  Future<void> _refresh() async {
    final generation = ++_generation;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final report = await widget.repository.load();
      if (!mounted || generation != _generation) return;
      setState(() {
        _data = report;
        _loading = false;
      });
    } catch (_) {
      if (!mounted || generation != _generation) return;
      setState(() {
        _error = 'Coverage is unavailable. It is owner-only and requires the configured owner session.';
        _loading = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('Intraday Coverage'),
        actions: [
          IconButton(
            key: const ValueKey('coverage-refresh'),
            onPressed: _loading ? null : _refresh,
            icon: const Icon(Icons.refresh_rounded),
          ),
        ],
      ),
      body: _buildBody(context),
    );
  }

  Widget _buildBody(BuildContext context) {
    if (_loading && _data == null) {
      return const Center(child: CircularProgressIndicator());
    }
    if (_error != null && _data == null) {
      return _MessagePanel(message: _error!, onRetry: _refresh);
    }
    final data = _data!;
    return RefreshIndicator(
      onRefresh: _refresh,
      child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          _summaryCard(context, data),
          const SizedBox(height: 12),
          for (final instrument in data.instruments)
            _InstrumentCard(instrument: instrument),
          const SizedBox(height: 8),
          Text(
            'Coverage is derived from actual stored candles against the exchange calendar. '
            'Eligibility means a session is exactly complete; it is not a trading authorization.',
            style: Theme.of(context).textTheme.bodySmall,
          ),
        ],
      ),
    );
  }

  Widget _summaryCard(BuildContext context, IntradayCoverageReport data) {
    final scheme = Theme.of(context).colorScheme;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('${data.fromDate} → ${data.toDate}',
                style: Theme.of(context).textTheme.titleMedium),
            const SizedBox(height: 4),
            Text('Eligible sessions ${data.eligibleSessions}/${data.requestedSessions} '
                '(${data.eligibleSessionPercent.toStringAsFixed(2)}%)',
                style: Theme.of(context).textTheme.bodyMedium),
            const SizedBox(height: 8),
            ClipRRect(
              borderRadius: BorderRadius.circular(6),
              child: LinearProgressIndicator(
                value: (data.eligibleSessionPercent / 100).clamp(0.0, 1.0),
                minHeight: 8,
                backgroundColor: scheme.surfaceContainerHighest,
              ),
            ),
            const SizedBox(height: 12),
            Wrap(spacing: 8, runSpacing: 8, children: [
              _Stat(label: 'Target', value: '${data.targetInstrumentCount}'),
              _Stat(label: 'Resolved', value: '${data.resolvedInstrumentCount}'),
              _Stat(label: 'Fully covered', value: '${data.fullyCoveredInstruments}'),
              _Stat(label: 'Partial', value: '${data.partiallyCoveredInstruments}'),
              _Stat(label: 'Missing', value: '${data.missingInstruments}'),
              _Stat(label: 'Complete sessions', value: '${data.completeSessions}'),
            ]),
            if (data.unresolvedSymbols.isNotEmpty) ...[
              const SizedBox(height: 8),
              Text('Unresolved: ${data.unresolvedSymbols.join(', ')}',
                  style: Theme.of(context).textTheme.bodySmall?.copyWith(color: scheme.error)),
            ],
            const SizedBox(height: 8),
            Text('Snapshot ${_shortId(data.eligibleSnapshotId)} · generated '
                '${data.generatedAt.toUtc().toIso8601String()}',
                style: Theme.of(context).textTheme.bodySmall),
          ],
        ),
      ),
    );
  }

  static String _shortId(String id) => id.length <= 12 ? id : id.substring(0, 12);
}

class _InstrumentCard extends StatelessWidget {
  const _InstrumentCard({required this.instrument});

  final InstrumentCoverage instrument;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    if (!instrument.resolved) {
      return Card(
        child: ListTile(
          leading: Icon(Icons.help_outline_rounded, color: scheme.error),
          title: Text(instrument.symbol),
          subtitle: const Text('UNRESOLVED — not found in the instrument master'),
        ),
      );
    }
    final fresh = instrument.lastCandleTime == null
        ? 'no candles yet'
        : 'last ${instrument.lastCandleTime!.toUtc().toIso8601String()}';
    return Card(
      child: ExpansionTile(
        key: ValueKey('coverage-instrument-${instrument.symbol}'),
        title: Text(instrument.symbol),
        subtitle: Text('token ${instrument.token} · $fresh'),
        childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
        children: [
          for (final interval in instrument.intervals) _intervalBlock(context, interval),
          if (instrument.recentFailures.isNotEmpty) ...[
            const SizedBox(height: 8),
            Align(
              alignment: Alignment.centerLeft,
              child: Text('Recent failed/incomplete windows',
                  style: Theme.of(context).textTheme.labelLarge),
            ),
            for (final failure in instrument.recentFailures)
              Align(
                alignment: Alignment.centerLeft,
                child: Text('${failure.interval} ${failure.dateFrom}→${failure.dateThrough}: '
                    '${failure.status}${failure.errorCode == null ? '' : ' (${failure.errorCode})'}',
                    style: Theme.of(context).textTheme.bodySmall),
              ),
          ],
        ],
      ),
    );
  }

  Widget _intervalBlock(BuildContext context, IntervalCoverage interval) {
    final scheme = Theme.of(context).colorScheme;
    final retry = instrument.retryStateByInterval[interval.interval];
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 6),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(interval.interval.replaceAll('_', ' '),
                    style: Theme.of(context).textTheme.titleSmall),
              ),
              Text('${interval.coveragePercent.toStringAsFixed(1)}%'),
            ],
          ),
          const SizedBox(height: 4),
          ClipRRect(
            borderRadius: BorderRadius.circular(6),
            child: LinearProgressIndicator(
              value: (interval.coveragePercent / 100).clamp(0.0, 1.0),
              minHeight: 6,
              backgroundColor: scheme.surfaceContainerHighest,
            ),
          ),
          const SizedBox(height: 4),
          Text('sessions ${interval.eligibleSessions}/${interval.requestedSessions} eligible · '
              'missing ${interval.missingTotal} candles'
              '${interval.anomalousSessions > 0 ? ' · ${interval.anomalousSessions} anomalous' : ''}'
              '${retry == null ? '' : ' · retry $retry'}',
              style: Theme.of(context).textTheme.bodySmall),
          if (interval.sessions.isNotEmpty)
            ExpansionTile(
              key: ValueKey('coverage-sessions-${instrument.symbol}-${interval.interval}'),
              tilePadding: EdgeInsets.zero,
              title: Text('${interval.sessions.length} sessions',
                  style: Theme.of(context).textTheme.bodySmall),
              children: [
                for (final session in interval.sessions)
                  _sessionRow(context, session),
              ],
            ),
        ],
      ),
    );
  }

  Widget _sessionRow(BuildContext context, SessionCoverage session) {
    final scheme = Theme.of(context).colorScheme;
    final Color dot;
    if (session.anomalous) {
      dot = scheme.error;
    } else if (session.complete) {
      dot = scheme.primary;
    } else {
      dot = scheme.tertiary;
    }
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 2),
      child: Row(
        children: [
          Icon(Icons.circle, size: 10, color: dot),
          const SizedBox(width: 8),
          Expanded(child: Text(session.date, style: Theme.of(context).textTheme.bodySmall)),
          Text('${session.present}/${session.expected}'
              '${session.missing > 0 ? '  (−${session.missing})' : ''}'
              '${session.zeroVolume > 0 ? ' · zero vol ${session.zeroVolume}' : ''}'
              '${session.offCalendar > 0 ? ' · off-grid ${session.offCalendar}' : ''}',
              style: Theme.of(context).textTheme.bodySmall),
        ],
      ),
    );
  }
}

class _Stat extends StatelessWidget {
  const _Stat({required this.label, required this.value});
  final String label;
  final String value;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
      decoration: BoxDecoration(
        color: scheme.surfaceContainerHighest,
        borderRadius: BorderRadius.circular(10),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(value, style: Theme.of(context).textTheme.titleMedium),
          Text(label, style: Theme.of(context).textTheme.bodySmall),
        ],
      ),
    );
  }
}

class _MessagePanel extends StatelessWidget {
  const _MessagePanel({required this.message, required this.onRetry});
  final String message;
  final Future<void> Function() onRetry;

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(message, textAlign: TextAlign.center),
            const SizedBox(height: 12),
            FilledButton(onPressed: onRetry, child: const Text('Retry')),
          ],
        ),
      ),
    );
  }
}
