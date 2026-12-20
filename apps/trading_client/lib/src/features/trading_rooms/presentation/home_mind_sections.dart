import 'package:flutter/material.dart';

import '../../mintick_mind/data/mind_home_repository.dart';

/// Rupees from paise. Whole rupees for headline figures, paise kept for small amounts.
String homeRupees(int paise, {bool signed = false}) {
  final negative = paise < 0;
  final abs = paise.abs();
  final whole = abs >= 100000;
  final rupees = (abs ~/ 100).toString().replaceAllMapped(RegExp(r'(\d)(?=(\d\d)*\d{3}$)'), (m) => '${m[1]},');
  final text = whole ? '₹$rupees' : '₹$rupees.${(abs % 100).toString().padLeft(2, '0')}';
  if (negative) return '−$text';
  return signed && paise > 0 ? '+$text' : text;
}

String homePrice(double? v) => v == null ? '—' : '₹${v.toStringAsFixed(2)}';
String homeR(double? v) => v == null ? '—' : '${v > 0 ? '+' : v < 0 ? '−' : ''}${v.abs().toStringAsFixed(2)}R';
String _pct(double? v) => v == null ? '—' : '${v > 0 ? '+' : v < 0 ? '−' : ''}${v.abs().toStringAsFixed(1)}%';
const _days = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
String _hm(DateTime t) => '${t.hour.toString().padLeft(2, '0')}:${t.minute.toString().padLeft(2, '0')}';

/// Short time label: "10:42" today, "Fri" this week, else "18/12".
String homeWhen(DateTime at, DateTime now) {
  final l = at.toLocal(), n = now.toLocal();
  if (l.year == n.year && l.month == n.month && l.day == n.day) return _hm(l);
  if (n.difference(l).inDays < 6) return _days[l.weekday - 1];
  return '${l.day}/${l.month}';
}

Color _pnlColor(ColorScheme c, int? v) => v == null || v == 0 ? c.onSurface : v > 0 ? c.primary : c.error;

class HomeStatusChips extends StatelessWidget {
  const HomeStatusChips({required this.home, this.upstox, this.onUpstox, super.key});
  final MindHome home;
  final String? upstox;
  final VoidCallback? onUpstox;

  @override
  Widget build(BuildContext context) {
    final c = Theme.of(context).colorScheme;
    final next = home.nextOpenAt?.toLocal();
    final market = home.marketOpen ? 'Market open'
        : next == null ? 'Market closed' : 'Closed · opens ${_days[next.weekday - 1]} ${_hm(next)}';
    Widget chip(String text, {Color? dot, bool accent = false, bool warn = false, VoidCallback? onTap, Key? key}) {
      final bg = warn ? c.errorContainer.withValues(alpha: .35) : accent ? c.primaryContainer.withValues(alpha: .45) : c.surfaceContainerLow;
      final fg = warn ? c.error : accent ? c.primary : c.onSurfaceVariant;
      final body = Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        decoration: BoxDecoration(color: bg, borderRadius: BorderRadius.circular(99),
          border: Border.all(color: c.outlineVariant)),
        child: Row(mainAxisSize: MainAxisSize.min, children: [
          if (dot != null) ...[
            Container(width: 7, height: 7, decoration: BoxDecoration(color: dot, shape: BoxShape.circle)),
            const SizedBox(width: 6),
          ],
          Flexible(child: Text(text, maxLines: 1, overflow: TextOverflow.ellipsis,
            style: TextStyle(fontSize: 12, color: fg, fontWeight: FontWeight.w600))),
        ]));
      return onTap == null ? KeyedSubtree(key: key, child: body)
          : InkWell(key: key, onTap: onTap, borderRadius: BorderRadius.circular(99), child: body);
    }
    return Wrap(spacing: 6, runSpacing: 6, children: [
      chip(market, dot: home.marketOpen ? c.primary : Colors.amber, key: const ValueKey('home-market-status')),
      chip(home.paperAutomated && !home.entriesHalted ? 'Paper auto: on' : 'Paper auto: paused',
        accent: home.paperAutomated && !home.entriesHalted, warn: !home.paperAutomated || home.entriesHalted,
        key: const ValueKey('home-paper-auto')),
      chip('Live orders: off'),
      if (upstox != null && upstox != 'CONNECTED')
        chip('Upstox: login needed', warn: true, onTap: onUpstox, key: const ValueKey('home-upstox-login')),
    ]);
  }
}

class HomeMindRecordCard extends StatelessWidget {
  const HomeMindRecordCard({required this.home, required this.onTap, super.key});
  final MindHome home;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final c = theme.colorScheme;
    final r = home.record;
    final total = r.totalPnlPaise;
    final headline = total ?? r.realizedPaise;
    final asOf = r.valueAsOf?.toLocal();
    final valueTag = r.openPositions == 0 ? 'No open trades'
        : home.marketOpen ? 'Live prices'
        : asOf == null ? 'Last price' : 'At ${_days[asOf.weekday - 1]} close';
    final lastDay = r.lastSessionDate;
    final now = DateTime.now();
    final lastLabel = lastDay == null ? 'Last session'
        : (lastDay.year == now.year && lastDay.month == now.month && lastDay.day == now.day) ? 'Today'
        : _days[lastDay.weekday - 1];
    Widget metric(String label, String value, {Color? color}) => Expanded(child: Column(
      crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(label, style: theme.textTheme.labelSmall?.copyWith(color: c.onSurfaceVariant)),
        const SizedBox(height: 2),
        Text(value, maxLines: 1, overflow: TextOverflow.ellipsis,
          style: theme.textTheme.titleSmall?.copyWith(fontWeight: FontWeight.w800, color: color)),
      ]));
    return Material(
      key: const ValueKey('home-mind-record'),
      color: c.primaryContainer.withValues(alpha: .18),
      borderRadius: BorderRadius.circular(16),
      child: InkWell(onTap: onTap, borderRadius: BorderRadius.circular(16), child: Container(
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(borderRadius: BorderRadius.circular(16),
          border: Border.all(color: c.primary.withValues(alpha: .35))),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Expanded(child: Text("Mind's paper record", style: theme.textTheme.labelMedium?.copyWith(
              color: c.primary, fontWeight: FontWeight.w800))),
            Text('$valueTag ›', style: theme.textTheme.labelSmall?.copyWith(color: c.onSurfaceVariant)),
          ]),
          const SizedBox(height: 6),
          Wrap(crossAxisAlignment: WrapCrossAlignment.end, spacing: 10, children: [
            Text(homeRupees(headline, signed: true), key: const ValueKey('home-record-total'),
              style: theme.textTheme.headlineMedium?.copyWith(fontWeight: FontWeight.w800, color: _pnlColor(c, headline))),
            if (r.returnPercent != null) Padding(padding: const EdgeInsets.only(bottom: 4),
              child: Text(_pct(r.returnPercent), style: theme.textTheme.titleSmall?.copyWith(
                fontWeight: FontWeight.w700, color: _pnlColor(c, headline)))),
          ]),
          Text(total == null
              ? 'Closed-trade profit · ${r.unpricedPositions} open trade${r.unpricedPositions == 1 ? '' : 's'} not priced yet'
              : 'Total profit after charges · return on the most capital Mind used at once',
            style: theme.textTheme.bodySmall?.copyWith(color: c.onSurfaceVariant)),
          if (r.curve.length >= 2) ...[
            const SizedBox(height: 10),
            SizedBox(height: 52, width: double.infinity, child: CustomPaint(
              key: const ValueKey('home-record-curve'),
              painter: _CurvePainter(r.curve, r.curve.last >= 0 ? c.primary : c.error))),
          ],
          Divider(height: 22, color: c.outlineVariant),
          Row(children: [
            metric('Invested now', homeRupees(r.openCostPaise)),
            metric('Current value', r.openValuePaise == null ? '—' : homeRupees(r.openValuePaise!)),
            metric(lastLabel, r.lastSessionPaise == null ? '—' : homeRupees(r.lastSessionPaise!, signed: true),
              color: _pnlColor(c, r.lastSessionPaise)),
          ]),
          const SizedBox(height: 10),
          Row(children: [
            metric('Trades', '${r.closedTrades}'),
            metric('Win rate', r.winRate == null ? '—' : '${r.winRate!.round()}%'),
            if (r.averageR != null)
              metric('Average R', homeR(r.averageR), color: r.averageR! >= 0 ? c.primary : c.error)
            else
              metric('Best trade', _pct(r.bestPercent),
                color: r.bestPercent == null ? null : r.bestPercent! >= 0 ? c.primary : c.error),
          ]),
        ]),
      )),
    );
  }
}

class _CurvePainter extends CustomPainter {
  _CurvePainter(this.points, this.color);
  final List<int> points;
  final Color color;
  @override
  void paint(Canvas canvas, Size size) {
    final lo = [0, ...points].reduce((a, b) => a < b ? a : b).toDouble();
    final hi = [0, ...points].reduce((a, b) => a > b ? a : b).toDouble();
    final span = hi - lo == 0 ? 1.0 : hi - lo;
    Offset at(int i) => Offset(size.width * i / (points.length - 1), size.height - (points[i] - lo) / span * size.height);
    final line = Path()..moveTo(at(0).dx, at(0).dy);
    for (var i = 1; i < points.length; i++) { line.lineTo(at(i).dx, at(i).dy); }
    final fill = Path.from(line)..lineTo(size.width, size.height)..lineTo(0, size.height)..close();
    canvas.drawPath(fill, Paint()..color = color.withValues(alpha: .16));
    final zero = size.height - (0 - lo) / span * size.height;
    canvas.drawLine(Offset(0, zero), Offset(size.width, zero), Paint()..color = color.withValues(alpha: .25)..strokeWidth = 1);
    canvas.drawPath(line, Paint()..color = color..strokeWidth = 2..style = PaintingStyle.stroke..strokeJoin = StrokeJoin.round);
  }
  @override
  bool shouldRepaint(_CurvePainter old) => old.points != points || old.color != color;
}

String homeEventTitle(MindHomeEvent e) => switch (e.kind) {
  'BUY' => 'Bought ${e.displaySymbol}',
  'SELL' => 'Sold ${e.displaySymbol}',
  'BASKET_OPEN' => 'Opened ${e.displaySymbol} ${e.strategyName ?? 'basket'}',
  'SKIP' => 'Skipped ${e.displaySymbol}',
  _ => 'Closed ${e.displaySymbol} ${e.strategyName ?? 'basket'}',
};

String exitReasonText(String? r) => switch (r) {
  'TARGET' => 'Target hit',
  'STOP_LOSS' => 'Stop loss hit',
  'SESSION_EXIT' => 'Closed at session end',
  null => 'Exit',
  _ => r.replaceAll('_', ' ').toLowerCase().replaceFirstMapped(RegExp(r'^.'), (m) => m[0]!.toUpperCase()),
};

/// Why Mind did not take a signal, in plain words. Unknown codes are shown as written, never guessed.
String skipReasonText(String? code) => switch (code) {
  'SIZING_STOP_TOO_WIDE' => 'The stop loss was further away than this room allows, so the trade was too loose.',
  'SIZING_PRICE_ABOVE_MAX_INVESTMENT' => 'One share costs more than this room allows per trade.',
  'SIZING_RISK_TOO_SMALL_FOR_ONE_SHARE' => 'Even one share would risk more than this room\'s risk per trade.',
  'SIZING_STOP_INVALID' => 'The stop loss was not below the price.',
  'SIZING_PRICE_ABOVE_FIXED_INVESTMENT' => 'One share costs more than this room\'s fixed amount per stock.',
  'TRENDLYNE_CAUTION' => 'Trendlyne\'s quality check flagged caution on this stock.',
  'QUOTE_OR_PROTECTION_INVALID' => 'The live price had moved too far from the signal (over 3%), or was already outside the stop or target.',
  'POSITION_ALREADY_OPEN' => 'Mind already holds this stock in this room.',
  'SIGNAL_INELIGIBLE' => 'The signal had expired or was not a buy signal.',
  'EXACT_PAPER_CONTRACT_NOT_CERTIFIED' => 'This strategy is not yet certified for paper trading.',
  'SOURCE_USE_UNAVAILABLE' => 'Market-data usage rights were not available at that moment.',
  'INSTRUMENT_CHANGED' => 'The stock\'s listing details changed after the signal.',
  'OPEN_TRADE_LIMIT' => 'Open trades could not be counted, so Mind did not add another.',
  null => 'No reason was recorded.',
  _ => humanizeCode(code),
};

String _skipShort(String? code) => switch (code) {
  'SIZING_STOP_TOO_WIDE' => 'stop too wide',
  'SIZING_PRICE_ABOVE_MAX_INVESTMENT' || 'SIZING_PRICE_ABOVE_FIXED_INVESTMENT' => 'price above per-trade limit',
  'SIZING_RISK_TOO_SMALL_FOR_ONE_SHARE' => 'one share risks too much',
  'TRENDLYNE_CAUTION' => 'Trendlyne caution',
  'QUOTE_OR_PROTECTION_INVALID' => 'price moved past the signal',
  'POSITION_ALREADY_OPEN' => 'already holding it',
  'EXACT_PAPER_CONTRACT_NOT_CERTIFIED' => 'strategy not certified',
  _ => 'not taken',
};

String humanizeCode(String code) {
  final t = code.replaceAll('_', ' ').toLowerCase().trim();
  return t.isEmpty ? code : '${t[0].toUpperCase()}${t.substring(1)}';
}

String homeEventSubtitle(MindHomeEvent e) {
  if (e.isSkip) return '${_skipShort(e.exitReason)} · ${e.strategyName ?? 'Mind signal'}';
  if (e.isSell || e.isBasketClose) {
    final why = e.isSell ? exitReasonText(e.exitReason) : 'Basket closed';
    return e.strategyName == null ? why : '$why · ${e.strategyName}';
  }
  final amount = e.amountPaise == null ? '' : ' · ${homeRupees(e.amountPaise!.abs())}';
  return '${e.strategyName ?? (e.mindSignalRecorded ? 'Mind signal' : 'No Mind signal linked')}$amount';
}

class HomeMindFeed extends StatelessWidget {
  const HomeMindFeed({required this.events, required this.onOpen, super.key});
  final List<MindHomeEvent> events;
  final ValueChanged<MindHomeEvent> onOpen;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final c = theme.colorScheme;
    final now = DateTime.now();
    if (events.isEmpty) {
      return Padding(padding: const EdgeInsets.symmetric(vertical: 10),
        child: Text('No trades yet. Mind\'s buys and sells will appear here with their reasons.',
          style: theme.textTheme.bodySmall?.copyWith(color: c.onSurfaceVariant)));
    }
    return Container(
      decoration: BoxDecoration(color: c.surfaceContainerLow, borderRadius: BorderRadius.circular(14),
        border: Border.all(color: c.outlineVariant)),
      child: Column(children: [
        for (final e in events)
          InkWell(
            key: ValueKey('home-feed-${e.id}'),
            onTap: () => onOpen(e),
            child: Container(
              constraints: const BoxConstraints(minHeight: 52),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
              decoration: BoxDecoration(border: Border(bottom: BorderSide(color: c.outlineVariant.withValues(alpha: .5)))),
              child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
                SizedBox(width: 40, child: Text(homeWhen(e.at, now),
                  style: theme.textTheme.labelSmall?.copyWith(color: c.onSurfaceVariant))),
                Padding(padding: const EdgeInsets.only(top: 4, right: 10), child: Container(width: 8, height: 8,
                  decoration: BoxDecoration(shape: BoxShape.circle,
                    color: e.pnlPaise != null ? _pnlColor(c, e.pnlPaise) : (e.isBuy || e.isBasketOpen) ? c.primary : c.onSurfaceVariant))),
                Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text(homeEventTitle(e), maxLines: 1, overflow: TextOverflow.ellipsis,
                    style: theme.textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w700)),
                  Text(homeEventSubtitle(e), maxLines: 1, overflow: TextOverflow.ellipsis,
                    style: theme.textTheme.bodySmall?.copyWith(color: c.onSurfaceVariant)),
                ])),
                if (e.pnlPaise != null) Text(homeRupees(e.pnlPaise!, signed: true),
                  style: theme.textTheme.labelMedium?.copyWith(fontWeight: FontWeight.w800, color: _pnlColor(c, e.pnlPaise))),
                Icon(Icons.chevron_right_rounded, size: 17, color: c.onSurfaceVariant),
              ]),
            ),
          ),
      ]),
    );
  }
}

class HomeActiveRooms extends StatelessWidget {
  const HomeActiveRooms({required this.rooms, required this.onOpen, super.key});
  final List<MindHomeRoom> rooms;
  final ValueChanged<MindHomeRoom> onOpen;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final c = theme.colorScheme;
    final now = DateTime.now();
    return Container(
      decoration: BoxDecoration(color: c.surfaceContainerLow, borderRadius: BorderRadius.circular(14),
        border: Border.all(color: c.outlineVariant)),
      child: Column(children: [
        for (final r in rooms)
          InkWell(
            key: ValueKey('home-active-room-${r.id}'),
            onTap: () => onOpen(r),
            child: Container(
              constraints: const BoxConstraints(minHeight: 52),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
              decoration: BoxDecoration(border: Border(bottom: BorderSide(color: c.outlineVariant.withValues(alpha: .5)))),
              child: Row(children: [
                Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text(r.name, maxLines: 1, overflow: TextOverflow.ellipsis,
                    style: theme.textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w700)),
                  Text(r.openPositions > 0 ? '${r.openPositions} open · ${homeRupees(r.openCostPaise)} invested'
                      : r.lastActivityAt == null ? 'Waiting for its first trade'
                      : 'No open trades · last active ${homeWhen(r.lastActivityAt!, now)}',
                    maxLines: 1, overflow: TextOverflow.ellipsis,
                    style: theme.textTheme.bodySmall?.copyWith(color: c.onSurfaceVariant)),
                ])),
                Column(crossAxisAlignment: CrossAxisAlignment.end, children: [
                  Text(r.closedTrades == 0 ? '—' : homeRupees(r.realizedPaise, signed: true),
                    style: theme.textTheme.labelMedium?.copyWith(fontWeight: FontWeight.w800,
                      color: r.closedTrades == 0 ? c.onSurfaceVariant : _pnlColor(c, r.realizedPaise))),
                  Text(r.closedTrades == 0 ? 'no closed trades'
                      : r.averageR == null ? '${r.closedTrades} closed' : '${r.closedTrades} closed · ${homeR(r.averageR)}',
                    style: theme.textTheme.labelSmall?.copyWith(color: c.onSurfaceVariant)),
                ]),
                Icon(Icons.chevron_right_rounded, size: 17, color: c.onSurfaceVariant),
              ]),
            ),
          ),
      ]),
    );
  }
}

/// What Mind did, why, and how it turned out — only from what was recorded.
class MindTradeDetailPage extends StatelessWidget {
  const MindTradeDetailPage({required this.event, super.key});
  final MindHomeEvent event;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final c = theme.colorScheme;
    final e = event;
    final local = e.at.toLocal();
    final when = '${_days[local.weekday - 1]} ${local.day}/${local.month} · ${_hm(local)}';
    Widget head(String t, {Color? color}) => Padding(padding: const EdgeInsets.only(top: 20, bottom: 6),
      child: Text(t.toUpperCase(), style: theme.textTheme.labelSmall?.copyWith(
        letterSpacing: .6, fontWeight: FontWeight.w800, color: color ?? c.primary)));
    Widget para(String t) => Container(width: double.infinity, margin: const EdgeInsets.symmetric(vertical: 3),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(color: c.surfaceContainerLow, borderRadius: BorderRadius.circular(12),
        border: Border.all(color: c.outlineVariant)),
      child: Text(t, style: theme.textTheme.bodyMedium?.copyWith(height: 1.45)));
    Widget kv(String k, String v, {Color? color}) => Container(
      padding: const EdgeInsets.symmetric(vertical: 10),
      decoration: BoxDecoration(border: Border(bottom: BorderSide(color: c.outlineVariant.withValues(alpha: .6)))),
      child: Row(children: [
        Expanded(child: Text(k, style: theme.textTheme.bodyMedium?.copyWith(color: c.onSurfaceVariant))),
        const SizedBox(width: 12),
        Flexible(child: Text(v, textAlign: TextAlign.right,
          style: theme.textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w700, color: color))),
      ]));
    final setup = e.strategyName == null ? null
        : e.strategyExplanation == null ? e.strategyName! : '${e.strategyName}: ${e.strategyExplanation}';
    final signal = e.signalAt == null ? null
        : 'Signal on the ${(e.interval ?? 'chart').replaceAll('_', ' ').toLowerCase()} chart at '
          '${_hm(e.signalAt!.toLocal())}${e.signalPrice == null ? '' : ', price ${homePrice(e.signalPrice)}'}.';
    final children = <Widget>[];
    String subtitle;
    String num2(Object? v, {String suffix = '', bool signed = false}) {
      if (v is! num) return '—';
      final d = v.toDouble();
      return '${signed && d > 0 ? '+' : ''}${d.toStringAsFixed(d.abs() >= 100 ? 0 : 2)}$suffix';
    }
    // The numbers behind the signal, recorded at the signal candle.
    List<Widget> signalEvidence() {
      final sig = e.section('signal');
      final reasons = e.signalReasons.where((r) => r != 'RESEARCH_CANDIDATE_ONLY').toList();
      if (sig.isEmpty && reasons.isEmpty) return const [];
      return [
        head('The numbers behind the signal'),
        for (final r in reasons) para(humanizeCode(r)),
        if (sig['rsi14'] != null) kv('RSI 14', num2(sig['rsi14'])),
        if (sig['volumeRatio20'] != null) kv('Volume vs 20-candle average', '${num2(sig['volumeRatio20'])}×'),
        if (sig['vwapDistancePercent'] != null) kv('Price vs VWAP (day average)', num2(sig['vwapDistancePercent'], suffix: '%', signed: true)),
        if (sig['aboveEma20'] is bool) kv('Above 20-candle average', sig['aboveEma20'] == true ? 'Yes' : 'No'),
        if (sig['atr14Percent'] != null) kv('Typical candle range (ATR 14)', num2(sig['atr14Percent'], suffix: '%')),
        if (sig['sessionChangePercent'] != null) kv('Day change at signal', num2(sig['sessionChangePercent'], suffix: '%', signed: true)),
      ];
    }
    List<Widget> backdrop(Map<String, Object?> section, String title) {
      final b = section['backdrop'];
      if (b is! Map || b['nifty50Advancers'] == null) return const [];
      return [
        head(title, color: c.onSurfaceVariant),
        kv('Nifty 50 stocks', '${b['nifty50Advancers']} up · ${b['nifty50Decliners']} down'),
        if (b['nifty50AvgChangePercent'] != null) kv('Nifty 50 average move', num2(b['nifty50AvgChangePercent'], suffix: '%', signed: true)),
      ];
    }
    if (e.isSkip) {
      subtitle = '$when · signal not traded';
      children.addAll([
        head('Why Mind skipped it', color: c.onSurfaceVariant),
        para(skipReasonText(e.exitReason)),
        head('The signal it saw'),
        if (setup != null) para(setup),
        if (signal != null) para(signal),
        if (e.stopPrice != null) kv('Stop loss it suggested', homePrice(e.stopPrice)),
        if (e.targetPrice != null) kv('Target it suggested', homePrice(e.targetPrice)),
        ...signalEvidence(),
      ]);
    } else if (e.isBuy) {
      subtitle = '$when · ${e.quantity ?? '—'} at ${homePrice(e.price)}'
          '${e.amountPaise == null ? '' : ' · ${homeRupees(e.amountPaise!)}'}';
      children.addAll([
        head('Why Mind bought'),
        if (setup != null) para(setup) else para(e.note ?? 'No Mind signal is linked to this order.'),
        if (signal != null) para(signal),
      ]);
      if (e.stopPrice != null || e.targetPrice != null) {
        final q = e.quantity ?? 0, p = e.price;
        final risk = p == null || e.stopPrice == null ? null : (p - e.stopPrice!) * q;
        final reward = p == null || e.targetPrice == null ? null : (e.targetPrice! - p) * q;
        children.addAll([
          head('Plan'),
          if (e.stopPrice != null) kv('Stop loss', '${homePrice(e.stopPrice)}${risk == null ? '' : ' · risk ₹${risk.toStringAsFixed(2)}'}', color: c.error),
          if (e.targetPrice != null) kv('Target', '${homePrice(e.targetPrice)}${reward == null ? '' : ' · reward ₹${reward.toStringAsFixed(2)}'}', color: c.primary),
          if (risk != null && reward != null && risk > 0) kv('Reward : risk', '${(reward / risk).toStringAsFixed(1)} : 1'),
          if (e.plannedRiskPaise != null) kv('Planned risk (incl. charges)', homeRupees(e.plannedRiskPaise!)),
        ]);
      }
      final entry = e.section('entry');
      final checks = entry['checks'] is Map ? entry['checks'] as Map : const {};
      final sizing = entry['sizing'] is Map ? entry['sizing'] as Map : const {};
      children.addAll([
        ...signalEvidence(),
        if (checks.isNotEmpty) ...[
          head('Checks passed'),
          if (checks['priceDriftPercent'] != null)
            kv('Price vs signal', '${num2(checks['priceDriftPercent'], suffix: '%')} (limit ${checks['maxPriceDriftPercent'] ?? 3}%)'),
          if (checks['trendlyne'] != null) kv('Trendlyne', humanizeCode('${checks['trendlyne']}')),
          if (checks['certifiedStrategy'] == true) kv('Strategy certified for paper', 'Yes'),
          if (checks['entryWindow'] != null) kv('Entry time', '${checks['entryWindow']}'),
        ],
        if (sizing.isNotEmpty) ...[
          head('How the size was chosen'),
          if (sizing['riskPerTradePaise'] is num) kv('Risk allowed per trade', homeRupees((sizing['riskPerTradePaise'] as num).toInt())),
          if (sizing['stopDistancePercent'] != null) kv('Stop distance', num2(sizing['stopDistancePercent'], suffix: '%')),
          if (sizing['quantity'] != null) kv('Shares', '${sizing['quantity']}'),
          if (sizing['investPaise'] is num) kv('Invested', homeRupees((sizing['investPaise'] as num).toInt())),
        ],
        ...backdrop(entry, 'Market backdrop at entry'),
      ]);
    } else if (e.isSell) {
      subtitle = '$when · ${e.quantity ?? '—'} at ${homePrice(e.price)} · ${exitReasonText(e.exitReason).toLowerCase()}';
      final pnl = e.pnlPaise;
      children.addAll([
        head('Result', color: _pnlColor(c, pnl)),
        if (pnl != null) kv('P&L after costs', '${homeRupees(pnl, signed: true)}${e.pnlPercent == null ? '' : ' (${_pct(e.pnlPercent)})'}', color: _pnlColor(c, pnl)),
        if (e.rMultiple != null) kv('Result in R', '${homeR(e.rMultiple)} (risk planned ${homeRupees(e.plannedRiskPaise ?? 0)})',
          color: _pnlColor(c, pnl)),
        if (e.entryPrice != null) kv('Bought → sold', '${homePrice(e.entryPrice)} → ${homePrice(e.price)}'),
        if (e.heldMinutes != null) kv('Held for', _held(e.heldMinutes!)),
        ...() {
          final x = e.section('exit');
          if (x['bestPercent'] == null) return const <Widget>[];
          return <Widget>[
            kv('Best point while open', '${num2(x['bestPercent'], suffix: '%', signed: true)} (₹${num2(x['bestPrice'])})', color: c.primary),
            kv('Worst point while open', '${num2(x['worstPercent'], suffix: '%', signed: true)} (₹${num2(x['worstPrice'])})', color: c.error),
          ];
        }(),
        head('Why Mind sold', color: _pnlColor(c, pnl)),
        para(switch (e.exitReason) {
          'TARGET' => 'Target ${homePrice(e.targetPrice)} reached, so Mind took the profit as planned.',
          'STOP_LOSS' => 'Stop loss ${homePrice(e.stopPrice)} hit, so Mind cut the loss as planned.',
          'SESSION_EXIT' => 'Intraday trades close before the session ends. Neither the stop (${homePrice(e.stopPrice)}) nor the target (${homePrice(e.targetPrice)}) was reached.',
          null => e.note ?? 'No exit reason was recorded for this order.',
          _ => exitReasonText(e.exitReason),
        }),
        if (e.exitReason != null) ...[
          head('Did the buy reason hold?', color: Colors.amber),
          para(switch (e.exitReason) {
            'TARGET' => 'Yes. Price reached the level the setup aimed for.',
            'STOP_LOSS' => 'No. Price went against the setup and hit the stop.',
            _ => (pnl ?? 0) > 0 ? 'Partly. Price moved the right way but did not reach the target in time.'
                : 'Not proven. The expected move did not develop before the session ended.',
          }),
        ],
        if (setup != null) ...[head('Original buy reason'), para(setup), if (signal != null) para(signal)],
        ...signalEvidence(),
        ...backdrop(e.section('exit'), 'Market backdrop at exit'),
      ]);
    } else {
      final close = e.isBasketClose;
      subtitle = '$when${e.amountPaise == null ? '' : ' · capital ${homeRupees(e.amountPaise!.abs())}'}';
      children.addAll([
        if (close && e.pnlPaise != null) ...[
          head('Result', color: _pnlColor(c, e.pnlPaise)),
          kv('P&L after costs', '${homeRupees(e.pnlPaise!, signed: true)}${e.pnlPercent == null ? '' : ' (${_pct(e.pnlPercent)})'}', color: _pnlColor(c, e.pnlPaise)),
          if (e.rMultiple != null) kv('Result in R', homeR(e.rMultiple), color: _pnlColor(c, e.pnlPaise)),
          if (e.heldMinutes != null) kv('Held for', _held(e.heldMinutes!)),
          if (e.exitReason != null) kv('Last check', exitReasonText(e.exitReason)),
        ],
        head(close ? 'Why Mind opened it' : 'Why Mind opened this basket'),
        if (setup != null) para(setup),
        if (e.regime != null) kv('Market regime', e.regime!.replaceAll('_', ' ').toLowerCase()),
        if (e.selectionScore != null) kv('Selection score', '${e.selectionScore}'),
        if (e.plannedRiskPaise != null) kv('Planned maximum loss', homeRupees(e.plannedRiskPaise!)),
        if (e.exitProfile != null) kv('Exit plan', e.exitProfile!.replaceAll('_', ' ').toLowerCase()),
      ]);
    }
    children.addAll([
      head('Trendlyne check', color: c.onSurfaceVariant),
      para(e.trendlyneEffect == null ? 'Not checked for this trade.'
          : '${e.trendlyneEffect![0]}${e.trendlyneEffect!.substring(1).toLowerCase()}'
            '${e.trendlyneReasons == null ? '' : ': ${e.trendlyneReasons}'}'),
      if (e.roomName != null) ...[head('Room', color: c.onSurfaceVariant), kv('Traded in', e.roomName!)],
      const SizedBox(height: 14),
      Text('Paper trade · virtual money only.', style: theme.textTheme.labelSmall?.copyWith(color: c.onSurfaceVariant)),
    ]);
    return Scaffold(
      appBar: AppBar(title: Text(homeEventTitle(e))),
      body: SafeArea(child: ListView(
        key: const ValueKey('mind-trade-detail'),
        padding: const EdgeInsets.fromLTRB(18, 6, 18, 24),
        children: [
          Text(subtitle, style: theme.textTheme.bodyMedium?.copyWith(color: c.onSurfaceVariant, height: 1.4)),
          ...children,
        ],
      )),
    );
  }

  static String _held(int minutes) {
    if (minutes < 60) return '$minutes min';
    if (minutes < 1440) return '${minutes ~/ 60} h ${minutes % 60} min';
    return '${minutes ~/ 1440} days';
  }
}
