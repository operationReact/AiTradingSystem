import 'dart:async';

import 'package:flutter/material.dart';
import 'package:url_launcher/url_launcher.dart';
import '../data/customer_flattrade_repository.dart';
import '../data/customer_portfolio_models.dart';
import 'minttick_customer_widgets.dart';
import 'minttick_broker_compact_widgets.dart';

class MintTickFlattradePage extends StatefulWidget {
  const MintTickFlattradePage({required this.repository, this.launchAuthentication, super.key});
  final HttpCustomerFlattradeRepository repository;
  final Future<bool> Function(Uri)? launchAuthentication;

  @override
  State<MintTickFlattradePage> createState() => _MintTickFlattradePageState();
}

class _MintTickFlattradePageState extends State<MintTickFlattradePage>
    with WidgetsBindingObserver {
  FlattradeStatus? _status;
  bool _busy = false;
  String? _error;
  String _section = 'holdings';
  final Map<String, Object?> _data = {};
  final Map<String, String> _errors = {};
  final Set<String> _reading = {};
  int _epoch = 0;
  bool _refreshAfterReturn = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_refresh());
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      if (_busy) {
        _refreshAfterReturn = true;
      } else {
        unawaited(_refresh());
      }
    }
  }

  void _clearReads() {
    ++_epoch;
    _data.clear();
    _errors.clear();
    _reading.clear();
  }

  Future<void> _run(Future<void> Function() task) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      await task();
    } catch (_) {
      if (mounted) {
        setState(() {
          _status = null;
          _clearReads();
          _error = 'Flattrade connection could not be verified. Refresh to retry.';
        });
      }
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        if (_refreshAfterReturn) {
          _refreshAfterReturn = false;
          unawaited(_refresh());
        }
      }
    }
  }

  Future<void> _refresh() => _run(() async {
    setState(() { _status = null; _clearReads(); });
    final status = await widget.repository.status();
    if (!mounted) return;
    setState(() => _status = status);
    if (status.connected) {
      unawaited(_read('holdings'));
      if (_section != 'holdings') unawaited(_read(_section));
    }
  });

  Future<void> _connect() => _run(() async {
    final uri = await widget.repository.start();
    if (!mounted) return;
    final launched = await (widget.launchAuthentication?.call(uri) ??
        launchUrl(uri, mode: LaunchMode.externalApplication));
    if (!launched) throw StateError('Browser could not be opened');
  });

  Future<void> _disconnect() => _run(() async {
    setState(() { _status = null; _clearReads(); _section = 'holdings'; });
    await widget.repository.disconnect();
    final status = await widget.repository.status();
    if (mounted) setState(() => _status = status);
  });

  static String _title(String section) =>
      section == 'holdings' ? 'My holdings' :
      section[0].toUpperCase() + section.substring(1);

  Future<void> _read(String section) async {
    if (_status?.connected != true || _reading.contains(section)) return;
    final epoch = _epoch;
    setState(() {
      _reading.add(section);
      _errors.remove(section);
      _data.remove(section);
    });
    try {
      final data = await widget.repository.read(section);
      if (!mounted || epoch != _epoch) return;
      final valid = switch (section) {
        'holdings' => PortfolioInstrument.decode(data, broker: 'FLATTRADE') != null,
        'positions' => PortfolioInstrument.decode(data, broker: 'FLATTRADE', position: true) != null,
        'funds' => portfolioAmount(data, broker: 'FLATTRADE') != null,
        'orders' || 'trades' => data is List &&
            data.every((row) => row is Map && row['tsym'] is String && (row['tsym'] as String).trim().isNotEmpty),
        _ => false,
      };
      setState(() {
        if (valid) {
          _data[section] = data;
        } else {
          _errors[section] = 'Broker response could not be verified. No zero balance was assumed.';
        }
      });
    } catch (_) {
      if (mounted && epoch == _epoch) {
        setState(() {
          _errors[section] = 'Broker data temporarily unavailable. Refresh to retry.';
        });
      }
    } finally {
      if (mounted && epoch == _epoch) setState(() => _reading.remove(section));
    }
  }

  void _select(String section) {
    if (_status?.connected != true) return;
    setState(() => _section = section);
    if (!_data.containsKey(section)) unawaited(_read(section));
  }

  static num? _number(Object? raw) {
    final n = raw is num ? raw : raw is String ? num.tryParse(raw.trim()) : null;
    return n != null && n.toDouble().isFinite ? n : null;
  }

  static num? _cost(PortfolioInstrument row) {
    final quantity = row.quantity;
    final average = row.averagePrice;
    return quantity != null && quantity >= 0 && average != null && average >= 0
        ? quantity * average : null;
  }

  void _accountDetails() {
    final status = _status;
    showModalBottomSheet<void>(
      context: context, showDragHandle: true,
      builder: (context) => SafeArea(child: Padding(
        padding: const EdgeInsets.fromLTRB(22, 6, 22, 24),
        child: Column(mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text('Flattrade connection', style: Theme.of(context).textTheme.titleLarge),
            const SizedBox(height: 10),
            const Text('Owner-linked account · Read-only access'),
            if (status?.expiresAt != null) ...[
              const SizedBox(height: 7),
              Text('Session expires ${status!.expiresAt!.toLocal()}'),
            ],
            const SizedBox(height: 10),
            const Text('After broker expiry, sign in again on the official Flattrade website. Live orders are not enabled here.'),
            const SizedBox(height: 12),
            TextButton.icon(
              key: const ValueKey('flattrade-disconnect'),
              icon: const Icon(Icons.link_off_rounded),
              label: const Text('Disconnect Flattrade'),
              onPressed: _busy ? null : () {
                Navigator.pop(context);
                unawaited(_disconnect());
              },
            ),
          ]),
      )),
    );
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final connected = _status?.connected == true;
    final holdings = PortfolioInstrument.decode(_data['holdings'], broker: 'FLATTRADE');
    final value = portfolioHoldingValue(holdings);
    num? invested = holdings == null ? null : 0;
    for (final row in holdings ?? const <PortfolioInstrument>[]) {
      final cost = _cost(row);
      invested = invested != null && cost != null ? invested + cost : null;
    }
    final pnl = invested != null && value != null ? value - invested : null;

    return MintTickCustomerScaffold(showHeader: false, children: [
      const SizedBox(height: 8),
      MintTickBrokerHeader(
        logo: Container(width: 38, height: 38,
          decoration: BoxDecoration(color: colors.primaryContainer,
            borderRadius: BorderRadius.circular(10)),
          child: Icon(Icons.account_balance_outlined, color: colors.primary)),
        broker: 'Flattrade',
        account: null,
        connected: connected,
        refreshKey: const ValueKey('flattrade-refresh-status'),
        onRefresh: _busy ? null : _refresh,
        menu: connected ? IconButton(
          key: const ValueKey('flattrade-account-menu'),
          tooltip: 'Broker settings',
          icon: const Icon(Icons.more_vert_rounded, size: 21),
          onPressed: _busy ? null : _accountDetails,
        ) : null,
      ),
      const SizedBox(height: 9),
      if (_busy) const LinearProgressIndicator(minHeight: 2),
      if (_error != null) ...[
        const SizedBox(height: 9),
        MintTickInfoText(_error!, icon: Icons.error_outline_rounded),
      ],
      if (!connected) ...[
        const SizedBox(height: 10),
        MintTickSurface(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('Connect Flattrade', style: text.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
          const SizedBox(height: 6),
          Text(_status?.configured == false
              ? 'Broker setup required. Verify the secure server configuration.'
              : 'Authorize your account on the official Flattrade website. Return to MintTick to refresh.',
            style: text.bodySmall?.copyWith(color: colors.onSurfaceVariant)),
          const SizedBox(height: 12),
          SizedBox(width: double.infinity, child: FilledButton.icon(
            key: const ValueKey('flattrade-connect'),
            onPressed: _busy || _status?.configured != true ? null : _connect,
            icon: const Icon(Icons.open_in_new_rounded, size: 18),
            label: const Text('Connect Flattrade'),
          )),
        ])),
      ] else ...[
        const SizedBox(height: 4),
        MintTickBrokerPortfolioHero(
          broker: 'Flattrade', value: value, invested: invested, pnl: pnl,
          holdingsCount: holdings?.length,
          isLoading: _reading.contains('holdings'),
          valueKey: const ValueKey('flattrade-portfolio-value'),
        ),
        const SizedBox(height: 12),
        MintTickBrokerTabs(selected: _section, keyPrefix: 'flattrade-tab-',
          includeTrades: true, onSelected: _select),
        const SizedBox(height: 9),
        MintTickBrokerSection(
          title: _title(_section), loading: _reading.contains(_section),
          error: _errors[_section], refreshKey: const ValueKey('flattrade-retry-section'),
          onRefresh: () => unawaited(_read(_section)),
          children: _reading.contains(_section) || _errors.containsKey(_section)
              ? const [] : _sectionContent(context, holdings),
        ),
      ],
    ]);
  }

  List<Widget> _sectionContent(BuildContext context, List<PortfolioInstrument>? holdings) {
    final raw = _data[_section];
    final text = Theme.of(context).textTheme;
    final colors = Theme.of(context).colorScheme;
    if (_section == 'holdings') return [MintTickBrokerHoldingsList(rows: holdings)];
    if (_section == 'funds' && raw is Map) {
      return [
        _metric(context, 'Broker cash', portfolioAmount(raw, broker: 'FLATTRADE')),
        _metric(context, 'Margin used', _number(raw['marginused'])),
        _metric(context, 'Collateral', _number(raw['brkcollamt'])),
        const SizedBox(height: 6),
        Text('Broker cash is not buying power. Missing amounts are shown as —.',
          style: text.labelSmall?.copyWith(color: colors.onSurfaceVariant)),
      ];
    }
    if (_section == 'positions') {
      final rows = PortfolioInstrument.decode(raw, broker: 'FLATTRADE', position: true);
      if (rows == null) return [const Text('Positions unavailable. Refresh to retry.')];
      if (rows.isEmpty) return [const Text('No positions reported by Flattrade.')];
      return [
        for (final row in rows.take(50)) ...[
          ListTile(contentPadding: EdgeInsets.zero, dense: true,
            title: Text(row.symbol),
            subtitle: Text('Net qty ${row.quantity ?? '—'} · Avg ${portfolioRupees(row.averagePrice)}'),
            trailing: Text(portfolioRupees(row.lastPrice))),
          const Divider(height: 1),
        ],
        if (rows.length > 50) const Text('Showing first 50 positions'),
      ];
    }
    if (raw is List) {
      if (raw.isEmpty) return [Text('No $_section reported by Flattrade.')];
      return [
        for (final row in raw.take(50))
          if (row is Map) ...[
            ListTile(contentPadding: EdgeInsets.zero, dense: true,
              title: Text('${row['tsym'] ?? 'Broker record'}', maxLines: 1, overflow: TextOverflow.ellipsis),
              subtitle: Text('${row['trantype'] ?? '—'} · Qty ${row[_section == 'trades' ? 'flqty' : 'qty'] ?? '—'}'),
              trailing: Text(_section == 'orders' ? '${row['status'] ?? '—'}' :
                portfolioRupees(_number(row['flprc'])))),
            const Divider(height: 1),
          ],
        if (raw.length > 50) const Text('Showing first 50 records'),
      ];
    }
    return [const Text('No verified broker data loaded. Refresh to retry.')];
  }

  Widget _metric(BuildContext context, String label, num? amount) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 6),
    child: Row(children: [
      Expanded(child: Text(label)),
      Text(portfolioRupees(amount), style: Theme.of(context).textTheme.titleSmall),
    ]),
  );
}
