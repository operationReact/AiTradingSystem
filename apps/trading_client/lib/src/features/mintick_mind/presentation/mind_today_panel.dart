import 'dart:async';
import 'package:flutter/material.dart';
import '../data/mind_fno_auto_paper_repository.dart';
import 'mind_fno_worker_summary.dart';
import 'mind_live_command_center.dart' show MindLiveSnapshot;
import 'mind_live_format.dart';
import 'mind_widgets.dart';

/// Compact customer overview. All observations come from existing owner-scoped
/// endpoints; a missing verdict, rank, or quote is never invented.
class MindTodayPanel extends StatefulWidget {
  const MindTodayPanel({required this.options,required this.loadRuntime,
    required this.loadIdeas,required this.onNavigate,super.key});
  final MindFnoAutoPaperRepository? options;
  final Future<Object?> Function() loadRuntime,loadIdeas;
  final ValueChanged<String> onNavigate;
  @override
  State<MindTodayPanel> createState()=>_MindTodayPanelState();
}

class _MindTodayPanelState extends State<MindTodayPanel> with WidgetsBindingObserver {
  MindLiveSnapshot? _runtime;
  FnoOptionsIntelligence? _intel;
  Map<String,dynamic>? _ideas;
  DateTime? _ideasAt;
  bool _runtimeFailed=false,_intelFailed=false,_ideasFailed=false,_visible=true;
  bool _runtimeBusy=false,_intelBusy=false,_ideasBusy=false;
  Timer? _timer;
  int _generation=0,_ticks=0;
  @override
  void initState(){
    super.initState();WidgetsBinding.instance.addObserver(this);_start();
  }
  void _start(){
    _timer?.cancel();_refreshRuntime();_refreshIntel();_refreshIdeas();
    _timer=Timer.periodic(const Duration(seconds:5),(_){
      if(!mounted||!_visible||ModalRoute.of(context)?.isCurrent==false)return;
      _ticks++;_refreshRuntime();
      if(_ticks%3==0)_refreshIntel();
      if(_ticks%12==0)_refreshIdeas();
    });
  }
  @override
  void didChangeAppLifecycleState(AppLifecycleState state){
    _visible=state==AppLifecycleState.resumed;
    if(_visible){_start();}else{
      _timer?.cancel();_generation++;
      _runtimeBusy=false;_intelBusy=false;_ideasBusy=false;
      if(mounted)setState((){_runtime=null;_intel=null;_ideas=null;_ideasAt=null;});
    }
  }
  @override
  void dispose(){_generation++;_timer?.cancel();WidgetsBinding.instance.removeObserver(this);super.dispose();}
  Future<void> _refreshRuntime() async {
    if(_runtimeBusy||!_visible)return;
    _runtimeBusy=true;final g=_generation;
    try{
      final value=MindLiveSnapshot.parse(await widget.loadRuntime().timeout(const Duration(seconds:8)));
      if(mounted&&g==_generation)setState((){_runtime=value;_runtimeFailed=false;});
    }catch(_){if(mounted&&g==_generation)setState(()=>_runtimeFailed=true);}
    finally{if(g==_generation)_runtimeBusy=false;}
  }
  Future<void> _refreshIntel() async {
    final repo=widget.options;
    if(repo is! MindFnoIntelligenceRepository||_intelBusy||!_visible)return;
    _intelBusy=true;final g=_generation;
    try{
      final value=await (repo as MindFnoIntelligenceRepository).intelligence().timeout(const Duration(seconds:8));
      if(mounted&&g==_generation)setState((){_intel=value;_intelFailed=false;});
    }catch(_){if(mounted&&g==_generation)setState(()=>_intelFailed=true);}
    finally{if(g==_generation)_intelBusy=false;}
  }
  Future<void> _refreshIdeas() async {
    if(_ideasBusy||!_visible)return;
    _ideasBusy=true;final g=_generation;
    try{
      final data=await widget.loadIdeas().timeout(const Duration(seconds:8));
      if(data is! Map<String,dynamic>||data['rows'] is! List)throw const FormatException('Invalid idea response');
      if(mounted&&g==_generation)setState((){_ideas=data;_ideasAt=DateTime.now();_ideasFailed=false;});
    }catch(_){if(mounted&&g==_generation)setState(()=>_ideasFailed=true);}
    finally{if(g==_generation)_ideasBusy=false;}
  }
  String _num(num? v,{String suffix=''})=>v==null?'—':'${v.toStringAsFixed(1)}$suffix';
  Widget _metric(String label,String value)=>Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
    Text(label,style:const TextStyle(color:MindPalette.muted,fontSize:11)),
    const SizedBox(height:3),
    Text(value,maxLines:1,overflow:TextOverflow.ellipsis,style:const TextStyle(color:MindPalette.text,fontSize:17,fontWeight:FontWeight.w800)),
  ]));
  String _human(Object? x)=>x is String?x.replaceAll('_',' '):'Unavailable';
  @override
  Widget build(BuildContext context){
    final now=DateTime.now();
    final r=_runtime;
    final runtimeFresh=_visible&&!_runtimeFailed&&r?.freshAt(now)==true;
    final streaming=runtimeFresh&&r?.streaming==true;
    final workerLabel=runtimeFresh?r?.automaticResearchLabel(now):null;
    final i=_intel;
    final at=i?.at;
    final fresh=_visible&&!_intelFailed&&at!=null&&now.difference(at).abs()<=const Duration(seconds:45);
    final regime=fresh&&i?.regime!='UNAVAILABLE'?_human(i?.regime):'Not verified';
    final rows=(_ideas?['rows'] as List? ?? const []).whereType<Map>().where((row)=>row['symbol'] is String).take(3).toList();
    final ideasStale=_ideasFailed||_ideasAt==null||now.difference(_ideasAt!)>const Duration(minutes:2);
    return Center(child:ConstrainedBox(constraints:const BoxConstraints(maxWidth:920),child:ListView(
      key:const PageStorageKey('mind-today-scroll'),padding:const EdgeInsets.fromLTRB(12,10,12,20),children:[
        MindPanel(highlight:true,child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Row(children:[
            const Expanded(child:Text('Market outlook',style:TextStyle(color:MindPalette.text,fontSize:15,fontWeight:FontWeight.w800))),
            MindTag(streaming?'Streaming':runtimeFresh?'Feed ${_human(r?.state).toLowerCase()}':'Feed unverified',color:streaming?MindPalette.mint:MindPalette.yellow),
          ]),
          const SizedBox(height:8),
          Text(regime,key:const ValueKey('mind-today-regime'),style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w800,fontSize:23)),
          const Text('NIFTY options regime · not an equity-market verdict',style:TextStyle(color:MindPalette.muted,fontSize:11)),
          const SizedBox(height:11),
          Row(children:[
            _metric('India VIX',_num(fresh?i?.vix:null)),
            _metric('ATM IV',_num(fresh?i?.atmIv:null,suffix:'%')),
            _metric('IV rank',_num(fresh?i?.ivRank:null,suffix:'%')),
          ]),
          const SizedBox(height:8),
          Text(runtimeFresh?'Feed checked: ${r?.provider??'Not reported'} · ${mindMarketTime(r!.asOf)}':'Awaiting current market evidence',
            style:const TextStyle(color:MindPalette.muted,fontSize:11)),
          if(workerLabel!=null) ...[
            const SizedBox(height:4),
            Text(workerLabel,style:const TextStyle(color:MindPalette.muted,fontSize:11)),
          ],
        ])),
        const SizedBox(height:10),
        MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Row(children:[
            const Expanded(child:Text('Top swing ideas',style:TextStyle(color:MindPalette.text,fontWeight:FontWeight.w800,fontSize:15))),
            TextButton(onPressed:()=>widget.onNavigate('ideas'),child:const Text('All ideas')),
          ]),
          Text(ideasStale?'Stored Trendlyne research · unavailable or last known':'Stored Trendlyne re-ranking · research only',
            style:TextStyle(color:ideasStale?MindPalette.yellow:MindPalette.muted,fontSize:11)),
          if(rows.isEmpty) const Padding(padding:EdgeInsets.symmetric(vertical:8),child:Text('No available ranked candidates.',style:TextStyle(color:MindPalette.muted,fontSize:12))),
          for(final row in rows) ...[
            const Divider(color:MindPalette.border,height:12),
            Wrap(crossAxisAlignment:WrapCrossAlignment.center,spacing:7,runSpacing:4,children:[
              Text('${row['symbol']}',style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
              if(row['rank'] is num) Text('#${row['rank']}',style:const TextStyle(color:MindPalette.text,fontSize:12)),
              Text(row['originalRank'] is num?'was #${row['originalRank']}':'',style:const TextStyle(color:MindPalette.muted,fontSize:11)),
              MindTag(_human(row['effectOnRanking']),color:row['effectOnRanking']=='PROMOTED'?MindPalette.mint:row['effectOnRanking']=='DEMOTED'?MindPalette.yellow:MindPalette.muted),
            ]),
          ],
        ])),
        const SizedBox(height:10),
        if(widget.options!=null) MindFnoWorkerSummary(repository:widget.options!,onDetails:()=>widget.onNavigate('auto-options'))
        else const MindEmptyState('Options worker status unavailable'),
        const SizedBox(height:10),
        MindPanel(onTap:()=>widget.onNavigate('assistant'),child:const Row(children:[
          Icon(Icons.forum_outlined,color:MindPalette.mint,size:21),SizedBox(width:10),
          Expanded(child:Text('Ask Mind about your recorded data',style:TextStyle(color:MindPalette.text,fontWeight:FontWeight.w600,fontSize:13))),
          Icon(Icons.chevron_right,color:MindPalette.muted),
        ])),
      ],
    )));
  }
}
