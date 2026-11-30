import 'dart:async';

import 'package:flutter/material.dart';

import '../../data/authenticated_api_client.dart';

const _programs = ['INTRADAY', 'SWING', 'FNO', 'LONG_TERM', 'SHARED'];
const _statuses = ['BACKLOG', 'IN_PROGRESS', 'BLOCKED', 'REVIEW', 'VERIFIED'];

String _requiredText(Object? value) {
  if (value is! String || value.trim().isEmpty) {
    throw const FormatException('Missing delivery progress text');
  }
  return value;
}

int _count(Object? value) {
  if (value is! int || value < 0) {
    throw const FormatException('Invalid delivery progress count');
  }
  return value;
}

class DeliveryTicket {
  const DeliveryTicket({
    required this.id, required this.program, required this.phase,
    required this.title, required this.acceptance, required this.notionUrl,
    required this.status, required this.dependsOn, this.blocker,
    this.receipt,
  });
  final String id, program, phase, title, acceptance, notionUrl, status;
  final List<String> dependsOn;
  final String? blocker;
  final Map<String, dynamic>? receipt;

  factory DeliveryTicket.parse(Object? raw) {
    if (raw is! Map<String, dynamic> || !_programs.contains(raw['program']) ||
        !_statuses.contains(raw['status']) || raw['dependsOn'] is! List) {
      throw const FormatException('Invalid delivery ticket');
    }
    final id = _requiredText(raw['id']);
    final url = _requiredText(raw['notionUrl']);
    if (!RegExp(r'^(P\d{2}-\d{2}|(?:SW|FO|SH|LT|RM)-\d{2})$').hasMatch(id) ||
        !RegExp(r'^https://app\.notion\.com/(?:p/)?[a-f0-9]{32}(?:\?pvs=204)?$').hasMatch(url)) {
      throw const FormatException('Invalid delivery ticket identity');
    }
    final receipt = raw['receipt'];
    if (receipt != null && (receipt is! Map<String, dynamic> ||
        receipt['ticketId'] != id || receipt['sequence'] is! int ||
        receipt['evidenceRef'] is! String || receipt['revision'] is! String ||
        DateTime.tryParse('${receipt['observedAt']}') == null)) {
      throw const FormatException('Invalid delivery evidence');
    }
    if (raw['status'] == 'VERIFIED' &&
        (receipt is! Map<String, dynamic> || receipt['state'] != 'VERIFIED' ||
         receipt['receiptKind'] != 'REVIEW')) {
      throw const FormatException('Accepted ticket without reviewed evidence');
    }
    return DeliveryTicket(id: id, program: raw['program'] as String,
      phase: _requiredText(raw['phase']), title: _requiredText(raw['title']),
      acceptance: _requiredText(raw['acceptance']), notionUrl: url,
      status: raw['status'] as String,
      dependsOn: List.unmodifiable((raw['dependsOn'] as List).map(_requiredText)),
      blocker: raw['blocker'] as String?, receipt: receipt as Map<String, dynamic>?);
  }
}

class DeliveryPhase {
  const DeliveryPhase(this.name, this.total, this.verified, this.blocked);
  final String name;
  final int total, verified, blocked;
}

class DeliveryProgram {
  const DeliveryProgram(this.id, this.total, this.verified, this.blocked,
      this.inProgress, this.phases);
  final String id;
  final int total, verified, blocked, inProgress;
  final List<DeliveryPhase> phases;
}

class DeliveryObservation {
  const DeliveryObservation(this.program, this.ticketId, this.metric, this.count,
      this.source, this.state, this.observedAt);
  final String program, ticketId, metric, source, state;
  final int? count;
  final DateTime observedAt;
}

class DeliverySnapshot {
  const DeliverySnapshot(this.generatedAt, this.programs, this.tickets, this.observations);
  final DateTime generatedAt;
  final Map<String, DeliveryProgram> programs;
  final List<DeliveryTicket> tickets;
  final List<DeliveryObservation> observations;

  factory DeliverySnapshot.parse(Object? raw) {
    if (raw is! Map<String, dynamic> ||
        raw['contractVersion'] != 'trading.delivery.v1' ||
        raw['tradingAuthority'] != false || raw['programs'] is! List ||
        raw['tickets'] is! List || raw['observations'] is! List) {
      throw const FormatException('Unsupported delivery progress contract');
    }
    final stamp = DateTime.tryParse(_requiredText(raw['generatedAt']));
    if (stamp == null) throw const FormatException('Invalid delivery timestamp');
    final tickets = (raw['tickets'] as List).map(DeliveryTicket.parse).toList();
    final byId = {for (final t in tickets) t.id: t};
    if (byId.length != tickets.length) {
      throw const FormatException('Duplicate delivery tickets');
    }
    for (final t in tickets) {
      if (t.dependsOn.any((id) => !byId.containsKey(id))) {
        throw const FormatException('Unknown delivery dependency');
      }
      if (t.status == 'VERIFIED' && t.dependsOn.any((id) {
        final dep = byId[id]!;
        return dep.status != 'VERIFIED' ||
          (dep.receipt?['sequence'] as int? ?? 0) >
              (t.receipt?['sequence'] as int? ?? 0);
      })) {
        throw const FormatException('Unaccepted delivery dependency');
      }
    }
    final programs = <String, DeliveryProgram>{};
    for (final p in raw['programs'] as List) {
      if (p is! Map<String, dynamic> || !_programs.contains(p['program']) ||
          p['phases'] is! List) {
        throw const FormatException('Invalid delivery program');
      }
      final id = p['program'] as String;
      if (programs.containsKey(id)) {
        throw const FormatException('Duplicate delivery program');
      }
      final rows = tickets.where((t) => t.program == id).toList();
      final total = _count(p['total']);
      final verified = _count(p['verified']);
      final blocked = _count(p['blocked']);
      final inProgress = _count(p['inProgress']);
      if (total != rows.length || verified != rows.where((t) => t.status == 'VERIFIED').length ||
          blocked != rows.where((t) => t.status == 'BLOCKED').length ||
          inProgress != rows.where((t) => t.status == 'IN_PROGRESS' || t.status == 'REVIEW').length) {
        throw const FormatException('Program counts do not reconcile');
      }
      final phases = <DeliveryPhase>[];
      final names = <String>{};
      for (final phase in p['phases'] as List) {
        if (phase is! Map<String, dynamic> || phase['program'] != id) {
          throw const FormatException('Invalid delivery phase');
        }
        final name = _requiredText(phase['phase']);
        final group = rows.where((t) => t.phase == name).toList();
        final count = _count(phase['total']);
        final done = _count(phase['verified']);
        final stopped = _count(phase['blocked']);
        if (!names.add(name) || count == 0 || count != group.length ||
            done != group.where((t) => t.status == 'VERIFIED').length ||
            stopped != group.where((t) => t.status == 'BLOCKED').length) {
          throw const FormatException('Phase counts do not reconcile');
        }
        phases.add(DeliveryPhase(name, count, done, stopped));
      }
      if (phases.fold<int>(0, (sum, phase) => sum + phase.total) != total) {
        throw const FormatException('Incomplete phase inventory');
      }
      programs[id] = DeliveryProgram(id, total, verified, blocked, inProgress,
          List.unmodifiable(phases));
    }
    if (programs.length != _programs.length) {
      throw const FormatException('Incomplete delivery program inventory');
    }
    final observations = <DeliveryObservation>[];
    final observationKeys = <String>{};
    for (final rawObservation in raw['observations'] as List) {
      if (rawObservation is! Map<String, dynamic> ||
          !_programs.contains(rawObservation['program'])) {
        throw const FormatException('Invalid source observation');
      }
      final id = _requiredText(rawObservation['ticketId']);
      final state = _requiredText(rawObservation['state']);
      final observedAt = DateTime.tryParse(_requiredText(rawObservation['observedAt']));
      final hasCount = state == 'OBSERVED' || state == 'PREPARATION_ONLY';
      if (byId[id]?.program != rawObservation['program'] || observedAt == null ||
          !const ['OBSERVED','PREPARATION_ONLY','UNAVAILABLE','NOT_CONNECTED','STALE'].contains(state) ||
          (!hasCount && rawObservation['count'] != null)) {
        throw const FormatException('Invalid observation identity or state');
      }
      final observation = DeliveryObservation(
        rawObservation['program'] as String, id, _requiredText(rawObservation['metric']),
        hasCount ? _count(rawObservation['count']) : null,
        _requiredText(rawObservation['source']), state, observedAt);
      if (!observationKeys.add('${observation.ticketId}:${observation.metric}')) {
        throw const FormatException('Duplicate source observation');
      }
      observations.add(observation);
    }
    return DeliverySnapshot(stamp, Map.unmodifiable(programs), List.unmodifiable(tickets),
      List.unmodifiable(observations));
  }
}

abstract interface class TradingDeliveryProgressRepository {
  Future<DeliverySnapshot> load();
}

class HttpTradingDeliveryProgressRepository implements TradingDeliveryProgressRepository {
  const HttpTradingDeliveryProgressRepository(this.api);
  final AuthenticatedApiClient api;
  @override
  Future<DeliverySnapshot> load() async => DeliverySnapshot.parse(
    await api.getJson('/api/customer/mind/v1/delivery-progress'));
}

class TradingDeliveryProgressPage extends StatefulWidget {
  const TradingDeliveryProgressPage({required this.repository, super.key});
  final TradingDeliveryProgressRepository repository;
  @override
  State<TradingDeliveryProgressPage> createState() => _TradingDeliveryProgressPageState();
}

class _TradingDeliveryProgressPageState extends State<TradingDeliveryProgressPage> {
  DeliverySnapshot? _snapshot;
  String _selected = 'INTRADAY';
  bool _loading = false;
  String? _error;
  Timer? _timer;

  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 30), (_) => _refresh());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    if (!mounted || _loading) return;
    setState(() => _loading = true);
    try {
      final data = await widget.repository.load();
      if (!mounted) return;
      final age = DateTime.now().toUtc().difference(data.generatedAt.toUtc());
      if (age > const Duration(minutes: 2) || age < const Duration(minutes: -2)) {
        throw const FormatException('Stale delivery snapshot');
      }
      setState(() { _snapshot = data; _error = null; });
    } on ApiHttpFailure catch (failure) {
      if (mounted) {
        setState(() {
          _snapshot = null;
          _error = failure.statusCode == 403
            ? 'This progress board is available only to the configured owner.'
            : 'Progress unavailable (HTTP ${failure.statusCode}).';
        });
      }
    } catch (_) {
      if (mounted) {
        setState(() {
          _snapshot = null;
          _error = 'Progress could not be verified. Refresh to retry.';
        });
      }
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  String _label(String program) => switch (program) {
    'INTRADAY' => 'Intraday',
    'SWING' => 'Swing',
    'FNO' => 'F&O',
    'LONG_TERM' => 'Long-term',
    _ => 'Shared',
  };

  String _time(DateTime value) => '${value.toUtc().add(const Duration(hours: 5, minutes: 30)).toIso8601String().substring(0, 16).replaceFirst('T', ' ')} IST';

  Color _statusColor(BuildContext context, String status) => switch(status) {
    'VERIFIED' => Theme.of(context).colorScheme.primary,
    'BLOCKED' => Theme.of(context).colorScheme.error,
    'IN_PROGRESS' || 'REVIEW' => Theme.of(context).colorScheme.tertiary,
    _ => Theme.of(context).colorScheme.onSurfaceVariant,
  };

  Widget _metric(String label, String value) => Expanded(child: Padding(
    padding: const EdgeInsets.all(5),
    child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Text(value, style: Theme.of(context).textTheme.headlineSmall?.copyWith(fontWeight: FontWeight.w800)),
      Text(label, style: Theme.of(context).textTheme.labelSmall),
    ]),
  ));

  Widget _observation(DeliveryObservation observation) => Padding(
    padding: const EdgeInsets.only(top: 8),
    child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Expanded(child: Text('${observation.ticketId} · ${observation.metric.replaceAll('_', ' ')}',
          style: Theme.of(context).textTheme.bodySmall)),
        const SizedBox(width: 8),
        Text(observation.count?.toString() ?? observation.state.replaceAll('_',' '),
          style: const TextStyle(fontSize: 12, fontWeight: FontWeight.w700)),
      ]),
      Text('${observation.source.replaceAll('_',' ')} · ${observation.state.replaceAll('_',' ')} · ${_time(observation.observedAt)}',
        style: Theme.of(context).textTheme.labelSmall),
    ]),
  );

  Widget _ticket(DeliveryTicket t, List<DeliveryObservation> observations) {
    final receipt = t.receipt;
    return Padding(padding: const EdgeInsets.symmetric(vertical: 6),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Expanded(child: Text('${t.id} · ${t.title}', style: const TextStyle(fontWeight: FontWeight.w600))),
          const SizedBox(width: 8),
          Text(t.status.replaceAll('_',' '), style: TextStyle(fontSize: 11,
            fontWeight: FontWeight.w700, color: _statusColor(context,t.status))),
        ]),
        const SizedBox(height: 4),
        Text(t.acceptance, style: Theme.of(context).textTheme.bodySmall),
        if (t.dependsOn.isNotEmpty) Text('Dependencies: ${t.dependsOn.join(', ')}',
          style: Theme.of(context).textTheme.labelSmall),
        if (t.blocker != null) Text('Blocker: ${t.blocker}', style: TextStyle(color: Theme.of(context).colorScheme.error)),
        if (receipt != null) ...[
          Text('Evidence: ${receipt['receiptKind']} · ${_time(DateTime.parse(receipt['observedAt'] as String))}',
            style: Theme.of(context).textTheme.labelSmall),
          SelectableText(receipt['evidenceRef'] as String, style: Theme.of(context).textTheme.labelSmall),
          Text('Revision: ${receipt['revision']}', style: Theme.of(context).textTheme.labelSmall),
        ] else Text('No evidence recorded', style: Theme.of(context).textTheme.labelSmall),
        for (final observation in observations.where((o) => o.ticketId == t.id))
          _observation(observation),
        SelectableText('Notion: ${t.notionUrl}', style: Theme.of(context).textTheme.labelSmall),
      ]));
  }

  @override
  Widget build(BuildContext context) {
    final data = _snapshot;
    final program = data?.programs[_selected];
    final shared = data?.programs['SHARED'];
    final observed = data?.observations.where((o) => o.program == _selected ||
      (_selected == 'LONG_TERM' && o.ticketId == 'SW-01')).toList() ?? const <DeliveryObservation>[];
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(title: const Text('Trading Progress'), actions: [
        IconButton(key: const ValueKey('delivery-refresh'), tooltip: 'Refresh progress',
          onPressed: _loading ? null : _refresh, icon: const Icon(Icons.refresh)),
      ]),
      body: SafeArea(child: Column(children: [
        if (_loading) const LinearProgressIndicator(minHeight: 2),
        Expanded(child: data == null || program == null
          ? Center(child: Padding(padding: const EdgeInsets.all(24),
            child: Text(_error ?? 'Loading verified delivery progress…', textAlign: TextAlign.center)))
          : RefreshIndicator(onRefresh: _refresh, child: ListView(
              padding: const EdgeInsets.all(16), children: [
                Text('IMPLEMENTATION CONTROL CENTER', style: Theme.of(context).textTheme.labelMedium?.copyWith(
                  color: scheme.primary, fontWeight: FontWeight.w800)),
                const SizedBox(height: 8),
                Wrap(spacing: 8, runSpacing: 4, children: [
                  for(final id in _programs)
                    ChoiceChip(key: ValueKey('delivery-tab-$id'), label: Text(_label(id)),
                      selected: id == _selected, onSelected: (_) => setState(() => _selected = id)),
                ]),
                const SizedBox(height: 12),
                Card(child: Padding(padding: const EdgeInsets.all(12), child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text('${_label(_selected)} · delivery acceptance', style: Theme.of(context).textTheme.titleMedium),
                  const SizedBox(height: 8),
                  Row(children: [
                    _metric('Verified / total', '${program.verified}/${program.total}'),
                    _metric('In progress', '${program.inProgress}'),
                    _metric('Blocked', '${program.blocked}'),
                  ]),
                  const SizedBox(height: 8),
                  LinearProgressIndicator(value: program.total == 0 ? 0 : program.verified / program.total),
                  const SizedBox(height: 8),
                  Text('Database snapshot · ${_time(data.generatedAt)}', style: Theme.of(context).textTheme.labelSmall),
                  const SizedBox(height: 6),
                  const Text('Reviewed delivery tickets only. Strategy certification, market data coverage, PAPER and LIVE readiness require separate evidence. This dashboard cannot authorize trades.'),
                ]))),
                if (_selected != 'SHARED' && shared != null)
                  Card(child: ListTile(
                    title: const Text('Shared dependencies'),
                    subtitle: Text('${shared.verified}/${shared.total} verified · counted once'),
                    trailing: const Icon(Icons.chevron_right),
                    onTap: () => setState(() => _selected = 'SHARED'),
                  )),
                const SizedBox(height: 12),
                Card(child: Padding(padding: const EdgeInsets.all(12), child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Text('Observed source progress', style: Theme.of(context).textTheme.titleMedium),
                    if (observed.isEmpty)
                      const Text('Source evidence has not been captured yet. No certification or coverage count claimed.'),
                    if (_selected == 'LONG_TERM')
                      const Text('Daily history (SW-01) is shared with Swing and counted once in delivery progress.'),
                    for (final observation in observed.take(4))
                      _observation(observation),
                    if (observed.length > 4)
                      ExpansionTile(
                        tilePadding: EdgeInsets.zero,
                        title: Text('More source evidence (${observed.length - 4})'),
                        children: [for (final observation in observed.skip(4)) _observation(observation)],
                      ),
                    const Text('Source counts reflect committed observations, not independent strategy certification or trading readiness.'),
                  ]))),
                const SizedBox(height: 12),
                Text('Phase acceptance criteria', style: Theme.of(context).textTheme.titleMedium),
                for (final phase in program.phases)
                  Card(child: ExpansionTile(
                    key: ValueKey('delivery-phase-${phase.name}'),
                    title: Text(phase.name),
                    subtitle: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      Text('${phase.verified}/${phase.total} verified · ${phase.blocked} blocked'),
                      const SizedBox(height: 5),
                      LinearProgressIndicator(value: phase.verified / phase.total),
                    ]),
                    childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
                    children: [
                      for(final ticket in data.tickets.where((t) => t.program == _selected && t.phase == phase.name))
                        _ticket(ticket, data.observations),
                    ],
                  )),
              ],
            ))),
      ])),
    );
  }
}
