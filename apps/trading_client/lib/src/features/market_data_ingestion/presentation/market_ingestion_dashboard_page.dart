import 'dart:async';
import 'dart:ui' show FontFeature;

import 'package:flutter/material.dart';

import '../../../data/authenticated_api_client.dart';
import '../data/market_ingestion_repository.dart';

class MarketIngestionDashboardPage extends StatefulWidget {
  const MarketIngestionDashboardPage({required this.repository, super.key});
  final MarketIngestionRepository repository;

  @override
  State<MarketIngestionDashboardPage> createState() => _MarketIngestionDashboardPageState();
}

class _MarketIngestionDashboardPageState extends State<MarketIngestionDashboardPage> {
  Timer? _timer;
  MarketIngestionSnapshot? _snapshot;
  bool _loading = true;
  bool _refreshing = false;
  String? _error;
  String _query = '';
  String _category = 'ALL';
  String _state = 'ALL';
  int _requestGeneration = 0;

  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 15), (_) {
      if (!_refreshing) _refresh();
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    _requestGeneration++;
    super.dispose();
  }

  Future<void> _refresh() async {
    final generation = ++_requestGeneration;
    if (!mounted) return;
    setState(() { _refreshing = true; _loading = _snapshot == null; _error = null; });
    try {
      final result = await widget.repository.load();
      if (!mounted || generation != _requestGeneration) return;
      setState(() { _snapshot = result; _error = null; });
    } on ApiHttpFailure catch (failure) {
      if (!mounted || generation != _requestGeneration) return;
      setState(() => _error = switch (failure.statusCode) {
        401 => 'Sign in again to view the operator ingestion dashboard.',
        403 => 'This view is restricted to an authorized operator account.',
        503 => 'The backend cannot read ingestion state right now.',
        _ => 'Could not refresh ingestion state (HTTP ${failure.statusCode}).',
      });
    } catch (_) {
      if (!mounted || generation != _requestGeneration) return;
      setState(() => _error = 'Could not reach the backend. Check the operator session or network.');
    } finally {
      if (mounted && generation == _requestGeneration) {
        setState(() { _loading = false; _refreshing = false; });
      }
    }
  }

  List<MarketIngestionItem> get _visibleItems {
    final items = _snapshot?.items ?? const <MarketIngestionItem>[];
    return items.where((item) {
      final query = _query.trim().toLowerCase();
      final matchesQuery = query.isEmpty || item.target.symbol.toLowerCase().contains(query) ||
          item.target.companyName.toLowerCase().contains(query);
      final matchesCategory = _category == 'ALL' || item.target.category == _category;
      final matchesState = switch (_state) {
        'WITH_DATA' => item.storedCandles > 0,
        'RUNNING' => item.latestRunStatus == 'RUNNING' || item.runningAttempts > 0,
        'FAILED' => item.failedAttempts > 0 || item.latestRunStatus == 'FAILED' || item.latestRunStatus == 'PARTIAL',
        'NOT_STARTED' => !item.instrumentMapped ||
            (item.storedCandles == 0 && item.latestRunStatus == null),
        _ => true,
      };
      return matchesQuery && matchesCategory && matchesState;
    }).toList(growable: false);
  }

  static String _number(int value) => value.toString().replaceAllMapped(
        RegExp(r'\B(?=(\d{3})+(?!\d))'), (_) => ',');

  static String _date(DateTime? value) {
    if (value == null) return '—';
    final d = value.toLocal();
    return '${d.day.toString().padLeft(2, '0')} ${_month(d.month)} ${d.year}';
  }

  static String _time(DateTime? value) {
    if (value == null) return 'No run yet';
    final d = value.toLocal();
    return '${_date(d)} · ${d.hour.toString().padLeft(2, '0')}:${d.minute.toString().padLeft(2, '0')}';
  }

  static String _month(int month) => const ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'][month - 1];

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final snapshot = _snapshot;
    final items = _visibleItems;
    return Scaffold(
      appBar: AppBar(
        title: const Text('Market Data Ingestion'),
        actions: [
          Padding(
            padding: const EdgeInsets.only(right: 12),
            child: IconButton(
              key: const ValueKey('ingestion-refresh'),
              tooltip: 'Refresh ingestion status',
              onPressed: _refreshing ? null : _refresh,
              icon: _refreshing
                  ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                  : const Icon(Icons.refresh_rounded),
            ),
          ),
        ],
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : CustomScrollView(
              key: const ValueKey('market-ingestion-dashboard'),
              slivers: [
                SliverPadding(
                  padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
                  sliver: SliverList.list(children: [
                    Row(children: [
                      const Icon(Icons.cloud_sync_outlined, size: 18),
                      const SizedBox(width: 8),
                      Text('PAPER · Read-only status', style: theme.textTheme.labelLarge?.copyWith(fontWeight: FontWeight.w700)),
                      const Spacer(),
                      Text('Auto-refresh · 15 sec', style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
                    ]),
                    if (_error != null) ...[
                      const SizedBox(height: 10),
                      _MessageCard(message: _error!, error: true, onRetry: _refresh),
                    ],
                    if (snapshot != null) ...[
                      const SizedBox(height: 12),
                      if (_error != null)
                        Padding(
                          padding: const EdgeInsets.only(bottom: 10),
                          child: _MessageCard(message: 'Showing the last successful snapshot from ${_time(snapshot.generatedAt)}. It is not live until refresh succeeds.', error: false),
                        ),
                      _summary(snapshot),
                      const SizedBox(height: 10),
                      _sourceNote(snapshot),
                      const SizedBox(height: 12),
                      _filters(),
                      const SizedBox(height: 10),
                      Row(children: [
                        Text('Stock ingestion', style: theme.textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
                        const Spacer(),
                        Text('${items.length} of ${snapshot.targetStocks}', style: theme.textTheme.labelMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
                      ]),
                      const SizedBox(height: 6),
                      Text('Successful attempts are not proof of complete exchange-session coverage.', style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
                      const SizedBox(height: 8),
                    ],
                  ]),
                ),
                if (snapshot != null && items.isNotEmpty)
                  SliverPadding(
                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 28),
                    sliver: SliverGrid.builder(
                      itemCount: items.length,
                      gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
                        maxCrossAxisExtent: 520,
                        mainAxisExtent: 164,
                        crossAxisSpacing: 10,
                        mainAxisSpacing: 10,
                      ),
                      itemBuilder: (context, index) => _stockCard(items[index]),
                    ),
                  )
                else if (snapshot != null)
                  SliverFillRemaining(
                    hasScrollBody: false,
                    child: Center(child: Text('No stock matches these filters.', style: theme.textTheme.bodyMedium)),
                  ),
              ],
            ),
    );
  }

  Widget _summary(MarketIngestionSnapshot data) {
    return LayoutBuilder(builder: (context, constraints) {
      final width = constraints.maxWidth < 720 ? (constraints.maxWidth - 8) / 2 : (constraints.maxWidth - 24) / 4;
      return Wrap(spacing: 8, runSpacing: 8, children: [
        _MetricCard(width: width, label: 'Stocks with stored daily candles', value: '${data.stocksWithCandles}/${data.targetStocks}', icon: Icons.check_circle_outline_rounded),
        _MetricCard(width: width, label: 'Active instrument mappings', value: '${data.mappedStocks}/${data.targetStocks}', icon: Icons.link_rounded),
        _MetricCard(width: width, label: 'Daily candles stored', value: _number(data.storedCandles), icon: Icons.storage_rounded),
        _MetricCard(width: width, label: 'Attempts · active / failed or partial', value: '${data.runningAttempts} / ${data.failedAttempts}', icon: Icons.sync_problem_rounded),
      ]);
    });
  }

  Widget _sourceNote(MarketIngestionSnapshot data) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: colors.surfaceContainerLow,
        border: Border.all(color: colors.outlineVariant),
        borderRadius: BorderRadius.circular(12),
      ),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text('Official universe snapshot · as of 29 Nov 2026', style: theme.textTheme.labelLarge?.copyWith(fontWeight: FontWeight.w800)),
        const SizedBox(height: 4),
        Text('${data.publishedRows} published constituent rows · ${data.targetStocks} EQ/BE stock series tracked · ${data.excludedReitRows} RR REIT rows excluded from stock totals. The source CSVs do not reconcile to the nominal 500 count.', style: theme.textTheme.bodySmall?.copyWith(color: colors.onSurfaceVariant)),
        const SizedBox(height: 4),
        Text('Window: ${_date(data.fromDate)}–${_date(data.throughDate)} · Data in database: ${_time(data.generatedAt)}', style: theme.textTheme.bodySmall?.copyWith(color: colors.onSurfaceVariant)),
      ]),
    );
  }

  Widget _filters() {
    final theme = Theme.of(context);
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      TextField(
        key: const ValueKey('ingestion-search'),
        decoration: const InputDecoration(
          prefixIcon: Icon(Icons.search_rounded),
          hintText: 'Search symbol or company',
          isDense: true,
          border: OutlineInputBorder(),
        ),
        onChanged: (value) => setState(() => _query = value),
      ),
      const SizedBox(height: 8),
      SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        child: Row(children: [
          _ChoiceChip(label: 'All categories', selected: _category == 'ALL', onTap: () => setState(() => _category = 'ALL')),
          _ChoiceChip(label: 'Large cap', selected: _category == 'NIFTY100', onTap: () => setState(() => _category = 'NIFTY100')),
          _ChoiceChip(label: 'Mid cap', selected: _category == 'NIFTYMIDCAP150', onTap: () => setState(() => _category = 'NIFTYMIDCAP150')),
          _ChoiceChip(label: 'Small cap', selected: _category == 'NIFTYSMALLCAP250', onTap: () => setState(() => _category = 'NIFTYSMALLCAP250')),
        ]),
      ),
      const SizedBox(height: 6),
      SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        child: Row(children: [
          _ChoiceChip(label: 'All states', selected: _state == 'ALL', onTap: () => setState(() => _state = 'ALL')),
          _ChoiceChip(label: 'Has data', selected: _state == 'WITH_DATA', onTap: () => setState(() => _state = 'WITH_DATA')),
          _ChoiceChip(label: 'Running', selected: _state == 'RUNNING', onTap: () => setState(() => _state = 'RUNNING')),
          _ChoiceChip(label: 'Failed / partial', selected: _state == 'FAILED', onTap: () => setState(() => _state = 'FAILED')),
          _ChoiceChip(label: 'Not started / unmapped', selected: _state == 'NOT_STARTED', onTap: () => setState(() => _state = 'NOT_STARTED')),
        ]),
      ),
      const SizedBox(height: 4),
      Text('Snapshot refreshed ${_time(_snapshot?.generatedAt)}', style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
    ]);
  }

  Widget _stockCard(MarketIngestionItem item) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final status = _itemStatus(item);
    final (label, color, icon) = switch (status) {
      'RUNNING' => ('Running', scheme.primary, Icons.sync_rounded),
      'FAILED' => ('Failed / partial', scheme.error, Icons.error_outline_rounded),
      'SUCCEEDED' => ('Has successful runs', Colors.green.shade700, Icons.check_circle_outline_rounded),
      'UNMAPPED' => ('No active mapping', scheme.error, Icons.link_off_rounded),
      _ => ('No run yet', scheme.onSurfaceVariant, Icons.hourglass_empty_rounded),
    };
    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Expanded(child: Text(item.target.tradingSymbol, maxLines: 1, overflow: TextOverflow.ellipsis, style: theme.textTheme.titleSmall?.copyWith(fontWeight: FontWeight.w800))),
            _StatusTag(label: label, color: color, icon: icon),
          ]),
          const SizedBox(height: 3),
          Text(item.target.companyName, maxLines: 1, overflow: TextOverflow.ellipsis, style: theme.textTheme.bodySmall?.copyWith(color: scheme.onSurfaceVariant)),
          const Spacer(),
          Row(children: [
            Expanded(child: Text('${item.storedCandles} daily candles · ${_date(item.firstStoredDate)} to ${_date(item.lastStoredDate)}', maxLines: 1, overflow: TextOverflow.ellipsis, style: theme.textTheme.labelSmall)),
          ]),
          const SizedBox(height: 4),
          Row(children: [
            Expanded(child: Text('Attempts: ${item.succeededAttempts} succeeded · ${item.failedAttempts} failed/partial · ${item.runningAttempts} active', maxLines: 1, overflow: TextOverflow.ellipsis, style: theme.textTheme.labelSmall?.copyWith(color: scheme.onSurfaceVariant))),
          ]),
          if (item.latestRunStatus != null)
            Text('Latest ${item.latestRunStatus} · ${_date(item.latestRunFromDate)}–${_date(item.latestRunThroughDate)} · ${_time(item.latestRunUpdatedAt)}${item.latestErrorCode == null ? '' : ' · ${item.latestErrorCode}'}', maxLines: 1, overflow: TextOverflow.ellipsis, style: theme.textTheme.labelSmall?.copyWith(color: item.latestRunStatus == 'FAILED' || item.latestRunStatus == 'PARTIAL' ? scheme.error : scheme.onSurfaceVariant)),
        ]),
      ),
    );
  }

  String _itemStatus(MarketIngestionItem item) {
    if (!item.instrumentMapped) return 'UNMAPPED';
    if (item.latestRunStatus == 'RUNNING' || item.runningAttempts > 0) return 'RUNNING';
    if (item.latestRunStatus == 'FAILED' || item.latestRunStatus == 'PARTIAL') return 'FAILED';
    if (item.succeededAttempts > 0 || item.storedCandles > 0) return 'SUCCEEDED';
    return 'NOT_STARTED';
  }
}

class _MetricCard extends StatelessWidget {
  const _MetricCard({required this.width, required this.label, required this.value, required this.icon});
  final double width;
  final String label;
  final String value;
  final IconData icon;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return SizedBox(
      width: width,
      child: Card(
        margin: EdgeInsets.zero,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
          child: Row(children: [
            Icon(icon, size: 19, color: theme.colorScheme.primary),
            const SizedBox(width: 10),
            Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(value, maxLines: 1, overflow: TextOverflow.ellipsis, style: theme.textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w800, fontFeatures: const [FontFeature.tabularFigures()])),
              const SizedBox(height: 2),
              Text(label, maxLines: 2, overflow: TextOverflow.ellipsis, style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
            ])),
          ]),
        ),
      ),
    );
  }
}

class _StatusTag extends StatelessWidget {
  const _StatusTag({required this.label, required this.color, required this.icon});
  final String label;
  final Color color;
  final IconData icon;
  @override
  Widget build(BuildContext context) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 4),
        decoration: BoxDecoration(color: color.withValues(alpha: 0.10), borderRadius: BorderRadius.circular(16)),
        child: Row(mainAxisSize: MainAxisSize.min, children: [
          Icon(icon, size: 13, color: color),
          const SizedBox(width: 4),
          Text(label, style: Theme.of(context).textTheme.labelSmall?.copyWith(color: color, fontWeight: FontWeight.w700)),
        ]),
      );
}

class _ChoiceChip extends StatelessWidget {
  const _ChoiceChip({required this.label, required this.selected, required this.onTap});
  final String label;
  final bool selected;
  final VoidCallback onTap;
  @override
  Widget build(BuildContext context) => Padding(
        padding: const EdgeInsets.only(right: 6),
        child: ChoiceChip(label: Text(label), selected: selected, onSelected: (_) => onTap()),
      );
}

class _MessageCard extends StatelessWidget {
  const _MessageCard({required this.message, required this.error, this.onRetry});
  final String message;
  final bool error;
  final VoidCallback? onRetry;
  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Card(
      child: Padding(padding: const EdgeInsets.all(12), child: Row(children: [
        Icon(error ? Icons.cloud_off_outlined : Icons.info_outline_rounded, color: error ? scheme.error : scheme.primary),
        const SizedBox(width: 9),
        Expanded(child: Text(message, style: Theme.of(context).textTheme.bodySmall)),
        if (onRetry != null) IconButton(tooltip: 'Retry', onPressed: onRetry, icon: const Icon(Icons.refresh_rounded)),
      ])),
    );
  }
}
