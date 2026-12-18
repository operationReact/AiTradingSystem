import 'dart:async';
import 'mind_widgets.dart';
import 'package:flutter/material.dart';
import '../data/mind_paper_portfolio_repository.dart';
import 'mind_live_format.dart';

/// Read-only evidence, deliberately separate from legacy manual PAPER cycles.
/// Polls persisted server evidence while visible; never polls a broker.
class MindPaperRuntimeEvidencePanel extends StatefulWidget {
  const MindPaperRuntimeEvidencePanel({required this.load, super.key});
  final Future<Object?> Function(String? roomId) load;
  @override
  State<MindPaperRuntimeEvidencePanel> createState() => _MindPaperRuntimeEvidencePanelState();
}

class _MindPaperRuntimeEvidencePanelState extends State<MindPaperRuntimeEvidencePanel> with WidgetsBindingObserver {
  String? _room;
  late Future<Map<String, dynamic>> _request;
  Map<String, dynamic>? _last;
  Timer? _timer;
  bool _visible=true, _loading=false;
  static const _text = MindPalette.text, _muted = MindPalette.muted, _amber = MindPalette.yellow;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _reload();
    _timer=Timer.periodic(const Duration(seconds:5), (_) {
      if(mounted && _visible && !_loading && ModalRoute.of(context)?.isCurrent!=false) _reload();
    });
  }
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible=state==AppLifecycleState.resumed;
    if(mounted) setState(() { if(_visible && !_loading) _reload(); });
  }
  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }
  void _reload() {
    if(_loading || !_visible) return;
    _loading=true;
    final room=_room;
    _request = widget.load(room).timeout(const Duration(seconds: 10)).then((raw) {
      if (raw is! Map<String, dynamic> ||
          raw['contractVersion'] != 'mind.paper-runtime-evidence.v1' ||
          raw['liveMoney'] != false || raw['orderDispatchAuthorized'] != false ||
          DateTime.tryParse('${raw['asOf']}') == null ||
          raw['rooms'] is! List || raw['risk'] is! Map<String, dynamic> ||
          raw['selectedRoomId'] != room ||
          (room != null && raw['lifecycle'] is! Map<String, dynamic>)) {
        throw const FormatException('Invalid PAPER evidence');
      }
      if (mounted && room == _room) setState(() => _last = raw);
      return raw;
    }).whenComplete(() { if(mounted) setState(() => _loading=false); });
  }
  String _value(Object? v) => v is num || v is String ? '$v' : 'Not reported';
  String _cash(Object? v) => v is int ? formatPaise(v) : 'Not reported';
  Widget _line(String title, String value) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 4),
    child: Row(children: [
      Expanded(child: Text(title, style: const TextStyle(color: _muted))),
      Flexible(child: Text(value, textAlign: TextAlign.end, style: const TextStyle(color: _text))),
    ]),
  );
  Widget _notice(String text) => Text(text, style: const TextStyle(color: _amber));
  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.only(bottom: 8), child: Material(
    color: MindPalette.card, borderRadius: BorderRadius.circular(12),
    child: Padding(padding: const EdgeInsets.all(12), child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      const Text('Automated PAPER evidence', style: TextStyle(color: _text, fontSize: 16, fontWeight: FontWeight.w800)),
      FutureBuilder<Map<String, dynamic>>(future: _request, builder: (context, snapshot) {
        if (!_visible) return _notice('Evidence paused while app is inactive');
        final data = snapshot.data ?? _last;
        if (data == null || data['selectedRoomId'] != _room) {
          return _notice(snapshot.hasError ? 'Automated PAPER evidence unavailable' : 'Waiting for PAPER evidence');
        }
        final risk = data['risk'] as Map<String, dynamic>;
        final rooms = (data['rooms'] as List).whereType<Map<String, dynamic>>().toList();
        final blockers = risk['blockers'];
        final approval = risk['approval'];
        final lifecycle = data['lifecycle'];
        return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          _line('Updated', mindMarketTime(DateTime.tryParse('${data['asOf']}'))),
          if(DateTime.now().toUtc().difference(DateTime.parse(data['asOf'] as String).toUtc())>const Duration(seconds:45))
            _notice('STALE · waiting for server'),
          _line('Automatic trades', '${rooms.fold<int>(0,(n,r)=>n+(r['openTrades'] is int ? r['openTrades'] as int : 0))} open · ${rooms.fold<int>(0,(n,r)=>n+(r['closedTrades'] is int ? r['closedTrades'] as int : 0))} closed'),
          if (blockers is List && blockers.isNotEmpty)
            _notice(blockers.whereType<String>().take(3).join(' · ')),
          ExpansionTile(tilePadding: EdgeInsets.zero, childrenPadding: EdgeInsets.zero,
            title: const Text('Risk, rooms & receipts', style: TextStyle(color: _text, fontSize: 13)),
            children: [
          _line('Risk policy version', _value(risk['policyVersion'])),
          _line('Owner approval record', approval is Map ? 'Present · see blockers' : 'Not recorded'),
          _line('Reserved virtual cash', _cash(risk['reservedPaise'])),
          _line('Conservative gross exposure (INR)', _value(risk['markedGrossInr'])),
          if (approval is Map) ...[
            _line('Approved gross cap', _cash(approval['maxAccountGrossPaise'])),
            _line('Approved sector cap (%)', _value(approval['maxSectorPercent'])),
          ],
          if (risk['sectorExposureInr'] is Map)
            for (final entry in (risk['sectorExposureInr'] as Map).entries.take(10))
              _line('Sector: ${entry.key} (INR)', _value(entry.value)),
          if (rooms.isEmpty) _notice('No funded PAPER rooms reported'),
          if (data['roomsTruncated'] == true) _notice('Room coverage is incomplete'),
          for (final room in rooms.take(10)) ...[
            _line(_value(room['name']), room['paused'] == true ? 'Paused' : 'Not paused'),
            _line('Automatic trades · open / closed', '${_value(room['openTrades'])} / ${_value(room['closedTrades'])}'),
            _line('Available / reserved', '${_cash(room['availablePaise'])} / ${_cash(room['reservedPaise'])}'),
          ],
          if (rooms.isNotEmpty) DropdownButton<String>(
            isExpanded: true,
            dropdownColor: MindPalette.card,
            style: const TextStyle(color: _text),
            value: rooms.any((r) => r['roomId'] == _room) ? _room : null,
            hint: const Text('Select room for trade receipts', style: TextStyle(color: _muted)),
            items: [for (final room in rooms)
              if (room['roomId'] is String) DropdownMenuItem<String>(
                value: room['roomId'] as String, child: Text(_value(room['name']), overflow: TextOverflow.ellipsis))],
            onChanged: _loading?null:(room) { setState(() { _room = room; _reload(); }); },
          ),
          if (lifecycle is Map) ...[
            _line('Wallet cash & realized P&L audit', lifecycle['walletCashAndPnlMatched'] == true ? 'Matched' : 'Not matched'),
            _line('Recorded automatic trades', _value(lifecycle['totalTrades'])),
            if (lifecycle['truncated'] == true) _notice('Showing latest receipts only'),
            if (lifecycle['receipts'] is List)
              for (final receipt in (lifecycle['receipts'] as List).whereType<Map>()) ...[
                const Divider(color: MindPalette.border),
                _line('Instrument ${_value(receipt['instrumentId'])}', '${_value(receipt['state'])} · qty ${_value(receipt['quantity'])}'),
                _line('Entry / exit price', '${_value(receipt['entryPrice'])} / ${_value(receipt['exitPrice'])}'),
                _line('Exit reason', _value(receipt['exitReason'])),
                _line('Simulated / expected fees', '${_cash(receipt['simulatedFeesPaise'])} / ${_cash(receipt['expectedSimulatorFeesPaise'])}'),
                _line('Realized PAPER P&L', _cash(receipt['realizedPnlPaise'])),
                if (receipt['blockers'] is List && (receipt['blockers'] as List).isNotEmpty)
                  _notice((receipt['blockers'] as List).whereType<String>().join(' · ')),
              ],
          ],
          _notice('Observation only. No order authorization or LIVE money.'),
            ],
          ),
        ]);
      }),
    ]))),
  );
}
