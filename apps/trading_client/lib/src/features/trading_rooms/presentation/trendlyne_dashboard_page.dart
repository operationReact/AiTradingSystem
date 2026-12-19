import 'package:flutter/material.dart';

import '../data/customer_market_repository.dart';
import 'trendlyne_evidence_card.dart';

/// Dedicated Trendlyne dashboard: what Trendlyne says about the PAPER holdings, the
/// swing candidates, multibagger screening, measured trade outcomes and any stock.
/// Reads stored evidence (no quota); only an explicit stock refresh uses Trendlyne quota.
class TrendlyneDashboardPage extends StatelessWidget {
  const TrendlyneDashboardPage({required this.repository, this.initialTab = 0, super.key});

  final CustomerTrendlyneEvidenceRepository repository;
  final int initialTab;

  static Future<void> open(BuildContext context, CustomerTrendlyneEvidenceRepository repository,
      {int initialTab = 0}) =>
      Navigator.of(context).push(MaterialPageRoute<void>(
          builder: (_) => TrendlyneDashboardPage(repository: repository, initialTab: initialTab)));

  @override
  Widget build(BuildContext context) => DefaultTabController(
        length: 5,
        initialIndex: initialTab.clamp(0, 4),
        child: Scaffold(
          appBar: AppBar(
            title: const Text('Trendlyne'),
            bottom: const TabBar(isScrollable: true, tabAlignment: TabAlignment.start, tabs: [
              Tab(text: 'My holdings'),
              Tab(text: 'Swing picks'),
              Tab(text: 'Multibagger'),
              Tab(text: 'Trade results'),
              Tab(text: 'Look up'),
            ]),
          ),
          body: TabBarView(children: [
            _ViewTab(repository: repository, view: 'portfolio', builder: _holdings),
            _ViewTab(repository: repository, view: 'swing', builder: _swing),
            _ViewTab(repository: repository, view: 'multibagger', builder: _multibagger),
            _ViewTab(repository: repository, view: 'trade-effects', builder: _trades),
            _LookupTab(repository: repository),
          ]),
        ),
      );

  static const _green = Color(0xFF2EC27E), _amber = Color(0xFFFFB547);

  static Color _color(BuildContext context, String effect) => switch (effect) {
        'SUPPORTS' => _green,
        'CAUTION' => _amber,
        _ => Theme.of(context).colorScheme.onSurfaceVariant,
      };

  static String _effect(String raw) {
    final e = raw.contains(':') ? raw.split(':').last : raw;
    return switch (e) {
      'SUPPORTS' => 'Supports',
      'CAUTION' => 'Caution',
      'MISSING' => 'No data yet',
      'NEUTRAL' => 'Neutral',
      'NOT_RECORDED' => 'Before Trendlyne',
      _ => e,
    };
  }

  static String _symbol(Object? s) => '${s ?? ''}'.replaceFirst(RegExp(r'-EQ$'), '');

  static Widget _summary(BuildContext context, String text) => Padding(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
        child: Text(text, style: Theme.of(context).textTheme.titleSmall),
      );

  static Widget _row(BuildContext context, CustomerTrendlyneEvidenceRepository repo, String title,
      String subtitle, Map? verdict, {String? code}) {
    final effect = '${verdict?['effect'] ?? 'MISSING'}';
    final reasons = (verdict?['reasons'] as List? ?? const []).join(' · ');
    return ListTile(
      title: Text(title),
      subtitle: Text([if (subtitle.isNotEmpty) subtitle, if (reasons.isNotEmpty) reasons].join('\n')),
      isThreeLine: subtitle.isNotEmpty && reasons.isNotEmpty,
      trailing: Text(_effect(effect),
          style: TextStyle(color: _color(context, effect), fontWeight: FontWeight.w700)),
      onTap: code == null
          ? null
          : () => showModalBottomSheet<void>(
              context: context,
              isScrollControlled: true,
              builder: (_) => SafeArea(child: SingleChildScrollView(
                  padding: const EdgeInsets.all(8),
                  child: TrendlyneEvidenceCard(repository: repo, symbol: code)))),
    );
  }

  static List<Widget> _holdings(BuildContext context, CustomerTrendlyneEvidenceRepository repo, Map data) {
    final rows = (data['rows'] as List? ?? const []).whereType<Map>().toList();
    return [
      _summary(context, '${data['holdings']} paper holdings · ${data['supports']} supported · '
          '${data['caution']} caution · ${(data['holdings'] as num? ?? 0) - (data['withEvidence'] as num? ?? 0)} no data yet'),
      if (rows.isEmpty) const ListTile(title: Text('No open paper holdings')),
      for (final r in rows)
        _row(context, repo, _symbol(r['symbol']),
            '${r['roomName']} · ${r['quantity']} ${r['quantity'] == 1 ? 'share' : 'shares'} · judged as ${'${r['roomFocus']}'.toLowerCase().replaceAll('_', ' ')}',
            r['verdict'] as Map?, code: r['stockCode'] as String?),
    ];
  }

  static List<Widget> _swing(BuildContext context, CustomerTrendlyneEvidenceRepository repo, Map data) {
    final rows = (data['rows'] as List? ?? const []).whereType<Map>().toList();
    return [
      _summary(context, '${data['candidates']} swing candidates from the latest scan · '
          '${data['promoted']} moved up · ${data['demoted']} moved down'),
      for (final r in rows)
        _row(context, repo, '#${r['rank']} ${_symbol(r['symbol'])}',
            'Scanner rank #${r['originalRank']} · ${(r['strategies'] as List? ?? const []).join(', ')}',
            r['swing'] as Map?, code: r['stockCode'] as String?),
    ];
  }

  static List<Widget> _multibagger(BuildContext context, CustomerTrendlyneEvidenceRepository repo, Map data) {
    final rows = (data['rows'] as List? ?? const []).whereType<Map>().toList();
    final universe = data['universe'] as Map?;
    String cr(Object? v) => v is num ? '₹${v.round()} Cr' : '—';
    String pct(Object? v) => v is num ? '${v.toStringAsFixed(0)}%' : '—';
    String size(Object? v) => switch ('$v') { 'NANO' => 'Nano cap', 'MICRO' => 'Micro cap', _ => '$v' };
    return [
      _summary(context, 'Micro and nano caps only (market cap up to ₹5,000 Cr)'),
      if (universe != null)
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16),
          child: Text('${universe['withFundamentals']} of ${universe['universe']} NSE micro/nano caps checked '
              '(${universe['nano']} nano · ${universe['micro']} micro · ${universe['sme'] ?? 0} on the SME board). '
              'More are added every evening.'),
        ),
      Padding(
        padding: const EdgeInsets.fromLTRB(16, 6, 16, 4),
        child: Text('${data['supports']} pass · ${data['neutral']} close · ${data['caution']} fail · '
            '${data['largerCapsExcluded'] ?? 0} larger companies left out'),
      ),
      const Padding(
        padding: EdgeInsets.symmetric(horizontal: 16),
        child: Text('Pass = 3Y ROE ≥ 15%, debt/equity ≤ 1, Piotroski ≥ 6, 3Y revenue and profit growth ≥ 15% '
            '(1Y revenue growth for companies listed under 3 years)',
            style: TextStyle(fontSize: 12)),
      ),
      if (rows.isEmpty)
        const ListTile(title: Text('No micro or nano caps checked yet'),
            subtitle: Text('The evening Trendlyne sweep fills this list.')),
      for (final r in rows)
        _row(context, repo, '${r['stockCode']}',
            '${r['board'] == 'NSE_SME' ? 'SME · ' : ''}${size(r['sizeClass'])} ${cr(r['marketCapCr'])} · revenue 3Y ${pct(r['revenueGrowth3y'])} · '
            'profit 3Y ${pct(r['profitGrowth3y'])}',
            r['verdict'] as Map?, code: r['stockCode'] as String?),
    ];
  }

  static List<Widget> _trades(BuildContext context, CustomerTrendlyneEvidenceRepository repo, Map data) {
    final summary = (data['summary'] as List? ?? const []).whereType<Map>().toList();
    final trades = (data['trades'] as List? ?? const []).whereType<Map>().toList();
    String money(Object? v) => v is num ? '${v >= 0 ? '+' : '−'}₹${v.abs().toStringAsFixed(2)}' : '—';
    return [
      _summary(context, 'Automatic paper trades grouped by what Trendlyne said at entry'),
      for (final g in summary)
        ListTile(
          title: Text(_effect('${g['effect']}')),
          subtitle: Text('${g['trades']} trades · ${g['closed']} closed'),
          trailing: Text(money(g['netInr']), style: const TextStyle(fontWeight: FontWeight.w700)),
        ),
      const Divider(),
      for (final t in trades.take(50))
        ListTile(
          dense: true,
          title: Text('${_symbol(t['symbol'])} · ${t['strategy']}'),
          subtitle: Text(_effect('${t['effect']}')),
          trailing: Text(t['closed'] == true ? money(t['netInr']) : 'Open'),
        ),
    ];
  }
}

typedef _Builder = List<Widget> Function(BuildContext, CustomerTrendlyneEvidenceRepository, Map);

class _ViewTab extends StatefulWidget {
  const _ViewTab({required this.repository, required this.view, required this.builder});
  final CustomerTrendlyneEvidenceRepository repository;
  final String view;
  final _Builder builder;

  @override
  State<_ViewTab> createState() => _ViewTabState();
}

class _ViewTabState extends State<_ViewTab> with AutomaticKeepAliveClientMixin {
  Map<String, dynamic>? _data;
  bool _failed = false;

  @override
  bool get wantKeepAlive => true;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      final data = await widget.repository.trendlyneMindView(widget.view);
      if (mounted) setState(() { _data = data; _failed = false; });
    } catch (_) {
      if (mounted) setState(() => _failed = true);
    }
  }

  @override
  Widget build(BuildContext context) {
    super.build(context);
    final data = _data;
    return RefreshIndicator(
      onRefresh: _load,
      child: ListView(children: [
        if (_failed) const ListTile(title: Text('Unavailable. Pull down to retry.')),
        if (data == null && !_failed) const Padding(padding: EdgeInsets.all(24), child: Center(child: CircularProgressIndicator())),
        if (data != null) ...widget.builder(context, widget.repository, data),
        const Padding(
          padding: EdgeInsets.all(16),
          child: Text('Source: Trendlyne, stored daily. Research context only; prices come from live quotes. Tap a stock for details.'),
        ),
      ]),
    );
  }
}

class _LookupTab extends StatefulWidget {
  const _LookupTab({required this.repository});
  final CustomerTrendlyneEvidenceRepository repository;

  @override
  State<_LookupTab> createState() => _LookupTabState();
}

class _LookupTabState extends State<_LookupTab> {
  final _controller = TextEditingController();
  String? _symbol;

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  void _go() {
    final s = _controller.text.trim().toUpperCase().replaceFirst(RegExp(r'-EQ$'), '');
    if (RegExp(r'^[A-Z0-9_.&-]{1,64}$').hasMatch(s)) setState(() => _symbol = s);
  }

  @override
  Widget build(BuildContext context) => ListView(padding: const EdgeInsets.all(12), children: [
        TextField(
          controller: _controller,
          textCapitalization: TextCapitalization.characters,
          decoration: InputDecoration(
            labelText: 'NSE symbol (e.g. INFY)',
            suffixIcon: IconButton(icon: const Icon(Icons.search), onPressed: _go),
          ),
          onSubmitted: (_) => _go(),
        ),
        const SizedBox(height: 12),
        if (_symbol != null)
          TrendlyneEvidenceCard(key: ValueKey(_symbol), repository: widget.repository, symbol: _symbol!),
      ]);
}
