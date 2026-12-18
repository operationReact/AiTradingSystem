import 'package:flutter/material.dart';

import '../../../data/authenticated_api_client.dart';
import '../data/customer_angel_one_repository.dart';
import '../data/customer_flattrade_repository.dart';
import '../data/customer_execution_repository.dart';
import '../data/customer_market_repository.dart';
import '../data/customer_paper_fno_repository.dart';
import '../data/customer_upstox_fno_live_repository.dart';
import '../data/customer_portfolio_models.dart';
import '../data/customer_portfolio_repository.dart';
import '../data/customer_room_repository.dart';
import '../data/customer_paper_trading_repository.dart';
import '../data/customer_upstox_repository.dart';
import '../domain/trading_room_draft.dart';
import '../domain/trading_workspace_mode.dart';
import 'minttick_customer_widgets.dart';
import 'trendlyne_dashboard_page.dart';

/// A broker-scoped snapshot. A failed read is never treated as a zero balance.
class _BrokerPortfolio {
  const _BrokerPortfolio({
    required this.name, required this.connected, required this.statusKnown,
    this.account, this.cash, this.fundsIssue, this.holdings, this.positions,
  });
  final String name;
  final bool connected;
  final bool statusKnown;
  final String? account;
  final num? cash;
  final String? fundsIssue;
  final List<PortfolioInstrument>? holdings;
  final List<PortfolioInstrument>? positions;
}

class _FundsSnapshot {
  const _FundsSnapshot(this.amount, this.issue);
  final num? amount;
  final String? issue;
}

class _PaperAccount {
  const _PaperAccount(this.room, this.wallet, {this.orders, this.positions,
    this.fnoPositions, this.fnoOrders});
  final TradingRoomDraft room;
  final CustomerPaperWallet wallet;
  final List<CustomerPaperOrder>? orders;
  final List<CustomerPaperPosition>? positions;
  final List<CustomerFnoPosition>? fnoPositions;
  final List<CustomerFnoFill>? fnoOrders;
  String symbol(int id) {
    for (final order in orders ?? const <CustomerPaperOrder>[]) {
      if (order.instrumentId == id) return order.tradingSymbol;
    }
    return 'Instrument #$id';
  }
}

/// Customer Portfolio: independent LIVE broker accounts and virtual PAPER rooms.
/// No live trade is attributed to MintTick without a reconciled order receipt.
class MintTickCustomerPortfolioPage extends StatefulWidget {
  const MintTickCustomerPortfolioPage({
    required this.mode,
    required this.rooms,
    required this.paperRepository,
    required this.brokerRepository,
    required this.upstoxRepository,
    this.flattradeRepository,
    this.portfolioRepository,
    this.paperTradingRepository,
    this.marketRepository,
    this.fnoRepository,
    this.executionRepository,
    this.liveFnoRepository,
    required this.onRooms,
    required this.onBroker,
    super.key,
  });

  final TradingWorkspaceMode mode;
  final TradingRoomDraftStore rooms;
  final HttpCustomerRoomRepository paperRepository;
  final HttpCustomerAngelOneRepository brokerRepository;
  final HttpCustomerUpstoxRepository upstoxRepository;
  final HttpCustomerFlattradeRepository? flattradeRepository;
  final HttpCustomerPortfolioRepository? portfolioRepository;
  final HttpCustomerPaperTradingRepository? paperTradingRepository;
  final HttpCustomerMarketRepository? marketRepository;
  final CustomerPaperFnoRepository? fnoRepository;
  final HttpCustomerExecutionRepository? executionRepository;
  final CustomerUpstoxFnoLiveRepository? liveFnoRepository;
  final VoidCallback onRooms;
  final VoidCallback onBroker;

  @override
  State<MintTickCustomerPortfolioPage> createState() =>
      _MintTickCustomerPortfolioPageState();
}

class _MintTickCustomerPortfolioPageState
    extends State<MintTickCustomerPortfolioPage> {
  bool _loading = true;
  String? _error;
  int _generation = 0;
  String _tab = 'Overall';
  String _selectedBroker = 'ANGEL_ONE';
  List<_BrokerPortfolio> _brokers = [];
  List<_PaperAccount> _paperAccounts = [];
  Map<int, CustomerLiveQuote> _paperMarks = {};
  Map<String, List<LiveEquityOrder>?>? _managedOrders;
  Map<String, List<UpstoxFnoLiveReceipt>?>? _managedFnoOrders;
  final Map<String, PortfolioHistory> _history = {};
  final Set<String> _historyBusy = {};
  final Map<String, String> _historyErrors = {};

  @override
  void initState() {
    super.initState();
    widget.mode.addListener(_modeChanged);
    _refresh();
  }

  void _modeChanged() {
    if (!mounted) return;
    setState(() => _tab = 'Overall');
    _refresh();
  }

  @override
  void dispose() {
    ++_generation;
    widget.mode.removeListener(_modeChanged);
    super.dispose();
  }

  Future<Object?> _read(Future<Object?> Function() reader) async {
    try {
      return await reader();
    } catch (_) {
      // The source is unknown, not verified empty. Do not expose provider
      // exceptions or credentials through the customer interface.
      return null;
    }
  }

  Future<_FundsSnapshot> _fundsRead(
      String broker, Future<Object?> Function() reader) async {
    try {
      final value = portfolioAmount(await reader(), broker: broker);
      return _FundsSnapshot(value,
          value == null ? 'BROKER_FUNDS_UNRECOGNIZED' : null);
    } on ApiFailure catch (failure) {
      return _FundsSnapshot(null,
          failure.code == 'UPSTOX_FUNDS_MAINTENANCE'
              ? failure.code : 'BROKER_FUNDS_UNAVAILABLE');
    } catch (_) {
      return const _FundsSnapshot(null, 'BROKER_FUNDS_UNAVAILABLE');
    }
  }

  Future<Object?> _recordsRead(
      String broker, bool positions, Future<Object?> Function() legacy) async {
    final normalized = widget.portfolioRepository;
    if (normalized != null) {
      try {
        return await normalized.records(broker, positions: positions);
      } catch (_) {
        // During API-edge rollout, use the existing protected provider route.
      }
    }
    return _read(legacy);
  }

  Future<_BrokerPortfolio> _angel() async {
    final CustomerAngelOneConnection status;
    try {
      status = await widget.brokerRepository.status();
    } catch (_) {
      return const _BrokerPortfolio(
        name: 'ANGEL_ONE', connected: false, statusKnown: false,
      );
    }
    if (!status.connected) {
      return _BrokerPortfolio(
        name: 'ANGEL_ONE', connected: false, statusKnown: true,
      );
    }
    final values = await Future.wait<Object?>([
      _fundsRead('ANGEL_ONE', widget.brokerRepository.funds),
      _recordsRead('ANGEL_ONE', false, widget.brokerRepository.holdings),
      _recordsRead('ANGEL_ONE', true, widget.brokerRepository.positions),
    ]);
    return _BrokerPortfolio(
      name: 'ANGEL_ONE', connected: true, statusKnown: true,
      account: status.clientCodeMasked,
      cash: (values[0] as _FundsSnapshot).amount,
      fundsIssue: (values[0] as _FundsSnapshot).issue,
      holdings: PortfolioInstrument.decode(values[1], broker: 'ANGEL_ONE'),
      positions: PortfolioInstrument.decode(
        values[2], broker: 'ANGEL_ONE', position: true,
      ),
    );
  }

  Future<_BrokerPortfolio> _flattrade() async {
    final repository = widget.flattradeRepository!;
    final FlattradeStatus status;
    try {
      status = await repository.status();
    } catch (_) {
      return const _BrokerPortfolio(
        name: 'FLATTRADE', connected: false, statusKnown: false,
      );
    }
    if (!status.connected) {
      return const _BrokerPortfolio(
        name: 'FLATTRADE', connected: false, statusKnown: true,
      );
    }
    final values = await Future.wait<Object?>([
      _fundsRead('FLATTRADE', () => repository.read('funds')),
      _read(() => repository.read('holdings')),
      _read(() => repository.read('positions')),
    ]);
    return _BrokerPortfolio(
      name: 'FLATTRADE', connected: true, statusKnown: true,
      cash: (values[0] as _FundsSnapshot).amount,
      fundsIssue: (values[0] as _FundsSnapshot).issue,
      holdings: PortfolioInstrument.decode(values[1], broker: 'FLATTRADE'),
      positions: PortfolioInstrument.decode(values[2],
        broker: 'FLATTRADE', position: true),
    );
  }

  Future<List<_BrokerPortfolio>> _readBrokers() => Future.wait([
    _angel(), _upstox(),
    if (widget.flattradeRepository != null) _flattrade(),
  ]);

  Future<_BrokerPortfolio> _upstox() async {
    final CustomerUpstoxStatus status;
    try {
      status = await widget.upstoxRepository.status();
    } catch (_) {
      return const _BrokerPortfolio(
        name: 'UPSTOX', connected: false, statusKnown: false,
      );
    }
    if (!status.connected) {
      return _BrokerPortfolio(
        name: 'UPSTOX', connected: false, statusKnown: true,
      );
    }
    final values = await Future.wait<Object?>([
      _fundsRead('UPSTOX', widget.upstoxRepository.funds),
      _recordsRead('UPSTOX', false, widget.upstoxRepository.holdings),
      _recordsRead('UPSTOX', true, widget.upstoxRepository.positions),
    ]);
    return _BrokerPortfolio(
      name: 'UPSTOX', connected: true, statusKnown: true,
      account: status.accountMasked,
      cash: (values[0] as _FundsSnapshot).amount,
      fundsIssue: (values[0] as _FundsSnapshot).issue,
      holdings: PortfolioInstrument.decode(values[1], broker: 'UPSTOX'),
      positions: PortfolioInstrument.decode(
        values[2], broker: 'UPSTOX', position: true,
      ),
    );
  }

  Future<void> _refresh() async {
    final generation = ++_generation;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      if (widget.mode.isPaper) {
        await widget.rooms.load();
        if (widget.rooms.lastError != null) {
          throw StateError('Paper room list unavailable');
        }
        final funded = widget.rooms.drafts.where(
          (room) => room.mode == 'PAPER' && room.status == 'PAPER_FUNDED',
        );
        final wallets = await Future.wait(
          funded.map((room) async {
            final wallet = await widget.paperRepository.paperAccount(room.id);
            final paper = widget.paperTradingRepository;
            final fno = widget.fnoRepository;
            List<CustomerFnoPosition>? fnoPositions;
            List<CustomerFnoFill>? fnoOrders;
            if (room.marketScope != 'EQUITY' && fno != null) {
              try { fnoPositions = await fno.positions(room.id); } catch (_) { fnoPositions = null; }
              try { fnoOrders = await fno.orders(room.id); } catch (_) { fnoOrders = null; }
            }
            // Preserve verified cash even when position or fill reads fail.
            List<CustomerPaperPosition>? positions;
            List<CustomerPaperOrder>? orders;
            try {
              if (room.marketScope != 'FNO' && paper != null) {
                positions = await paper.positions(room.id);
              }
            } catch (_) {
              positions = null;
            }
            try {
              if (room.marketScope != 'FNO' && paper != null) {
                orders = await paper.orders(room.id);
              }
            } catch (_) {
              orders = null;
            }
            return _PaperAccount(room, wallet,
              positions: positions, orders: orders,
              fnoPositions: fnoPositions, fnoOrders: fnoOrders);
          }),
        );
        if (!mounted || generation != _generation) return;
        final marks = <int, CustomerLiveQuote>{};
        final ids = wallets.expand((a) => a.positions ?? const <CustomerPaperPosition>[])
            .where((p) => p.quantity > 0).map((p) => p.instrumentId).toSet().toList();
        final market = widget.marketRepository;
        if (market != null) {
          for (var i = 0; i < ids.length; i += 30) {
            if (!mounted || generation != _generation) return;
            try {
              final snapshot = await market.snapshot(ids.sublist(i, (i + 30).clamp(0, ids.length).toInt()));
              for (final row in snapshot.rows) {
                if (row.status == 'LIVE' && row.ltp != null && row.exchangeAt != null) {
                  marks[row.instrumentId] = row;
                }
              }
            } catch (_) { /* Missing marks remain unavailable. */ }
          }
        }
        if (!mounted || generation != _generation) return;
        setState(() { _paperAccounts = wallets; _paperMarks = marks; });
        await _loadHistory('PAPER', observe: true);
      } else {
        final sources = await _readBrokers();
        Map<String, List<LiveEquityOrder>?>? managed;
        Map<String, List<UpstoxFnoLiveReceipt>?>? managedFno;
        final execution = widget.executionRepository;
        final liveFno = widget.liveFnoRepository;
        if (execution != null || liveFno != null) {
          await widget.rooms.load();
          if (widget.rooms.lastError == null) {
            if (execution != null) managed = {};
            if (liveFno != null) managedFno = {};
            for (final room in widget.rooms.drafts.where((r) => r.mode == 'LIVE')) {
              if (!mounted || generation != _generation) return;
              if (execution != null && managed != null && room.marketScope != 'FNO') {
                try {
                  managed[room.id] = await execution.liveOrders(room.id);
                } catch (_) { managed[room.id] = null; }
              }
              if (liveFno != null && managedFno != null && room.marketScope != 'EQUITY') {
                try {
                  managedFno[room.id] = await liveFno.orders(room.id);
                } catch (_) { managedFno[room.id] = null; }
              }
            }
          }
        }
        if (!mounted || generation != _generation) return;
        setState(() {
          _brokers = sources;
          _managedOrders = managed;
          _managedFnoOrders = managedFno;
          if (_tab != 'Broker accounts' && !sources.any((b) => b.name == _selectedBroker && b.connected)) {
            for (final source in sources) {
              if (source.connected) { _selectedBroker = source.name; break; }
            }
          }
        });
        await Future.wait(sources.where((source) => source.connected && source.name != 'FLATTRADE')
          .map((source) => _loadHistory(source.name, observe: true)));
      }
    } catch (_) {
      if (mounted && generation == _generation) {
        setState(() => _error = widget.mode.isPaper
          ? 'Paper room balances are unavailable. Please retry.'
          : 'Broker portfolio data is unavailable. Please retry.');
      }
    } finally {
      if (mounted && generation == _generation) {
        setState(() => _loading = false);
      }
    }
  }

  _BrokerPortfolio _source(String name) => _brokers.firstWhere(
    (b) => b.name == name,
    orElse: () => _BrokerPortfolio(
      name: name, connected: false, statusKnown: false,
    ),
  );

  String _name(String code) => switch (code) {
    'UPSTOX' => 'Upstox', 'FLATTRADE' => 'Flattrade', _ => 'Angel One',
  };
  List<PortfolioInstrument> _records(bool positions) {
    return _brokers.expand((broker) =>
      (positions ? broker.positions : broker.holdings) ??
          const <PortfolioInstrument>[]).toList();
  }

  /// Do not treat one unavailable broker as a verified zero in totals.
  num? _totalHoldingValue() {
    final connected = _brokers.where((broker) => broker.connected).toList();
    if (connected.isEmpty || _brokers.any((b) => !b.statusKnown)) return null;
    num total = 0;
    for (final broker in connected) {
      final value = portfolioHoldingValue(broker.holdings);
      if (value == null) return null;
      total += value;
    }
    return total;
  }

  /// Partial subtotal is never a claim about the entire broker portfolio.
  num? _verifiedHoldingSubtotal() {
    num total = 0;
    var verified = 0;
    for (final broker in _brokers.where((b) => b.connected)) {
      final amount = portfolioHoldingValue(broker.holdings);
      if (amount != null) {
        total += amount;
        verified++;
      }
    }
    return verified > 0 ? total : null;
  }

  int? _totalCount(bool positions) {
    if (_brokers.any((b) => !b.statusKnown)) return null;
    var count = 0;
    for (final broker in _brokers.where((b) => b.connected)) {
      final rows = positions ? broker.positions : broker.holdings;
      if (rows == null) return null;
      count += rows.length;
    }
    return count;
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return MintTickCustomerScaffold(showHeader: false, children: [
      Row(children: [
        Expanded(child: Text('Portfolio', style: Theme.of(context).textTheme.titleLarge
          ?.copyWith(fontWeight: FontWeight.w800))),
        SegmentedButton<String>(
          key: const ValueKey('paper-live-toggle'),
          showSelectedIcon: false,
          style: const ButtonStyle(
            visualDensity: VisualDensity.compact,
            padding: WidgetStatePropertyAll(EdgeInsets.symmetric(horizontal: 8)),
            minimumSize: WidgetStatePropertyAll(Size(0, 38)),
            tapTargetSize: MaterialTapTargetSize.padded,
          ),
          segments: const [
            ButtonSegment(value: TradingWorkspaceMode.paper, label: Text('Paper')),
            ButtonSegment(value: TradingWorkspaceMode.live, label: Text('Live')),
          ],
          selected: {widget.mode.selected},
          onSelectionChanged: (value) => widget.mode.select(value.first),
        ),
        IconButton(
          key: const ValueKey('portfolio-refresh'),
          onPressed: _loading ? null : _refresh,
          tooltip: 'Refresh portfolio',
          icon: const Icon(Icons.refresh_rounded, size: 20),
        ),
      ]),
      Text(widget.mode.isPaper ? 'Virtual cash · Not real money' : 'Broker accounts · Read-only',
        style: Theme.of(context).textTheme.labelSmall?.copyWith(color: scheme.onSurfaceVariant)),
      const SizedBox(height: 5),
      if (!widget.mode.isPaper) _tabs(),
      if (_loading) ...[
        const SizedBox(height: 14),
        const LinearProgressIndicator(minHeight: 2),
      ] else if (_error != null) ...[
        const SizedBox(height: 12),
        MintTickInfoText(_error!, icon: Icons.error_outline_rounded),
        const SizedBox(height: 9),
        OutlinedButton(onPressed: _refresh, child: const Text('Retry portfolio')),
      ] else if (widget.mode.isPaper) ...[
        _paperContent(),
      ] else ...[
        if (_tab == 'Overall') _liveOverview(),
        if (_tab == 'MintTick managed') _managedTab(),
        if (_tab == 'Broker accounts') _brokersTab(),
      ],
    ]);
  }

  Widget _tabs() {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.only(bottom: 5),
      child: DecoratedBox(
        decoration: BoxDecoration(
          color: scheme.surfaceContainerLow,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: scheme.outlineVariant),
        ),
        child: Row(children: [
          for (final name in ['Overall', 'MintTick managed', 'Broker accounts'])
            Expanded(
              child: Padding(
                padding: const EdgeInsets.all(3),
                child: Semantics(
                  selected: _tab == name,
                  button: true,
                  child: TextButton(
                    onPressed: () => setState(() => _tab = name),
                    style: TextButton.styleFrom(
                      minimumSize: const Size(0, 48),
                      padding: const EdgeInsets.symmetric(horizontal: 3, vertical: 6),
                      foregroundColor: _tab == name
                          ? scheme.onSurface : scheme.onSurfaceVariant,
                      backgroundColor: _tab == name
                          ? scheme.primary.withValues(alpha: .16) : Colors.transparent,
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(9),
                      ),
                    ),
                    child: Text(name, textAlign: TextAlign.center,
                      style: Theme.of(context).textTheme.labelSmall?.copyWith(
                        color: _tab == name ? scheme.onSurface : scheme.onSurfaceVariant,
                        fontWeight: FontWeight.w700,
                      )),
                  ),
                ),
              ),
            ),
        ]),
      ),
    );
  }

  Widget _section(String title, List<Widget> children, {
      IconData icon = Icons.account_balance_wallet_outlined,
      VoidCallback? action, String? actionText}) {
    final scheme = Theme.of(context).colorScheme;
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Row(children: [
        Icon(icon, color: scheme.primary, size: 16),
        const SizedBox(width: 7),
        Expanded(child: Text(title, style: Theme.of(context).textTheme.titleSmall
          ?.copyWith(fontWeight: FontWeight.w800))),
        if (action != null)
          TextButton(onPressed: action, style: TextButton.styleFrom(
            visualDensity: VisualDensity.compact,
            padding: const EdgeInsets.symmetric(horizontal: 7)),
            child: Text(actionText ?? 'View all')),
      ]),
      ...children,
      const Divider(height: 12),
    ]);
  }

  Widget _collapsed(String title, List<Widget> children, {IconData icon = Icons.show_chart_rounded}) {
    return ExpansionTile(
      key: ValueKey('portfolio-expand-$title'),
      dense: true,
      tilePadding: EdgeInsets.zero,
      childrenPadding: const EdgeInsets.only(bottom: 4),
      leading: Icon(icon, size: 18, color: Theme.of(context).colorScheme.primary),
      title: Text(title, style: Theme.of(context).textTheme.titleSmall),
      children: children,
    );
  }

  Widget _row(String title, String trailing, IconData icon, VoidCallback onTap) {
    final scheme = Theme.of(context).colorScheme;
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(9),
      child: ConstrainedBox(
        constraints: const BoxConstraints(minHeight: 48),
        child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 4, horizontal: 2),
        child: Row(children: [
          Icon(icon, size: 18, color: scheme.primary),
          const SizedBox(width: 8),
          Expanded(child: Text(title, style: Theme.of(context).textTheme.bodySmall?.copyWith(fontWeight: FontWeight.w600))),
          const SizedBox(width: 5),
          ConstrainedBox(
            constraints: BoxConstraints(maxWidth: MediaQuery.sizeOf(context).width * 0.42),
            child: Text(trailing,
              textAlign: TextAlign.end,
              style: Theme.of(context).textTheme.labelMedium?.copyWith(
                color: scheme.onSurfaceVariant,
              ))),
          const SizedBox(width: 6),
          Icon(Icons.chevron_right_rounded,
              size: 17, color: scheme.onSurfaceVariant),
        ]),
        ),
      ),
    );
  }

  Color _pnlColor(num? value) {
    final scheme = Theme.of(context).colorScheme;
    if (value == null || value == 0) return scheme.onSurface;
    return value > 0 ? scheme.primary : scheme.error;
  }

  Widget _metric(String label, String value, {Color? color}) {
    final scheme = Theme.of(context).colorScheme;
    return Expanded(child: Padding(
      padding: const EdgeInsets.symmetric(horizontal: 2, vertical: 3),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(label, style: Theme.of(context).textTheme.labelSmall?.copyWith(
            color: scheme.onSurfaceVariant)),
        const SizedBox(height: 2),
        Text(value, style: Theme.of(context).textTheme.titleSmall?.copyWith(
            color: color, fontWeight: FontWeight.w800,
          )),
      ]),
    ));
  }

  num? _holdingCost() {
    final connected = _brokers.where((b) => b.connected).toList();
    if (connected.isEmpty || _brokers.any((b) => !b.statusKnown)) return null;
    num total = 0;
    for (final broker in connected) {
      final rows = broker.holdings;
      if (rows == null) return null;
      for (final row in rows) {
        final quantity = row.quantity;
        final price = row.averagePrice;
        if (quantity == null || price == null || quantity < 0 || price < 0) {
          return null;
        }
        total += quantity * price;
      }
    }
    return total;
  }

  Widget _notice(String message, {bool warning = false}) {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Icon(warning ? Icons.error_outline_rounded : Icons.info_outline_rounded,
          size: 17, color: warning ? scheme.error : scheme.onSurfaceVariant),
        const SizedBox(width: 8),
        Expanded(child: Text(message,
          style: Theme.of(context).textTheme.bodySmall?.copyWith(
            color: scheme.onSurfaceVariant, height: 1.3,
          ))),
      ]),
    );
  }

  // Allocation reflects verified values, not a fabricated performance series.
  Widget _allocation(List<MapEntry<String, num>> amounts) {
    final total = amounts.fold<num>(0, (sum, item) => sum + item.value);
    if (amounts.isEmpty || total <= 0 || amounts.any((item) => item.value < 0)) {
      return const SizedBox.shrink();
    }
    // One distinct colour per room so the bar and legend can be read.
    const colors = [Color(0xFF2EC27E), Color(0xFF4DA3FF), Color(0xFFFFB547),
      Color(0xFFB57BFF), Color(0xFFFF6B8A), Color(0xFF2DD4BF),
      Color(0xFFE2E8F0), Color(0xFFF97316)];
    return Padding(
      padding: const EdgeInsets.only(top: 8, bottom: 4),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        ClipRRect(
          borderRadius: BorderRadius.circular(4),
          child: SizedBox(height: 7, child: Row(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
            for (var i = 0; i < amounts.length; i++)
              if (amounts[i].value > 0)
                Expanded(
                  flex: (amounts[i].value / total * 10000).round().clamp(1, 10000).toInt(),
                  child: ColoredBox(color: colors[i % colors.length]),
                ),
          ])),
        ),
        const SizedBox(height: 8),
        for (var i = 0; i < amounts.length; i++)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 2),
            child: Row(children: [
              Icon(Icons.circle, size: 8, color: colors[i % colors.length]),
              const SizedBox(width: 7),
              Expanded(child: Text(amounts[i].key,
                style: Theme.of(context).textTheme.labelSmall)),
              Text('${(amounts[i].value / total * 100).toStringAsFixed(1)}%',
                style: Theme.of(context).textTheme.labelSmall),
            ]),
          ),
      ]),
    );
  }

  Future<void> _loadHistory(String scope, {bool observe = false}) async {
    final repository = widget.portfolioRepository;
    if (repository == null || _historyBusy.contains(scope)) return;
    setState(() { _historyBusy.add(scope); _historyErrors.remove(scope); });
    try {
      PortfolioHistory result;
      try {
        result = await repository.history(scope, observe: observe);
      } catch (_) {
        if (!observe) rethrow;
        result = await repository.history(scope);
      }
      if (!mounted) return;
      setState(() {
        _history[scope] = result;
        // Outside market hours a new observation is not taken; the stored
        // value is still correct, so no error is shown.
      });
    } catch (_) {
      if (mounted) setState(() => _historyErrors[scope] = 'History unavailable. Retry when connected.');
    } finally {
      if (mounted) setState(() => _historyBusy.remove(scope));
    }
  }

  Widget _historyPanel(String scope, String label) {
    final result = _history[scope];
    final points = result?.points ?? const <PortfolioHistoryPoint>[];
    final theme = Theme.of(context);
    return _collapsed(label, [
      if (_historyBusy.contains(scope)) const LinearProgressIndicator(minHeight: 2),
      if (points.isEmpty)
        _notice('No recorded observations yet. Values accumulate from successful server reads.')
      else ...[
        Text(portfolioRupees(points.last.value), style: theme.textTheme.titleLarge),
        Text('Latest stored observation · ${points.last.date.toIso8601String().substring(0, 10)}',
          style: theme.textTheme.bodySmall),
        if (points.length >= 2) ...[
          const SizedBox(height: 10),
          Semantics(
            label: '${points.length} observed daily values from ${points.first.date.toIso8601String().substring(0, 10)} to ${points.last.date.toIso8601String().substring(0, 10)}',
            child: SizedBox(height: 90, width: double.infinity, child: CustomPaint(
              painter: _ObservationPainter(points, theme.colorScheme.primary,
                theme.colorScheme.outlineVariant),
            )),
          ),
          Row(children: [
            Text(points.first.date.toIso8601String().substring(0, 10),
              style: theme.textTheme.labelSmall),
            const Spacer(),
            Text(points.last.date.toIso8601String().substring(0, 10),
              style: theme.textTheme.labelSmall),
          ]),
        ] else _notice('A second dated observation is needed to show a trend.'),
      ],
      if (_historyErrors[scope] != null) _notice(_historyErrors[scope]!, warning: true),
      _notice(scope == 'PAPER'
        ? 'Virtual cash and marked positions; options use indicative exit proceeds. Not a return series.'
        : 'Observed broker holdings, excluding funds and margin. Deposits, trades and account changes can affect values. Not a return series.'),
      Align(alignment: Alignment.centerRight, child: TextButton.icon(
        onPressed: _historyBusy.contains(scope) || widget.portfolioRepository == null
          ? null : () => _loadHistory(scope, observe: true),
        icon: const Icon(Icons.refresh_rounded),
        label: const Text('Record latest value'),
      )),
    ], icon: Icons.show_chart_rounded);
  }

  num? _holdingDayMovement() {
    if (_totalHoldingValue() == null) return null;
    num total = 0;
    for (final row in _records(false)) {
      final movement = row.dayMovement;
      if (movement == null) return null;
      total += movement;
    }
    return total;
  }

  List<LiveEquityOrder> get _confirmedManagedFills =>
      (_managedOrders?.values ?? const <List<LiveEquityOrder>?>[])
          .expand((orders) => orders ?? const <LiveEquityOrder>[])
          .where((order) => order.filledQuantity > 0 && order.brokerOrderId != null &&
              const {'ANGEL_ONE', 'UPSTOX'}.contains(order.broker) && !const {'UNKNOWN', 'SUBMITTING'}.contains(order.state)).toList();

  List<UpstoxFnoLiveReceipt> get _confirmedFnoOrders =>
      (_managedFnoOrders?.values ?? const <List<UpstoxFnoLiveReceipt>?>[])
          .expand((orders) => orders ?? const <UpstoxFnoLiveReceipt>[])
          .where((order) => order.state == 'COMPLETE' &&
              (order.brokerOrderId?.isNotEmpty ?? false)).toList();

  Widget _liveOverview() {
    final scheme = Theme.of(context).colorScheme;
    final connected = _brokers.where((b) => b.connected).length;
    final count = _totalCount(false);
    final positions = _totalCount(true);
    final value = _totalHoldingValue();
    final verifiedSubtotal = value == null ? _verifiedHoldingSubtotal() : null;
    final cost = _holdingCost();
    final gain = value != null && cost != null ? value - cost : null;
    final movement = _holdingDayMovement();
    final partial = _brokers.any((b) => !b.statusKnown ||
        (b.connected && (b.holdings == null || b.positions == null)));
    return Column(children: [
      MintTickSurface(
        accent: true, padding: const EdgeInsets.all(10),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          MintTickEyebrow(value == null && verifiedSubtotal != null
              ? 'Verified holdings subtotal' : 'Total holdings value'),
          const SizedBox(height: 6),
          Text(portfolioRupees(value ?? verifiedSubtotal),
            key: const ValueKey('portfolio-total-holdings'),
            style: Theme.of(context).textTheme.headlineSmall?.copyWith(
              fontWeight: FontWeight.w800,
            )),
          const SizedBox(height: 3),
          Text(connected == 0
            ? 'Connect a broker to verify live investments'
            : partial || value == null
              ? (verifiedSubtotal != null
                  ? 'Partial broker valuation · complete total unavailable'
                  : 'Valuation incomplete · no estimated total')
              : 'Broker-reported holdings · read-only',
            style: Theme.of(context).textTheme.bodySmall?.copyWith(
              color: scheme.onSurfaceVariant,
            )),
          const Divider(height: 18),
          Row(children: [
            _metric('Estimated cost basis', portfolioRupees(cost)),
            const SizedBox(width: 9),
            _metric('Estimated unrealized P&L', portfolioRupees(gain),
              color: _pnlColor(gain)),
          ]),
          const Divider(height: 12),
          Row(children: [
            _metric('Holdings day change', portfolioRupees(movement), color: _pnlColor(movement)),
            _metric('Estimated return', gain != null && cost != null && cost > 0
              ? '${(gain / cost * 100).toStringAsFixed(2)}%' : '—', color: _pnlColor(gain)),
          ]),
          Text('Day change: current quantity × price change; excludes realized P&L.',
            style: Theme.of(context).textTheme.labelSmall?.copyWith(color: scheme.onSurfaceVariant)),
        ]),
      ),
      const SizedBox(height: 4),
      _section('Portfolio breakdown', [
        _row('All holdings', count == null ? 'Unavailable' : '$count assets',
          Icons.inventory_2_outlined, () => _openInstruments(false)),
        _row('Open positions', positions == null ? 'Unavailable' : '$positions positions',
          Icons.candlestick_chart_rounded, () => _openInstruments(true)),
        _row('Cash & margin', 'By broker', Icons.account_balance_wallet_outlined,
          _openCash),
      ], icon: Icons.layers_outlined),
      const SizedBox(height: 4),
      _section('Connected brokers', [
        if (value != null && value > 0) ...[
          const Text('Holdings allocation'),
          _allocation([
            for (final broker in _brokers.where((b) => b.connected))
              MapEntry(_name(broker.name), portfolioHoldingValue(broker.holdings)!),
          ]),
        ],
        for (final broker in _brokers)
          _row(_name(broker.name),
            !broker.statusKnown ? 'Status unavailable'
              : broker.connected
                ? (broker.holdings == null || broker.positions == null
                    ? 'Data pending' : 'Connected')
                : 'Not connected',
            Icons.link_rounded,
            () => setState(() { _tab = 'Broker accounts'; _selectedBroker = broker.name; })),
      ], icon: Icons.link_rounded, action: widget.onBroker,
          actionText: 'Manage'),
      const SizedBox(height: 10),
      if (widget.portfolioRepository != null) ...[
        for (final broker in _brokers.where((b) => b.connected && b.name != 'FLATTRADE')) ...[
          _historyPanel(broker.name, '${_name(broker.name)} holdings history'),
          const SizedBox(height: 10),
        ],
      ],
      _collapsed('MintTick managed exposure', [
        Padding(
          padding: const EdgeInsets.only(top: 8, bottom: 4),
          child: Text(_confirmedManagedFills.isEmpty
              ? 'No verified managed equity fills in the available history.'
              : '${_confirmedManagedFills.length} broker-confirmed equity order receipts. '
                'Current holdings are not attributed from receipts alone.',
              style: Theme.of(context).textTheme.bodySmall?.copyWith(
                color: scheme.onSurfaceVariant, height: 1.35,
              )),
        ),
        Align(alignment: Alignment.centerRight, child: TextButton(
          onPressed: () => setState(() => _tab = 'MintTick managed'), child: const Text('Details'))),
      ], icon: Icons.psychology_outlined),
    ]);
  }

  Widget _managedTab() => Column(children: [
    _section('MintTick managed portfolio', [
      if (_confirmedManagedFills.isEmpty && _confirmedFnoOrders.isEmpty)
        const Center(child: Text('No verified live MintTick executions yet.',
          textAlign: TextAlign.center)),
      if (_managedOrders == null || _managedOrders!.values.any((rows) => rows == null))
        _notice('Some managed equity order history is unavailable.', warning: true),
      for (final order in _confirmedManagedFills)
        _row(order.tradingSymbol, '${order.side} · ${order.filledQuantity} filled',
          Icons.receipt_long_outlined, () => _open('Confirmed equity order', [
            Text('Broker: ${_name(order.broker)}'),
            Text('Broker order ID: ${order.brokerOrderId}'),
            Text('Room ID: ${order.roomId}'),
            Text('Filled quantity: ${order.filledQuantity} / ${order.quantity}'),
            Text('State: ${order.state}'),
          ])),
      if (_managedFnoOrders != null && _managedFnoOrders!.values.any((rows) => rows == null))
        _notice('Some live F&O order history is unavailable.', warning: true),
      for (final order in _confirmedFnoOrders)
        _row(order.instrumentKey, '${order.side} · COMPLETE', Icons.receipt_long_outlined,
          () => _open('Confirmed F&O order', [
            const Text('Broker: Upstox'),
            Text('Broker order ID: ${order.brokerOrderId}'),
            Text('Requested quantity: ${order.quantity}'),
            Text('Limit price: ${portfolioRupees(order.limitPrice)}'),
            Text('Created: ${order.createdAt.toLocal()}'),
            const Text('Completed order state is not a current position or confirmed fill-price record.'),
          ])),
      _notice('Equity and F&O order receipts do not prove current managed holdings. Broker trades outside MintTick may change exposure.'),
      _notice('Managed holdings are shown only after order and fill reconciliation.'),
      SizedBox(width: double.infinity, child: OutlinedButton.icon(
        onPressed: widget.onRooms,
        icon: const Icon(Icons.layers_outlined),
        label: const Text('View Trading Rooms'),
      )),
    ], icon: Icons.psychology_outlined),
    const SizedBox(height: 8),
    _notice('Live order placement is not authorized. Broker connection is read-only.',
      warning: true),
  ]);

  Widget _brokersTab() {
    final broker = _source(_selectedBroker);
    final scheme = Theme.of(context).colorScheme;
    return Column(children: [
      _section('Broker accounts', [
        const SizedBox(height: 8),
        SizedBox(width: double.infinity, child: SegmentedButton<String>(
          key: const ValueKey('live-broker-selector'),
          showSelectedIcon: false,
          segments: [
            const ButtonSegment(value: 'ANGEL_ONE', label: Text('Angel One')),
            const ButtonSegment(value: 'UPSTOX', label: Text('Upstox')),
            if (widget.flattradeRepository != null)
              const ButtonSegment(value: 'FLATTRADE', label: Text('Flattrade')),
          ],
          selected: {_selectedBroker},
          onSelectionChanged: (value) => setState(() => _selectedBroker = value.first),
        )),
        const SizedBox(height: 5),
        MintTickEyebrow('Live · ${_name(broker.name)}'),
        const SizedBox(height: 7),
        Text(!broker.statusKnown ? 'Connection status unavailable'
          : broker.connected ? 'Connected · Read-only' : 'Not connected',
          style: Theme.of(context).textTheme.titleMedium?.copyWith(
            fontWeight: FontWeight.w800)),
        if (broker.account != null)
          Text('Account ${broker.account!}', style:
            Theme.of(context).textTheme.bodySmall?.copyWith(
              color: scheme.onSurfaceVariant)),
        if (broker.connected) ...[
          const Divider(height: 18),
          Row(children: [
            _metric(broker.name == 'FLATTRADE' ? 'Broker cash' : 'Available funds', portfolioRupees(broker.cash),
              color: broker.cash != null && broker.cash! < 0 ? scheme.error : null),
            const SizedBox(width: 9),
            _metric('Holdings value',
              portfolioRupees(portfolioHoldingValue(broker.holdings))),
          ]),
          const SizedBox(height: 10),
          _row('Holdings',
              broker.holdings == null ? 'Unavailable' : '${broker.holdings!.length} assets',
              Icons.inventory_2_outlined,
              () => _openInstruments(false, brokerName: broker.name)),
          _row('Positions', broker.positions == null ? 'Unavailable' : '${broker.positions!.length}', Icons.candlestick_chart_rounded,
              () => _openInstruments(true, brokerName: broker.name)),
          if (broker.fundsIssue == 'UPSTOX_FUNDS_MAINTENANCE')
            _notice('Upstox funds unavailable during maintenance: '
              '12:00 AM–5:30 AM IST. Refresh after the window.'),
          if (broker.cash == null || broker.holdings == null || broker.positions == null)
            _notice('Some broker data is unavailable. '
                'Missing account data is not a zero balance.', warning: true),
        ] else ...[
          const SizedBox(height: 8),
          Text(broker.statusKnown
              ? 'Connect this account from the secure broker page.'
              : 'Retry to check the account connection.',
              style: Theme.of(context).textTheme.bodySmall),
        ],
      ], icon: Icons.account_balance_outlined),
      const SizedBox(height: 10),
      SizedBox(width: double.infinity, child: FilledButton.icon(
        onPressed: widget.onBroker,
        icon: const Icon(Icons.link_rounded),
        label: const Text('Manage broker connections'),
      )),
      const SizedBox(height: 8),
      _notice('Broker-reported data. Paper cash is kept separate.'),
    ]);
  }

  int? _paperUnrealized() {
    var pnl = 0;
    for (final a in _paperAccounts) {
      if (a.room.marketScope != 'FNO') {
        if (a.positions == null || a.positions!.length >= 300) return null;
        for (final p in a.positions!.where((p) => p.quantity > 0)) {
          final mark = _paperMarks[p.instrumentId];
          final stamp = mark?.exchangeAt;
          if (mark == null || mark.ltp == null || stamp == null ||
              DateTime.now().difference(stamp).abs() > const Duration(seconds: 15)) {
            return null;
          }
          pnl += (mark.ltp! * p.quantity * 100).round() - p.avgCostPaise * p.quantity;
        }
      }
      if (a.room.marketScope != 'EQUITY') {
        if (a.fnoPositions == null || a.fnoPositions!.length >= 100) return null;
        for (final p in a.fnoPositions!.where((p) => p.quantity > 0)) {
          if (!p.priceFresh || p.indicativeUnrealizedPnlPaise == null) return null;
          pnl += p.indicativeUnrealizedPnlPaise!;
        }
      }
    }
    return pnl;
  }

  Widget _paperContent() {
    final scheme = Theme.of(context).colorScheme;
    final cash = _paperAccounts.fold<int>(
      0, (sum, account) => sum + account.wallet.availableCashPaise);
    final reserved = _paperAccounts.fold<int>(
      0, (sum, account) => sum + account.wallet.reservedCashPaise);
    final realized = _paperAccounts.fold<int>(
      0, (sum, account) => sum + account.wallet.realizedPnlPaise);
    final unrealized = _paperUnrealized();
    return Column(children: [
      MintTickSurface(accent: true, padding: const EdgeInsets.all(10), child:
        Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          const MintTickEyebrow('Virtual Paper cash · Not real money'),
          const SizedBox(height: 6),
          Text(_formatPaise(cash),
            key: const ValueKey('paper-portfolio-available'),
            style: Theme.of(context).textTheme.headlineSmall?.copyWith(
              fontWeight: FontWeight.w800)),
          const SizedBox(height: 4),
          Text('Available across ${_paperAccounts.length} funded Paper rooms',
            style: Theme.of(context).textTheme.bodySmall?.copyWith(
              color: scheme.onSurfaceVariant)),
          const Divider(height: 18),
          Row(children: [
            _metric('Reserved cash', _formatPaise(reserved)),
            const SizedBox(width: 9),
            _metric('Realized P&L', _formatPaise(realized), color: _pnlColor(realized)),
          ]),
          const Divider(height: 12),
          Row(children: [
            _metric('Indicative unrealized P&L', unrealized == null ? '—' : _formatPaise(unrealized), color: _pnlColor(unrealized)),
            _metric('Starting virtual cash', _formatPaise(_paperAccounts.fold<int>(0, (sum, a) => sum + a.wallet.initialCashPaise))),
          ]),
          if (unrealized == null && _paperAccounts.any((a) => (a.positions ?? const []).isNotEmpty))
            _notice('Unrealized P&L updates during market hours.'),
        ]),
      ),
      const SizedBox(height: 4),
      _section('Paper trading rooms', [
        if (cash > 0 && _paperAccounts.every((a) => a.wallet.availableCashPaise >= 0)) ...[
          const Text('Available cash allocation'),
          _allocation([
            for (final account in _paperAccounts)
              MapEntry(account.room.name, account.wallet.availableCashPaise),
          ]),
        ],
        if (_paperAccounts.isEmpty)
          Padding(padding: const EdgeInsets.symmetric(vertical: 12),
            child: Text('No funded Paper rooms. Create and fund a virtual room '
              'to begin testing.',
              style: Theme.of(context).textTheme.bodySmall)),
        for (final account in _paperAccounts)
          _row(account.room.name, _formatPaise(account.wallet.availableCashPaise),
            Icons.layers_outlined, () => _openPaperRoom(account)),
      ], icon: Icons.layers_outlined, action: widget.onRooms),
      const SizedBox(height: 10),
      if (widget.portfolioRepository != null)
        _historyPanel('PAPER', 'Virtual portfolio history'),
      _collapsed('Paper portfolio breakdown', [
        _row('Available virtual cash', _formatPaise(cash),
          Icons.account_balance_wallet_outlined, () => _openPaperBalances()),
        _row('Reserved virtual cash', _formatPaise(reserved),
          Icons.lock_outline_rounded, () => _openPaperBalances()),
        _row('Paper transaction ledger', 'By room',
          Icons.receipt_long_outlined, () => _openPaperBalances()),
      ], icon: Icons.pie_chart_outline_rounded),
      const SizedBox(height: 4),
      if (widget.marketRepository != null)
        _row('Trendlyne view of holdings', 'Scores & effect',
          Icons.insights_outlined,
          () => TrendlyneDashboardPage.open(context, widget.marketRepository!)),
      const SizedBox(height: 4),
      _collapsed('Paper holdings', [
        for (final account in _paperAccounts) ...[
          if (account.room.marketScope != 'EQUITY' && account.fnoPositions == null)
            _notice('${account.room.name}: F&O positions unavailable.'),
          for (final p in account.fnoPositions ?? const <CustomerFnoPosition>[])
            _row('${p.optionType} · ${p.instrumentKey}', '${p.quantity} qty · ${account.room.name}',
              Icons.candlestick_chart_rounded, () => _openPaperRoom(account)),
          if (account.room.marketScope != 'FNO' && account.positions == null)
            Padding(padding: const EdgeInsets.symmetric(vertical: 6),
              child: Text('${account.room.name}: Holdings unavailable. '
                'Refresh to retry.')),
          for (final position in account.positions ?? const <CustomerPaperPosition>[])
            _row(
              '${_symbol(account.symbol(position.instrumentId))}\n${account.room.name}',
              _shares(position.quantity, position.avgCostPaise),
              Icons.candlestick_chart_rounded,
              () => _openPaperRoom(account)),
        ],
        if (_paperAccounts.every((a) => a.positions != null && a.positions!.isEmpty
            && (a.fnoPositions ?? const []).isEmpty))
          const Padding(padding: EdgeInsets.symmetric(vertical: 6),
            child: Text('No open Paper positions.')),
      ], icon: Icons.list_alt_rounded),
      const SizedBox(height: 4),
      _collapsed('Recent Paper orders', [
        for (final account in _paperAccounts) ...[
          if (account.room.marketScope != 'EQUITY' && account.fnoOrders == null)
            _notice('${account.room.name}: F&O fills unavailable.'),
          for (final order in (account.fnoOrders ?? const <CustomerFnoFill>[]).take(10))
            _row('${order.side} ${order.optionType} · ${account.room.name}',
              _formatPaise(order.notionalPaise), Icons.receipt_long_outlined,
              () => _openPaperRoom(account)),
          if (account.room.marketScope != 'FNO' && account.orders == null)
            Padding(padding: const EdgeInsets.symmetric(vertical: 5),
              child: Text('${account.room.name}: Order history unavailable.')),
          for (final order in (account.orders ?? const <CustomerPaperOrder>[]).take(10))
            _row('${order.side} ${_symbol(order.tradingSymbol)}\n${account.room.name} · ${_when(order.exchangeAt)}',
              '${order.quantity} × ${portfolioRupees(order.fillPrice)}',
              Icons.receipt_long_outlined, () => _openPaperRoom(account)),
        ],
        if (_paperAccounts.isEmpty)
          const Padding(padding: EdgeInsets.symmetric(vertical: 6),
            child: Text('No virtual fills recorded.')),
      ], icon: Icons.history_rounded),
    ]);
  }

  String _formatPaise(int paise) => portfolioRupees(paise / 100);
  String _symbol(String s) => s.endsWith('-EQ') ? s.substring(0, s.length - 3) : s;
  String _shares(int qty, int avgPaise) =>
      '$qty ${qty == 1 ? 'share' : 'shares'} · avg ${_formatPaise(avgPaise)}';
  String _when(DateTime t) {
    final l = t.toLocal();
    const m = ['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'];
    String two(int v) => v.toString().padLeft(2, '0');
    return '${l.day} ${m[l.month - 1]} ${two(l.hour)}:${two(l.minute)}';
  }

  void _open(String title, List<Widget> content) {
    Navigator.of(context).push(MaterialPageRoute<void>(
      builder: (routeContext) => MintTickCustomerScaffold(showHeader: false, children: [
        Row(children: [
          IconButton(onPressed: () => Navigator.of(routeContext).pop(),
            icon: const Icon(Icons.arrow_back_rounded),
            tooltip: 'Back to Portfolio'),
          Expanded(child: Text(title, style: Theme.of(routeContext).textTheme.titleLarge
            ?.copyWith(fontWeight: FontWeight.w800))),
        ]),
        const SizedBox(height: 7),
        ...content,
      ]),
    ));
  }

  void _openInstruments(bool positions, {String? brokerName}) {
    Navigator.of(context).push(MaterialPageRoute<void>(
      builder: (_) => _PortfolioInstrumentsPage(
        positions: positions, initial: List.unmodifiable(_brokers),
        brokerName: brokerName, openInstrument: _openInstrument,
        reload: _readBrokers,
      ),
    ));
  }

  void _openInstrument(PortfolioInstrument item) {
    final cost = _instrumentCost(item);
    final gain = _instrumentGain(item);
    final theme = Theme.of(context);
    final movement = item.dayMovement;
    Widget line(String label, String value, {Color? color}) => Padding(
      padding: const EdgeInsets.symmetric(vertical: 8),
      child: Row(children: [
        Expanded(child: Text(label, style: theme.textTheme.bodySmall)),
        Flexible(child: Text(value, textAlign: TextAlign.end,
          style: theme.textTheme.bodyMedium?.copyWith(
            fontWeight: FontWeight.w600, color: color))),
      ]),
    );
    _open(item.symbol, [
      if (item.name != null)
        Text(item.name!, style: theme.textTheme.titleSmall),
      Text('${_name(item.broker)} · Broker reported',
        style: theme.textTheme.labelSmall),
      const SizedBox(height: 8),
      MintTickSurface(accent: true, padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text(item.position ? 'Reported position value' : 'Current holdings value',
            style: theme.textTheme.labelMedium),
          Text(portfolioRupees(item.marketValue), style: theme.textTheme.headlineSmall
            ?.copyWith(fontWeight: FontWeight.w800)),
          const Divider(height: 16),
          Row(children: [
            _metric(item.position ? 'Broker P&L' : 'Estimated unrealised P&L',
              portfolioRupees(gain), color: _pnlColor(gain)),
            if (!item.position)
              _metric('Estimated return', _returnText(gain, cost), color: _pnlColor(gain)),
          ]),
        ]),
      ),
      const SizedBox(height: 12),
      Text('Position details', style: theme.textTheme.titleSmall),
      line('Quantity', item.quantity?.toString() ?? '—'),
      const Divider(height: 1),
      line('Last reported price', portfolioRupees(item.lastPrice)),
      const Divider(height: 1),
      line('Average price', portfolioRupees(item.averagePrice)),
      if (!item.position) ...[
        const Divider(height: 1),
        line('Estimated invested amount', portfolioRupees(cost)),
        const Divider(height: 1),
        line('Previous close', portfolioRupees(item.previousClose)),
        const Divider(height: 1),
        line('Holdings day change', portfolioRupees(movement), color: _pnlColor(movement)),
      ],
      const Divider(height: 1),
      line('Broker-reported P&L', portfolioRupees(item.pnl), color: _pnlColor(item.pnl)),
      const SizedBox(height: 8),
      Text('Broker snapshot · Quote freshness unverified. No managed attribution or trading permission is implied.',
        style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
    ]);
  }

  void _openCash() {
    _open('Cash & margin', [
      const MintTickInfoText('Funds are reported per broker account. Flattrade cash is not buying power. '
        'Do not add collateral or margin to holdings market value.'),
      const SizedBox(height: 10),
      for (final broker in _brokers) ...[
        MintTickSurface(child: Column(
          crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text(_name(broker.name), style: Theme.of(context).textTheme.titleSmall
              ?.copyWith(fontWeight: FontWeight.w800)),
            const SizedBox(height: 7),
            Text(!broker.statusKnown ? 'Status unavailable'
              : !broker.connected ? 'Not connected'
              : portfolioRupees(broker.cash)),
          ],
        )),
        const SizedBox(height: 9),
      ],
    ]);
  }

  void _openPaperBalances() {
    _open('Virtual Paper ledger', [
      const MintTickInfoText('Paper balances are entirely simulated. '
        'Select a room to inspect its actual persisted cash events.'),
      for (final account in _paperAccounts)
        _row(account.room.name, _formatPaise(account.wallet.availableCashPaise),
          Icons.receipt_long_outlined, () => _openPaperRoom(account)),
      if (_paperAccounts.isEmpty) const MintTickInfoText('No funded rooms yet.'),
    ]);
  }

  void _openPaperRoom(_PaperAccount account) {
    _open(account.room.name, [
      MintTickSurface(accent: true, child: Column(
        crossAxisAlignment: CrossAxisAlignment.start, children: [
          const MintTickEyebrow('Virtual wallet · Paper only'),
          const SizedBox(height: 9),
          Text('Available: ${_formatPaise(account.wallet.availableCashPaise)}'),
          const SizedBox(height: 7),
          Text('Initial: ${_formatPaise(account.wallet.initialCashPaise)}'),
          const SizedBox(height: 7),
          Text('Reserved: ${_formatPaise(account.wallet.reservedCashPaise)}'),
          const SizedBox(height: 7),
          Text('Realized P&L: ${_formatPaise(account.wallet.realizedPnlPaise)}'),
        ],
      )),
      const SizedBox(height: 12),
      const Text('Paper positions', style: TextStyle(fontWeight: FontWeight.w800)),
      if (account.room.marketScope != 'EQUITY' && account.fnoPositions == null)
        _notice('F&O position read unavailable. Refresh Portfolio.'),
      for (final p in account.fnoPositions ?? const <CustomerFnoPosition>[])
        _row(p.instrumentKey, '${p.quantity} qty · ${p.priceFresh && p.indicativeUnrealizedPnlPaise != null ? _formatPaise(p.indicativeUnrealizedPnlPaise!) : '—'}',
          Icons.candlestick_chart_outlined, () => _open('Paper option position', [
            Text('Instrument: ${p.instrumentKey}'), Text('Quantity: ${p.quantity}'),
            Text('Cost basis: ${_formatPaise(p.costBasisPaise)}'),
          ])),
      if (account.room.marketScope != 'FNO' && account.positions == null)
        const MintTickInfoText('Position read unavailable. Refresh Portfolio.'),
      if (account.positions != null && account.positions!.isEmpty)
        const Text('No Paper holdings in this room.'),
      for (final position in account.positions ?? const <CustomerPaperPosition>[])
        _row(_symbol(account.symbol(position.instrumentId)),
          _shares(position.quantity, position.avgCostPaise),
          Icons.candlestick_chart_outlined, () {}),
      const SizedBox(height: 12),
      const Text('Recent Paper fills', style: TextStyle(fontWeight: FontWeight.w800)),
      if (account.room.marketScope != 'EQUITY' && account.fnoOrders == null)
        _notice('F&O fills unavailable.'),
      for (final order in (account.fnoOrders ?? const <CustomerFnoFill>[]).take(20))
        _row('${order.side} ${order.instrumentKey}', _formatPaise(order.notionalPaise),
          Icons.receipt_long_outlined, () => _open('Paper option fill', [
            Text('Fill price: ${portfolioRupees(order.fillPrice)}'),
            Text('Quantity: ${order.quantity}'),
            Text('Fees: ${_formatPaise(order.estimatedFeesPaise)}'),
            Text('Time: ${order.createdAt?.toLocal() ?? 'Unavailable'}'),
          ])),
      if (account.room.marketScope != 'FNO' && account.orders == null)
        const MintTickInfoText('Order history unavailable. Refresh Portfolio.'),
      if (account.orders != null && account.orders!.isEmpty)
        const Text('No confirmed virtual fills.'),
      for (final order in (account.orders ?? const <CustomerPaperOrder>[]).take(20))
        _row('${order.side} ${_symbol(order.tradingSymbol)}\n${_when(order.exchangeAt)}',
          '${order.quantity} × ${portfolioRupees(order.fillPrice)}',
          Icons.receipt_long_outlined, () {}),
      const SizedBox(height: 12),
      const Text('Cash history', style: TextStyle(fontWeight: FontWeight.w800)),
      FutureBuilder<List<CustomerPaperCashEvent>>(
        future: widget.paperRepository.paperLedger(account.room.id),
        builder: (context, snapshot) {
          if (snapshot.connectionState != ConnectionState.done) {
            return const LinearProgressIndicator(minHeight: 2);
          }
          if (snapshot.hasError) {
            return const MintTickInfoText('Cash ledger could not be verified.');
          }
          final events = snapshot.data ?? const <CustomerPaperCashEvent>[];
          if (events.isEmpty) return const Text('No recorded cash events.');
          return Column(children: [
            for (final event in events)
              _row(event.eventKind.replaceAll('_', ' '),
                  _formatPaise(event.cashDeltaPaise),
                Icons.receipt_long_outlined, () {}),
          ]);
        },
      ),
    ]);
  }
}

/// Holdings calculations never substitute missing cost/price with zero.
num? _instrumentCost(PortfolioInstrument item) {
  if (item.position || item.quantity == null || item.averagePrice == null ||
      item.quantity! < 0 || item.averagePrice! < 0) {
    return null;
  }
  final value = item.quantity! * item.averagePrice!;
  return value.isFinite ? value : null;
}

num? _instrumentGain(PortfolioInstrument item) {
  if (item.position) return item.pnl;
  final cost = _instrumentCost(item), value = item.marketValue;
  if (cost == null || value == null || !value.isFinite || value < 0) return null;
  return value - cost;
}

String _returnText(num? gain, num? cost) => gain == null || cost == null || cost <= 0
    ? '—' : '${gain > 0 ? '+' : ''}${(gain / cost * 100).toStringAsFixed(2)}%';

class _PortfolioInstrumentsPage extends StatefulWidget {
  const _PortfolioInstrumentsPage({
    required this.positions, required this.initial, required this.reload,
    required this.openInstrument, this.brokerName,
  });
  final bool positions;
  final List<_BrokerPortfolio> initial;
  final Future<List<_BrokerPortfolio>> Function() reload;
  final ValueChanged<PortfolioInstrument> openInstrument;
  final String? brokerName;

  @override
  State<_PortfolioInstrumentsPage> createState() => _PortfolioInstrumentsPageState();
}

class _PortfolioInstrumentsPageState extends State<_PortfolioInstrumentsPage> {
  late List<_BrokerPortfolio> _sources = widget.initial;
  late String _filter = widget.brokerName ?? 'ALL';
  String _search = '', _sort = 'Value';
  bool _loading = false, _failed = false;
  DateTime? _retrieved;
  String _name(String code) => switch (code) {
    'ANGEL_ONE' => 'Angel One', 'FLATTRADE' => 'Flattrade', _ => 'Upstox',
  };

  List<_BrokerPortfolio> get _scope => _sources.where((b) =>
      _filter == 'ALL' || b.name == _filter).toList();
  List<PortfolioInstrument>? _rows(_BrokerPortfolio source) =>
      widget.positions ? source.positions : source.holdings;

  bool get _complete => !_failed && _scope.any((b) => b.connected) &&
      _scope.every((b) => b.statusKnown && (!b.connected || _rows(b) != null));

  num? _sum(List<PortfolioInstrument> rows, num? Function(PortfolioInstrument) read) {
    num result = 0;
    for (final item in rows) {
      final value = read(item);
      if (value == null || !value.isFinite) return null;
      result += value;
    }
    return result.isFinite ? result : null;
  }

  num? _holdingValue(PortfolioInstrument item) {
    final value = item.marketValue;
    return value == null || !value.isFinite || value < 0 ? null : value;
  }

  Color _tone(num? value) {
    final colors = Theme.of(context).colorScheme;
    return value == null || value == 0 ? colors.onSurfaceVariant :
        value > 0 ? colors.primary : colors.error;
  }

  Future<void> _refresh() async {
    if (_loading) return;
    setState(() { _loading = true; _failed = false; });
    try {
      final sources = await widget.reload();
      if (!mounted) return;
      setState(() { _sources = sources; _retrieved = DateTime.now(); });
    } catch (_) {
      if (mounted) setState(() => _failed = true);
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  void _info() {
    showDialog<void>(context: context, builder: (context) => AlertDialog(
      title: const Text('Broker-reported data'),
      content: const Text('Holdings and positions come from the connected broker accounts. Unknown amounts stay unavailable. Estimated holding returns exclude fees and realised P&L. Day change uses current quantity and previous close. Retrieval time is not exchange quote time. No MintTick-managed ownership or trading permission is implied.'),
      actions: [TextButton(onPressed: () => Navigator.pop(context), child: const Text('Close'))],
    ));
  }

  Widget _metric(String label, String value, {Color? color}) {
    final theme = Theme.of(context);
    return Expanded(child: Padding(
      padding: const EdgeInsets.only(right: 4),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(label, style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
        const SizedBox(height: 3),
        Text(value, style: theme.textTheme.titleSmall?.copyWith(
          color: color, fontWeight: FontWeight.w700)),
      ]),
    ));
  }

  Widget _summary(List<PortfolioInstrument> all) {
    final theme = Theme.of(context);
    final value = !widget.positions && _complete ? _sum(all, _holdingValue) : null;
    final cost = !widget.positions && _complete ? _sum(all, _instrumentCost) : null;
    final gain = _complete ? (widget.positions ? _sum(all, _instrumentGain)
        : value != null && cost != null ? value - cost : null) : null;
    final movement = !widget.positions && _complete ? _sum(all, (r) => r.dayMovement) : null;
    final known = all.where((r) => _holdingValue(r) != null).toList();
    final subtotal = !widget.positions && known.isNotEmpty ? _sum(known, _holdingValue) : null;
    final allocation = value != null && value > 0;
    return MintTickSurface(accent: true, padding: const EdgeInsets.all(10),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(widget.positions ? 'Broker-reported position P&L' : value == null
          ? 'Reported holdings subtotal' : 'Total holdings value',
          style: theme.textTheme.labelMedium),
        Text(portfolioRupees(widget.positions ? gain : value ?? subtotal),
          key: const ValueKey('holdings-summary-value'),
          style: theme.textTheme.headlineSmall?.copyWith(fontWeight: FontWeight.w800,
            color: widget.positions ? _tone(gain) : null)),
        Text('${all.length} ${widget.positions ? 'positions' : 'holdings'} · ${_scope.where((b) => b.connected).length} connected brokers',
          style: theme.textTheme.labelSmall),
        if (!_complete || (!widget.positions && value == null))
          Text('Incomplete data · not an account total', style: theme.textTheme.labelSmall
            ?.copyWith(color: theme.colorScheme.error)),
        if (!widget.positions) ...[
          const Divider(height: 12),
          Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
            _metric('Invested (est.)', portfolioRupees(cost)),
            _metric('Unrealised P&L', portfolioRupees(gain), color: _tone(gain)),
            _metric('Return (est.)', _returnText(gain, cost), color: _tone(gain)),
          ]),
          const SizedBox(height: 8),
          Row(children: [_metric('Holdings day change', portfolioRupees(movement), color: _tone(movement))]),
          if (allocation) ...[
            const SizedBox(height: 7),
            ClipRRect(borderRadius: BorderRadius.circular(3), child: SizedBox(height: 5,
              child: Row(children: [
                for (final source in _scope.where((b) => b.connected))
                  if ((_sum(_rows(source)!, _holdingValue) ?? 0) > 0)
                    Expanded(flex: ((_sum(_rows(source)!, _holdingValue)! / value) * 10000).round().clamp(1, 10000).toInt(),
                      child: ColoredBox(color: source.name == 'ANGEL_ONE' ? theme.colorScheme.primary : theme.colorScheme.tertiary)),
              ]))),
          ],
        ],
      ]),
    );
  }

  Widget _holdingRow(PortfolioInstrument item, num? total) {
    final theme = Theme.of(context);
    final gain = _instrumentGain(item);
    final cost = _instrumentCost(item);
    final value = _holdingValue(item);
    final share = !widget.positions && value != null && total != null && total > 0
        ? ' · ${(value / total * 100).toStringAsFixed(1)}%' : '';
    return InkWell(
      key: ValueKey('holding-${item.broker}-${item.symbol}'),
      onTap: () => widget.openInstrument(item),
      child: Container(
        constraints: const BoxConstraints(minHeight: 60),
        padding: const EdgeInsets.symmetric(vertical: 6, horizontal: 2),
        decoration: BoxDecoration(border: Border(bottom: BorderSide(color: theme.colorScheme.outlineVariant))),
        child: Row(children: [
          Container(width: 3, height: 38, decoration: BoxDecoration(
            color: item.broker == 'ANGEL_ONE' ? theme.colorScheme.primary : theme.colorScheme.tertiary,
            borderRadius: BorderRadius.circular(2))),
          const SizedBox(width: 8),
          Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text(item.symbol, maxLines: 1, overflow: TextOverflow.ellipsis,
              style: theme.textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w700)),
            if (item.name != null)
              Text(item.name!, maxLines: 1, overflow: TextOverflow.ellipsis, style: theme.textTheme.labelSmall),
            Text('${_name(item.broker)} · Qty ${item.quantity ?? '—'}$share',
              style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
            Text('LTP ${portfolioRupees(item.lastPrice)} · Avg ${portfolioRupees(item.averagePrice)}',
              style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
          ])),
          const SizedBox(width: 5),
          Flexible(child: Column(crossAxisAlignment: CrossAxisAlignment.end, children: [
            Text(portfolioRupees(item.marketValue), textAlign: TextAlign.end,
              style: theme.textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w700)),
            Text(gain == null ? 'P&L —' : '${portfolioRupees(gain)}${widget.positions ? '' : ' · ${_returnText(gain, cost)}'}',
              textAlign: TextAlign.end, style: theme.textTheme.labelSmall?.copyWith(color: _tone(gain))),
            if (!widget.positions && item.dayMovement != null)
              Text('Day ${portfolioRupees(item.dayMovement)}',
                textAlign: TextAlign.end, style: theme.textTheme.labelSmall?.copyWith(color: _tone(item.dayMovement))),
          ])),
          Icon(Icons.chevron_right_rounded, size: 17, color: theme.colorScheme.onSurfaceVariant),
        ]),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final all = _scope.expand((b) => _rows(b) ?? const <PortfolioInstrument>[]).toList();
    final total = _complete && !widget.positions ? _sum(all, _holdingValue) : null;
    final query = _search.trim().toLowerCase();
    final visible = all.where((r) =>
      '${r.symbol} ${r.name ?? ''}'.toLowerCase().contains(query)).toList();
    num? rank(PortfolioInstrument item) => switch (_sort) {
      'P&L' => _instrumentGain(item),
      'Return' => _instrumentCost(item) != null && _instrumentCost(item)! > 0 && _instrumentGain(item) != null
          ? _instrumentGain(item)! / _instrumentCost(item)! : null,
      'Quantity' => item.quantity,
      _ => item.marketValue,
    };
    visible.sort((a,b) {
      if (_sort == 'Name') return a.symbol.compareTo(b.symbol);
      final x = rank(a), y = rank(b);
      if (x == null && y == null) return a.symbol.compareTo(b.symbol);
      if (x == null) return 1;
      if (y == null) return -1;
      return y.compareTo(x);
    });
    String count(String broker) => '${_sources.where((b) => broker == 'ALL' || b.name == broker).fold<int>(0, (n,b) => n + (_rows(b)?.length ?? 0))}';
    final stamp = _retrieved;
    return MintTickCustomerScaffold(showHeader: false, children: [
      Row(children: [
        IconButton(onPressed: () => Navigator.pop(context), tooltip: 'Back to Portfolio',
          icon: const Icon(Icons.arrow_back_rounded)),
        Expanded(child: Text(widget.positions ? 'Positions' : 'Holdings',
          style: theme.textTheme.titleLarge?.copyWith(fontWeight: FontWeight.w800))),
        IconButton(key: const ValueKey('holdings-refresh'), tooltip: 'Refresh broker records',
          onPressed: _loading ? null : _refresh, icon: const Icon(Icons.refresh_rounded, size: 21)),
        IconButton(tooltip: 'About broker data', onPressed: _info,
          icon: const Icon(Icons.info_outline, size: 20)),
      ]),
      if (_loading) const LinearProgressIndicator(minHeight: 2),
      _summary(all),
      const SizedBox(height: 8),
      if (widget.brokerName == null)
        Row(children: [
          for (final broker in ['ALL', ..._sources.map((b) => b.name)])
            Expanded(child: Padding(padding: const EdgeInsets.symmetric(horizontal: 2),
              child: ChoiceChip(label: Text('${broker == 'ALL' ? 'All' : _name(broker)} (${count(broker)})',
                style: theme.textTheme.labelSmall, maxLines: 1, overflow: TextOverflow.ellipsis),
                showCheckmark: false, selected: _filter == broker,
                onSelected: (_) => setState(() => _filter = broker)))),
        ]),
      const SizedBox(height: 5),
      Row(children: [
        Expanded(child: TextField(key: const ValueKey('holdings-search'),
          onChanged: (value) => setState(() => _search = value),
          decoration: const InputDecoration(isDense: true, hintText: 'Search holdings',
            prefixIcon: Icon(Icons.search, size: 18),
            contentPadding: EdgeInsets.symmetric(horizontal: 8, vertical: 10),
            border: OutlineInputBorder()))),
        const SizedBox(width: 8),
        DropdownButton<String>(key: const ValueKey('holdings-sort'), value: _sort,
          items: [for (final option in ['Value','P&L',if (!widget.positions) 'Return','Quantity','Name'])
            DropdownMenuItem(value: option, child: Text(option, style: theme.textTheme.labelMedium))],
          onChanged: (value) { if (value != null) setState(() => _sort = value); }),
      ]),
      const SizedBox(height: 7),
      Row(children: [
        Expanded(child: Text('Instrument / quantity', style: theme.textTheme.labelSmall)),
        Text('Value / P&L', style: theme.textTheme.labelSmall),
      ]),
      const Divider(height: 8),
      if (visible.isEmpty)
        Padding(padding: const EdgeInsets.symmetric(vertical: 12), child: Text(all.isNotEmpty
          ? 'No matching instruments.' : _complete ? 'No verified records.' : 'Broker records unavailable. Refresh to retry.')),
      for (final item in visible) _holdingRow(item, total),
      const SizedBox(height: 8),
      Text('BROKER REPORTED · ${stamp == null ? 'Portfolio snapshot' : 'Retrieved ${TimeOfDay.fromDateTime(stamp).format(context)}'} · Quote freshness unverified',
        style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
    ]);
  }
}

class _ObservationPainter extends CustomPainter {
  _ObservationPainter(this.points, this.ink, this.grid);
  final List<PortfolioHistoryPoint> points;
  final Color ink, grid;

  @override
  void paint(Canvas canvas, Size size) {
    if (points.length < 2 || size.width <= 0 || size.height <= 0) return;
    final minValue = points.map((p) => p.value.toDouble()).reduce((a, b) => a < b ? a : b);
    final maxValue = points.map((p) => p.value.toDouble()).reduce((a, b) => a > b ? a : b);
    final range = maxValue - minValue;
    final duration = points.last.date.difference(points.first.date).inDays;
    final guide = Paint()..color = grid..strokeWidth = 1;
    for (var i = 0; i < 3; i++) {
      final y = 5 + (size.height - 10) * i / 2;
      canvas.drawLine(Offset(0, y), Offset(size.width, y), guide);
    }
    final path = Path();
    final dots = <Offset>[];
    for (var i = 0; i < points.length; i++) {
      final p = points[i];
      final x = 4 + (size.width - 8) * (duration == 0
        ? i / (points.length - 1)
        : p.date.difference(points.first.date).inDays / duration);
      final y = range == 0 ? size.height / 2
        : 5 + (size.height - 10) * (1 - (p.value - minValue) / range);
      final dot = Offset(x.toDouble(), y.toDouble());
      dots.add(dot);
      if (i == 0) { path.moveTo(dot.dx, dot.dy); } else { path.lineTo(dot.dx, dot.dy); }
    }
    canvas.drawPath(path, Paint()..color = ink..strokeWidth = 2
      ..style = PaintingStyle.stroke..strokeJoin = StrokeJoin.round);
    for (final dot in dots) { canvas.drawCircle(dot, 2, Paint()..color = ink); }
  }

  @override
  bool shouldRepaint(covariant _ObservationPainter oldDelegate) =>
      oldDelegate.points != points || oldDelegate.ink != ink || oldDelegate.grid != grid;
}
