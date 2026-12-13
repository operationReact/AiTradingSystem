import 'package:flutter/material.dart';
import '../data/mind_paper_portfolio_repository.dart';

class MindDecisionReceipt {
  const MindDecisionReceipt(this.id, this.symbol, this.strategy, this.direction,
      this.provider, this.freshness, this.expiresAt);
  final String id, symbol, strategy, direction, provider, freshness;
  final DateTime expiresAt;
  static final uuid = RegExp(r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$');
  static List<MindDecisionReceipt> parse(Object? raw) {
    if (raw is! Map || raw['orderDispatchAuthorized'] != false || raw['decisions'] is! List ||
        DateTime.tryParse('${raw['asOf']}') == null) {
      throw const FormatException('Invalid decision evidence');
    }
    final rows = raw['decisions'] as List;
    if (rows.length > 100) throw const FormatException('Too many decisions');
    final seen = <String>{};
    return List.unmodifiable(rows.map((row) {
      if (row is! Map || row['posture'] != 'RESEARCH_ONLY' ||
          row['orderDispatchAuthorized'] != false || row['observation'] is! Map ||
          !const ['UNEXPIRED','EXPIRED','FUTURE'].contains(row['freshness'])) {
        throw const FormatException('Invalid research posture');
      }
      final o = row['observation'] as Map;
      final expiry = DateTime.tryParse('${o['expiresAt']}');
      if (o['signalId'] is! String || !uuid.hasMatch(o['signalId'] as String) ||
          o['symbol'] is! String || o['strategyId'] is! String ||
          !const ['LONG','SHORT'].contains(o['direction']) || o['provider'] is! String || expiry == null) {
        throw const FormatException('Invalid research observation');
      }
      if (!seen.add(o['signalId'] as String)) {
        throw const FormatException('Duplicate research observation');
      }
      return MindDecisionReceipt(o['signalId'] as String, o['symbol'] as String,
          o['strategyId'] as String, o['direction'] as String, o['provider'] as String,
          row['freshness'] as String, expiry.toUtc());
    }));
  }
}

class MindQualificationReceipt {
  const MindQualificationReceipt(this.signal, this.room, this.broker, this.destination,
      this.certified, this.reasons, this.asOf);
  final String signal, room, broker, destination;
  final bool certified;
  final List<String> reasons;
  final DateTime asOf;
  factory MindQualificationReceipt.parse(Object? raw, String signal, String room) {
    if (raw is! Map || raw['signalId'] != signal || raw['roomId'] != room ||
        raw['orderDispatchAuthorized'] != false || raw['selectedBroker'] is! String ||
        raw['destination'] is! String || raw['paperCertificationPresent'] is! bool ||
        raw['blockers'] is! List) {
      throw const FormatException('Invalid qualification response');
    }
    final reasons = raw['blockers'] as List;
    final at = DateTime.tryParse('${raw['asOf']}');
    if (at == null || reasons.any((r) => r is! String)) {
      throw const FormatException('Invalid qualification evidence');
    }
    return MindQualificationReceipt(signal, room, raw['selectedBroker'] as String,
      raw['destination'] as String, raw['paperCertificationPresent'] as bool,
      List.unmodifiable(reasons.cast<String>()), at.toUtc());
  }
}

/// Explicit room and signal selection; no implicit dispatch or order button.
class MindLiveQualificationPanel extends StatefulWidget {
  const MindLiveQualificationPanel({required this.loadDecisions, required this.qualify,
    required this.rooms, super.key});
  final Future<Object?> Function() loadDecisions;
  final Future<Object?> Function(String signal, String room) qualify;
  final List<MindPaperRoomSummary> rooms;
  @override
  State<MindLiveQualificationPanel> createState() => _MindLiveQualificationPanelState();
}

class _MindLiveQualificationPanelState extends State<MindLiveQualificationPanel> {
  static const _text = Color(0xFFEAF4F8), _muted = Color(0xFF8EA7B8),
      _amber = Color(0xFFFFB547), _cyan = Color(0xFF00CFFF);
  late Future<List<MindDecisionReceipt>> _decisions;
  Future<MindQualificationReceipt>? _plan;
  String? _room, _signal;
  @override
  void initState() { super.initState(); _reload(); }
  @override
  void didUpdateWidget(covariant MindLiveQualificationPanel oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.rooms.any((r) => r.roomId == _room && !r.paused && r.availableCashPaise > 0)) {
      _room = null;
      _plan = null;
    }
  }
  void _reload() {
    _signal = null;
    _plan = null;
    _decisions = Future.sync(widget.loadDecisions).timeout(const Duration(seconds:10))
        .then(MindDecisionReceipt.parse);
  }
  void _qualify(String signal, String room) {
    setState(() {
      _plan = Future.sync(() => widget.qualify(signal, room)).timeout(const Duration(seconds:10))
          .then((raw) => MindQualificationReceipt.parse(raw, signal, room));
    });
  }

  @override
  Widget build(BuildContext context) {
    final rooms = widget.rooms.where((r) => !r.paused && r.availableCashPaise > 0 &&
        MindDecisionReceipt.uuid.hasMatch(r.roomId)).toList();
    final room = rooms.any((r) => r.roomId == _room) ? _room : null;
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      Row(children: [
        const Expanded(child: Text('Research → execution qualification',
          style: TextStyle(color: _text, fontWeight: FontWeight.w800))),
        IconButton(onPressed: () => setState(_reload), tooltip: 'Refresh research decisions',
          icon: const Icon(Icons.refresh, color: _cyan)),
      ]),
      const Text('Read-only preflight. No orders are dispatched.', style: TextStyle(color: _amber)),
      const SizedBox(height: 8),
      DropdownButton<String>(isExpanded: true, value: room, dropdownColor: const Color(0xFF102330),
        hint: const Text('Select a funded PAPER room', style: TextStyle(color: _muted)),
        style: const TextStyle(color: _text),
        items: [for (final r in rooms) DropdownMenuItem(value:r.roomId, child:Text(r.name, overflow:TextOverflow.ellipsis))],
        onChanged: (v) => setState(() { _room = v; _plan = null; })),
      FutureBuilder<List<MindDecisionReceipt>>(future:_decisions, builder:(context,snapshot) {
        if (snapshot.connectionState != ConnectionState.done) {
          return const Text('Loading research ledger', style:TextStyle(color:_muted));
        }
        final rows = snapshot.data;
        if (snapshot.hasError || rows == null) {
          return const Text('Research evidence unavailable', style:TextStyle(color:_amber));
        }
        if (rows.isEmpty) return const Text('No display-authorized research observations returned.', style:TextStyle(color:_muted));
        final selected = rows.where((r) => r.id == _signal).firstOrNull;
        return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children:[
          DropdownButton<String>(isExpanded:true,value:selected?.id,dropdownColor:const Color(0xFF102330),
            hint:const Text('Select a research observation',style:TextStyle(color:_muted)),
            style:const TextStyle(color:_text),
            items:[for(final d in rows) DropdownMenuItem(value:d.id,child:Text('${d.symbol} · ${d.strategy} · ${d.direction}',overflow:TextOverflow.ellipsis))],
            onChanged:(v)=>setState((){_signal=v;_plan=null;})),
          if(selected!=null) ...[
            Text('Source: ${selected.provider} · Server freshness: ${selected.freshness}',style:const TextStyle(color:_muted)),
            Text('Expires (UTC): ${selected.expiresAt.toIso8601String()}',style:const TextStyle(color:_muted)),
          ],
          OutlinedButton(onPressed:room==null||selected==null?null:()=>_qualify(selected.id,room),
            child:const Text('Check execution qualification')),
        ]);
      }),
      if(_plan!=null) FutureBuilder<MindQualificationReceipt>(future:_plan,builder:(context,snapshot){
        if(snapshot.connectionState!=ConnectionState.done) {
          return const Text('Checking server gates',style:TextStyle(color:_muted));
        }
        final p=snapshot.data;
        if(snapshot.hasError||p==null) {
          return const Text('Qualification unavailable',style:TextStyle(color:_amber));
        }
        return Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Text('Selected broker: ${p.broker}',style:const TextStyle(color:_text)),
          Text('Destination: ${p.destination}',style:const TextStyle(color:_text)),
          Text('Registry PAPER certification: ${p.certified?"Present":"Not present"}',style:const TextStyle(color:_text)),
          Text('Checked (UTC): ${p.asOf.toIso8601String()}',style:const TextStyle(color:_muted)),
          const Text('Dispatch not authorized',style:TextStyle(color:_amber,fontWeight:FontWeight.w700)),
          for(final reason in p.reasons) Text(reason,style:const TextStyle(color:_amber)),
        ]);
      }),
    ]);
  }
}
