import 'dart:async';
import 'package:flutter/material.dart';
import 'mind_live_format.dart';
import 'mind_widgets.dart';

enum MindTradingEngine {
  equityIntraday('Equity Intraday','EQUITY_INTRADAY'),
  equitySwing('Equity Swing','EQUITY_SWING'),
  equityPositional('Equity Positional','EQUITY_POSITIONAL'),
  optionsIntraday('Options Intraday','OPTIONS_INTRADAY'),
  optionsPositional('Options Positional','OPTIONS_POSITIONAL'),
  futuresIntraday('Futures Intraday','FUTURES_INTRADAY'),
  futuresPositional('Futures Positional','FUTURES_POSITIONAL'),
  multibagger('Multibagger','MULTIBAGGER');
  const MindTradingEngine(this.label,this.code);
  final String label,code;
  bool get research=>this==equitySwing||this==multibagger;
  static MindTradingEngine? fromCode(Object? code)=>values.where((e)=>e.code==code).firstOrNull;
}

String _human(Object? value)=>value==null?'Not recorded':value.toString().replaceAll('_',' ');
List<Map> _rows(Object? raw)=>raw is List?raw.whereType<Map>().toList():<Map>[];
DateTime? _date(Object? value)=>DateTime.tryParse('$value');

class MindAnalysisSnapshot {
  const MindAnalysisSnapshot(this.asOf,this.decisions,this.latestOptions,this.strategies,this.periods,this.latestEngines,this.enginePeriods);
  final DateTime asOf;
  final List<Map> decisions,latestOptions,strategies,periods,latestEngines,enginePeriods;
  static MindAnalysisSnapshot parse(Object? raw){
    if(raw is! Map||raw['contractVersion']!='mind.analysis.v1'||raw['readOnly']!=true||
        _date(raw['asOf'])==null){
      throw const FormatException('Invalid analysis contract');
    }
    List<Map> list(String key,int limit){
      final v=raw[key];
      if(v is! List||v.length>limit||v.any((r)=>r is! Map))throw FormatException('Invalid $key');
      return v.cast<Map>();
    }
    final decisions=list('decisions',320),latest=list('latestOptions',2),strategies=list('strategies',1000),periods=list('periods',3);
    final latestEngines=list('latestEngines',8),enginePeriods=list('enginePeriods',24);
    for(final r in [...decisions,...latest,...latestEngines]){
      if(MindTradingEngine.fromCode(r['engine'])==null||_date(r['evaluatedAt'])==null||
         r['symbol'] is! String||r['reason'] is! String||r['signal'] is! String||
         !const {'RESEARCH_CANDIDATE','NO_TRADE','BLOCKED'}.contains(r['status'])){
        throw const FormatException('Invalid decision');
      }
    }
    for(final r in strategies){
      if(MindTradingEngine.fromCode(r['engine'])==null||r['strategy'] is! String||
        ['observations','abstentions','blocked'].any((k)=>r[k] is! int||(r[k] as int)<0)){
        throw const FormatException('Invalid strategy');
      }
    }
    for(final r in periods){
      if(!const {1,7,30}.contains(r['days'])||
        ['equityObservations','optionCandidates','optionAbstentions','optionBlocked'].any((k)=>r[k] is! int||(r[k] as int)<0)){
        throw const FormatException('Invalid period');
      }
    }
    for(final r in enginePeriods){
      if(MindTradingEngine.fromCode(r['engine'])==null||!const {1,7,30}.contains(r['days'])||
        ['candidates','abstentions','blocked'].any((k)=>r[k] is! int||(r[k] as int)<0)){
        throw const FormatException('Invalid engine period');
      }
    }
    return MindAnalysisSnapshot(_date(raw['asOf'])!,decisions,latest,strategies,periods,latestEngines,enginePeriods);
  }
}

class MindIntelligenceWorkspace extends StatefulWidget {
  const MindIntelligenceWorkspace({required this.route,required this.load,required this.onNavigate,super.key});
  final String route;
  final Future<Object?> Function(String path) load;
  final ValueChanged<String> onNavigate;
  @override
  State<MindIntelligenceWorkspace> createState()=>_MindIntelligenceWorkspaceState();
}

class _MindIntelligenceWorkspaceState extends State<MindIntelligenceWorkspace> with WidgetsBindingObserver {
  final Map<String,Object> _data={};
  final Set<String> _busy={},_failed={};
  Timer? _timer;
  bool _visible=true;
  int _generation=0,_tick=0,_resultDays=1;
  String _filter='All';
  MindTradingEngine? _filterEngine;
  String? _filterStrategy;
  List<Map>? _filtered;
  bool _filterUnavailable=false;
  int _filterGeneration=0;
  bool get _hasFilter=>_filterEngine!=null||_filterStrategy!=null||_filter!='All';
  MindAnalysisSnapshot? get _analysis=>_data['analysis'] as MindAnalysisSnapshot?;
  Map? get _runtime=>_data['runtime'] as Map?;
  MindTradingEngine? get _engine=>MindTradingEngine.values.where((e)=>widget.route=='engine-${e.name}').firstOrNull;
  @override
  void initState(){super.initState();WidgetsBinding.instance.addObserver(this);_start();}
  void _start(){
    _timer?.cancel();_refresh(true);
    _timer=Timer.periodic(const Duration(seconds:15),(_){
      if(mounted&&_visible&&ModalRoute.of(context)?.isCurrent!=false){_tick++;_refresh(_tick%4==0);}
    });
  }
  @override
  void didChangeAppLifecycleState(AppLifecycleState state){
    _visible=state==AppLifecycleState.resumed;
    if(_visible){_start();}else{_timer?.cancel();_generation++;_busy.clear();}
  }
  @override
  void dispose(){_timer?.cancel();_generation++;WidgetsBinding.instance.removeObserver(this);super.dispose();}
  Future<void> _read(String key,Future<Object> Function() work)async{
    if(!_visible||!_busy.add(key))return;
    final g=_generation;
    try{
      final result=await work().timeout(const Duration(seconds:12));
      if(mounted&&_visible&&g==_generation)setState((){_data[key]=result;_failed.remove(key);});
    }catch(_){if(mounted&&g==_generation)setState(()=>_failed.add(key));}
    finally{if(g==_generation)_busy.remove(key);}
  }
  void _refresh(bool ideas){
    if(ideas&&widget.route=='decisions-hub'&&_hasFilter)unawaited(_loadFiltered());
    if(ideas||_analysis==null)unawaited(_read('analysis',()async=>MindAnalysisSnapshot.parse(await widget.load('analysis'))));
    unawaited(_read('runtime',()async{
      final result=await widget.load('live-processing');
      if(result is! Map||result['automaticResearch'] is! Map)throw const FormatException('Invalid runtime');
      return result;
    }));
    if(ideas){
      unawaited(_read('trendlyne-intelligence',() async {
        final result=await widget.load('analysis/intelligence');
        if(result is! Map||result['contractVersion']!='mind.trendlyne.intelligence.v1'||result['readOnly']!=true){
          throw const FormatException('Invalid Trendlyne intelligence');
        }
        return result;
      }));
      unawaited(_read('options-intelligence',()async{
      final result=await widget.load('fno-intelligence');
      if(result is! Map||result['regime'] is! String)throw const FormatException('Invalid market intelligence');
      return result;
      }));
    }
    if(ideas){
      for(final view in ['swing','multibagger']){
      unawaited(_read(view,()async{
        final result=await widget.load('trendlyne/$view');
        if(result is! Map||result['rows'] is! List)throw const FormatException('Invalid research');
        return result;
      }));
      }
    }
  }
  void _changeFilter(VoidCallback change){
    setState((){change();_filtered=null;_filterUnavailable=false;_filterGeneration++;});
    if(_hasFilter)unawaited(_loadFiltered());
  }
  Future<void> _loadFiltered()async{
    final generation=++_filterGeneration;
    final query=<String,String>{if(_filterEngine!=null)'engine':_filterEngine!.code,
      'strategy':?_filterStrategy,if(_filter!='All')'status':_filter};
    try{
      final raw=await widget.load('analysis/decisions?${Uri(queryParameters:query).query}').timeout(const Duration(seconds:15));
      if(raw is! Map||raw['contractVersion']!='mind.analysis.decisions.v1'||raw['readOnly']!=true)throw const FormatException('Invalid decision page');
      final parsed=MindAnalysisSnapshot.parse({'contractVersion':'mind.analysis.v1','readOnly':true,
        'asOf':raw['asOf'],'decisions':raw['decisions'],'latestOptions':[],'strategies':[],'periods':[],'latestEngines':[],'enginePeriods':[]});
      if(mounted&&_visible&&generation==_filterGeneration)setState((){_filtered=parsed.decisions;_filterUnavailable=false;});
    }catch(_){if(mounted&&generation==_filterGeneration)setState(()=>_filterUnavailable=true);}
  }
  String _availability(String key)=>_failed.contains(key)?(_data.containsKey(key)?'Last known · refresh unavailable':'Unavailable'):
    _data.containsKey(key)?'Recorded evidence':'Awaiting evidence';
  String _status(MindTradingEngine e){
    if(e==MindTradingEngine.equityIntraday){
      final r=_runtime?['automaticResearch'];
      if(r is! Map||_failed.contains('runtime'))return _availability('runtime');
      if(r['enabled']==false)return 'Analysis disabled';
      final checked=_date(r['checkedAt']);
      if(checked==null||DateTime.now().difference(checked).inSeconds>90)return 'Worker status unverified';
      return switch(r['state']){
        'MONITORING'=>'Monitoring · verify feed','WAITING_FOR_SESSION'=>'Waiting for market session',
        'RUNTIME_DISABLED'=>'Analysis disabled','WORKER_BLOCKED'=>'Source blocked',
        _=>'Worker status unverified',
      };
    }
    final r=_analysis?.latestEngines.where((r)=>r['engine']==e.code).firstOrNull;
    if(r==null)return _analysis==null?_availability('analysis'):'No independent observation yet';
    return (_failed.contains('analysis')?'Last known · ':'Last observation · ')+mindMarketTime(_date(r['evaluatedAt']));
  }
  Widget _heading(String text)=>Padding(padding:const EdgeInsets.only(bottom:8),child:Text(text,
    style:const TextStyle(color:MindPalette.text,fontSize:18,fontWeight:FontWeight.w800)));
  Widget _small(String text)=>Text(text,style:const TextStyle(color:MindPalette.muted,fontSize:12));
  Widget _panel(List<Widget> children)=>Padding(padding:const EdgeInsets.only(bottom:8),child:MindPanel(
    child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:children)));
  Widget _line(String a,String b)=>Padding(padding:const EdgeInsets.symmetric(vertical:4),child:Row(children:[
    Expanded(child:_small(a)),const SizedBox(width:8),Flexible(child:Text(b,textAlign:TextAlign.end,
      style:const TextStyle(color:MindPalette.text,fontSize:13,fontWeight:FontWeight.w600))),
  ]));
  Widget _engineTile(MindTradingEngine e)=>Padding(padding:const EdgeInsets.only(bottom:7),child:MindPanel(
    onTap:()=>widget.onNavigate('engine-${e.name}'),child:Row(children:[
      const Icon(Icons.insights,color:MindPalette.mint,size:20),const SizedBox(width:10),
      Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Text(e.label,style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),_small(_status(e)),
      ])),const Icon(Icons.chevron_right,color:MindPalette.muted),
    ])));
  /// Paper baskets (legs, payoff, adjustments, rolls) live in the Auto options screen.
  Widget _positionsLink(MindTradingEngine e)=>Padding(padding:const EdgeInsets.only(bottom:10),child:Material(
    color:MindPalette.card,borderRadius:BorderRadius.circular(14),child:InkWell(
      key:ValueKey('mind-engine-positions-${e.name}'),borderRadius:BorderRadius.circular(14),
      onTap:()=>widget.onNavigate(e==MindTradingEngine.optionsPositional?'auto-options-positional':'auto-options-intraday'),
      child:Container(padding:const EdgeInsets.all(13),
        decoration:BoxDecoration(borderRadius:BorderRadius.circular(14),border:Border.all(color:MindPalette.mint)),
        child:const Row(children:[
          Icon(Icons.layers_outlined,color:MindPalette.mint),
          SizedBox(width:10),
          Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Text('Paper positions & baskets',style:TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700,fontSize:14)),
            SizedBox(height:2),
            Text('Open trades with legs, payoff chart, exits, adjustments and rolls',style:TextStyle(color:MindPalette.muted,fontSize:11.5)),
          ])),
          Icon(Icons.chevron_right,color:MindPalette.muted),
        ])))));
  Widget _link(String title,String route)=>TextButton(onPressed:()=>widget.onNavigate(route),child:Text(title));
  String _reason(Map row)=>switch(row['reason']){
    'STRATEGY_OBSERVATION_RECORDED'=>'The evaluator recorded a directional observation. Individual rule measurements were not retained.',
    'NO_NEW_DIRECTIONAL_CROSSOVER'=>'No new directional crossover was detected.',
    'ANALYSIS_SOURCE_UNAVAILABLE'=>'The analysis source could not be read.',
    _=>_human(row['reason']),
  };
  void _details(Map r)=>showModalBottomSheet<void>(context:context,isScrollControlled:true,
    backgroundColor:MindPalette.card,builder:(context)=>SafeArea(child:SingleChildScrollView(
      padding:const EdgeInsets.all(18),child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
        _heading('Why this decision?'),_small(_reason(r)),
        for(final entry in <String,Object?>{'Engine':MindTradingEngine.fromCode(r['engine'])?.label,
          'Instrument':r['symbol'],'Strategy':r['strategy'],'Observation':r['signal'],'Reason code':r['reason'],
          'Data source':r['source'],'Evaluated':mindMarketTime(_date(r['evaluatedAt'])),
          'Closed bar':mindMarketTime(_date(r['barAt'])),'Expires':mindMarketTime(_date(r['expiresAt'])),
          'Evaluator revision':r['revision']}.entries)_line(entry.key,_human(entry.value)),
      ]))));
  Widget _decision(Map r)=>Padding(padding:const EdgeInsets.only(bottom:7),child:MindPanel(
    onTap:()=>_details(r),child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Row(children:[Expanded(child:Text('${r['symbol']} · ${r['strategy']??'Unattributed'}',
        style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700))),const Icon(Icons.chevron_right,color:MindPalette.muted)]),
      Text(_human(r['status']),style:TextStyle(color:r['status']=='RESEARCH_CANDIDATE'?MindPalette.mint:MindPalette.muted,fontSize:12,fontWeight:FontWeight.w700)),
      _small('${MindTradingEngine.fromCode(r['engine'])?.label} · ${mindMarketTime(_date(r['evaluatedAt']))}'),
      _small(_reason(r)),
    ])));
  List<Widget> _ideas(MindTradingEngine e){
    final key=e==MindTradingEngine.equitySwing?'swing':'multibagger';
    final data=_data[key] as Map?;
    final rows=_rows(data?['rows']);
    return [_panel([_heading('Stored research'),_small(_availability(key)),
      if(rows.isEmpty)_small('No research ideas returned.'),
      for(final r in rows.take(20))_line(_human(r['symbol']??r['tradingSymbol']??r['companyName']??r['stockCode']),_human(r['verdict'] is Map?(r['verdict'] as Map)['effect']:r['rank']??r['finalRank'])),
    ])];
  }
  List<Widget> _strategies([MindTradingEngine? engine])=>[
    _small('Last 30 days · observations recorded by the server. Missing records are not failed strategies.'),
    for(final r in (_analysis?.strategies??[]).where((r)=>engine==null||r['engine']==engine.code))
      Padding(padding:const EdgeInsets.only(bottom:7),child:MindPanel(onTap:(){
        _changeFilter((){_filterEngine=MindTradingEngine.fromCode(r['engine']);_filterStrategy=r['strategy']=='UNATTRIBUTED'?null:r['strategy'] as String;_filter='All';});
        widget.onNavigate('decisions-hub');
      },child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
        _line(_human(r['strategy']),MindTradingEngine.fromCode(r['engine'])!.label),
        _line('Candidates / abstentions / blocked',"${r['observations']} / ${r['abstentions']} / ${r['blocked']}"),
        _small('View decisions'),
      ]))),
    if((_analysis?.strategies??[]).where((r)=>engine==null||r['engine']==engine.code).isEmpty)_panel([_small('No strategy observations returned.')]),
  ];
  List<Widget> _optionMarket(){
    final data=_data['options-intelligence'] as Map?;
    final market=data?['market'];
    final chain=data?['fullChain'];
    final volatility=data?['volatility'];
    return [_panel([_heading('Options market intelligence'),_small(_availability('options-intelligence')),
      _line('Market regime',_human(data?['regime'])),
      _line('Regime bar',mindMarketTime(_date(data?['regimeBar']))),
      if(market is Map)for(final k in ['atmIv','ivRank','pcr','maxPain'])if(market[k]!=null)_line(_human(k),_human(market[k])),
      if(chain is Map)for(final k in ['pcr','maxPain'])if(chain[k]!=null)_line('Full chain ${_human(k)}',_human(chain[k])),
      if(volatility is Map)for(final k in ['realizedVolatility','ivTrend'])if(volatility[k]!=null)_line(_human(k),_human(volatility[k])),
      _line('Term structure',_human(data?['termStructure'])),
      _line('Events source',_human(data?['events'])),
      _link('Option chain','options-chain'),_link('Payoff builder','option-builder'),
    ])];
  }
  Widget _trendlyneIntelligence([MindTradingEngine? engine]){
    final data=_data['trendlyne-intelligence'] as Map?;
    final coverage=_rows(data?['engines']).where((r)=>engine==null||r['engine']==engine.code);
    final assessments=_rows(data?['assessments']).where((r)=>engine==null||r['engine']==engine.code);
    return _panel([
      _heading('Trendlyne intelligence'),
      _small(_availability('trendlyne-intelligence')),
      _small('Point-in-time evidence · last 7 days. Separate assessment, not the original strategy decision.'),
      for(final r in coverage)_line(MindTradingEngine.fromCode(r['engine'])?.label??_human(r['engine']),
        "${r['supports']} support · ${r['caution']} caution · ${r['missing']} missing · ${r['contextOnly']} context"),
      if(engine!=null)for(final r in assessments.take(5))...[
        const Divider(),
        _line(_human(r['symbol']),_human(r['effect'])),
        _small(_human(r['reason'])),
        _small('Provider date: ${_human(r['providerAsOf'])}'),
      ],
      if(engine==null)ExpansionTile(
        tilePadding:EdgeInsets.zero,title:const Text('Provider coverage'),
        children:[for(final r in _rows(data?['categories']))_line(_human(r['category']),_human(r['state']))],
      ),
      if(engine==null)...[
        _small('Next-session equity price response · not trade returns or causal proof'),
        for(final r in _rows(data?['outcomes']))_line(_human(r['effect']),
          "${r['positive']} / ${r['samples']} positive · mean ${r['meanPercent']}%"),
      ],
      if(data!=null)_small(_human(data['comparisonState'])),
    ]);
  }
  Widget _engineCounts(MindTradingEngine e,int days){
    final row=_analysis?.enginePeriods.where((r)=>r['engine']==e.code&&r['days']==days).firstOrNull;
    return _panel([
      _line('Candidates / no signal / blocked',row==null?'No recorded evidence':"${row['candidates']} / ${row['abstentions']} / ${row['blocked']}"),
      if(row==null)_small('No records were returned for this period.'),
    ]);
  }
  List<Widget> _content(){
    final e=_engine;
    if(e!=null){
      return [_heading(e.label),_panel([_small(_status(e))]),
      if(e.research)..._ideas(e),
      if(e==MindTradingEngine.equityIntraday)_link('Equity scanner','scanner'),
      if(e==MindTradingEngine.optionsIntraday||e==MindTradingEngine.optionsPositional)...[
        _positionsLink(e),
        ..._optionMarket(),
      ],
      _trendlyneIntelligence(e),
       _heading('Research activity · last 24h'),
      _engineCounts(e,1),
      _heading('Recent decisions'),
      for(final r in (_analysis?.decisions??[]).where((r)=>r['engine']==e.code).take(30))_decision(r),
      if(!(_analysis?.decisions??[]).any((r)=>r['engine']==e.code))_small('No independent decisions recorded.'),
      _heading('Strategies'),..._strategies(e)];
    }
    switch(widget.route){
      case 'engines-hub':return [_heading('Analysis engines'),for(final e in MindTradingEngine.values)_engineTile(e)];
      case 'strategies-hub':return [_heading('Strategy activity'),..._strategies()];
      case 'decisions-hub':
        final rows=_hasFilter?(_filtered??[]):(_analysis?.decisions??[]);
        return [_heading('Decision timeline'),
          DropdownButton<MindTradingEngine>(isExpanded:true,value:_filterEngine,hint:const Text('All engines'),
            items:MindTradingEngine.values.map((e)=>DropdownMenuItem(value:e,child:Text(e.label))).toList(),
            onChanged:(e)=>_changeFilter((){_filterEngine=e;_filterStrategy=null;})),
          if(_filterEngine!=null)TextButton(onPressed:()=>_changeFilter((){_filterEngine=null;_filterStrategy=null;}),child:const Text('All engines')),
          if(_filterStrategy!=null)InputChip(label:Text(_filterStrategy!),onDeleted:()=>_changeFilter(()=>_filterStrategy=null)),
          if(_filterUnavailable)_small(_filtered==null?'Filtered decisions unavailable':'Last known filtered decisions · refresh unavailable'),
          if(_hasFilter&&_filtered==null&&!_filterUnavailable)_small('Loading matching observations…'),
          Wrap(spacing:5,children:forFilters()),
          for(final r in rows.take(100))_decision(r),
          if(rows.isEmpty&&(!_hasFilter||_filtered!=null))_panel([_small('No matching observations.')])];
      case 'results-hub':return [_heading('Analysis results'),_trendlyneIntelligence(),
        _small('Recorded research assessments, not investment returns or verified prediction accuracy.'),
        Wrap(spacing:7,children:[for(final days in [1,7,30])ChoiceChip(label:Text('$days days'),
          selected:_resultDays==days,onSelected:(_)=>setState(()=>_resultDays=days))]),
        for(final engine in MindTradingEngine.values)...[_heading(engine.label),_engineCounts(engine,_resultDays)],
        if(_analysis==null)_panel([_small(_availability('analysis'))])];
      default:return [_heading('Market intelligence'),_panel([_small('Independent market analysis'),
        _line('Research worker',_status(MindTradingEngine.equityIntraday)),
        _line('Latest analysis',mindMarketTime(_analysis?.asOf)),_small(_availability('analysis'))]),
        _trendlyneIntelligence(),
         _heading('Engines'),for(final e in MindTradingEngine.values)_engineTile(e),
        _heading('Latest decisions'),for(final r in (_analysis?.decisions??[]).take(5))_decision(r),
        _link('See all decisions','decisions-hub'),_link('News analysis','news-analyzer')];
    }
  }
  List<Widget> forFilters()=>[for(final f in ['All','RESEARCH_CANDIDATE','NO_TRADE','BLOCKED'])
    ChoiceChip(label:Text(_human(f)),selected:_filter==f,onSelected:(_)=>_changeFilter(()=>_filter=f))];
  @override
  Widget build(BuildContext context)=>ListView(
    key:ValueKey(widget.route=='overview'?'mind-today':'mind-screen-${widget.route}'),
    padding:const EdgeInsets.all(12),children:[
      if(_failed.contains('analysis'))_panel([_small(_availability('analysis'))]),
      ..._content(),
    ]);
}
