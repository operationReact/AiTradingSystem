import 'package:flutter/material.dart';
import 'package:url_launcher/url_launcher.dart';

import '../data/mind_news_article_repository.dart';
import '../data/mind_news_decision_repository.dart';
import 'mind_news_decision_panel.dart';

/// News-first Mind assessment for one analyzed article.
///
/// Shows the article's timing and validity, then how each stock its analysis named resolves to a
/// canonical active NSE cash-equity instrument. Only a uniquely resolved stock receives a Mind decision,
/// evaluated at the resolution cutoff. Ambiguous or unknown names are shown as such and are never
/// assessed. The page is read-only research and never places or authorizes an order.
class MindArticleAssessmentPage extends StatefulWidget {
  const MindArticleAssessmentPage({
    required this.articleId,
    required this.resolutionRepository,
    required this.decisionRepository,
    super.key,
  });

  final String articleId;
  final MindNewsArticleRepository resolutionRepository;
  final MindNewsDecisionRepository decisionRepository;

  @override
  State<MindArticleAssessmentPage> createState() => _MindArticleAssessmentPageState();
}

class _MindArticleAssessmentPageState extends State<MindArticleAssessmentPage> {
  late Future<MindNewsArticleResolution?> _future;

  @override
  void initState() {
    super.initState();
    _future = _load();
  }

  Future<MindNewsArticleResolution?> _load() async {
    try {
      return await widget.resolutionRepository.resolutionFor(articleId: widget.articleId);
    } catch (_) {
      return null; // Unavailable, not permitted or untrustworthy: nothing is inferred.
    }
  }

  void _retry() => setState(() => _future = _load());

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Mind assessment')),
      body: SafeArea(
        child: FutureBuilder<MindNewsArticleResolution?>(
          future: _future,
          builder: (context, snapshot) {
            if (snapshot.connectionState != ConnectionState.done) {
              return const Center(child: CircularProgressIndicator());
            }
            final resolution = snapshot.data;
            if (resolution == null) {
              return _unavailable(context);
            }
            return _body(context, resolution);
          },
        ),
      ),
    );
  }

  Widget _unavailable(BuildContext context) {
    final theme = Theme.of(context);
    return Center(
      key: const ValueKey('mind-article-assessment-unavailable'),
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Column(mainAxisSize: MainAxisSize.min, children: [
          Icon(Icons.cloud_off_outlined, size: 30, color: theme.colorScheme.onSurfaceVariant),
          const SizedBox(height: 12),
          Text('This article cannot be assessed right now. It may be unavailable or no longer '
              'permitted for display. Nothing is inferred.',
              textAlign: TextAlign.center, style: theme.textTheme.bodyMedium),
          const SizedBox(height: 12),
          OutlinedButton(onPressed: _retry, child: const Text('Retry')),
        ]),
      ),
    );
  }

  Widget _body(BuildContext context, MindNewsArticleResolution r) {
    final theme = Theme.of(context);
    final muted = theme.colorScheme.onSurfaceVariant;
    return SingleChildScrollView(
      padding: const EdgeInsets.all(16),
      child: Column(
        key: const ValueKey('mind-article-assessment'),
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          // Article: what happened and where it came from.
          Text(r.title, style: theme.textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w700)),
          const SizedBox(height: 4),
          Text('${r.source} · published ${_ist(r.publishedAt)}', style: theme.textTheme.labelSmall?.copyWith(color: muted)),
          const SizedBox(height: 10),

          // Timing preserved: when it was seen, analyzed, and how long it remains valid.
          _timingCard(theme, r),
          const SizedBox(height: 14),

          // Stock mapping and per-stock Mind assessment.
          Text('AFFECTED STOCKS · AS THE ANALYZER NAMED THEM',
            style: theme.textTheme.labelSmall?.copyWith(color: muted)),
          const SizedBox(height: 6),
          if (!r.analyzed)
            _note(theme, 'The analysis did not complete (${r.analysisStatus.toLowerCase()}). No stock is assessed.')
          else if (r.symbols.isEmpty)
            _note(theme, 'The analyzer named no stocks for this article, so Mind has no stock to assess.')
          else
            for (final s in r.symbols) _symbolCard(context, r, s),

          const SizedBox(height: 14),
          for (final limit in r.limitations)
            Padding(
              padding: const EdgeInsets.only(bottom: 3),
              child: Text('• $limit', style: theme.textTheme.labelSmall?.copyWith(color: muted)),
            ),
          if (r.url != null)
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton.icon(
                onPressed: () => _openSource(r.url!),
                icon: const Icon(Icons.open_in_new, size: 15),
                label: const Text('Publisher source'),
              ),
            ),
        ],
      ),
    );
  }

  Widget _timingCard(ThemeData theme, MindNewsArticleResolution r) {
    final muted = theme.colorScheme.onSurfaceVariant;
    final inWindow = r.withinValidityAtAsOf;
    final color = inWindow ? theme.colorScheme.primary : theme.colorScheme.tertiary;
    return Container(
      key: const ValueKey('mind-article-timing'),
      width: double.infinity,
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: theme.colorScheme.outlineVariant),
      ),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _timingRow(theme, 'Published', _ist(r.publishedAt)),
        _timingRow(theme, 'Received by MintTick', _ist(r.ingestedAt)),
        _timingRow(theme, 'Analyzed', r.analyzedAt == null ? 'not completed' : _ist(r.analyzedAt!)),
        _timingRow(theme, 'Valid until', '${_ist(r.validUntil)}${r.horizon == null ? '' : ' · ${r.horizon!.toLowerCase().replaceAll('_', ' ')} horizon'}'),
        const SizedBox(height: 6),
        Row(children: [
          Icon(inWindow ? Icons.check_circle_outline : Icons.history_toggle_off, size: 15, color: color),
          const SizedBox(width: 6),
          Expanded(child: Text(
            inWindow
                ? 'Inside its validity window at ${_ist(r.asOf)}.'
                : 'Outside its validity window at ${_ist(r.asOf)}. Mind will not treat it as current.',
            style: theme.textTheme.labelSmall?.copyWith(color: color))),
        ]),
        Text('Assessed as of ${_ist(r.asOf)}', style: theme.textTheme.labelSmall?.copyWith(color: muted)),
      ]),
    );
  }

  Widget _timingRow(ThemeData theme, String label, String value) => Padding(
    padding: const EdgeInsets.only(bottom: 3),
    child: Row(children: [
      SizedBox(width: 132, child: Text(label, style: theme.textTheme.labelSmall)),
      Expanded(child: Text(value, style: theme.textTheme.bodySmall)),
    ]),
  );

  Widget _symbolCard(BuildContext context, MindNewsArticleResolution r, MindNewsSymbolResolution s) {
    final theme = Theme.of(context);
    final muted = theme.colorScheme.onSurfaceVariant;
    final id = s.instrumentId;
    return Container(
      key: ValueKey('mind-article-symbol-${s.symbol}'),
      margin: const EdgeInsets.only(bottom: 12),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: theme.colorScheme.outlineVariant),
      ),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Expanded(child: Text(s.tradingSymbol ?? s.symbol,
            style: theme.textTheme.titleSmall?.copyWith(fontWeight: FontWeight.w700))),
          Text(_statusLabel(s.status),
            style: theme.textTheme.labelSmall?.copyWith(
              color: s.status == 'RESOLVED' ? theme.colorScheme.primary : muted,
              fontWeight: FontWeight.w700)),
        ]),
        const SizedBox(height: 4),
        Text(_statusExplanation(s), style: theme.textTheme.labelSmall?.copyWith(color: muted)),
        if (s.status == 'RESOLVED' && id != null) ...[
          const SizedBox(height: 10),
          MindNewsDecisionPanel(
            key: ValueKey('mind-article-decision-$id'),
            instrumentId: id,
            asOf: r.asOf,
            repository: widget.decisionRepository,
          ),
        ],
      ]),
    );
  }

  Widget _note(ThemeData theme, String text) => Container(
    width: double.infinity,
    padding: const EdgeInsets.all(12),
    decoration: BoxDecoration(
      borderRadius: BorderRadius.circular(10),
      border: Border.all(color: theme.colorScheme.outlineVariant),
    ),
    child: Text(text, style: theme.textTheme.bodySmall),
  );

  static String _statusLabel(String status) => switch (status) {
    'RESOLVED' => 'Matched', 'AMBIGUOUS' => 'Ambiguous',
    'NOT_FOUND' => 'No match', _ => 'Not assessable',
  };

  static String _statusExplanation(MindNewsSymbolResolution s) => switch (s.status) {
    'RESOLVED' => 'One active NSE cash-equity instrument matches. Mind assesses it below.',
    'AMBIGUOUS' => 'More than one active NSE cash-equity listing matches. Mind will not choose one.',
    'NOT_FOUND' => 'No active NSE cash-equity match. An index or non-cash name is not assessed.',
    _ => 'This name is not a valid stock symbol, so it is not assessed.',
  };

  Future<void> _openSource(Uri uri) async {
    if (uri.scheme != 'https' || uri.host.isEmpty || uri.userInfo.isNotEmpty) return;
    try {
      await launchUrl(uri, mode: LaunchMode.externalApplication);
    } catch (_) {
      // A browser error never changes evidence or triggers a trading action.
    }
  }

  static String _ist(DateTime input) {
    final date = input.toUtc().add(const Duration(hours: 5, minutes: 30));
    String two(int n) => n.toString().padLeft(2, '0');
    return '${two(date.day)}/${two(date.month)}/${date.year} '
        '${two(date.hour)}:${two(date.minute)} IST';
  }
}
