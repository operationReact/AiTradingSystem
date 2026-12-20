import 'package:flutter/material.dart';

import '../data/customer_home_summary_repository.dart';
import '../data/customer_home_live_portfolio.dart';
import '../data/customer_portfolio_models.dart';
import '../data/customer_market_repository.dart';
import '../../mintick_mind/data/mind_paper_portfolio_repository.dart';
import '../../mintick_mind/data/mind_decision_history_repository.dart';
import '../../mintick_mind/data/mind_progress_repository.dart';
import '../../mintick_mind/data/mind_home_repository.dart';
import '../../mintick_mind/presentation/mind_ideas.dart';
import 'home_mind_sections.dart';
import '../domain/trading_room_draft.dart';
import '../domain/trading_workspace_mode.dart';
import 'minttick_customer_widgets.dart';

/// Approved compact Home layout backed only by authenticated customer evidence.
/// No market-price guesses, simulated broker balances or order submission.
class MintTickHomeCommandCentre extends StatefulWidget {
  const MintTickHomeCommandCentre({
    required this.loadProfile, required this.summaryRepository,
    this.paperPortfolioRepository, this.mindHistoryRepository,
    this.mindProgressRepository, this.livePortfolioRepository, this.marketRepository,
    this.homeRepository,
    required this.drafts, required this.mode,
    required this.onCreateRoom, required this.onOpenRoom,
    required this.onRooms, required this.onMarkets,
    required this.onMind, required this.onPortfolio,
    required this.onActivity, required this.onBroker,
    required this.onAccount, required this.onNotifications,
    super.key,
  });

  final Future<Map<String, dynamic>> Function() loadProfile;
  final CustomerHomeSummaryRepository summaryRepository;
  final MindPaperPortfolioRepository? paperPortfolioRepository;
  final MindDecisionHistoryRepository? mindHistoryRepository;
  final MindProgressRepository? mindProgressRepository;
  final CustomerHomeLivePortfolioRepository? livePortfolioRepository;
  final CustomerOverviewRepository? marketRepository;
  /// PAPER home summary (Mind's record, what it did, active rooms). Optional for older hosts.
  final MindHomeRepository? homeRepository;
  final TradingRoomDraftStore drafts;
  final TradingWorkspaceMode mode;
  final VoidCallback onCreateRoom;
  final ValueChanged<TradingRoomDraft> onOpenRoom;
  final VoidCallback onRooms;
  final VoidCallback onMarkets;
  final VoidCallback onMind;
  final VoidCallback onPortfolio;
  final VoidCallback onActivity;
  final VoidCallback onBroker;
  final VoidCallback onAccount;
  final VoidCallback onNotifications;

  @override
  State<MintTickHomeCommandCentre> createState() =>
      _MintTickHomeCommandCentreState();
}

class _MintTickHomeCommandCentreState extends State<MintTickHomeCommandCentre> {
  bool _checkingIdentity = true;
  bool _verifiedIdentity = false;
  bool _loadingSummary = false;
  String? _identityError;
  String? _summaryError;
  CustomerHomeSummary? _summary;
  MindPaperPortfolio? _paperPortfolio;
  MindDecisionHistory? _mindHistory;
  MindProgressDetail? _multibaggerProgress;
  HomeLivePortfolio? _livePortfolio;
  CustomerMarketOverview? _market;
  MindHome? _home;
  MindIdeasSnapshot? _ideas;
  MindMultibaggerCoverage? _multibagger;
  bool _liveLoading = false;
  int _generation = 0;

  @override
  void initState() {
    super.initState();
    widget.mode.addListener(_modeChanged);
    _initialize();
  }

  @override
  void dispose() {
    ++_generation;
    widget.mode.removeListener(_modeChanged);
    super.dispose();
  }

  void _modeChanged() {
    if (_verifiedIdentity && mounted) _refresh();
  }

  Future<void> _initialize() async {
    ++_generation;
    setState(() {
      _checkingIdentity = true;
      _verifiedIdentity = false;
      _identityError = null;
      _summary = null;
    });
    try {
      final profile = await widget.loadProfile();
      if (profile['role'] != 'CUSTOMER' ||
          profile['userId'] is! String ||
          (profile['userId'] as String).isEmpty ||
          profile['email'] is! String ||
          (profile['email'] as String).isEmpty) {
        throw const FormatException('Customer identity unverified');
      }
      if (!mounted) return;
      await widget.mode.loadForCustomer(profile['userId'] as String);
      if (!mounted) return;
      await widget.drafts.load();
      if (!mounted) return;
      setState(() {
        _checkingIdentity = false;
        _verifiedIdentity = true;
      });
      await _refresh();
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _checkingIdentity = false;
        _verifiedIdentity = false;
        _identityError = 'Your account could not be verified. '
            'Sign in again or retry the secure connection.';
      });
    }
  }

  Future<void> _refresh() async {
    if (!mounted || !_verifiedIdentity) return;
    final request = ++_generation;
    final mode = widget.mode.selected;
    setState(() {
      _loadingSummary = true;
      _summaryError = null;
      if (_summary?.mode != mode) _summary = null;
    });
    setState(() {
      _livePortfolio = null;
      _paperPortfolio = null;
      _mindHistory = null;
      _multibaggerProgress = null;
      _market = null;
      _liveLoading = mode == 'LIVE' && widget.livePortfolioRepository != null;
    });
    bool current() => mounted && request == _generation && mode == widget.mode.selected;
    Future<void> read<T>(Future<T> Function() fetch, void Function(T) apply) async {
      try {
        final result = await fetch();
        if (current()) setState(() => apply(result));
      } catch (_) {
        // Each source can fail independently; no fabricated replacement data.
      }
    }
    Future<void> summary() async {
      try {
        final result = await widget.summaryRepository.load(mode);
        if (current() && result.mode == mode) setState(() => _summary = result);
      } catch (_) {
        if (current()) setState(() => _summaryError = 'Room summary unavailable. Other sources are checked separately.');
      }
    }
    Future<void> live() async {
      final repository = widget.livePortfolioRepository;
      if (mode != 'LIVE' || repository == null) return;
      await read(repository.load, (value) => _livePortfolio = value);
      if (current()) setState(() => _liveLoading = false);
    }
    await Future.wait<void>([
      summary(), live(),
      if (mode == 'PAPER' && widget.paperPortfolioRepository != null)
        read(widget.paperPortfolioRepository!.load, (value) => _paperPortfolio = value),
      if (widget.mindHistoryRepository != null)
        read(widget.mindHistoryRepository!.load, (value) => _mindHistory = value),
      if (widget.mindProgressRepository != null)
        read(() => widget.mindProgressRepository!.detail('screen.multibagger'), (value) => _multibaggerProgress = value),
      if (widget.marketRepository != null)
        read(widget.marketRepository!.overview, (value) => _market = value),
      if (mode == 'PAPER' && widget.homeRepository != null) ...[
        read(widget.homeRepository!.load, (value) => _home = value),
        read(widget.homeRepository!.ideas, (value) => _ideas = value),
        read(widget.homeRepository!.multibagger, (value) => _multibagger = value),
      ],
    ]);
    if (current()) setState(() => _loadingSummary = false);
  }

  void _openRoom(String? id) {
    for (final room in widget.drafts.drafts) {
      if (room.id == id) {
        widget.onOpenRoom(room);
        return;
      }
    }
    // The authoritative room list may have updated since this Home snapshot.
    widget.onRooms();
  }

  String _recorded(HomeEvidence evidence, {bool market = false}) {
    if (evidence.status == 'UNAVAILABLE') {
      return market ? 'No verified market snapshot'
          : 'Research evidence unavailable';
    }
    final value = evidence.asOf?.toLocal();
    final time = value == null ? 'time unavailable'
        : '${value.day}/${value.month} '
          '${value.hour.toString().padLeft(2, '0')}:'
          '${value.minute.toString().padLeft(2, '0')}';
    if (evidence.status == 'STALE') return 'Recorded $time · stale';
    return market ? 'Last recorded $time · not live'
        : 'Research ${evidence.status.toLowerCase()} · $time';
  }

  Widget _heading(String title, String action, VoidCallback onTap) {
    final theme = Theme.of(context);
    return Row(children: [
      Expanded(child: Text(title,
        style: theme.textTheme.titleSmall?.copyWith(
          fontWeight: FontWeight.w800))),
      TextButton(
        onPressed: onTap,
        style: TextButton.styleFrom(
          visualDensity: VisualDensity.compact,
          padding: const EdgeInsets.symmetric(horizontal: 5)),
        child: Text(action, style: theme.textTheme.labelMedium?.copyWith(
          color: theme.colorScheme.primary,
          fontWeight: FontWeight.w700)),
      ),
    ]);
  }

  Widget _row(String label, String subtitle, IconData icon,
      VoidCallback onTap, {String? tag, Key? key}) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Material(
      key: key,
      color: Colors.transparent,
      child: InkWell(
        borderRadius: BorderRadius.circular(12),
        onTap: onTap,
        child: Container(
          constraints: const BoxConstraints(minHeight: 48),
          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
          decoration: BoxDecoration(border: Border(bottom: BorderSide(color: colors.outlineVariant))),
          child: Row(children: [
            Icon(icon, size: 18, color: colors.primary),
            const SizedBox(width: 10),
            Expanded(child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(label, maxLines: 1, overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.bodyMedium?.copyWith(
                    fontWeight: FontWeight.w700)),
                const SizedBox(height: 2),
                Text(subtitle, maxLines: 2, overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: colors.onSurfaceVariant, fontSize: 11.5,
                    height: 1.25)),
              ],
            )),
            if (tag != null) ...[
              const SizedBox(width: 5),
              Text(tag, style: theme.textTheme.labelSmall?.copyWith(
                color: colors.primary, fontWeight: FontWeight.w800)),
            ],
            Icon(Icons.chevron_right_rounded, size: 17,
                color: colors.onSurfaceVariant),
          ]),
        ),
      ),
    );
  }

  Widget _financialMetric(String label, num? value, {bool signed = false}) {
    final theme = Theme.of(context);
    final color = signed && value != null && value != 0
        ? (value > 0 ? theme.colorScheme.primary : theme.colorScheme.error)
        : theme.colorScheme.onSurface;
    return Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Text(label, style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
      const SizedBox(height: 3),
      Text(value == null ? '—' : '${signed && value > 0 ? '+' : ''}${portfolioRupees(value)}',
        style: theme.textTheme.titleSmall?.copyWith(color: color, fontWeight: FontWeight.w800)),
    ]));
  }

  Widget _portfolioCard(bool paper) {
    final theme = Theme.of(context);
    final p = _paperPortfolio;
    final live = _livePortfolio;
    final amount = paper ? (p?.equityPaise == null ? null : p!.equityPaise! / 100) : live?.value;
    final pnl = paper ? (p?.unrealizedPnlPaise == null ? null :
        (p!.realizedPnlPaise + p.unrealizedPnlPaise!) / 100) : live?.pnl;
    final color = pnl == null || pnl == 0 ? theme.colorScheme.onSurface :
        pnl > 0 ? theme.colorScheme.primary : theme.colorScheme.error;
    final status = paper
        ? (p == null ? 'Virtual portfolio unavailable' : !p.optionsCoverageReported
             ? 'Equity-only valuation · options not reported' : !p.inventoryComplete
             ? 'Inventory incomplete · no total valuation' : '${p.staleOrMissingMarks} stale / missing marks')
        : _liveLoading ? 'Reading broker accounts…'
          : live == null ? 'Broker data unavailable'
          : live.complete ? 'Broker-reported holdings · read-only'
          : live.value != null ? 'Partial holdings subtotal · not complete'
          : 'No verified holdings valuation';
    return Material(
      key: const ValueKey('home-portfolio-performance'),
      color: theme.colorScheme.surfaceContainerLow,
      borderRadius: BorderRadius.circular(12),
      child: InkWell(onTap: widget.onPortfolio, borderRadius: BorderRadius.circular(12),
        child: Container(padding: const EdgeInsets.all(11),
          decoration: BoxDecoration(borderRadius: BorderRadius.circular(12),
            border: Border.all(color: color.withValues(alpha: .35))),
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Row(children: [
              Expanded(child: Text(paper ? 'Paper portfolio' : 'Live holdings value',
                style: theme.textTheme.labelMedium?.copyWith(fontWeight: FontWeight.w700))),
              const Icon(Icons.chevron_right_rounded, size: 18),
            ]),
            Text(portfolioRupees(amount), key: const ValueKey('home-portfolio-value'),
              style: theme.textTheme.headlineSmall?.copyWith(fontWeight: FontWeight.w800)),
            Text(status, style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
            const Divider(height: 16),
            Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
              _financialMetric(paper ? 'Total P&L' : 'Unrealised P&L', pnl, signed: true),
              _financialMetric(paper ? 'Realised P&L' : 'Holdings day change',
                paper ? (p == null ? null : p.realizedPnlPaise / 100) : live?.dayMovement, signed: true),
            ]),
            if (!paper) ...[
              const SizedBox(height: 8),
              Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
                _financialMetric('Invested value', live?.cost),
                _financialMetric('Available funds*', live?.cash),
              ]),
              if (live?.cash != null)
                Text('*Broker-reported available funds, not total account equity.',
                  style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
            ],
          ])),
      ),
    );
  }

  Widget _marketStrip() {
    final theme = Theme.of(context);
    final indices = _market?.indices.where((i) =>
      i.freshness != 'STALE' && (i.indexCode.contains('NIFTY') || i.indexCode.contains('SENSEX'))).take(2).toList() ?? [];
    return InkWell(onTap: widget.onMarkets, child: Padding(
      padding: const EdgeInsets.symmetric(vertical: 6),
      child: indices.isEmpty ? Row(children: [
        const Icon(Icons.show_chart_rounded, size: 18),
        const SizedBox(width: 6),
        Expanded(child: Text('Market data · ${_summary == null ? 'Unavailable' : _recorded(_summary!.mind.market, market: true)}',
          style: theme.textTheme.labelSmall)),
        const Icon(Icons.chevron_right_rounded, size: 16),
      ]) : Row(children: [
        for (final i in indices) Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text(i.displayName, style: theme.textTheme.labelSmall),
          Text(i.ltp.toStringAsFixed(2), style: theme.textTheme.titleSmall?.copyWith(fontWeight: FontWeight.w800)),
          Text('${i.changePct >= 0 ? '+' : ''}${i.changePct.toStringAsFixed(2)}% · ${i.freshness == 'LIVE' && DateTime.now().difference(i.exchangeAt).abs() < const Duration(seconds: 30) ? 'Live' : 'Last close'}',
            style: theme.textTheme.labelSmall?.copyWith(color: i.changePct >= 0 ? theme.colorScheme.primary : theme.colorScheme.error)),
        ])),
      ]),
    ));
  }

  MindHome? get _paperHome => widget.mode.isPaper ? _home : null;

  void _openEvent(MindHomeEvent event) {
    Navigator.of(context).push(MaterialPageRoute<void>(
      settings: const RouteSettings(name: '/home/trade'),
      builder: (_) => MindTradeDetailPage(event: event)));
  }

  /// PAPER home: what Mind did (each line opens its reasons), active rooms, top ideas.
  List<Widget> _paperHomeContent(MindHome home) {
    final theme = Theme.of(context);
    final ideas = _ideas?.ideas.take(3).toList() ?? const <MindIdea>[];
    final rooms = home.rooms.take(4).toList();
    final mb = _multibagger;
    return [
      const SizedBox(height: 8),
      _heading('What Mind did', 'Portfolio', widget.onPortfolio),
      HomeMindFeed(key: const ValueKey('home-mind-feed'), events: home.feed.take(6).toList(), onOpen: _openEvent),
      const SizedBox(height: 8),
      _heading('Active rooms', 'All ${home.rooms.length}', widget.onRooms),
      if (rooms.isEmpty)
        _row('No Paper rooms', 'Create a room for Mind to trade in', Icons.layers_outlined, widget.onCreateRoom)
      else
        HomeActiveRooms(key: const ValueKey('home-active-rooms'), rooms: rooms, onOpen: (r) => _openRoom(r.id)),
      const SizedBox(height: 8),
      _heading("Mind's top ideas", 'Explore', widget.onMind),
      if (ideas.isEmpty)
        _row('Mind findings', _ideas == null ? 'Ideas unavailable right now' : 'No ranked ideas right now',
          Icons.psychology_outlined, widget.onMind, key: const ValueKey('home-mind-status'))
      else
        for (final idea in ideas)
          _row('${idea.displaySymbol} · ${idea.status.toLowerCase()}', '${idea.headline} · score ${idea.score}',
            Icons.psychology_outlined, () => showMindIdeaDetail(context, idea),
            key: ValueKey('home-idea-${idea.engine}-${idea.symbol}')),
      _row('Multibagger shortlist', mb == null ? 'Micro & nano caps · coverage unavailable'
          : '${mb.supports} pass the checks · ${mb.checked} of ${mb.universe} micro & nano caps checked',
        Icons.trending_up_rounded, widget.onMind, key: const ValueKey('home-multibagger-status')),
      const SizedBox(height: 10),
      Text('Virtual Paper values only. Selecting Live does not enable order execution.',
        style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant, height: 1.3)),
    ];
  }

  List<Widget> _verifiedContent(CustomerHomeSummary s) {
    final paper = s.mode == 'PAPER';
    final featured = s.rooms.featured;
    final candidates = _mindHistory?.decisions.take(2).toList() ?? const [];
    return [
      if (!paper) InkWell(onTap: widget.onBroker, child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 8),
        child: Row(children: [
          Expanded(child: Text('Angel One · ${_livePortfolio?.angelOne.label ?? s.brokers.angelOne.toLowerCase().replaceAll('_', ' ')}',
            style: Theme.of(context).textTheme.labelSmall)),
          Expanded(child: Text('Upstox · ${_livePortfolio?.upstox.label ?? s.brokers.upstox.toLowerCase().replaceAll('_', ' ')}',
            style: Theme.of(context).textTheme.labelSmall)),
          const Icon(Icons.chevron_right_rounded, size: 16),
        ]),
      )),
      _heading('MintTick Mind', 'Explore', widget.onMind),
      if (candidates.isEmpty)
        _row('Mind findings', s.mind.research.status == 'UNAVAILABLE'
            ? 'No verified research candidates available' : 'Research scan history is unavailable',
          Icons.psychology_outlined, widget.onMind, key: const ValueKey('home-mind-status'))
      else ...[
        for (final candidate in candidates)
          _row('${candidate.tradingSymbol} · ${candidate.exchange}',
            '${candidate.strategy} · ${candidate.interval} · research candidate only',
            Icons.psychology_outlined, widget.onMind,
            key: ValueKey('home-mind-${candidate.candidateFingerprint}')),
        Padding(padding: const EdgeInsets.only(top: 2), child: Text('Recorded candidates are research evidence, not multibagger predictions or buy calls.',
          style: Theme.of(context).textTheme.labelSmall?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant))),
      ],
      _row('Potential multibaggers', _multibaggerProgress?.item.status == MindProgressStatus.dataBlocked
          ? 'No validated stock list · data source blocked'
          : _multibaggerProgress?.item.status.label ?? 'Mind status unavailable',
        Icons.auto_awesome_outlined, widget.onMind,
        key: const ValueKey('home-multibagger-status')),
      const SizedBox(height: 5),
      _heading('Trading Rooms', '${s.rooms.count} · View all', widget.onRooms),
      if (featured.isEmpty)
        _row('No ${paper ? 'Paper' : 'Live'} Rooms',
          'Create a plan · no automated orders enabled',
          Icons.layers_outlined, widget.onCreateRoom)
      else
        for (final room in featured) ...[
          _row(room.name,
            room.mode == 'PAPER'
              ? 'PAPER · ${room.focus.replaceAll('_', ' ')} · Mind sizes each trade'
              : '${room.mode} · ${room.focus.replaceAll('_', ' ')} · '
                '${formatPaperRupees(room.plannedBudgetInr)} planned',
            Icons.layers_outlined, () => _openRoom(room.id),
            tag: room.status == 'PAPER_FUNDED' ? 'ACTIVE' : room.mode == 'PAPER' ? 'NEW' : 'DRAFT',
            key: ValueKey('home-room-${room.id}')),
          const SizedBox(height: 5),
        ],
      const SizedBox(height: 5),
      Text(paper ? 'Virtual Paper values only. Selecting Live does not enable order execution.'
          : 'Broker holdings only; excludes margin and open-position P&L. Selecting Live does not enable order execution.',
        style: Theme.of(context).textTheme.labelSmall?.copyWith(
          color: Theme.of(context).colorScheme.onSurfaceVariant, height: 1.3)),
    ];
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return MintTickCustomerScaffold(
      onAccount: widget.onAccount,
      onNotifications: widget.onNotifications,
      children: [
        if (_checkingIdentity)
          const Padding(padding: EdgeInsets.symmetric(vertical: 50),
            child: Center(child: CircularProgressIndicator()))
        else if (!_verifiedIdentity) ...[
          const MintTickEyebrow('Account verification'),
          const SizedBox(height: 8),
          Text('Your workspace is unavailable.',
            style: theme.textTheme.titleLarge),
          const SizedBox(height: 9),
          MintTickInfoText(_identityError ?? 'Sign-in required.'),
          const SizedBox(height: 8),
          OutlinedButton.icon(
            key: const ValueKey('customer-home-retry'),
            onPressed: _initialize,
            icon: const Icon(Icons.refresh_rounded),
            label: const Text('Retry account verification')),
        ] else ...[
          Row(children: [
            const Expanded(child: Text('Overview', key: ValueKey('home-compact-title'),
              style: TextStyle(fontSize: 18, fontWeight: FontWeight.w800))),
            SegmentedButton<String>(
              key: const ValueKey('paper-live-toggle'),
              showSelectedIcon: false,
              style: const ButtonStyle(visualDensity: VisualDensity.compact,
                minimumSize: WidgetStatePropertyAll(Size(0, 38)),
                padding: WidgetStatePropertyAll(EdgeInsets.symmetric(horizontal: 8))),
              segments: const [
                ButtonSegment(value: 'PAPER', label: Text('Paper')),
                ButtonSegment(value: 'LIVE', label: Text('Live')),
              ],
              selected: {widget.mode.selected},
              onSelectionChanged: (values) => widget.mode.select(values.first),
            ),
            IconButton(key: const ValueKey('home-refresh-summary'),
              tooltip: 'Refresh verified Home summary',
              onPressed: _loadingSummary ? null : _refresh,
              icon: const Icon(Icons.refresh_rounded, size: 20)),
          ]),
          const SizedBox(height: 4),
          if (_paperHome != null) ...[
            HomeStatusChips(home: _paperHome!, upstox: _summary?.brokers.upstox, onUpstox: widget.onBroker),
            const SizedBox(height: 6),
          ],
          _marketStrip(),
          const SizedBox(height: 4),
          if (_paperHome != null)
            HomeMindRecordCard(home: _paperHome!, onTap: widget.onPortfolio)
          else
            _portfolioCard(widget.mode.isPaper),
          if (_loadingSummary && _summary == null)
            const LinearProgressIndicator(minHeight: 2),
          if (_summaryError != null) ...[
            MintTickInfoText(_summaryError!,
              icon: Icons.error_outline_rounded),
            const SizedBox(height: 4),
            TextButton.icon(
              key: const ValueKey('home-summary-retry'),
              onPressed: _refresh,
              icon: const Icon(Icons.refresh_rounded),
              label: const Text('Retry Home summary')),
          ],
          if (_paperHome != null) ..._paperHomeContent(_paperHome!)
          else if (_summary != null) ..._verifiedContent(_summary!),
        ],
      ],
    );
  }
}
