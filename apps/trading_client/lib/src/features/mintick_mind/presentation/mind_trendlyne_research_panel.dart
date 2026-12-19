import 'package:flutter/material.dart';
import 'mind_widgets.dart';

/// How stored Trendlyne evidence affects Mind: swing re-ranking, multibagger research
/// and the measured result of intraday entries by Trendlyne effect. Local reads only;
/// no Trendlyne quota is used here and nothing here places an order.
class MindTrendlyneResearchPanel extends StatefulWidget {
  const MindTrendlyneResearchPanel({required this.load, this.onOpenDashboard, super.key});

  final Future<Object?> Function(String view) load;
  final VoidCallback? onOpenDashboard;

  @override
  State<MindTrendlyneResearchPanel> createState() => _MindTrendlyneResearchPanelState();
}

class _MindTrendlyneResearchPanelState extends State<MindTrendlyneResearchPanel> {
  static const _text = MindPalette.text, _muted = MindPalette.muted, _panel = MindPalette.card;
  final Map<String, Map<String, dynamic>> _data = {};
  final Set<String> _failed = {};

  @override
  void initState() {
    super.initState();
    for (final view in const ['trade-effects', 'swing', 'multibagger']) {
      widget.load(view).then((value) {
        if (!mounted) return;
        setState(() {
          if (value is Map<String, dynamic>) {
            _data[view] = value;
          } else {
            _failed.add(view);
          }
        });
      }).catchError((Object _) {
        if (mounted) setState(() => _failed.add(view));
      });
    }
  }

  static Color _color(String effect) => switch (effect) {
        'SUPPORTS' || 'PROMOTED' => MindPalette.mint,
        'CAUTION' || 'DEMOTED' => MindPalette.yellow,
        _ => _muted,
      };

  static String _effect(String raw) {
    final e = raw.contains(':') ? raw.split(':').last : raw;
    return switch (e) {
      'SUPPORTS' => 'Supports',
      'CAUTION' => 'Caution',
      'MISSING' => 'No evidence',
      'NEUTRAL' => 'Neutral',
      'NOT_RECORDED' => 'Before Trendlyne',
      _ => e,
    };
  }

  static String _money(Object? v) => v is num ? '${v >= 0 ? '+' : '−'}₹${v.abs().toStringAsFixed(2)}' : '—';

  Widget _title(String t) => Padding(
      padding: const EdgeInsets.only(top: 12, bottom: 4),
      child: Text(t, style: const TextStyle(color: _text, fontWeight: FontWeight.w700)));

  Widget _line(String left, String right, {Color? color}) => Padding(
        padding: const EdgeInsets.symmetric(vertical: 3),
        child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Expanded(child: Text(left, style: const TextStyle(color: _text, fontSize: 13))),
          const SizedBox(width: 8),
          Flexible(child: Text(right, textAlign: TextAlign.end,
              style: TextStyle(color: color ?? _muted, fontSize: 13))),
        ]),
      );

  @override
  Widget build(BuildContext context) {
    final effects = _data['trade-effects'];
    final swing = _data['swing'];
    final multi = _data['multibagger'];
    return Container(
      key: const ValueKey('mind-trendlyne-research'),
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(color: _panel, borderRadius: BorderRadius.circular(18)),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          const Expanded(child: Text('Trendlyne in Mind', style: TextStyle(color: _text, fontSize: 18, fontWeight: FontWeight.w800))),
          if (widget.onOpenDashboard != null)
            TextButton(key: const ValueKey('open-trendlyne-dashboard'), onPressed: widget.onOpenDashboard,
                child: const Text('Open dashboard')),
        ]),
        const Text('Source: Trendlyne (stored daily). Research context only; prices come from live quotes.',
            style: TextStyle(color: _muted, fontSize: 12)),
        _title('Intraday trades by Trendlyne effect'),
        if (_failed.contains('trade-effects')) _line('Unavailable', ''),
        if (effects != null)
          for (final g in (effects['summary'] as List? ?? const []).whereType<Map>())
            _line('${_effect('${g['effect']}')} · ${g['trades']} trades (${g['closed']} closed)', _money(g['netInr']),
                color: _color('${g['effect']}'.split(':').last)),
        if (effects != null && (effects['summary'] as List? ?? const []).isEmpty) _line('No automatic trades yet', ''),
        _title('Swing candidates re-ranked'),
        if (_failed.contains('swing')) _line('Unavailable', ''),
        if (swing != null) ...[
          _line('${swing['candidates']} candidates · ${swing['withEvidence']} with evidence',
              '${swing['promoted']} up · ${swing['demoted']} down'),
          for (final r in (swing['rows'] as List? ?? const []).whereType<Map>().take(8))
            _line('#${r['rank']} ${r['symbol']} (was #${r['originalRank']})',
                '${_effect('${(r['swing'] as Map?)?['effect']}')} · ${(((r['swing'] as Map?)?['reasons'] as List?) ?? const []).take(1).join()}',
                color: _color('${r['effectOnRanking']}')),
        ],
        _title('Multibagger research · micro & nano caps'),
        if (_failed.contains('multibagger')) _line('Unavailable', ''),
        if (multi != null) ...[
          _line('${multi['stocksWithEvidence']} micro/nano caps with evidence',
              '${multi['supports']} pass · ${multi['neutral']} near · ${multi['caution']} fail'),
          for (final r in (multi['rows'] as List? ?? const []).whereType<Map>().take(8))
            _line('${r['stockCode']}', '${_effect('${(r['verdict'] as Map?)?['effect']}')} · '
                '${(((r['verdict'] as Map?)?['reasons'] as List?) ?? const []).take(1).join()}',
                color: _color('${(r['verdict'] as Map?)?['effect']}')),
        ],
      ]),
    );
  }
}
