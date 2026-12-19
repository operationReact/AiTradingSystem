import 'dart:async';
import 'package:flutter/material.dart';
import '../data/mind_fno_auto_paper_repository.dart';
import '../data/mind_paper_cycle_repository.dart';
import '../data/mind_paper_journal_repository.dart';
import '../data/mind_paper_portfolio_repository.dart';
import '../data/mind_progress_repository.dart' hide MindPaperStage;
import 'mind_live_command_center.dart' show MindLiveSnapshot;
import 'mind_live_format.dart';
import 'mind_widgets.dart';
import 'mind_auto_options_screen.dart' show describeCycle;

enum MindTradingEngine {
  equityIntraday('Equity Intraday'), equitySwing('Equity Swing'),
  equityPositional('Equity Positional'), optionsIntraday('Options Intraday'),
  optionsPositional('Options Positional'), futuresIntraday('Futures Intraday'),
  futuresPositional('Futures Positional'), multibagger('Multibagger');
  const MindTradingEngine(this.label);
  final String label;
  bool get options => this == optionsIntraday || this == optionsPositional;
  bool get research => this == equitySwing || this == equityPositional || this == multibagger;
  static MindTradingEngine? forFocus(String? focus) => switch(focus) {
    'Intraday' => optionsIntraday, 'Swing' => optionsPositional, _ => null,
  };
}

/// Bounded, read-only observations. A missing receipt is never a rejected decision.
class MindDecisionReceipt {
  const MindDecisionReceipt({required this.at,required this.source,required this.symbol,
    required this.status,required this.reason,required this.action,required this.evidence,
    this.strategy,this.engine,this.net});
  final DateTime at;
  final String source,symbol,status,reason,action;
  final String? strategy;
  final MindTradingEngine? engine;
  final String? net;
  final Map<String,String> evidence;
}

String _human(String? s)=>s==null||s.isEmpty?'Not recorded':s.replaceAll('_',' ');
String _money(num? n)=>n==null?'—':'₹${n.toStringAsFixed(2)}';
String _cash(int? n)=>n==null?'—':formatPaise(n);
String _value(Object? v)=>v is String||v is num?'$v':'Not reported';
List<Map> _maps(Object? v)=>v is List?v.whereType<Map>().toList():<Map>[];

List<MindDecisionReceipt> mindForwardDecisions(Object? raw) {
  if(raw is! Map || raw['contractVersion']!='mind.equity-forward-receipts.v1' ||
      raw['liveMoney']!=false || raw['orderDispatchAuthorized']!=false ||
      raw['receipts'] is! List || raw['truncated'] is! bool ||
      DateTime.tryParse('${raw['asOf']}')==null) {
    throw const FormatException('Unverified equity receipt contract');
  }
  final out=<MindDecisionReceipt>[];
  if((raw['receipts'] as List).any((r)=>r is! Map))throw const FormatException('Invalid receipt list');
  for(final r in _maps(raw['receipts'])){
    final entry=DateTime.tryParse('${r['entryAt']}'),exit=DateTime.tryParse('${r['exitAt']}');
    if(entry==null||r['signalId'] is! String||r['strategy'] is! String||r['symbol'] is! String ||
        (r['exitAt']!=null&&(exit==null||r['exitReason'] is! String||r['netPnl'] is! num||!(r['netPnl'] as num).isFinite||exit.isBefore(entry)))) {
      throw const FormatException('Invalid equity simulation receipt');
    }
    final evidence=<String,String>{
      'Signal receipt':_value(r['signalId']),'Direction':_value(r['direction']),
      'Provider':_value(r['provider']),'Signal recorded':mindMarketTime(DateTime.tryParse('${r['signalAt']}')),
      'Signal expiry':mindMarketTime(DateTime.tryParse('${r['expiresAt']}')),
      'Evaluator revision':_value(r['evaluatorRevision']),
      'Model':'One-share forward simulation; estimated costs; no wallet order',
    };
    out.add(MindDecisionReceipt(at:entry,source:'Equity forward simulation',symbol:r['symbol'] as String,
      strategy:r['strategy'] as String,engine:MindTradingEngine.equityIntraday,status:'SIMULATED ENTRY',
      action:'Entry',reason:'Recorded research signal became a virtual entry. Individual gate measurements were not retained.',
      evidence:evidence));
    if(exit!=null){
      out.add(MindDecisionReceipt(at:exit,source:'Equity forward simulation',symbol:r['symbol'] as String,
        strategy:r['strategy'] as String,engine:MindTradingEngine.equityIntraday,status:'SIMULATED EXIT',
        action:'Exit',reason:_human(r['exitReason'] as String?),net:_money(r['netPnl'] as num?),
        evidence:{...evidence,'Entry time':mindMarketTime(entry),'Exit reason':_value(r['exitReason'])}));
    }
  }
  return out;
}

class _OptionRoomEvidence {
  const _OptionRoomEvidence(this.room,this.state,this.events,this.analytics,this.baskets,this.performance);
  final FnoPaperRoom room;
  final FnoPaperAutomationState? state;
  final List<FnoPaperCycleEvent>? events;
  final FnoStrategyAnalytics? analytics;
  final List<FnoOpenBasket>? baskets;
  final List<FnoPaperStrategyPerformance>? performance;
  bool get partial=>state==null||events==null||analytics==null||baskets==null||performance==null;
}

/// One workspace keeps filters and data stable between the five product tabs.
/// It only reads existing owner-scoped PAPER endpoints and never submits orders.
class MindIntelligenceWorkspace extends StatefulWidget {
  const MindIntelligenceWorkspace({required this.route,required this.load,required this.options,
    required this.portfolio,required this.journal,required this.progress,required this.onNavigate,super.key});
  final String route;
  final Future<Object?> Function(String path) load;
  final MindFnoAutoPaperRepository? options;
  final MindPaperPortfolioRepository? portfolio;
  final MindPaperJournalRepository? journal;
  final MindProgressRepository? progress;
  final ValueChanged<String> onNavigate;
  @override
  State<MindIntelligenceWorkspace> createState()=>_MindIntelligenceWorkspaceState();
}

class _MindIntelligenceWorkspaceState extends State<MindIntelligenceWorkspace> with WidgetsBindingObserver {
  final Map<String,Object> _data={};
  final Set<String> _busy={},_failed={};
  final Map<String,DateTime> _checked={};
  bool _visible=true;
  int _generation=0,_tick=0,_shown=40;
  Timer? _timer;
  String _decisionFilter='All',_strategyFilter='All',_query='';
  MindTradingEngine? _decisionEngine;
  MindLiveSnapshot? get _runtime=>_data['runtime'] as MindLiveSnapshot?;
  Map? get _research=>_data['research'] as Map?;
  Map? get _forward=>_data['forward'] as Map?;
  MindPaperPortfolio? get _portfolio=>_data['portfolio'] as MindPaperPortfolio?;
  MindPaperJournal? get _journal=>_data['journal'] as MindPaperJournal?;
  MindProgressSnapshot? get _registry=>_data['registry'] as MindProgressSnapshot?;
  FnoOptionsIntelligence? get _intel=>_data['intel'] as FnoOptionsIntelligence?;
  List<_OptionRoomEvidence>? get _rooms=>_data['rooms'] as List<_OptionRoomEvidence>?;
  List<Map> get _equityRows=>_maps(_research?['experimentalPaper']);
  MindTradingEngine? get _engine=>MindTradingEngine.values.where((e)=>widget.route=='engine-${e.name}').firstOrNull;

  @override
  void initState(){super.initState();WidgetsBinding.instance.addObserver(this);_start();}
  void _start(){
    _timer?.cancel();_refresh(runtime:true,heavy:true,registry:true);
    _timer=Timer.periodic(const Duration(seconds:5),(_){
      if(!mounted||!_visible||ModalRoute.of(context)?.isCurrent==false)return;
      _tick++;_refresh(runtime:true,heavy:_tick%6==0,registry:_tick%24==0);
    });
  }
  @override
  void didChangeAppLifecycleState(AppLifecycleState state){
    _visible=state==AppLifecycleState.resumed;
    if(_visible){_start();}else{
      _timer?.cancel();_generation++;_busy.clear();
      if(mounted)setState(()=>_failed.addAll(_data.keys));
    }
  }
  @override
  void dispose(){_timer?.cancel();_generation++;WidgetsBinding.instance.removeObserver(this);super.dispose();}
  Future<void> _read<T extends Object>(String key,Future<T> Function() load) async {
    if(!_visible||_busy.contains(key))return;
    _busy.add(key);final g=_generation;
    try{
      final result=await load().timeout(const Duration(seconds:12));
      if(mounted&&_visible&&g==_generation){
        setState((){
          _data[key]=result;_checked[key]=DateTime.now();_failed.remove(key);
        });
      }
    }catch(_){
      if(mounted&&g==_generation)setState(()=>_failed.add(key));
    }finally{if(g==_generation)_busy.remove(key);}
  }
  Future<T?> _optional<T>(Future<T> Function() call) async {
    try{return await call().timeout(const Duration(seconds:8));}catch(_){return null;}
  }
  Future<List<_OptionRoomEvidence>> _loadRooms(MindFnoAutoPaperRepository repo) async {
    final rooms=await repo.rooms();
    if(rooms.length>10)throw const FormatException('Room coverage exceeds bounded workspace');
    return Future.wait(rooms.map((r)async{
      final values=await Future.wait<Object?>([
        _optional(()=>repo.state(r.id)),_optional(()=>repo.history(r.id)),
        if(repo is MindFnoStrategyAnalyticsRepository)
          _optional(()=>(repo as MindFnoStrategyAnalyticsRepository).strategyAnalytics(r.id))
        else Future<Object?>.value(null),
        if(repo is MindFnoOpenBasketRepository)
          _optional(()=>(repo as MindFnoOpenBasketRepository).openBaskets(r.id))
        else Future<Object?>.value(null),
        _optional(()=>repo.performance(r.id)),
      ]);
      return _OptionRoomEvidence(r,values[0] as FnoPaperAutomationState?,values[1] as List<FnoPaperCycleEvent>?,
        values[2] as FnoStrategyAnalytics?,values[3] as List<FnoOpenBasket>?,values[4] as List<FnoPaperStrategyPerformance>?);
    }));
  }
  void _refresh({required bool runtime,required bool heavy,required bool registry}){
    if(runtime)unawaited(_read('runtime',()async=>MindLiveSnapshot.parse(await widget.load('live-processing'))));
    if(heavy){
      unawaited(_read('research',()async{
        final r=await widget.load('research-runtime-evidence');
        if(r is! Map||r['contractVersion']!='mind.research-runtime-evidence.v1'||
            r['orderDispatchAuthorized']!=false||r['signals'] is! Map||
            r['experimentalPaperModel']!='FORWARD_ONE_SHARE_V1_30D_ESTIMATED_COSTS'||r['experimentalPaper'] is! List){
          throw const FormatException('Invalid research evidence');
        }
        if((r['experimentalPaper'] as List).any((row)=>row is! Map||
            ['entries','closed','open','wins'].any((k)=>row[k] is! int||(row[k] as int)<0)||
            (row['netPnlPerShareSum']!=null&&(row['netPnlPerShareSum'] is! num||!(row['netPnlPerShareSum'] as num).isFinite)))){
          throw const FormatException('Invalid equity strategy aggregates');
        }
        return r;
      }));
      unawaited(_read('forward',()async {
        final r=await widget.load('equity-forward-receipts');
        mindForwardDecisions(r);
        return r as Map;
      }));
      for(final view in ['swing','multibagger']) {
        unawaited(_read(view,()async {
          final result=await widget.load('trendlyne/$view');
          if(result is! Map||result['rows'] is! List)throw const FormatException('Invalid stored research');
          return result;
        }));
      }
      if(widget.portfolio!=null)unawaited(_read('portfolio',widget.portfolio!.load));
      if(widget.journal!=null)unawaited(_read('journal',widget.journal!.load));
      final repo=widget.options;
      if(repo!=null)unawaited(_read('rooms',()=>_loadRooms(repo)));
      if(repo is MindFnoIntelligenceRepository){
        unawaited(_read('intel',(repo as MindFnoIntelligenceRepository).intelligence));
      }
    }
    if(registry&&widget.progress!=null)unawaited(_read('registry',widget.progress!.load));
  }
  List<_OptionRoomEvidence> _engineRooms(MindTradingEngine e)=>(_rooms??[])
      .where((r)=>MindTradingEngine.forFocus(r.room.focus)==e).toList();
  bool _fresh(String key,[int seconds=75]) {
    final checked=_checked[key];
    return _visible&&!_failed.contains(key)&&checked!=null&&DateTime.now().difference(checked)<=Duration(seconds:key=='registry'?150:seconds);
  }
  String _source(String key)=>_fresh(key)?'Recorded source':
    _data.containsKey(key)?'Last known · refresh unavailable':_failed.contains(key)?'Unavailable':'Awaiting evidence';
  num? _sumEquity(String key){
    if(_research==null)return null;
    if(_equityRows.any((r)=>r[key] is! num))return null;
    return _equityRows.fold<num>(0,(n,r)=>n+(r[key] as num));
  }
  num? get _equityNet {
    if(_research==null||_sumEquity('closed')==null)return null;
    if(_equityRows.any((r)=>(r['closed'] is num&&(r['closed'] as num)>0)&&r['netPnlPerShareSum'] is! num))return null;
    return _equityRows.fold<num>(0,(n,r)=>n+(r['netPnlPerShareSum'] is num?r['netPnlPerShareSum'] as num:0));
  }
  String _engineStatus(MindTradingEngine e){
    if(e.options){
      if(!_fresh('rooms'))return _source('rooms');
      final rows=_engineRooms(e);
      if(rows.isEmpty)return 'No funded room reported';
      if(rows.any((r)=>r.state==null))return 'Worker state incomplete';
      final enabled=rows.where((r)=>r.state!.enabled).length;
      return '$enabled/${rows.length} enabled';
    }
    if(e==MindTradingEngine.equityIntraday){
      final r=_runtime;
      if(!_fresh('runtime',15)||r?.freshAt(DateTime.now())!=true)return 'Feed unverified';
      return r!.streaming?'Feed streaming':_human(r.state);
    }
    return e.research?'Research only · execution unverified':'Execution not verified';
  }
  Widget _caption(String s,{Color color=MindPalette.muted})=>Text(s,style:TextStyle(color:color,fontSize:11));
  Widget _heading(String s)=>Text(s,style:const TextStyle(color:MindPalette.text,fontSize:17,fontWeight:FontWeight.w800));
  Widget _line(String name,String value,{Color color=MindPalette.text})=>Padding(
    padding:const EdgeInsets.symmetric(vertical:3),child:Row(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Expanded(child:_caption(name)),const SizedBox(width:8),
      Flexible(child:Text(value,textAlign:TextAlign.end,style:TextStyle(color:color,fontSize:12,fontWeight:FontWeight.w600))),
    ]));
  Widget _panel(List<Widget> children)=>Padding(padding:const EdgeInsets.only(bottom:8),
    child:MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:children)));
  Widget _link(String label,String route)=>Align(alignment:Alignment.centerLeft,
    child:TextButton(onPressed:()=>widget.onNavigate(route),child:Text(label)));
  Widget _metric(String label,String value)=>Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
    _caption(label),const SizedBox(height:3),Text(value,maxLines:1,overflow:TextOverflow.ellipsis,style:const TextStyle(color:MindPalette.text,fontSize:18,fontWeight:FontWeight.w800)),
  ]));
  Widget _engineTile(MindTradingEngine e)=>Padding(padding:const EdgeInsets.only(bottom:6),child:MindPanel(
    onTap:()=>widget.onNavigate('engine-${e.name}'),child:Row(children:[
      Icon(e.options?Icons.show_chart:e.research?Icons.lightbulb_outline:Icons.auto_graph,color:MindPalette.mint,size:19),
      const SizedBox(width:9),Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Text(e.label,style:const TextStyle(color:MindPalette.text,fontSize:13,fontWeight:FontWeight.w700)),
        _caption(_engineStatus(e)),
      ])),const Icon(Icons.chevron_right,color:MindPalette.muted,size:18),
    ])));

  List<MindDecisionReceipt> _decisions(){
    final out=<MindDecisionReceipt>[];
    if(_forward!=null)out.addAll(mindForwardDecisions(_forward));
    for(final room in _rooms??<_OptionRoomEvidence>[]){
      for(final e in room.events??const <FnoPaperCycleEvent>[]){
        out.add(MindDecisionReceipt(at:e.at,source:'Options PAPER · ${room.room.name}',symbol:e.instrument??'No contract recorded',
          strategy:e.strategyId,engine:MindTradingEngine.forFocus(room.room.focus),status:_human(e.status),reason:describeCycle(e),
          action:switch(e.action){'ENTER'=>'Entry','EXIT'=>'Exit','ADJUST'=>'Adjustment',_=>e.status=='NO_TRADE'?'No trade':'Other'},
          net:e.realizedPnlPaise==null?null:_cash(e.realizedPnlPaise),
          evidence:{'Room':room.room.name,'Worker action':e.action,'Reason code':e.reason,
            'Fill receipt':e.fillId??'Not recorded','Cash after event':_cash(e.cashPaise),
            if(e.basketLegs.isNotEmpty)'Recorded basket legs':e.basketLegs.map((l)=>'${l.instrument} · ${l.type} · qty ${l.quantity}').join('\n')}));
      }
    }
    for(final c in _journal?.cycles??const <MindPaperCycle>[]){
      out.add(MindDecisionReceipt(at:c.createdAt,source:'Standard PAPER cycle',symbol:c.tradingSymbol,
        strategy:c.strategyCode,status:c.outcome.label,reason:c.reasons.isEmpty?'No reason recorded':c.reasons.map(_human).join(' · '),
        action:c.outcome==MindPaperOutcome.filled?'Fill':c.outcome==MindPaperOutcome.noEntry?'No trade':'Other',
        evidence:{'Cycle receipt':c.id,'Data source':c.dataLabel,'Interval':c.interval,
          'Order receipt':c.orderId??'Not recorded','Signal':_human(c.signalAction),
          for(final (index,stage) in c.stages.indexed) 'Check ${index+1} · ${stage.code}':'${stage.result} · ${stage.detail}'}));
    }
    out.sort((a,b)=>b.at.compareTo(a.at));return out;
  }
  void _decisionDetail(MindDecisionReceipt d){
    showModalBottomSheet<void>(context:context,isScrollControlled:true,backgroundColor:MindPalette.background,
      builder:(context)=>SafeArea(child:FractionallySizedBox(heightFactor:.84,child:ListView(
        padding:const EdgeInsets.all(16),children:[
          Row(children:[Expanded(child:_heading(d.symbol)),IconButton(onPressed:()=>Navigator.pop(context),icon:const Icon(Icons.close,color:MindPalette.text))]),
          _caption('${d.source} · ${mindMarketTime(d.at)}'),const SizedBox(height:8),
          _panel([_heading(d.status),_caption(d.strategy??'Strategy not recorded'),const SizedBox(height:8),
            const Text('Why this decision?',style:TextStyle(color:MindPalette.mint,fontWeight:FontWeight.w700)),
            Text(d.reason,style:const TextStyle(color:MindPalette.text,fontSize:13)),
            if(d.net!=null)_line('Recorded realized P&L',d.net!)]),
          _panel([_heading('Recorded evidence'),for(final x in d.evidence.entries)_line(x.key,x.value),
            _caption('Only stored receipts are shown. Missing historical checks are not reconstructed.')]),
        ],
      ))));
  }
  Widget _decisionTile(MindDecisionReceipt d)=>Padding(padding:const EdgeInsets.only(bottom:6),child:MindPanel(
    onTap:()=>_decisionDetail(d),child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Row(children:[Expanded(child:_caption(mindMarketTime(d.at))),Flexible(child:Text(d.status,textAlign:TextAlign.end,
        style:const TextStyle(color:MindPalette.mint,fontSize:10,fontWeight:FontWeight.w700)))]),
      Row(children:[Expanded(child:Text(d.symbol,style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w800))),
        const Icon(Icons.chevron_right,color:MindPalette.muted,size:17)]),
      _caption('${d.strategy??'Strategy not recorded'} · ${d.source}'),
      const SizedBox(height:3),Text(d.reason,maxLines:2,overflow:TextOverflow.ellipsis,
        style:const TextStyle(color:MindPalette.muted,fontSize:12)),
    ])));
  List<Widget> _ideaRows(String key){
    final rows=_maps((_data[key] as Map?)?['rows']);
    return [_caption('Stored Trendlyne research · ${_source(key)}'),
      if(rows.isEmpty)_caption('No available candidates reported.'),
      for(final row in rows.take(5))_line(_value(row['symbol']??row['tradingSymbol']),
        [if(row['rank']!=null)'#${row['rank']}',if(row['effectOnRanking'] is String)_human(row['effectOnRanking'] as String),
          if(row['score'] is num)'Score ${row['score']}'].join(' · ')),
      _link('Full research evidence','ideas')];
  }
  List<Widget> _overview(){
    final r=_runtime;
    final fresh=_fresh('runtime',15)&&r?.freshAt(DateTime.now())==true;
    final recent=_decisions();
    final intel=_intel,at=_intel?.at;
    final marketCurrent=_fresh('intel')&&at!=null&&DateTime.now().difference(at).abs()<=const Duration(seconds:75);
    return [
      _panel([Row(children:[const Icon(Icons.psychology_outlined,color:MindPalette.mint,size:25),const SizedBox(width:8),
        Expanded(child:_heading(fresh&&r?.streaming==true?'Market feed streaming':fresh?_human(r?.state):'Awaiting market evidence'))]),
        _caption(fresh?r?.automaticResearchLabel(DateTime.now())??'Automatic worker state not reported':'Feed snapshot not current'),
        const SizedBox(height:9),
        Row(children:[_metric('Fresh stocks',_value(fresh?r?.count('fresh','feed'):null)),_metric('Research signals · 24h',_value((_research?['signals'] as Map?)?['observations'])),_metric('Funded rooms',_value(_portfolio?.fundedRooms))]),
        _caption('Feed, research and account evidence are independent. ${_source('research')}')]),
      _panel([_heading('Options market outlook'),_line('NIFTY regime',marketCurrent?_human(intel?.regime):'Not current'),
        Row(children:[_metric('India VIX',_value(marketCurrent?intel?.vix:null)),_metric('ATM IV',_value(marketCurrent?intel?.atmIv:null)),_metric('IV rank',_value(marketCurrent?intel?.ivRank:null))]),
        _caption('Options regime, not an equity-market verdict · ${mindMarketTime(at)}')]),
      _panel([_heading('Swing research'),..._ideaRows('swing')]),
      _panel([_heading('Recorded results'),const SizedBox(height:6),
        _line('Equity simulation · 30d entries',_money(_equityNet)),_line('Funded PAPER wallet realized',_cash(_portfolio?.realizedPnlPaise)),
        _caption('Separate ledgers; never added together. ${_source('portfolio')}'),_link('Full results','results-hub')]),
      _heading('Trading engines'),const SizedBox(height:6),for(final e in MindTradingEngine.values)_engineTile(e),
      _heading('Latest decisions'),const SizedBox(height:6),
      if(recent.isEmpty)_panel([_caption('No available receipts · check source status')]),
      for(final d in recent.take(3))_decisionTile(d),_link('View decision timeline','decisions-hub'),
      _link('Ask Mind','assistant'),_link('Market research','market-research'),_link('Trading rooms','trading-rooms'),
    ];
  }
  List<Widget> _engines()=>[_heading('Engines'),_caption('Separate horizons, workers and evidence'),const SizedBox(height:8),
    for(final e in MindTradingEngine.values)_engineTile(e),
    if((_rooms??[]).any((r)=>MindTradingEngine.forFocus(r.room.focus)==null))_panel([_caption('Some returned option rooms do not report a recognised horizon.'),_link('All option rooms','auto-options')]),_link('Trading rooms','trading-rooms'),_link('Execution checks','execution')];

  List<Widget> _engineDetail(MindTradingEngine e){
    final recent=_decisions().where((d)=>d.engine==e).take(10);
    final rooms=_engineRooms(e);
    final intel=_intel,at=_intel?.at;
    return [
      _panel([_heading(e.label),_caption(_engineStatus(e)),const SizedBox(height:6),
        if(e==MindTradingEngine.equityIntraday)...[
          _line('Forward entries · 30d',_value(_sumEquity('entries'))),
          _line('Open / closed','${_value(_sumEquity('open'))} / ${_value(_sumEquity('closed'))}'),
          _line('Net simulated P&L',_money(_equityNet)),_caption('One share per signal, modeled costs, separate from wallets. ${_source('research')}'),
          _link('Stock scanner','scanner'),
        ]else if(e.options)...[
          _line('Market regime',_fresh('intel')&&at!=null&&DateTime.now().difference(at).abs()<const Duration(seconds:75)?_human(intel?.regime):'Not current'),
          _line('Room coverage',_source('rooms')),
          if(rooms.isEmpty)_caption('No matching funded option room reported.'),
          for(final room in rooms)...[
            const Divider(color:MindPalette.border),_heading(room.room.name),_line('Worker',room.state==null?'Unavailable':room.state!.enabled?'Enabled':'Disabled'),
            _line('Latest cycle',mindMarketTime(room.state?.lastRunAt)),_line('Decision',_human(room.state?.lastStatus)),
            _line('Reason',_human(room.state?.lastReason)),_line('Open baskets',_value(room.baskets?.length)),
            if(room.partial)_caption('One or more room sources unavailable',color:MindPalette.yellow),
          ],
          _link('Manage this options engine',e==MindTradingEngine.optionsIntraday?'options-intraday-control':'options-positional-control'),
          _link('Option chain','options-chain'),_link('Payoff builder','option-builder'),
        ]else if(e.research)...[
          _caption('No verified automatic execution lifecycle for this engine. Stored research remains available.'),
          if(e!=MindTradingEngine.equityPositional)..._ideaRows(e==MindTradingEngine.multibagger?'multibagger':'swing')
          else _link('Stored research ideas','ideas'),
        ]else ...[
          _caption('Automatic futures entry, fill and exit receipts are not verified. No running status or P&L is inferred.'),
          _link('Capability evidence','data-readiness'),
        ],
      ]),
      if(e.options)for(final room in rooms)for(final b in room.baskets??const <FnoOpenBasket>[])
        _panel([_heading(b.strategyId),_caption('${room.room.name} · ${b.underlying} · ${b.expiry}'),
          _line('Mark status',b.markStatus),_line('Unrealized PAPER P&L',_cash(b.unrealizedPaise)),
          for(final leg in b.legs)_line(leg.instrument,'${leg.quantity} · ${leg.type}')]),
      _heading('Recent recorded decisions'),const SizedBox(height:6),
      if(recent.isEmpty)_panel([_caption('No engine-specific receipt available. This is not proof of no activity.')]),
      for(final d in recent)_decisionTile(d),
      _link('View all decisions','decisions-hub'),
    ];
  }
  Widget _filters(List<String> labels,String value,ValueChanged<String> select)=>Padding(
    padding:const EdgeInsets.symmetric(vertical:7),child:SingleChildScrollView(scrollDirection:Axis.horizontal,
      child:Row(children:[for(final label in labels)Padding(padding:const EdgeInsets.only(right:5),
        child:ChoiceChip(label:Text(label,style:const TextStyle(fontSize:11)),selected:label==value,onSelected:(_)=>select(label)))])));
  List<Widget> _timeline(){
    final all=_decisions();
    final rows=all.where((d)=>(_decisionEngine==null||d.engine==_decisionEngine)&&(_decisionFilter=='All'||d.action==_decisionFilter)
      &&('${d.symbol} ${d.strategy} ${d.reason}'.toLowerCase().contains(_query.toLowerCase()))).toList();
    return [
      _heading('Decisions'),_caption('Recorded events only · no invented rejects or missing reasons'),
      _filters(['All','Entry','Exit','Adjustment','Fill','No trade','Other'],_decisionFilter,(v)=>setState((){_decisionFilter=v;_shown=40;})),
      DropdownButton<MindTradingEngine?>(
        isExpanded:true,dropdownColor:MindPalette.card,value:_decisionEngine,
        items:[const DropdownMenuItem<MindTradingEngine?>(value:null,child:Text('All engines / unclassified')),
          for(final e in MindTradingEngine.values)DropdownMenuItem(value:e,child:Text(e.label))],
        onChanged:(e)=>setState((){_decisionEngine=e;_shown=40;})),
      TextField(onChanged:(v)=>setState((){_query=v;_shown=40;}),style:const TextStyle(color:MindPalette.text),
        decoration:const InputDecoration(prefixIcon:Icon(Icons.search),hintText:'Search instrument, strategy or reason',isDense:true)),
      const SizedBox(height:8),_caption('Equity: ${_source('forward')} · Options: ${_source('rooms')} · Standard: ${_source('journal')}'),
      if(_forward?['truncated']==true)_caption('Equity receipts limited to latest 100 trades.',color:MindPalette.yellow),
      if(rows.isEmpty)_panel([_caption('No available records match this filter.')]),
      _link('Standard decision evidence','decisions'),
      for(final d in rows.take(_shown))_decisionTile(d),
      if(rows.length>_shown)TextButton(onPressed:()=>setState(()=>_shown+=40),child:Text('Show more (${rows.length-_shown})')),
    ];
  }

  void _strategyDetail(String id,String title,Map<String,String> data){
    final records=_decisions().where((d)=>d.strategy==id).take(20);
    showModalBottomSheet<void>(context:context,isScrollControlled:true,backgroundColor:MindPalette.background,
      builder:(context)=>SafeArea(child:FractionallySizedBox(heightFactor:.84,child:ListView(padding:const EdgeInsets.all(16),children:[
        Row(children:[Expanded(child:_heading(title)),IconButton(onPressed:()=>Navigator.pop(context),icon:const Icon(Icons.close,color:MindPalette.text))]),
        _panel([for(final item in data.entries)_line(item.key,item.value)]),
        _heading('Recorded decisions · all matching sources'),const SizedBox(height:6),
        if(records.isEmpty)_caption('No matching decision receipt returned.'),
        for(final d in records)_decisionTile(d),
      ]))));
  }
  Widget _strategyTile(String id,String name,String info,String value,Map<String,String> details)=>Padding(
    padding:const EdgeInsets.only(bottom:6),child:MindPanel(onTap:()=>_strategyDetail(id,name,details),child:Row(children:[
      Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Text(name,style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700,fontSize:13)),_caption(info)])),
      Flexible(child:Text(value,textAlign:TextAlign.end,style:const TextStyle(color:MindPalette.mint,fontSize:12))),
      const Icon(Icons.chevron_right,color:MindPalette.muted,size:16),
    ])));
  List<Widget> _strategies(){
    final equity=[..._equityRows]..sort((a,b)=>((b['netPnlPerShareSum'] as num?)??0).compareTo((a['netPnlPerShareSum'] as num?)??0));
    final catalog=(_registry?.items??const <MindProgressItem>[]).where((i)=>i.kind=='STRATEGY').toList();
    return [
      _heading('Strategies'),_caption('Separate simulated and funded-room performance'),
      _filters(['All','Equity','Options','Registry'],_strategyFilter,(v)=>setState(()=>_strategyFilter=v)),
      if(_strategyFilter=='All'||_strategyFilter=='Equity')...[
        _panel([_heading('Equity forward simulation'),_caption('30-day entry cohort · one-share modeled costs · ${_source('research')}')]),
        if(equity.isEmpty)_caption('No equity strategy receipts returned.'),
        for(final r in equity.take(60))_strategyTile(_value(r['strategy']),_value(r['strategy']),
          '${_value(r['direction'])} · ${_value(r['provider'])} · ${_value(r['closed'])} closed',
          _money(r['netPnlPerShareSum'] is num?r['netPnlPerShareSum'] as num:null),
          {'Model':'Experimental one share','Entries':_value(r['entries']),'Open':_value(r['open']),
            'Closed':_value(r['closed']),'Wins':_value(r['wins']),'Provider':_value(r['provider']),
            'Evaluator':_value(r['evaluatorRevision']),'After modeled costs':_money(r['netPnlPerShareSum'] is num?r['netPnlPerShareSum'] as num:null)}),
        if(equity.length>60)_caption('Showing top 60 source/direction groups; full evidence in Advanced.'),
      ],
      if(_strategyFilter=='All'||_strategyFilter=='Options')...[
        _panel([_heading('Options strategies'),_caption('Room-specific results · ${_source('rooms')}')]),
        if(_rooms==null||_rooms!.isEmpty)_caption('No option room evidence returned.'),
        for(final room in _rooms??<_OptionRoomEvidence>[])...[
          _heading(room.room.name),
          if(room.analytics==null)_caption('Strategy analytics unavailable.'),
          for(final m in room.analytics?.strategies??const <FnoStrategyMetric>[])
            _strategyTile(m.strategyId,m.strategyId,'${m.closed} closed · ${room.room.name}',_cash(m.netPnlPaise),
              {'Room':room.room.name,'Closed':m.closed.toString(),'Wins':m.wins.toString(),'Losses':m.losses.toString(),
                'Net P&L':_cash(m.netPnlPaise),'Fees':_cash(m.feesPaise),'Slippage':_cash(m.slippagePaise),
                'Max drawdown':_cash(m.maxDrawdownPaise),'Win rate':_value(m.winRate),'Profit factor':_value(m.profitFactor),
                'Sample status':_human(m.sampleStatus)}),
          for(final c in room.analytics?.catalog??const <FnoCatalogEntry>[])
            if(!(room.analytics?.strategies.any((m)=>m.strategyId==c.strategyId)??false))
              _strategyTile(c.strategyId,c.name,_human(c.status),'—',{'Room':room.room.name,'Status':_human(c.status),'Reason':_human(c.reason)}),
        ],
      ],
      if(_strategyFilter=='All'||_strategyFilter=='Registry')...[
        _panel([_heading('Strategy registry'),_caption('${catalog.length} returned records · ${_source('registry')}'),_link('Full registry & research','strategies')]),
        for(final c in catalog.take(_strategyFilter=='Registry'?50:5))
          _strategyTile(c.id,c.name,c.group,c.status.label,{'Registry ID':c.id,'Status':c.status.label,
            'Implementation':_human(c.implementationCode),'Blocker':_human(c.blockerCode),
            'Inputs':c.requiredInputs.join(' · '),'Evidence':c.evidence.map((x)=>x.path??x.ref??x.kind).join(' · ')}),
      ],
    ];
  }
  List<Widget> _results(){
    final p=_portfolio,j=_journal;
    return [
      _heading('Results'),_caption('No combined P&L across independent ledgers'),
      _panel([_heading('Equity forward simulation · 30 days'),_line('Entries / closed','${_value(_sumEquity('entries'))} / ${_value(_sumEquity('closed'))}'),
        _line('Wins',_value(_sumEquity('wins'))),_line('Net modeled P&L',_money(_equityNet)),
        _caption('One share per signal; entry cohort and estimated costs. ${_source('research')}')]),
      _panel([_heading('Equity closed-trade periods'),_caption('Trailing 24h, 7 and 30 days · exit-time cohort · ${_source('forward')}'),
        if(_maps(_forward?['periods']).isEmpty)_caption('Period totals unavailable.'),
        for(final period in _maps(_forward?['periods']))_line('${period['days']}d · ${period['closed']} closed · ${period['wins']} wins',_money(period['netPnl'] is num?period['netPnl'] as num:null))]),
      for(final room in _rooms??<_OptionRoomEvidence>[])_panel([
        _heading(room.room.name),_caption('Options PAPER · room performance'),
        if(room.performance==null)_caption('Performance unavailable',color:MindPalette.yellow)
        else ...[
          _line('Closed baskets','${room.performance!.fold<int>(0,(n,m)=>n+m.closedCount)}'),
          _line('Realized P&L',_cash(room.performance!.fold<int>(0,(n,m)=>n+m.realizedPnlPaise))),
          _line('Fees',_cash(room.performance!.fold<int>(0,(n,m)=>n+m.closedFeesPaise))),
        ],_line('Open baskets',_value(room.baskets?.length)),if(room.partial)_caption('Room evidence incomplete')]),
      _panel([_heading('Funded PAPER portfolio'),_line('Available virtual capital',_cash(p?.availableCashPaise)),
        _line('Realized P&L',_cash(p?.realizedPnlPaise)),_line('Unrealized P&L',_cash(p?.unrealizedPnlPaise)),
        _caption('${_source('portfolio')} · not added to strategy results'),_link('Portfolio and risk','risk-portfolio')]),
      _panel([_heading('Standard PAPER journal'),_line('Closed cycles',_value(j?.performance.closedTrades)),
        _line('Realized P&L',_cash(j?.performance.realizedPnlPaise)),_line('Maximum drawdown',_cash(j?.performance.maxDrawdownPaise)),
        if(j?.performance.sampleTooSmall==true)_caption('Sample too small for performance inference',color:MindPalette.yellow),
        _caption(_source('journal')),_link('Journal evidence','journal')]),
      _link('Strategy breakdown','strategies-hub'),
    ];
  }
  @override
  Widget build(BuildContext context){
    final e=_engine;
    final children=e!=null?_engineDetail(e):switch(widget.route){
      'engines-hub'=>_engines(),'strategies-hub'=>_strategies(),'decisions-hub'=>_timeline(),'results-hub'=>_results(),_=>_overview(),
    };
    return KeyedSubtree(key:ValueKey(widget.route=='overview'?'mind-today':'mind-screen-${widget.route}'),
      child:Center(child:ConstrainedBox(constraints:const BoxConstraints(maxWidth:920),
      child:ListView(key:PageStorageKey('mind-intelligence-${widget.route}'),
        padding:const EdgeInsets.fromLTRB(12,10,12,20),children:children))));
  }
}
