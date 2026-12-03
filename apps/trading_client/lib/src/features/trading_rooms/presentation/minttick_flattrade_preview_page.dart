import 'package:flutter/material.dart';

import '../data/flattrade_preview_data.dart';
import 'minttick_customer_widgets.dart';

/// Local, read-only design preview. No authentication, live data or order API.
class MintTickFlattradePreviewPage extends StatefulWidget {
  const MintTickFlattradePreviewPage({required this.onBack, super.key});
  final VoidCallback onBack;

  @override
  State<MintTickFlattradePreviewPage> createState() =>
      _MintTickFlattradePreviewPageState();
}

class _MintTickFlattradePreviewPageState
    extends State<MintTickFlattradePreviewPage> {
  static const _data = FlattradePreviewData();
  String _section = 'Holdings';

  String _money(int amount) => formatPaperRupees(amount);
  String _signed(int amount) => amount > 0 ? '+${_money(amount)}' : _money(amount);

  Color _pnlColor(BuildContext context, int amount) =>
      amount < 0 ? Theme.of(context).colorScheme.error
          : Theme.of(context).colorScheme.primary;

  Widget _metric(BuildContext context, String label, String value, {Color? color}) {
    final theme = Theme.of(context);
    return Expanded(child: Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(label, style: theme.textTheme.labelSmall?.copyWith(
          color: theme.colorScheme.onSurfaceVariant)),
        const SizedBox(height: 3),
        FittedBox(
          fit: BoxFit.scaleDown,
          alignment: Alignment.centerLeft,
          child: Text(value, style: theme.textTheme.titleMedium?.copyWith(
            color: color, fontWeight: FontWeight.w800)),
        ),
      ],
    ));
  }

  Widget _line(BuildContext context, String title, String detail, String amount,
      {String? extra, Color? color}) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 8),
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text(title, style: theme.textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w800)),
          const SizedBox(height: 3),
          Text(detail, style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
        ])),
        const SizedBox(width: 8),
        Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.end, children: [
          Text(amount, textAlign: TextAlign.end, style: theme.textTheme.bodyMedium?.copyWith(
            fontWeight: FontWeight.w800, color: color)),
          if (extra != null) Text(extra, textAlign: TextAlign.end, style: theme.textTheme.labelSmall?.copyWith(
            color: theme.colorScheme.onSurfaceVariant)),
        ])),
      ]),
    );
  }

  List<Widget> _rows(BuildContext context) {
    switch (_section) {
      case 'Funds':
        return [
          _line(context, 'Opening funds', 'Illustrative cash', _money(_data.openingFunds)),
          const Divider(height: 1),
          _line(context, 'Used margin', 'Illustrative blocked amount', _money(_data.usedMargin)),
          const Divider(height: 1),
          _line(context, 'Available funds', 'Opening funds less used margin', _money(_data.availableFunds)),
        ];
      case 'Positions':
        return [
          for (final position in _data.positions) ...[
            _line(context, position.symbol,
              '${position.quantity < 0 ? 'SHORT' : 'LONG'} · Qty ${position.quantity.abs()} · INTRADAY',
              _signed(position.pnl), color: _pnlColor(context, position.pnl),
              extra: 'Entry ${_money(position.entry)} · Last ${_money(position.last)}'),
            const Divider(height: 1),
          ],
          _line(context, 'Net position P&L', 'Sample unrealized P&L', _signed(_data.positionPnl),
            color: _pnlColor(context, _data.positionPnl)),
        ];
      case 'Orders':
        return [
          for (final order in _data.orders) ...[
            _line(context, order.symbol, '${order.side} · Qty ${order.quantity} · LIMIT',
              order.status, extra: _money(order.limit)),
            const Divider(height: 1),
          ],
          const Text('Illustrative order history. No orders were submitted.'),
        ];
      default:
        return [
          for (final holding in _data.holdings) ...[
            _line(context, holding.symbol,
              'Qty ${holding.quantity} · Avg ${_money(holding.average)} · Last ${_money(holding.last)}',
              _money(holding.value), extra: 'P&L ${_signed(holding.pnl)}'),
            const Divider(height: 1),
          ],
        ];
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    return MintTickCustomerScaffold(showHeader: false, children: [
      Row(children: [
        IconButton(onPressed: widget.onBack, tooltip: 'Back to brokers',
          icon: const Icon(Icons.arrow_back_rounded)),
        const MintTickIconTile(Icons.account_balance_outlined),
        const SizedBox(width: 9),
        Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('FLATTRADE', style: theme.textTheme.titleLarge?.copyWith(fontWeight: FontWeight.w800)),
          Text('Pi API V2 · ${_data.account}', style: theme.textTheme.labelSmall?.copyWith(
            color: scheme.onSurfaceVariant)),
        ])),
      ]),
      const SizedBox(height: 8),
      const MintTickSurface(
        padding: EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          MintTickStatusLabel('MOCK DATA', warning: true),
          SizedBox(height: 6),
          Text('Not connected to FLATTRADE. All values are fictional. No real trading or portfolio aggregation.'),
        ]),
      ),
      const SizedBox(height: 10),
      MintTickSurface(
        accent: true, padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('Sample holdings value', style: theme.textTheme.labelMedium),
          Text(_money(_data.holdingValue), key: const ValueKey('flattrade-preview-value'),
            style: theme.textTheme.headlineMedium?.copyWith(fontWeight: FontWeight.w900)),
          const SizedBox(height: 8),
          Row(children: [
            _metric(context, 'Invested', _money(_data.invested)),
            const SizedBox(width: 8),
            _metric(context, 'Total P&L', _signed(_data.holdingPnl),
              color: _pnlColor(context, _data.holdingPnl)),
          ]),
          const Divider(height: 20),
          Row(children: [
            _metric(context, 'Available funds', _money(_data.availableFunds)),
            const SizedBox(width: 8),
            _metric(context, 'Used margin', _money(_data.usedMargin)),
          ]),
        ]),
      ),
      const SizedBox(height: 10),
      Wrap(spacing: 6, runSpacing: 5, children: [
        for (final section in const ['Holdings', 'Positions', 'Funds', 'Orders'])
          ChoiceChip(
            key: ValueKey('flattrade-preview-$section'),
            label: Text(section), selected: _section == section,
            visualDensity: VisualDensity.compact,
            materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
            onSelected: (_) => setState(() => _section = section),
          ),
      ]),
      const SizedBox(height: 10),
      MintTickSurface(
        padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('Sample ${_section.toLowerCase()}', style: theme.textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
          const SizedBox(height: 4),
          ..._rows(context),
        ]),
      ),
      const SizedBox(height: 10),
      OutlinedButton.icon(
        onPressed: null,
        icon: const Icon(Icons.lock_outline_rounded),
        label: const Text('Connect FLATTRADE · Not available yet'),
      ),
      const SizedBox(height: 6),
      const Text('Real login will be enabled after secure API configuration and verification.'),
    ]);
  }
}
