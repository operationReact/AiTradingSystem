import 'dart:async';
import 'package:flutter/material.dart';

/// Low-frequency evidence polling is separate from the two-second feed monitor.
/// No paid provider request is made by this read.
class MindResearchRuntimeEvidencePanel extends StatefulWidget {
  const MindResearchRuntimeEvidencePanel({required this.load, super.key});
  final Future<Object?> Function() load;
  @override
  State<MindResearchRuntimeEvidencePanel> createState() => _MindResearchRuntimeEvidencePanelState();
}

class _MindResearchRuntimeEvidencePanelState extends State<MindResearchRuntimeEvidencePanel>
    with WidgetsBindingObserver {
  static const _text=Color(0xFFEAF4F8), _muted=Color(0xFF8EA7B8), _amber=Color(0xFFFFB547);
  Timer? _timer;
  Map<String,dynamic>? _data;
  bool _busy=false, _error=false, _visible=true;
  int _generation=0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _start();
  }
  void _start() {
    _timer?.cancel();
    unawaited(_refresh());
    _timer=Timer.periodic(const Duration(seconds:30), (_) {
      if(mounted) setState(() {});
      unawaited(_refresh());
    });
  }
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible=state==AppLifecycleState.resumed;
    if(_visible) {
      _start();
    } else {
      _timer?.cancel();
      _generation++;
      _busy=false;
      if(mounted) setState(() {_data=null;});
    }
  }
  Future<void> _refresh() async {
    if(!mounted||!_visible||_busy)return;
    _busy=true;
    final generation=++_generation;
    try {
      final raw=await widget.load().timeout(const Duration(seconds:10));
      if(!mounted||generation!=_generation||!_visible)return;
      if(raw is! Map<String,dynamic>||raw['contractVersion']!='mind.research-runtime-evidence.v1'||
          raw['orderDispatchAuthorized']!=false||raw['strategies'] is! List||
          raw['signals'] is! Map||raw['delivery'] is! Map||
          DateTime.tryParse('${raw['asOf']}')==null) {
        throw const FormatException('Invalid research evidence');
      }
      setState(() {_data=raw;_error=false;});
    } catch (_) {
      if(mounted&&generation==_generation&&_visible) {
        setState(() {_data=null;_error=true;});
      }
    } finally {
      if(generation==_generation)_busy=false;
    }
  }
  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }
  bool _fresh(Map<String,dynamic> data) {
    final at=DateTime.tryParse('${data['asOf']}');
    if(at==null)return false;
    final age=DateTime.now().toUtc().difference(at.toUtc());
    return age>=const Duration(seconds:-5)&&age<=const Duration(seconds:75);
  }
  String _count(Object? value)=>value is int&&value>=0?'$value':'—';
  String _value(Object? value)=>value is String?value:'Not reported';
  Widget _line(String name,String value)=>Padding(
    padding:const EdgeInsets.symmetric(vertical:4),
    child:Row(children:[
      Expanded(child:Text(name,style:const TextStyle(color:_muted))),
      Flexible(child:Text(value,textAlign:TextAlign.end,style:const TextStyle(color:_text))),
    ]),
  );
  Widget _notice(String text)=>Text(text,style:const TextStyle(color:_amber));
  @override
  Widget build(BuildContext context) {
    final raw=_data;
    final data=raw!=null&&_fresh(raw)?raw:null;
    final signals=data?['signals'] as Map?;
    final delivery=data?['delivery'] as Map?;
    final reuse=data?['reuse'] as Map?;
    final enrichment=data?['enrichment'] as Map?;
    return Container(
      margin:const EdgeInsets.only(top:10,bottom:10),padding:const EdgeInsets.all(14),
      decoration:BoxDecoration(color:const Color(0xFF102330),borderRadius:BorderRadius.circular(12)),
      child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
        Row(children:[
          const Expanded(child:Text('Research & delivery evidence',
            style:TextStyle(color:_text,fontSize:16,fontWeight:FontWeight.w800))),
          IconButton(onPressed:()=>unawaited(_refresh()),tooltip:'Refresh research evidence',
            icon:const Icon(Icons.refresh,color:_text)),
        ]),
        if(data==null)
          _notice(_error?'Research evidence unavailable':raw==null?'Loading research evidence':'Research evidence stale')
        else ...[
          _line('Snapshot (UTC)',_value(data['asOf'])),
          for(final row in (data['strategies'] as List).whereType<Map>()) ...[
            const Divider(color:Color(0xFF284553)),
            _line(_value(row['assetClass']),'Intraday registry'),
            _line('Registered / in scope','${_count(row['registered'])} / ${_count(row['intradayScope'])}'),
            _line('Data ready',_count(row['dataReady'])),
            _line('Evaluation completed',_count(row['evaluationCompleted'])),
            _line('Unexpired certification flags',_count(row['currentCertified'])),
            _line('PAPER / LIVE readiness flags','${_count(row['paperReadyFlags'])} / ${_count(row['liveReadyFlags'])}'),
          ],
          const Divider(color:Color(0xFF284553)),
          _line('Persisted research observations · 24h',_count(signals?['observations'])),
          _line('Distinct instruments / strategies','${_count(signals?['distinctInstruments'])} / ${_count(signals?['distinctStrategies'])}'),
          _line('Unexpired observations',_count(signals?['unexpired'])),
          _line('Active exact PAPER contract records',_count(data['activePaperContracts'])),
          _notice('Registry flags and contract records are not execution permission.'),
          const Divider(color:Color(0xFF284553)),
          _line('Trendlyne enrichment worker',_value(enrichment?['state'])),
          _line('Last worker check',_value(enrichment?['checkedAt'])),
          _line('Last batch metrics received / missing','${_count(enrichment?['receivedMetrics'])} / ${_count(enrichment?['missingMetrics'])}'),
          _line('Reused batches · process lifetime',_count(reuse?['reusedBatches'])),
          _line('Gateway attempts · process lifetime',_count(reuse?['providerAttempts'])),
          _line('Deferred recent attempts',_count(reuse?['deferredRecentAttempts'])),
          _line('Last acquisition',_value(reuse?['lastAcquiredAt'])),
          _notice('Acquisition is not provider data freshness; counters reset on process restart.'),
          const Divider(color:Color(0xFF284553)),
          _line('PostgreSQL delivery definitions',_count(delivery?['definitions'])),
          _line('Registered MM definitions',_count(delivery?['mmDefinitions'])),
          if(delivery?['mmDefinitions']==0)
            _notice('MM roadmap is not yet mapped into the delivery registry; no completion percentage inferred.'),
        ],
      ]),
    );
  }
}
