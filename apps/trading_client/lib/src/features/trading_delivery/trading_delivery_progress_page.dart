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
    this.receipt, this.stageEvidence = const [],
    this.implementationCompleted = false, this.completionReceipt,
  });
  final String id, program, phase, title, acceptance, notionUrl, status;
  final List<String> dependsOn;
  final String? blocker;
  final Map<String, dynamic>? receipt;
  final bool implementationCompleted;
  final Map<String, dynamic>? completionReceipt;
  final List<Map<String, dynamic>> stageEvidence;

  // Evidence is a recorded activity, not an assertion that a stage passed.
  bool get hasEvidence => receipt != null || stageEvidence.isNotEmpty;
  bool hasKind(String kind) => stageEvidence.any((e) => e['kind'] == kind) ||
      receipt?['receiptKind'] == kind;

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
    final completion = raw['completionReceipt'];
    final completed = raw['implementationCompleted'] ?? (raw['status'] == 'VERIFIED');
    if (completed is! bool ||
        (completion != null && (completion is! Map<String, dynamic> ||
            receipt is! Map<String, dynamic> || completion['ticketId'] != id ||
            completion['definitionVersion'] != raw['definitionVersion'] ||
            completion['state'] != 'IN_PROGRESS' ||
            completion['reasonCode'] != 'IMPLEMENTATION_COMPLETED' ||
            !const ['CI','DATA','RUNTIME'].contains(completion['receiptKind']) ||
            completion['revision'] != receipt['revision'] ||
            completion['sequence'] is! int ||
            (completion['sequence'] as int) > (receipt['sequence'] as int) ||
            completion['evidenceRef'] is! String ||
            DateTime.tryParse('${completion['observedAt']}') == null)) ||
        (completed && completion == null &&
            (receipt is! Map<String, dynamic> || receipt['state'] != 'VERIFIED')) ||
        (!completed && (completion != null || raw['status'] == 'VERIFIED'))) {
      throw const FormatException('Invalid implementation completion evidence');
    }
    final stages = <Map<String, dynamic>>[];
    final kinds = <String>{};
    final rawStages = raw['stageEvidence'] ?? const [];
    if (rawStages is! List) throw const FormatException('Invalid stage evidence');
    for (final stage in rawStages) {
      if (stage is! Map<String, dynamic> ||
          !const ['CI','DATA','RUNTIME','REVIEW'].contains(stage['kind']) ||
          !kinds.add(stage['kind'] as String) ||
          !const ['IN_PROGRESS','BLOCKED','REVIEW','VERIFIED','REOPENED'].contains(stage['state']) ||
          stage['evidenceRef'] is! String || stage['revision'] is! String ||
          stage['reasonCode'] is! String ||
          DateTime.tryParse('${stage['observedAt']}') == null) {
        throw const FormatException('Invalid stage evidence');
      }
      stages.add(Map.unmodifiable(stage));
    }
    return DeliveryTicket(id: id, program: raw['program'] as String,
      phase: _requiredText(raw['phase']), title: _requiredText(raw['title']),
      acceptance: _requiredText(raw['acceptance']), notionUrl: url,
      status: raw['status'] as String,
      dependsOn: List.unmodifiable((raw['dependsOn'] as List).map(_requiredText)),
      blocker: raw['blocker'] as String?, receipt: receipt as Map<String, dynamic>?,
      stageEvidence: List.unmodifiable(stages), implementationCompleted: completed,
      completionReceipt: completion as Map<String, dynamic>?);
  }
}

class DeliveryPhase {
  const DeliveryPhase(this.name, this.total, this.verified, this.blocked, this.completed);
  final String name;
  final int total, verified, blocked, completed;
}

class DeliveryProgram {
  const DeliveryProgram(this.id, this.total, this.verified, this.blocked,
      this.inProgress, this.phases, this.completed);
  final String id;
  final int total, verified, blocked, inProgress, completed;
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
      final completed = _count(p['completed'] ?? verified);
      final inProgress = _count(p['inProgress']);
      if (total != rows.length || completed != rows.where((t) => t.implementationCompleted).length ||
          verified != rows.where((t) => t.status == 'VERIFIED').length ||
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
        final implemented = _count(phase['completed'] ?? done);
        if (!names.add(name) || count == 0 || count != group.length ||
            implemented != group.where((t) => t.implementationCompleted).length ||
            done != group.where((t) => t.status == 'VERIFIED').length ||
            stopped != group.where((t) => t.status == 'BLOCKED').length) {
          throw const FormatException('Phase counts do not reconcile');
        }
        phases.add(DeliveryPhase(name, count, done, stopped, implemented));
      }
      if (phases.fold<int>(0, (sum, phase) => sum + phase.total) != total) {
        throw const FormatException('Incomplete phase inventory');
      }
      programs[id] = DeliveryProgram(id, total, verified, blocked, inProgress,
          List.unmodifiable(phases), completed);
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
  static const _snapshotLifetime = Duration(minutes: 2);
  static const _loadTimeout = Duration(seconds: 20);
  static const _signInRequired = 'Sign in again to view delivery progress.';

  DeliverySnapshot? _snapshot;
  String _selected = 'INTRADAY';
  bool _loading = false;
  String? _error;
  Timer? _timer;
  Timer? _snapshotExpiry;

  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 30), (_) => _refresh());
  }

  @override
  void dispose() {
    _timer?.cancel();
    _snapshotExpiry?.cancel();
    super.dispose();
  }

  void _showUnavailable(String message) {
    _snapshotExpiry?.cancel();
    setState(() {
      _snapshot = null;
      _error = message;
    });
  }

  Future<void> _refresh() async {
    if (!mounted || _loading) return;
    setState(() => _loading = true);
    try {
      final data = await widget.repository.load().timeout(_loadTimeout);
      if (!mounted) return;
      final age = DateTime.now().toUtc().difference(data.generatedAt.toUtc());
      if (age >= _snapshotLifetime || age < -_snapshotLifetime) {
        _showUnavailable('Progress snapshot is stale. Refresh to retry.');
        return;
      }
      // Limit the lifetime even if the next refresh stalls or the server clock is ahead.
      _snapshotExpiry?.cancel();
      _snapshotExpiry = Timer(
        age.isNegative ? _snapshotLifetime : _snapshotLifetime - age,
        () => _showUnavailable('Progress snapshot is stale. Refresh to retry.'),
      );
      setState(() {
        _snapshot = data;
        _error = null;
      });
    } on ApiAuthenticationRequired {
      if (mounted) _showUnavailable(_signInRequired);
    } on ApiHttpFailure catch (failure) {
      if (!mounted) return;
      _showUnavailable(switch (failure.statusCode) {
        401 => _signInRequired,
        403 => 'This progress board is available only to the configured owner.',
        _ => 'Progress unavailable (HTTP ${failure.statusCode}).',
      });
    } on TimeoutException {
      if (mounted) _showUnavailable('Progress refresh timed out. Refresh to retry.');
    } catch (_) {
      if (mounted) _showUnavailable('Progress could not be verified. Refresh to retry.');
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

  String _statusLabel(String status) => switch(status) {
    'IN_PROGRESS' => 'In progress',
    'REVIEW' => 'Under review',
    'VERIFIED' => 'Accepted',
    'BLOCKED' => 'Blocked',
    _ => 'Backlog',
  };

  Widget _evidenceSummary(DeliveryTicket t, List<DeliveryObservation> observations) {
    final observed = observations.where((o) => o.ticketId == t.id && o.state == 'OBSERVED').length;
    final labels = <String>[
      if (t.hasKind('CI')) 'CI',
      if (t.hasKind('DATA')) 'Data',
      if (t.hasKind('RUNTIME')) 'Runtime',
      if (t.hasKind('REVIEW')) 'Review receipt',
      if (observed > 0) '$observed live metrics',
    ];
    return Text(labels.isEmpty ? 'No evidence recorded' : 'Evidence: ${labels.join(' · ')}',
      style: Theme.of(context).textTheme.labelSmall);
  }

  Widget _ticket(DeliveryTicket t, List<DeliveryObservation> observations, {bool showTitle = true}) {
    final receipt = t.receipt;
    return Padding(padding: const EdgeInsets.symmetric(vertical: 6),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        if (showTitle) Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Expanded(child: Text('${t.id} · ${t.title}', style: const TextStyle(fontWeight: FontWeight.w600))),
          const SizedBox(width: 8),
          Text(t.implementationCompleted && t.status == 'IN_PROGRESS' ? 'COMPLETED' : t.status.replaceAll('_',' '), style: TextStyle(fontSize: 11,
            fontWeight: FontWeight.w700, color: t.implementationCompleted && t.status == 'IN_PROGRESS' ? Theme.of(context).colorScheme.primary : _statusColor(context,t.status))),
        ]),
        const SizedBox(height: 4),
        Text(t.acceptance, style: Theme.of(context).textTheme.bodySmall),
        if (t.implementationCompleted && t.status != 'VERIFIED')
          const Text('Implementation completed · formal verification pending'),
        if (t.completionReceipt != null)
          SelectableText('Completion evidence: ${t.completionReceipt!['evidenceRef']} · ${t.completionReceipt!['revision']}',
            style: Theme.of(context).textTheme.labelSmall),
        if (t.dependsOn.isNotEmpty) Text('Dependencies: ${t.dependsOn.join(', ')}',
          style: Theme.of(context).textTheme.labelSmall),
        if (t.blocker != null) Text('Blocker: ${t.blocker}', style: TextStyle(color: Theme.of(context).colorScheme.error)),
        if (receipt != null) ...[
          Text('Evidence: ${receipt['receiptKind']} · ${_time(DateTime.parse(receipt['observedAt'] as String))}',
            style: Theme.of(context).textTheme.labelSmall),
          SelectableText(receipt['evidenceRef'] as String, style: Theme.of(context).textTheme.labelSmall),
          Text('Revision: ${receipt['revision']}', style: Theme.of(context).textTheme.labelSmall),
        ] else Text('No evidence recorded', style: Theme.of(context).textTheme.labelSmall),
        for (final stage in t.stageEvidence) ...[
          const SizedBox(height: 5),
          Text('${stage['kind']} · ${stage['state']} · ${_time(DateTime.parse(stage['observedAt'] as String))}',
            style: Theme.of(context).textTheme.labelSmall),
          Text('${stage['reasonCode']}'.replaceAll('_', ' '), style: Theme.of(context).textTheme.bodySmall),
          SelectableText('${stage['evidenceRef']} · ${stage['revision']}',
            style: Theme.of(context).textTheme.labelSmall),
        ],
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
    final rows = data?.tickets.where((t) => t.program == _selected).toList() ?? const <DeliveryTicket>[];
    final reviewing = rows.where((t) => t.status == 'REVIEW').length;
    final active = rows.where((t) => t.status == 'IN_PROGRESS' && !t.implementationCompleted).length;
    final evidenced = rows.where((t) => t.hasEvidence).length;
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
                    _metric('Completed / total', '${program.completed}/${program.total}'),
                    _metric('In progress', '$active'),
                    _metric('Under review', '$reviewing'),
                    _metric('Blocked', '${program.blocked}'),
                  ]),
                  const SizedBox(height: 8),
                  Text('Formal verification · ${program.verified}/${program.total} verified',
                    style: Theme.of(context).textTheme.labelMedium),
                  LinearProgressIndicator(minHeight: 4,
                    value: program.total == 0 ? 0 : program.completed / program.total,
                    color: scheme.primary),
                  const SizedBox(height: 8),
                  Text('Evidence recorded · $evidenced/${program.total} tickets',
                    style: Theme.of(context).textTheme.labelMedium),
                  const SizedBox(height: 4),
                  LinearProgressIndicator(minHeight: 4,
                    value: program.total == 0 ? 0 : evidenced / program.total,
                    color: scheme.tertiary),
                  const SizedBox(height: 8),
                  Text('Database snapshot · ${_time(data.generatedAt)}', style: Theme.of(context).textTheme.labelSmall),
                  const SizedBox(height: 6),
                  Text('Implementation completion is separate from formal acceptance and trading readiness.',
                    style: Theme.of(context).textTheme.bodySmall),
                ]))),
                if (_selected != 'SHARED' && shared != null)
                  Card(child: ListTile(
                    title: const Text('Shared dependencies'),
                    subtitle: Text('${shared.completed}/${shared.total} completed · ${shared.verified}/${shared.total} verified · counted once'),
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
                Text('Ticket progress and acceptance', style: Theme.of(context).textTheme.titleMedium),
                if (_selected == 'SHARED')
                  for (final ticket in rows)
                    Card(margin: const EdgeInsets.symmetric(vertical: 3), child: ExpansionTile(
                      key: ValueKey('delivery-ticket-${ticket.id}'),
                      tilePadding: const EdgeInsets.symmetric(horizontal: 12),
                      title: Text('${ticket.id} · ${ticket.title}', style: Theme.of(context).textTheme.bodyMedium),
                      subtitle: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                        Text(ticket.implementationCompleted && ticket.status == 'IN_PROGRESS' ? 'Completed' : _statusLabel(ticket.status), style: Theme.of(context).textTheme.labelMedium?.copyWith(
                          color: ticket.implementationCompleted && ticket.status == 'IN_PROGRESS' ? scheme.primary : _statusColor(context, ticket.status), fontWeight: FontWeight.w700)),
                        _evidenceSummary(ticket, observed),
                      ]),
                      childrenPadding: const EdgeInsets.fromLTRB(12,0,12,8),
                      children: [_ticket(ticket, data.observations, showTitle: false)],
                    )),
                if (_selected != 'SHARED')
                for (final phase in program.phases)
                  Card(child: ExpansionTile(
                    key: ValueKey('delivery-phase-${phase.name}'),
                    title: Text(phase.name),
                    subtitle: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      Text('${phase.completed}/${phase.total} completed · ${phase.verified}/${phase.total} verified · ${phase.blocked} blocked'),
                      const SizedBox(height: 5),
                      LinearProgressIndicator(value: phase.completed / phase.total),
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
