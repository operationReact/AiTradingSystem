import 'dart:async';

import 'package:flutter/material.dart';
import 'package:url_launcher/url_launcher.dart';

import '../data/mind_news_decision_repository.dart';

/// Connects the News Analyzer to MintTick Mind for one instrument and cutoff.
///
/// It answers, for a real instrument: what happened and where from, what direction and confidence
/// Mind infers with evidence, whether the news is new/stale/conflicting/too uncertain, and how Mind
/// uses it both when news alone surfaces the stock and when a strategy already selected it — in PAPER
/// and (advisory) LIVE. It is read-only research and never triggers a trading action.
class MindNewsDecisionPanel extends StatefulWidget {
  const MindNewsDecisionPanel({
    required this.instrumentId,
    required this.asOf,
    required this.repository,
    this.initialStrategyDirection,
    super.key,
  });

  final int instrumentId;
  final DateTime asOf;
  final MindNewsDecisionRepository repository;

  /// When provided, the panel opens in STRATEGY_SELECTED mode on that side (+1 long / -1 short).
  final int? initialStrategyDirection;

  @override
  State<MindNewsDecisionPanel> createState() => _MindNewsDecisionPanelState();
}

class _MindNewsDecisionPanelState extends State<MindNewsDecisionPanel> {
  // null = news alone (candidate), 1 = strategy long, -1 = strategy short.
  int? _strategyDirection;
  late Future<MindNewsDecision?> _future;
  bool _showDrivers = false;

  @override
  void initState() {
    super.initState();
    _strategyDirection = widget.initialStrategyDirection == null
        ? null
        : widget.initialStrategyDirection!.sign;
    _future = _load();
  }

  Future<MindNewsDecision?> _load() async {
    try {
      return await widget.repository.decisionFor(
        instrumentId: widget.instrumentId,
        asOf: widget.asOf,
        strategyDirection: _strategyDirection,
      );
    } catch (_) {
      return null; // No stale or invented fallback.
    }
  }

  void _selectMode(int? direction) {
    if (direction == _strategyDirection) return;
    setState(() {
      _strategyDirection = direction;
      _showDrivers = false;
      _future = _load();
    });
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Column(
      key: const ValueKey('mind-news-decision'),
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text('MintTick Mind · news decision',
          style: theme.textTheme.titleSmall?.copyWith(fontWeight: FontWeight.w700)),
        Text('Read-only research · news can surface a stock or inform a selected one · it never places an order',
          style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
        const SizedBox(height: 10),
        _modeSelector(theme),
        const SizedBox(height: 12),
        FutureBuilder<MindNewsDecision?>(
          future: _future,
          builder: (context, snapshot) {
            if (snapshot.connectionState != ConnectionState.done) {
              return const Padding(
                padding: EdgeInsets.symmetric(vertical: 24),
                child: Center(child: CircularProgressIndicator(strokeWidth: 2)),
              );
            }
            final decision = snapshot.data;
            if (decision == null) {
              return Row(
                key: const ValueKey('mind-news-decision-unavailable'),
                children: [
                  Expanded(child: Text(
                    'Mind could not produce a news decision for this instrument and cutoff.',
                    style: theme.textTheme.bodySmall)),
                  TextButton(
                    onPressed: () => setState(() => _future = _load()),
                    child: const Text('Retry')),
                ],
              );
            }
            return _decisionBody(theme, decision);
          },
        ),
      ],
    );
  }

  Widget _modeSelector(ThemeData theme) {
    Widget seg(String label, int? direction) {
      final selected = direction == _strategyDirection;
      return Expanded(
        child: InkWell(
          key: ValueKey('mind-news-decision-mode-${direction ?? 'alone'}'),
          onTap: () => _selectMode(direction),
          child: Container(
            padding: const EdgeInsets.symmetric(vertical: 9),
            alignment: Alignment.center,
            decoration: BoxDecoration(
              color: selected ? theme.colorScheme.secondaryContainer : Colors.transparent,
              border: Border.all(color: theme.colorScheme.outlineVariant),
            ),
            child: Text(label,
              textAlign: TextAlign.center,
              style: theme.textTheme.labelMedium?.copyWith(
                fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                color: selected
                    ? theme.colorScheme.onSecondaryContainer
                    : theme.colorScheme.onSurfaceVariant)),
          ),
        ),
      );
    }

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text('HOW MIND IS ASKED TO USE THE NEWS',
          style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
        const SizedBox(height: 5),
        ClipRRect(
          borderRadius: BorderRadius.circular(9),
          child: Row(children: [
            seg('News alone', null),
            seg('If strategy is long', 1),
            seg('If strategy is short', -1),
          ]),
        ),
        const SizedBox(height: 4),
        Text(_strategyDirection == null
            ? 'News alone: does a news event surface this stock and a direction on its own?'
            : 'Strategy selected: a strategy already chose ${_strategyDirection == 1 ? 'a long' : 'a short'}; how does the news inform it?',
          style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
      ],
    );
  }

  Widget _decisionBody(ThemeData theme, MindNewsDecision d) {
    final muted = theme.colorScheme.onSurfaceVariant;
    return Column(
      key: const ValueKey('mind-news-decision-body'),
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        // 1. What Mind concluded in one line.
        Container(
          width: double.infinity,
          padding: const EdgeInsets.all(12),
          decoration: BoxDecoration(
            color: theme.colorScheme.surfaceContainerHighest.withValues(alpha: 0.35),
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: theme.colorScheme.outlineVariant),
          ),
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text(d.headline,
              style: theme.textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w700)),
            const SizedBox(height: 4),
            Text('${d.tradingSymbol} · as of ${_ist(d.asOf)}',
              style: theme.textTheme.labelSmall?.copyWith(color: muted)),
          ]),
        ),
        const SizedBox(height: 10),

        // 2. Impact, direction, confidence, candidate side / strategy alignment.
        Wrap(spacing: 8, runSpacing: 8, children: [
          _chip(theme, 'Impact', d.impact, _impactColor(theme, d.impact)),
          _chip(theme, 'Direction', _directionLabel(d.direction), _directionColor(theme, d.direction)),
          _chip(theme, 'Confidence', '${d.confidenceBand} · ${d.confidencePercent}%',
            _confidenceColor(theme, d.confidenceBand)),
          if (d.isCandidateMode)
            _chip(theme, 'News-surfaced side', d.candidateSide ?? 'NONE',
              _sideColor(theme, d.candidateSide))
          else
            _chip(theme, 'Vs strategy', _alignmentLabel(d.strategyAlignment),
              _alignmentColor(theme, d.strategyAlignment)),
        ]),
        const SizedBox(height: 8),
        if (d.netDirection != null)
          Text('Net evidence direction ${d.netDirection!.toStringAsFixed(2)} '
              '(confidence- and materiality-weighted, range -1…+1)',
            style: theme.textTheme.labelSmall?.copyWith(color: muted)),
        Align(
          alignment: Alignment.centerLeft,
          child: TextButton(
            key: const ValueKey('mind-news-decision-drivers-toggle'),
            onPressed: () => setState(() => _showDrivers = !_showDrivers),
            child: Text(_showDrivers ? 'Hide confidence reasoning' : 'Why this confidence?'),
          ),
        ),
        if (_showDrivers)
          for (final driver in d.confidenceDrivers)
            Padding(
              padding: const EdgeInsets.only(bottom: 3),
              child: Text('• $driver', style: theme.textTheme.labelSmall?.copyWith(color: muted)),
            ),

        const SizedBox(height: 6),
        // 3. New / stale / conflicting / too uncertain.
        _dataStateBanner(theme, d),
        const SizedBox(height: 10),

        // 4. How Mind uses it in PAPER and LIVE.
        Text('WHAT MIND CONCLUDES', style: theme.textTheme.labelSmall?.copyWith(color: muted)),
        const SizedBox(height: 5),
        _modeConclusionCard(theme, 'Paper', d.paper),
        const SizedBox(height: 7),
        _modeConclusionCard(theme, 'Live', d.live),
        const SizedBox(height: 12),

        // Evidence — where the information came from.
        Text('EVIDENCE · ${d.includedCount} included · ${d.excludedCount} excluded',
          style: theme.textTheme.labelSmall?.copyWith(color: muted)),
        const SizedBox(height: 4),
        if (d.evidence.isEmpty)
          Text('No per-article evidence is attached at this cutoff.',
            style: theme.textTheme.bodySmall?.copyWith(color: muted))
        else
          for (final e in d.evidence.take(6)) _evidenceRow(theme, e),

        const SizedBox(height: 10),
        for (final limit in d.limitations)
          Padding(
            padding: const EdgeInsets.only(bottom: 3),
            child: Text('• $limit', style: theme.textTheme.labelSmall?.copyWith(color: muted)),
          ),
      ],
    );
  }

  Widget _dataStateBanner(ThemeData theme, MindNewsDecision d) {
    final (label, explain, color) = switch (d.dataState) {
      'FRESH' => ('New', 'Evidence is within the fresh part of its validity window.', theme.colorScheme.primary),
      'AGING' => ('Aging', 'Some evidence is past the fresh window but still valid.', theme.colorScheme.tertiary),
      'STALE' => ('Stale', 'All usable evidence is aging within its validity window.', theme.colorScheme.tertiary),
      'CONFLICTING' => ('Conflicting', 'Evidence conflicts or sits inside an event blackout; direction is not trusted.', theme.colorScheme.error),
      'UNCERTAIN' => ('Too uncertain', 'Coverage exists but nothing is usable, or the direction cannot be trusted.', theme.colorScheme.error),
      'NO_COVERAGE' => ('No coverage', 'No analyzed article mentions this instrument at this cutoff.', theme.colorScheme.onSurfaceVariant),
      _ => ('Unavailable', 'The news lookup was unavailable. Nothing is inferred.', theme.colorScheme.onSurfaceVariant),
    };
    return Container(
      key: ValueKey('mind-news-decision-state-${d.dataState}'),
      width: double.infinity,
      padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 9),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.10),
        borderRadius: BorderRadius.circular(9),
        border: Border.all(color: color.withValues(alpha: 0.5)),
      ),
      child: Row(children: [
        Icon(_stateIcon(d.dataState), size: 17, color: color),
        const SizedBox(width: 9),
        Expanded(child: RichText(text: TextSpan(style: theme.textTheme.bodySmall, children: [
          TextSpan(text: '$label. ', style: TextStyle(fontWeight: FontWeight.w700, color: color)),
          TextSpan(text: explain, style: TextStyle(color: theme.colorScheme.onSurface)),
        ]))),
      ]),
    );
  }

  Widget _modeConclusionCard(ThemeData theme, String title, MindNewsModeConclusion c) {
    final muted = theme.colorScheme.onSurfaceVariant;
    final postureColor = switch (c.posture) {
      'SUPPORTS' => theme.colorScheme.primary,
      'CONFLICTS' => theme.colorScheme.error,
      'NEUTRAL' => theme.colorScheme.tertiary,
      _ => muted,
    };
    return Container(
      key: ValueKey('mind-news-decision-mode-card-${title.toLowerCase()}'),
      width: double.infinity,
      padding: const EdgeInsets.all(11),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(9),
        border: Border.all(color: theme.colorScheme.outlineVariant),
      ),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Text('$title mode', style: theme.textTheme.labelMedium?.copyWith(fontWeight: FontWeight.w700)),
          const Spacer(),
          if (!c.available)
            _chip(theme, '', 'Not available', muted)
          else
            _chip(theme, '', c.posture, postureColor),
        ]),
        const SizedBox(height: 6),
        Text(c.conclusion, style: theme.textTheme.bodySmall),
      ]),
    );
  }

  Widget _evidenceRow(ThemeData theme, MindNewsDecisionEvidence e) {
    final muted = theme.colorScheme.onSurfaceVariant;
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 5),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Icon(e.included ? Icons.check_circle_outline : Icons.remove_circle_outline,
            size: 15, color: e.included ? theme.colorScheme.primary : muted),
          const SizedBox(width: 6),
          Expanded(child: Text('${e.source}${e.publishedAt == null ? '' : ' · ${_ist(e.publishedAt!)}'}',
            style: theme.textTheme.labelSmall?.copyWith(color: muted))),
          Text(e.included ? e.freshness : 'excluded',
            style: theme.textTheme.labelSmall?.copyWith(
              color: e.included
                  ? (e.freshness == 'FRESH' ? theme.colorScheme.primary : theme.colorScheme.tertiary)
                  : muted)),
        ]),
        Text(e.title, maxLines: 2, overflow: TextOverflow.ellipsis,
          style: theme.textTheme.bodySmall),
        if (!e.included && e.status.isNotEmpty)
          Text('Excluded: ${e.status.toLowerCase().replaceAll('_', ' ')}',
            style: theme.textTheme.labelSmall?.copyWith(color: muted)),
        if (e.url != null)
          Align(
            alignment: Alignment.centerLeft,
            child: TextButton.icon(
              onPressed: () => unawaited(_openSource(e.url!)),
              icon: const Icon(Icons.open_in_new, size: 14),
              label: const Text('Publisher source'),
              style: TextButton.styleFrom(padding: const EdgeInsets.symmetric(horizontal: 4)),
            ),
          ),
      ]),
    );
  }

  Widget _chip(ThemeData theme, String label, String value, Color color) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 5),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(20),
        border: Border.all(color: color.withValues(alpha: 0.45)),
      ),
      child: Text(label.isEmpty ? value : '$label: $value',
        style: theme.textTheme.labelSmall?.copyWith(color: color, fontWeight: FontWeight.w700)),
    );
  }

  static String _directionLabel(String d) => switch (d) {
    'POSITIVE' => 'Positive', 'NEGATIVE' => 'Negative',
    'NEUTRAL' => 'Neutral', _ => 'Uncertain',
  };

  static String _alignmentLabel(String? a) => switch (a) {
    'AGREES' => 'Agrees', 'CONFLICTS' => 'Conflicts',
    'NEUTRAL' => 'Neutral', _ => 'Insufficient',
  };

  Color _impactColor(ThemeData t, String impact) => switch (impact) {
    'MATERIAL' => t.colorScheme.primary, 'MINOR' => t.colorScheme.tertiary,
    _ => t.colorScheme.onSurfaceVariant,
  };
  Color _directionColor(ThemeData t, String d) => switch (d) {
    'POSITIVE' => t.colorScheme.primary, 'NEGATIVE' => t.colorScheme.error,
    'NEUTRAL' => t.colorScheme.tertiary, _ => t.colorScheme.onSurfaceVariant,
  };
  Color _confidenceColor(ThemeData t, String band) => switch (band) {
    'HIGH' => t.colorScheme.primary, 'MODERATE' => t.colorScheme.tertiary,
    'LOW' => t.colorScheme.error, _ => t.colorScheme.onSurfaceVariant,
  };
  Color _sideColor(ThemeData t, String? side) => switch (side) {
    'LONG' => t.colorScheme.primary, 'SHORT' => t.colorScheme.error,
    _ => t.colorScheme.onSurfaceVariant,
  };
  Color _alignmentColor(ThemeData t, String? a) => switch (a) {
    'AGREES' => t.colorScheme.primary, 'CONFLICTS' => t.colorScheme.error,
    'NEUTRAL' => t.colorScheme.tertiary, _ => t.colorScheme.onSurfaceVariant,
  };
  IconData _stateIcon(String s) => switch (s) {
    'FRESH' => Icons.fiber_new_outlined, 'AGING' => Icons.history_toggle_off,
    'STALE' => Icons.hourglass_bottom, 'CONFLICTING' => Icons.warning_amber_rounded,
    'UNCERTAIN' => Icons.help_outline, 'NO_COVERAGE' => Icons.inbox_outlined,
    _ => Icons.cloud_off_outlined,
  };

  Future<void> _openSource(Uri uri) async {
    if (uri.scheme != 'https' || uri.host.isEmpty || uri.userInfo.isNotEmpty) return;
    try {
      await launchUrl(uri, mode: LaunchMode.externalApplication);
    } catch (_) {
      // A browser error never mutates evidence or triggers trading actions.
    }
  }

  static String _ist(DateTime input) {
    final date = input.toUtc().add(const Duration(hours: 5, minutes: 30));
    String two(int n) => n.toString().padLeft(2, '0');
    return '${two(date.day)}/${two(date.month)}/${date.year} '
        '${two(date.hour)}:${two(date.minute)} IST';
  }
}
