
import 'dart:math';
import 'package:flutter/material.dart';
import '../../../data/instrument_repository.dart';
import '../data/customer_execution_repository.dart';
import '../data/customer_market_repository.dart';
import '../data/customer_paper_trading_repository.dart';
import '../data/customer_room_repository.dart';
import 'minttick_room_stock_picker.dart';

/// The Buy/Sell bottom sheet matches the interactive MintTick HTML blueprint.
/// PAPER submits virtual fills. LIVE submits only after server readiness, fresh preflight and owner confirmation.
class MintTickRoomOrderSheet extends StatefulWidget {
  const MintTickRoomOrderSheet({
    required this.roomId,
    required this.mode,
    required this.side,
    required this.market,
    required this.onChanged,
    this.onInstrumentSelected,
    this.initialInstrument,
    this.wallet,
    this.paper,
    this.execution,
    this.liveEquityCapability,
    super.key,
  });
  final String roomId, mode, side;
  final InstrumentRecord? initialInstrument;
  final HttpCustomerMarketRepository market;
  final CustomerPaperWallet? wallet;
  final HttpCustomerPaperTradingRepository? paper;
  final HttpCustomerExecutionRepository? execution;
  final LiveEquityCapability? liveEquityCapability;
  final Future<void> Function() onChanged;
  final ValueChanged<InstrumentRecord>? onInstrumentSelected;

  @override
  State<MintTickRoomOrderSheet> createState() => _MintTickRoomOrderSheetState();
}

class _MintTickRoomOrderSheetState extends State<MintTickRoomOrderSheet> {
  late String _side;
  late InstrumentRecord? _stock;
  final _qty = TextEditingController(text: '1');
  final _limit = TextEditingController();
  CustomerLiveQuote? _quote;
  bool _busy = false, _unknown = false, _awaitingConfirmation = false;
  late bool _paperEnabled;
  String? _error;
  String? _pendingKey;
  Map<String, dynamic>? _preview;
  String? _quoteStatus;
  CustomerCandle? _storedBar;
  List<LiveEquityOrder> _liveOrders = const [];
  bool _historyVerified = false, _historyLoading = false, _reconciling = false;
  String? _historyMessage;
  List<LiveEquityOrder> get _unresolved => _liveOrders.where((o) => o.requiresReconciliation).toList();
  bool get _historyBlocked => widget.mode == 'LIVE' && widget.liveEquityCapability?.executionEnabled == true &&
      (!_historyVerified || _historyLoading || _reconciling || _unresolved.isNotEmpty);

  @override
  void initState() {
    super.initState();
    _side = widget.side;
    _stock = widget.initialInstrument;
    _paperEnabled = widget.wallet?.halted == false;
    if (widget.mode == 'LIVE') _loadLiveHistory();
    if (_stock != null) {
      _verifyQuote();
    }
  }

  @override
  void dispose() {
    _qty.dispose();
    _limit.dispose();
    super.dispose();
  }

  Future<void> _loadLiveHistory() async {
    final execution = widget.execution;
    if (!mounted || execution == null || widget.mode != 'LIVE' || _historyLoading) return;
    setState(() { _historyLoading = true; _historyVerified = false; });
    try {
      final rows = await execution.liveOrders(widget.roomId);
      if (rows.any((order) => order.roomId != widget.roomId)) {
        throw const FormatException('Unexpected room history');
      }
      if (mounted) setState(() { _liveOrders = rows; _historyVerified = true; });
    } catch (_) {
      if (mounted) setState(() => _historyVerified = false);
    } finally {
      if (mounted) setState(() => _historyLoading = false);
    }
  }

  Future<void> _reconcileOrder(LiveEquityOrder order) async {
    final execution = widget.execution;
    if (_busy || _reconciling || execution == null || !_historyVerified) return;
    setState(() { _reconciling = true; _historyMessage = null; });
    try {
      final result = await execution.reconcileLiveOrder(roomId: widget.roomId, orderId: order.id);
      if (result.id != order.id || result.roomId != widget.roomId ||
          result.instrumentId != order.instrumentId || result.broker != order.broker) {
        throw const FormatException('Unexpected reconciliation receipt');
      }
      await _loadLiveHistory();
      if (!mounted) return;
      setState(() {
        _historyMessage = result.requiresReconciliation
          ? 'Order remains open or unresolved. Review broker history.'
          : 'Broker reconciliation: ${result.state} · ${result.filledQuantity}/${result.quantity} filled.';
        // An unrelated terminal order must never clear this ticket's uncertain submission.
        // Keep its local UNKNOWN lock; reopen only after reviewing the server history.
      });
      await widget.onChanged();
    } catch (_) {
      if (mounted) setState(() => _historyMessage = 'Reconciliation could not be verified. Orders stay blocked.');
    } finally {
      if (mounted) setState(() => _reconciling = false);
    }
  }

  String _key() {
    final random = Random.secure();
    final bytes = List.generate(16, (_) => random.nextInt(256));
    return '${widget.mode.toLowerCase()}_${bytes.map((n) => n.toRadixString(16).padLeft(2, '0')).join()}';
  }

  void _invalidate() {
    _pendingKey = null;
    _error = null;
    _preview = null;
  }

  Future<void> _chooseStock() async {
    if (_busy || _unknown || _reconciling) return;
    final chosen = await showModalBottomSheet<InstrumentRecord>(
      context: context,
      useSafeArea: true,
      isScrollControlled: true,
      backgroundColor: Theme.of(context).colorScheme.surfaceContainerHigh,
      shape: const RoundedRectangleBorder(
        borderRadius: BorderRadius.vertical(top: Radius.circular(16))),
      builder: (_) => MintTickRoomStockPicker(
        market: widget.market,
        initialQuery: _stock?.tradingSymbol ?? '',
      ),
    );
    if (chosen == null || !mounted) return;
    setState(() {
      _stock = chosen;
      _quote = null;
      _quoteStatus = null;
      _storedBar = null;
      _limit.clear();
      _invalidate();
    });
    widget.onInstrumentSelected?.call(chosen);
    await _verifyQuote();
  }

  Future<void> _verifyQuote() async {
    final stock = _stock;
    if (stock == null || _busy) return;
    setState(() { _busy = true; _quote = null; _quoteStatus = null; _storedBar = null; _error = null; _preview = null; });
    try {
      final value = await widget.market.liveQuote(stock.id);
      if (!mounted || _stock?.id != stock.id) return;
      if (value.instrumentId != stock.id || value.exchange != stock.exchange ||
          value.tradingSymbol != stock.tradingSymbol) {
        throw const FormatException('Quote identity mismatch');
      }
      if (!const {'LIVE', 'LAST_CLOSE'}.contains(value.status) ||
          value.ltp == null || value.exchangeAt == null ||
          !value.ltp!.isFinite || value.ltp! <= 0) {
        setState(() => _quoteStatus = value.status);
        await _loadStoredBar(stock);
        return;
      }
      setState(() {
        _quote = value;
        _quoteStatus = value.status;
        // Auto-populate a limit from verified LIVE quotes only, never
        // an off-hours last-recorded price.
        if (value.status == 'LIVE' && _limit.text.trim().isEmpty) {
          _limit.text = value.ltp!.toStringAsFixed(2);
        }
      });
    } catch (_) {
      if (mounted && _stock?.id == stock.id) {
        setState(() => _quoteStatus = 'UNAVAILABLE');
        await _loadStoredBar(stock);
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _loadStoredBar(InstrumentRecord stock) async {
    // Historical data is for display only: never populate _quote, the limit
    // field, or the live-order eligibility from a candle close.
    final now = DateTime.now().toUtc().add(const Duration(hours: 5, minutes: 30));
    String date(DateTime value) => value.toIso8601String().substring(0, 10);
    try {
      final page = await widget.market.candles(
        instrumentId: stock.id, interval: 'FIVE_MINUTE',
        fromDate: date(now.subtract(const Duration(days: 7))), toDate: date(now));
      if (!mounted || _stock?.id != stock.id ||
          page.instrumentId != stock.id || page.interval != 'FIVE_MINUTE') {
        return;
      }
      final bars = [...page.items]..sort((a, b) => a.candleTime.compareTo(b.candleTime));
      if (bars.isNotEmpty) setState(() => _storedBar = bars.last);
    } catch (_) {
      // An empty or unauthorized archive must never produce a price.
    }
  }

  Future<void> _resume() async {
    if (widget.mode != 'PAPER' || widget.paper == null || _busy) return;
    final proceed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Enable manual Paper orders?'),
        content: const Text(
          'This enables virtual orders in this room only. '
          'The exchange tick must be fresh and each order requires confirmation. '
          'It does not enable MintTick Mind automation or real-money orders.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false),
            child: const Text('Cancel')),
          FilledButton(onPressed: () => Navigator.pop(context, true),
            child: const Text('Enable Paper orders')),
        ],
      ),
    );
    if (proceed != true || !mounted) return;
    setState(() { _busy = true; _error = null; });
    try {
      final updated = await widget.paper!.resume(widget.roomId);
      if (!mounted) return;
      setState(() => _paperEnabled = !updated.halted);
      await widget.onChanged();
    } catch (_) {
      if (mounted) { setState(() =>
          _error = 'Paper order state could not be verified.'); }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  bool _valid() {
    final quantity = int.tryParse(_qty.text.trim());
    final priceText = _limit.text.trim();
    final allowed = widget.mode == 'PAPER'
      ? RegExp(r'^\d{1,7}(\.\d{1,4})?$')
      : RegExp(r'^\d{1,8}(\.\d{1,2})?$');
    final price = num.tryParse(priceText);
    return _stock != null && quantity != null &&
      quantity >= 1 && quantity <= 10000 &&
      allowed.hasMatch(priceText) && price != null &&
      price.isFinite && price > 0 &&
      price <= (widget.mode == 'PAPER' ? 1000000 : 10000000);
  }

  Future<bool> _confirm(String message, String action) async {
    // Keep duplicate submission disabled while allowing the confirmation
    // sheet to settle; an infinite spinner behind a dialog would prevent
    // deterministic widget validation and wastes rendering resources.
    setState(() => _awaitingConfirmation = true);
    try {
      final result = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('Confirm order review'),
          content: Text(message),
          actions: [
            TextButton(onPressed: () => Navigator.pop(context, false),
              child: const Text('Cancel')),
            FilledButton(
              key: const ValueKey('room-order-final-confirm'),
              onPressed: () => Navigator.pop(context, true),
              child: Text(action)),
          ],
        ),
      );
      return result == true && mounted;
    } finally {
      if (mounted) setState(() => _awaitingConfirmation = false);
    }
  }

  String _quoteMessage() {
    switch (_quoteStatus) {
      case 'MARKET_CLOSED':
      case 'LAST_CLOSE':
        return 'Market closed or last recorded price only. A fresh quote is required to trade.';
      case 'CONNECTING':
      case 'RECONNECTING':
        return 'Market feed reconnecting. Refresh before trading.';
      case 'BROKER_CONNECTION_REQUIRED':
        return 'Broker market-data connection required.';
      case 'STALE':
        return 'Market quote is stale. Refresh before trading.';
      default:
        return 'Verified live quote unavailable. Refresh before trading.';
    }
  }

  String _blockerLabel(String code) {
    switch (code) {
      case 'EXECUTION_DISABLED':
      case 'LIVE_INTRADAY_EQUITY_ORDER_ROUTE_NOT_IMPLEMENTED':
        return 'LIVE dispatch is disabled on the server';
      case 'CASH_MARKET_SESSION_CLOSED':
        return 'Exchange session is closed';
      case 'BROKER_NOT_CONNECTED':
        return 'Reconnect the selected broker';
      case 'REGISTERED_STATIC_IP_NOT_VERIFIED':
        return 'Broker registered IP is not verified';
      case 'INSUFFICIENT_BROKER_AVAILABLE_FUNDS':
        return 'Insufficient broker funds for this order';
      case 'BROKER_AVAILABLE_FUNDS_NOT_VERIFIED':
        return 'Available broker funds could not be verified';
      case 'ROOM_BROKER_ASSIGNMENT_NOT_CONFIGURED':
        return 'Choose a broker for this LIVE room';
      case 'AUTHORITATIVE_QUOTE_NOT_VERIFIED':
        return 'A fresh broker quote is required';
      default:
        return code.replaceAll('_', ' ');
    }
  }

  Future<Map<String, dynamic>> _readPreview() async {
    final execution = widget.execution;
    final stock = _stock;
    if (execution == null || stock == null || !_valid()) {
      throw StateError('Preflight unavailable');
    }
    final value = await execution.preflight(
      roomId: widget.roomId, instrumentId: stock.id, side: _side,
      quantity: int.parse(_qty.text.trim()),
      limitPrice: num.parse(_limit.text.trim()),
    );
    if (value is! Map<String, dynamic> ||
        value['roomId'] != widget.roomId || value['mode'] != 'LIVE' ||
        value['instrumentId'] != stock.id || value['executable'] is! bool ||
        value['blockers'] is! List ||
        (value['blockers'] as List).any((item) => item is! String)) {
      throw const FormatException('Unverified LIVE preflight');
    }
    return value;
  }

  Future<void> _checkPreview() async {
    if (_busy || !_valid() || widget.mode != 'LIVE') return;
    setState(() { _busy = true; _error = null; _preview = null; });
    try {
      final value = await _readPreview();
      if (!mounted) return;
      setState(() => _preview = value);
    } catch (_) {
      if (mounted) setState(() => _error = 'Server preflight unavailable. No order was sent.');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String _money(Object? value) => value is num && value.isFinite
      ? '₹${value.toStringAsFixed(2)}' : 'Not verified';

  Future<void> _place() async {
    if (_busy || _unknown || _historyBlocked || !_valid() || _quote?.status != 'LIVE') {
      setState(() => _error = 'Select a verified stock, quantity and limit price.');
      return;
    }
    final stock = _stock!;
    final quantity = int.parse(_qty.text.trim());
    final limitPrice = _limit.text.trim();
    final price = num.parse(limitPrice);
    setState(() { _busy = true; _error = null; });
    var requestSent = false;
    String? liveOrderState;
    try {
      if (widget.mode == 'PAPER') {
        if (!_paperEnabled || widget.paper == null || widget.wallet == null) {
          throw StateError('Manual Paper orders not enabled');
        }
        // Refresh immediately before confirmation. Backend independently
        // verifies exchange time, price bounds, cash and exposure on submit.
        final quote = await widget.market.liveQuote(stock.id);
        final exchangeAt = quote.exchangeAt;
        final now = DateTime.now();
        if (quote.status != 'LIVE' || quote.ltp == null ||
            quote.instrumentId != stock.id || exchangeAt == null ||
            exchangeAt.isAfter(now.add(const Duration(seconds: 2))) ||
            now.difference(exchangeAt).inSeconds > 15) {
          throw StateError('Fresh broker quote unavailable');
        }
        if (!mounted) return;
        final approved = await _confirm(
          '$_side $quantity ${stock.tradingSymbol} at ₹$limitPrice.\n'
          'Verified broker tick ₹${quote.ltp}.\n\n'
          'Virtual cash only. The backend validates price, market hours, '
          'fees and position limits. No real broker order will be sent.',
          'Confirm Paper order',
        );
        if (!approved) return;
        final key = _pendingKey ??= _key();
        requestSent = true;
        final receipt = await widget.paper!.submit(
          roomId: widget.roomId,
          idempotencyKey: key,
          instrumentId: stock.id,
          side: _side,
          quantity: quantity,
          limitPrice: limitPrice,
        );
        if (receipt.roomId != widget.roomId ||
            receipt.instrumentId != stock.id || receipt.side != _side) {
          throw const FormatException('Unexpected Paper order receipt');
        }
      } else {
        final capability = widget.liveEquityCapability;
        final liveBlockers = capability?.blockers ?? const <String>['READINESS_UNVERIFIED'];
        if (capability?.executionEnabled != true) {
          setState(() => _error = liveBlockers.isEmpty
            ? 'LIVE dispatch is disabled or readiness could not be verified.'
            : 'LIVE dispatch blocked: ${liveBlockers.map(_blockerLabel).join(' · ')}');
          return;
        }
        final execution = widget.execution;
        if (execution == null) {
          throw StateError('LIVE execution service unavailable');
        }
        final preview = await _readPreview();
        if (!mounted) return;
        final blockers = (preview['blockers'] as List).cast<String>();
        setState(() => _preview = preview);
        if (preview['executable'] != true || blockers.isNotEmpty) {
          setState(() => _error = blockers.isEmpty
            ? 'Server preflight did not authorize execution.'
            : 'Server preflight blocked: ${blockers.map(_blockerLabel).join(' · ')}');
          return;
        }
        final approved = await _confirm(
          'Broker: ${capability?.selectedBroker ?? 'unverified'}\n'
          '$_side $quantity ${stock.tradingSymbol} at ₹$limitPrice · INTRADAY LIMIT DAY.\n\n'
          'This sends one real-money order to your selected broker if the server rechecks pass. '
          'No stop-loss or target order is attached. Review the order state in LIVE Orders; '
          'do not resubmit if the result is unknown.',
          'Submit LIVE order',
        );
        if (!approved) return;
        final key = _pendingKey ??= _key();
        requestSent = true;
        final order = await execution.submitLiveOrder(
          roomId: widget.roomId, idempotencyKey: key,
          instrumentId: stock.id, side: _side,
          quantity: quantity, limitPrice: price,
        );
        if (order.roomId != widget.roomId || order.instrumentId != stock.id ||
            order.side != _side || order.quantity != quantity) {
          throw const FormatException('Unexpected LIVE order receipt');
        }
        liveOrderState = order.state;
      }
      if (!mounted) return;
      _pendingKey = null;
      await widget.onChanged();
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text(widget.mode == 'PAPER'
          ? 'Virtual Paper fill confirmed. No brokerage order placed.'
          : 'LIVE order recorded: ${liveOrderState ?? 'state unavailable'}.'),
      ));
      Navigator.of(context).pop();
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _unknown = requestSent;
        _error = requestSent
          ? 'Order outcome UNKNOWN. Reconcile room order history '
            'before placing another order. Automatic resubmission is disabled.'
          : 'Order could not be verified. Check stock, quote, price and '
            'trading availability before retrying.';
      });
      if (requestSent && widget.mode == 'LIVE') await _loadLiveHistory();
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final type = Theme.of(context).textTheme;
    final isPaper = widget.mode == 'PAPER';
    final liveReady = widget.liveEquityCapability?.executionEnabled == true;
    final liveBlockers = widget.liveEquityCapability?.blockers ?? const <String>[];
    final quantity = int.tryParse(_qty.text.trim());
    final price = num.tryParse(_limit.text.trim());
    final notional = quantity != null && quantity > 0 && price != null &&
        price.isFinite && price > 0 ? quantity * price : null;
    final previewBlockers = (_preview?['blockers'] as List?)?.cast<String>() ?? const <String>[];
    return SafeArea(
      top: false,
      child: Padding(
        padding: EdgeInsets.fromLTRB(20, 18, 20,
          MediaQuery.viewInsetsOf(context).bottom + 20),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 480),
          child: SingleChildScrollView(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min, children: [
              Text(isPaper ? 'Paper order ticket' : 'Live intraday order ticket',
                style: type.titleLarge?.copyWith(fontWeight: FontWeight.w800)),
              const SizedBox(height: 13),
              Row(children: [
                Expanded(child: _SideButton(
                  side: 'BUY', selected: _side == 'BUY',
                  onPressed: () { if (!_busy && !_unknown) setState(() { _side = 'BUY'; _invalidate(); }); })),
                const SizedBox(width: 6),
                Expanded(child: _SideButton(
                  side: 'SELL', selected: _side == 'SELL',
                  onPressed: () { if (!_busy && !_unknown) setState(() { _side = 'SELL'; _invalidate(); }); })),
              ]),
              Row(children: [
                Expanded(child: _TicketField(
                  label: 'Instrument',
                  child: InkWell(
                    key: const ValueKey('room-ticket-stock'),
                    onTap: _busy ? null : _chooseStock,
                    borderRadius: BorderRadius.circular(11),
                    child: Container(
                      height: 48,
                      padding: const EdgeInsets.symmetric(horizontal: 10),
                      decoration: BoxDecoration(
                        color: colors.surfaceContainerLow,
                        border: Border.all(color: colors.outlineVariant),
                        borderRadius: BorderRadius.circular(11)),
                      child: Row(children: [
                        Expanded(child: Text(
                          _stock?.tradingSymbol ?? 'Search & select stock',
                          maxLines: 1, overflow: TextOverflow.ellipsis,
                          style: type.bodySmall?.copyWith(
                            color: _stock == null ? colors.onSurfaceVariant
                                : colors.onSurface,
                            fontWeight: FontWeight.w700))),
                        Icon(Icons.search_rounded, size: 19, color: colors.primary),
                      ]),
                    ),
                  ),
                )),
                const SizedBox(width: 8),
                Expanded(child: _TicketField(
                  label: 'Product',
                  child: isPaper
                    // Manual Paper fills are cash-equity positions; the
                    // backend does not accept productType or manage an
                    // intraday lifecycle for this order endpoint.
                    ? const SizedBox(
                        height: 48,
                        child: Align(
                          alignment: Alignment.centerLeft,
                          child: Text('Cash equity'),
                        ),
                      )
                    : const SizedBox(
                        height: 48,
                        child: Align(
                          alignment: Alignment.centerLeft,
                          child: Text('Intraday · Day limit'),
                        ),
                      ),
                )),
              ]),
              if (_stock != null)
                Padding(padding: const EdgeInsets.only(top: 5),
                  child: Text('${_stock!.exchange} · ${_stock!.tradingSymbol}',
                    key: const ValueKey('room-ticket-exchange'),
                    style: type.labelSmall?.copyWith(color: colors.onSurfaceVariant))),
              if (!isPaper)
                _TicketValue('Broker', widget.liveEquityCapability?.selectedBroker == 'ANGEL_ONE'
                  ? 'Angel One' : widget.liveEquityCapability?.selectedBroker == 'UPSTOX'
                    ? 'Upstox' : 'Not selected'),
              Row(children: [
                Expanded(child: _TicketField(
                  label: 'Quantity',
                  child: TextField(
                    key: const ValueKey('room-ticket-quantity'),
                    controller: _qty, enabled: !_busy && !_unknown, keyboardType: TextInputType.number,
                    onChanged: (_) => setState(_invalidate)),
                )),
                const SizedBox(width: 8),
                Expanded(child: _TicketField(
                  label: 'Limit ₹',
                  child: TextField(
                    key: const ValueKey('room-ticket-limit'),
                    controller: _limit, enabled: !_busy && !_unknown,
                    keyboardType: const TextInputType.numberWithOptions(decimal: true),
                    onChanged: (_) => setState(_invalidate)),
                )),
              ]),
              _TicketValue('Price source', _quote == null
                ? (_quoteStatus ?? (_busy ? 'Checking' : 'Unavailable')).replaceAll('_', ' ')
                : _quote!.status == 'LIVE'
                  ? 'LIVE · ₹${_quote!.ltp}'
                  : 'LAST RECORDED · ₹${_quote!.ltp}'),
              if (_quote == null && _storedBar != null) ...[
                _TicketValue('Last stored 5m close', _money(_storedBar!.close)),
                _TicketValue('Stored bar time (IST)',
                  _storedBar!.candleTime.toUtc().add(const Duration(hours: 5, minutes: 30))
                    .toIso8601String().substring(0, 16).replaceFirst('T', ' ')),
              ],
              if (_quote?.exchangeAt != null)
                _TicketValue('Quote time (IST)',
                  _quote!.exchangeAt!.toUtc().add(const Duration(hours: 5, minutes: 30))
                    .toIso8601String().substring(0, 16).replaceFirst('T', ' ')),
              if (_quote?.status != 'LIVE')
                Text(_quoteMessage(), style: type.bodySmall?.copyWith(color: colors.onSurfaceVariant)),
              if (_stock != null)
                Align(alignment: Alignment.centerRight, child: TextButton.icon(
                  key: const ValueKey('room-ticket-refresh-quote'),
                  onPressed: _busy || _unknown ? null : _verifyQuote,
                  icon: const Icon(Icons.refresh, size: 17), label: const Text('Refresh quote'))),
              _TicketValue('Order value (before charges)', _money(notional)),
              if (isPaper)
                _TicketValue('Available virtual cash',
                  _money(widget.wallet == null ? null : widget.wallet!.availableCashPaise / 100))
              else ...[
                _TicketValue('Available broker funds',
                  _preview?['brokerCashVerified'] == true
                    ? _money(_preview?['availableBrokerFunds']) : 'Not verified'),
                _TicketValue('Margin / charges', 'Not quoted'),
                if (_preview != null) ...[
                  _TicketValue('Room budget', _money(_preview?['roomBudget'])),
                  for (final blocker in previewBlockers)
                    Text(_blockerLabel(blocker), key: ValueKey('preflight-$blocker'),
                      style: type.bodySmall?.copyWith(color: colors.error)),
                ],
                OutlinedButton(
                  key: const ValueKey('room-ticket-check-preflight'),
                  onPressed: _busy || _unknown || !_valid() || widget.execution == null
                    ? null : _checkPreview,
                  child: const Text('Check funds & readiness')),
              ],
              const SizedBox(height: 9),
              Container(
                decoration: BoxDecoration(
                  color: colors.surfaceContainerLow,
                  border: Border(left: BorderSide(color: colors.primary, width: 2))),
                padding: const EdgeInsets.all(10),
                child: Text(isPaper
                  ? 'Virtual orders only. The server independently checks a fresh '
                    'broker tick, exchange hours and available cash.'
                  : liveReady
                    ? 'Server preflight and one owner confirmation are required. '
                      'Stop/target exits are not attached.'
                    : liveBlockers.isEmpty
                      ? 'LIVE dispatch is disabled or readiness could not be verified.'
                      : 'LIVE dispatch blocked: ${liveBlockers.map(_blockerLabel).join(' · ')}',
                  style: type.bodySmall?.copyWith(color: colors.onSurfaceVariant)),
              ),
              if (isPaper && !_paperEnabled) ...[
                const SizedBox(height: 9),
                OutlinedButton(
                  key: const ValueKey('room-enable-paper-manual'),
                  onPressed: _busy ? null : _resume,
                  child: const Text('Enable manual Paper orders')),
              ],
              if (!isPaper && !_historyVerified && liveReady)
                Padding(padding: const EdgeInsets.only(top: 8), child: Row(children: [
                  const Expanded(child: Text('LIVE order history not verified. New orders blocked.',
                    key: ValueKey('room-live-history-unverified'))),
                  TextButton(onPressed: _busy || _historyLoading || _reconciling ? null : _loadLiveHistory,
                    child: const Text('Refresh history')),
                ])),
              if (!isPaper && _unresolved.isNotEmpty)
                Container(key: const ValueKey('room-live-unresolved'),
                  margin: const EdgeInsets.only(top: 8),
                  padding: const EdgeInsets.all(8),
                  decoration: BoxDecoration(border: Border.all(color: colors.error),
                    borderRadius: BorderRadius.circular(8)),
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    const Text('Open or unresolved LIVE orders · reconcile first'),
                    for (final order in _unresolved)
                      Row(children: [
                        Expanded(child: Text('${order.tradingSymbol} · ${order.state} · ${order.filledQuantity}/${order.quantity}')),
                        TextButton(key: ValueKey('room-live-reconcile-${order.id}'),
                          onPressed: _busy || _reconciling || !_historyVerified
                            ? null : () => _reconcileOrder(order),
                          child: const Text('Reconcile')),
                      ]),
                  ])),
              if (_historyMessage != null)
                Text(_historyMessage!, key: const ValueKey('room-live-reconcile-message'),
                  style: type.bodySmall),
              if (_busy && !_awaitingConfirmation)
                const LinearProgressIndicator(minHeight: 2),
              if (_error != null) Padding(padding: const EdgeInsets.only(top: 7),
                child: Text(_error!, key: const ValueKey('room-order-error'),
                  style: type.bodySmall?.copyWith(color: colors.error))),
              const SizedBox(height: 13),
              Row(children: [
                Expanded(child: OutlinedButton(
                  onPressed: () => Navigator.of(context).pop(),
                  child: const Text('Cancel'))),
                const SizedBox(width: 9),
                Expanded(child: FilledButton(
                  key: const ValueKey('room-ticket-review'),
                  onPressed: _busy || _unknown || _historyBlocked || !_valid() ||
                    _quote?.status != 'LIVE' || (isPaper && !_paperEnabled) ? null : _place,
                  child: Text(isPaper ? 'Review Paper order' : 'Review LIVE order'))),
              ]),
            ]),
          ),
        ),
      ),
    );
  }
}

class _TicketField extends StatelessWidget {
  const _TicketField({required this.label, required this.child});
  final String label;
  final Widget child;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.only(top: 9),
    child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Text(label.toUpperCase(), style: Theme.of(context).textTheme.labelSmall
        ?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant)),
      const SizedBox(height: 4),
      child,
    ]),
  );
}

class _SideButton extends StatelessWidget {
  const _SideButton({required this.side, required this.selected,
    required this.onPressed});
  final String side;
  final bool selected;
  final VoidCallback onPressed;
  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return OutlinedButton(
      onPressed: onPressed,
      style: OutlinedButton.styleFrom(
        backgroundColor: selected ? colors.primaryContainer
          : colors.surfaceContainerLow,
        foregroundColor: selected ? colors.primary : colors.onSurfaceVariant,
        side: BorderSide(color: selected ? colors.primary : colors.outlineVariant),
        minimumSize: const Size(0, 36),
        padding: const EdgeInsets.all(6),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(6)),
      ),
      child: Text(side, style: const TextStyle(fontWeight: FontWeight.w700)),
    );
  }
}

class _TicketValue extends StatelessWidget {
  const _TicketValue(this.label, this.value);
  final String label, value;
  @override
  Widget build(BuildContext context) {
    final type = Theme.of(context).textTheme;
    return Padding(padding: const EdgeInsets.symmetric(vertical: 8),
      child: Row(children: [
        Expanded(child: Text(label, style: type.bodySmall)),
        Text(value, style: type.bodySmall?.copyWith(fontWeight: FontWeight.w700)),
      ]));
  }
}
