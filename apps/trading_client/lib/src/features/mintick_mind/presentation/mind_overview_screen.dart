import 'dart:async';
import 'package:flutter/material.dart';
import '../../../data/authenticated_api_client.dart';
import '../../trading_rooms/data/customer_execution_repository.dart';
import '../../trading_rooms/data/customer_market_repository.dart';
import '../../trading_rooms/data/customer_paper_trading_repository.dart';
import '../../trading_rooms/data/customer_room_repository.dart';
import '../../trading_rooms/presentation/minttick_room_order_sheet.dart';
import 'mind_intelligence_workspace.dart';
import 'mind_live_format.dart';
import 'mind_widgets.dart';

typedef MindOverviewLoad = Future<Object?> Function(String path);

class MindOverviewSnapshot {
  MindOverviewSnapshot._(this.asOf,this.engines,this.opportunities,this.analysts,this.analystState,this.optionPreparation);
  final DateTime asOf;
  final List<Map<String,dynamic>> engines,opportunities,analysts,optionPreparation;
  final String analystState;
  factory MindOverviewSnapshot.parse(Object? raw) {
    if(raw is! Map || raw['contractVersion']!='mind.overview.v1' || raw['readOnly']!=true) {
      throw const FormatException('Invalid Mind overview');
    }
    final asOf=DateTime.tryParse('${raw['asOf']}');
    if(asOf==null || raw['analystState'] is! String) throw const FormatException('Invalid snapshot');
    List<Map<String,dynamic>> rows(String key,int limit) {
      final list=raw[key];
      if(list is! List || list.length>limit || list.any((v)=>v is! Map<String,dynamic>)) {
        throw FormatException('Invalid $key');
      }
      return list.cast<Map<String,dynamic>>();
    }
    final engines=rows('engines',8), opportunities=rows('opportunities',12), analysts=rows('analysts',12);
    if(engines.length!=8 || engines.map((r)=>r['engine']).toSet().length!=8) throw const FormatException('Invalid engine coverage');
    for(final r in engines) {
      if(MindTradingEngine.fromCode(r['engine'])==null ||
        ['candidates','abstentions','blocked'].any((k)=>r[k] is! int || (r[k] as int)<0)) {
        throw const FormatException('Invalid engine counts');
      }
    }
    for(final r in opportunities) {
      if(MindTradingEngine.fromCode(r['engine'])==null || r['status']!='RESEARCH_CANDIDATE' ||
          r['symbol'] is! String || r['reason'] is! String || DateTime.tryParse('${r['evaluatedAt']}')==null) {
        throw const FormatException('Invalid opportunity');
      }
    }
    for(final r in analysts) {
      if(r['symbol'] is! String || DateTime.tryParse('${r['acquiredAt']}')==null) throw const FormatException('Invalid analyst');
    }
    final preparation=raw.containsKey('optionPreparation')?rows('optionPreparation',8):<Map<String,dynamic>>[];
    return MindOverviewSnapshot._(asOf,engines,opportunities,analysts,raw['analystState'] as String,preparation);
  }
}

const _optionStrategyNames=<String,String>{
  'strategy.STR-181':'Long Call','strategy.STR-182':'Long Put','strategy.STR-183':'Bull Call Spread',
  'strategy.STR-184':'Bear Put Spread','strategy.STR-185':'Bull Put Spread','strategy.STR-186':'Bear Call Spread',
  'strategy.STR-187':'Protective Put','strategy.STR-188':'Covered Call','strategy.STR-189':'Collar',
  'strategy.STR-190':'Call Ratio Spread','strategy.STR-191':'Put Ratio Spread','strategy.STR-192':'Long Straddle',
  'strategy.STR-193':'Long Strangle','strategy.STR-194':'Short Straddle','strategy.STR-195':'Short Strangle',
  'strategy.STR-196':'Iron Condor','strategy.STR-197':'Iron Butterfly','strategy.STR-198':'Long Butterfly',
  'strategy.STR-199':'Calendar Spread','strategy.STR-200':'Call Diagonal','experimental.PUT_DIAGONAL':'Put Diagonal',
  'experimental.CALL_BACKSPREAD':'Call Backspread','experimental.PUT_BACKSPREAD':'Put Backspread',
  'experimental.CALL_BROKEN_WING_BUTTERFLY':'Call Broken-Wing Butterfly','experimental.PUT_BROKEN_WING_BUTTERFLY':'Put Broken-Wing Butterfly',
};
String _strategyLabel(Object? value)=>_optionStrategyNames[value]??_text(value).replaceFirst('strategy.','');
String _symbolLabel(Object? value)=>_text(value).split('|').last;
String _text(Object? value)=>value==null?'Unavailable':'$value';
String _price(Object? value)=>value is num?'₹${value.toStringAsFixed(2)}':'Not recorded';
DateTime? _date(Object? v)=>DateTime.tryParse('$v');
String _time(Object? v)=>mindMarketTime(_date(v));
String _reason(Object? reason)=>switch(reason){
  'STRATEGY_OBSERVATION_RECORDED'=>'Directional strategy observation recorded. Individual rule measurements were not retained.',
  'NO_NEW_DIRECTIONAL_CROSSOVER'=>'No new directional crossover.',
  'ANALYSIS_SOURCE_UNAVAILABLE'=>'Analysis source unavailable.',
  _=>reason is String&&reason.startsWith('[')?'Research evidence was retained. Open engine decisions for the recorded details.':_text(reason).replaceAll('|','\n').replaceAll('_',' '),
};

/// A lightweight read model, not a scanner. Retains prior successful data on transient failures.
/// Pull-to-refresh joins the same in-flight request; backend workers run independently.
class MindOverviewScreen extends StatefulWidget {
  const MindOverviewScreen({required this.load,required this.loadMarket,required this.onNavigate,this.reviewOrder,super.key});
  final MindOverviewLoad load;
  final Future<CustomerMarketOverview> Function() loadMarket;
  final ValueChanged<String> onNavigate;
  final Future<void> Function(BuildContext,Map<String,dynamic>)? reviewOrder;
  @override State<MindOverviewScreen> createState()=>_MindOverviewScreenState();
}

class _MindOverviewScreenState extends State<MindOverviewScreen> with WidgetsBindingObserver {
  MindOverviewSnapshot? _snapshot;
  CustomerMarketOverview? _market;
  bool _failed=false,_marketFailed=false,_visible=true;
  String _failureMessage='Research service unavailable';
  Timer? _timer;
  Future<void>? _inFlight;
  DateTime? _marketFetched;
  int _generation=0;
  @override void initState(){super.initState();WidgetsBinding.instance.addObserver(this);_start();}
  void _start(){
    _timer?.cancel();
    unawaited(_refresh(forceMarket:true));
    _timer=Timer.periodic(const Duration(seconds:15),(_){
      if(mounted&&_visible&&ModalRoute.of(context)?.isCurrent!=false) unawaited(_refresh());
    });
  }
  @override void didChangeAppLifecycleState(AppLifecycleState state){
    _visible=state==AppLifecycleState.resumed;
    if(_visible){_start();}else{_timer?.cancel();_generation++;_inFlight=null;}
  }
  @override void dispose(){_timer?.cancel();_generation++;WidgetsBinding.instance.removeObserver(this);super.dispose();}
  Future<void> _refresh({bool forceMarket=false}){
    if(!_visible)return Future.value();
    if(_inFlight!=null)return _inFlight!;
    final generation=_generation;
    final job=Future.wait<void>([
      ()async{
        try {
          final snapshot=MindOverviewSnapshot.parse(await widget.load('analysis/overview').timeout(const Duration(seconds:22)));
          if(mounted&&_visible&&generation==_generation)setState((){_snapshot=snapshot;_failed=false;});
        }catch(error){
          debugPrint('Mind overview read failed: ${error.runtimeType}');
          if(mounted&&_visible&&generation==_generation){
          setState((){
            _failed=true;
            _failureMessage=error is ApiFailure&&(error.statusCode==401||error.statusCode==403)?'Research access denied':
              error is TimeoutException?'Research request timed out':error is FormatException?'Research response invalid':'Research service unavailable';
          });
          }
        }
      }(),
      if(forceMarket||_marketFetched==null||DateTime.now().difference(_marketFetched!)>=const Duration(seconds:60))
        ()async{
          try{
            final result=await widget.loadMarket().timeout(const Duration(seconds:15));
            if(mounted&&_visible&&generation==_generation)setState((){_market=result;_marketFetched=DateTime.now();_marketFailed=false;});
          }catch(_){if(mounted&&_visible&&generation==_generation)setState((){_marketFailed=true;_market=_market?.asLastRecorded();_marketFetched=DateTime.now();});}
        }(),
    ]).then<void>((_){}).whenComplete((){if(generation==_generation)_inFlight=null;});
    _inFlight=job;return job;
  }
  String _runtimeLabel(Object? state)=>switch(state){
    'MARKET_CLOSED'=>'Market closed · awaiting session',
    'DISABLED'=>'Analysis worker disabled',
    'AWAITING_FIRST_EVALUATION'=>'Awaiting first evaluation',
    'OBSERVATION_DELAYED'=>'Evaluation delayed',
    'RECENT_EVALUATION'=>'Recent evaluation',
    'SESSION_UNKNOWN'=>'Session status unavailable',
    _=>'Not evaluated in period',
  };
  Widget _label(String s)=>Text(s,style:const TextStyle(color:MindPalette.muted,fontSize:12));
  Widget _section(String s,{String? link,VoidCallback? tap})=>Padding(padding:const EdgeInsets.only(top:12,bottom:5),child:Row(children:[
    Expanded(child:Text(s,style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700,fontSize:16))),
    if(link!=null)TextButton(onPressed:tap,child:Text(link)),
  ]));
  Widget _panel(Widget child,{VoidCallback? tap,bool highlight=false})=>Padding(padding:const EdgeInsets.only(bottom:7),child:MindPanel(onTap:tap,highlight:highlight,padding:const EdgeInsets.all(10),child:child));
  Widget _metric(String title,String value,{Color color=MindPalette.text})=>Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
    Text(value,style:TextStyle(color:color,fontWeight:FontWeight.w800,fontSize:18),maxLines:1,overflow:TextOverflow.ellipsis),
    _label(title),
  ]));
  Widget _marketCard(){
    final market=_market;
    final fresh=market!=null&&!_marketFailed&&market.exchangeAsOf!=null&&
      !market.exchangeAsOf!.isAfter(DateTime.now())&&DateTime.now().difference(market.exchangeAsOf!)<=const Duration(minutes:2);
    final breadth=market?.breadth;
    final trend=breadth==null||breadth.total<=0?'Market outlook unavailable':
      breadth.advancers>breadth.decliners?'Positive breadth':breadth.decliners>breadth.advancers?'Negative breadth':'Balanced breadth';
    return _panel(Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Row(children:[Expanded(child:Text(trend,style:const TextStyle(fontSize:20,fontWeight:FontWeight.w800,color:MindPalette.text))),
        _label(fresh?'Current':'Last recorded')]),
      if(breadth!=null)_label('${market!.breadthScope.replaceAll('_',' ')} breadth · ${breadth.advancers} advancing / ${breadth.decliners} declining'),
      if(market!=null)_label('Market data: ${mindMarketTime(market.exchangeAsOf)}'),
      const SizedBox(height:8),
      LayoutBuilder(builder:(context,c)=>Wrap(spacing:10,runSpacing:10,children:[
        for(final name in ['NIFTY','BANKNIFTY','SENSEX','INDIA VIX'])
          SizedBox(width:(c.maxWidth-10)/2,child:Builder(builder:(_){
            final codes={'NIFTY':'NIFTY50','BANKNIFTY':'BANKNIFTY','SENSEX':'SENSEX','INDIA VIX':'INDIAVIX'};
            final row=market?.indices.where((r)=>r.indexCode.toUpperCase()==codes[name]).firstOrNull;
            final now=DateTime.now();
            final current=row!=null&&row.freshness=='LIVE'&&!_marketFailed&&
                !row.exchangeAt.isAfter(now)&&now.difference(row.exchangeAt)<=const Duration(minutes:2);
            final recorded=row!=null&&row.freshness=='LAST_CLOSE'&&!_marketFailed&&
                !row.exchangeAt.isAfter(now)&&now.difference(row.exchangeAt)<=const Duration(days:4);
            final historical=row!=null&&!current&&!recorded&&row.hasVerifiedRecordedValue;
            final shown=(current||recorded||historical)?row:null;
            return Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
              _label(name),
              Text(shown!=null?shown.ltp.toStringAsFixed(2):'—',style:const TextStyle(color:MindPalette.text,fontSize:17,fontWeight:FontWeight.w700)),
              if(shown!=null)Text('${shown.changePct>=0?'+':''}${shown.changePct.toStringAsFixed(2)}%',style:TextStyle(fontSize:12,color:historical?MindPalette.muted:shown.changePct>=0?MindPalette.mint:MindPalette.red)),
              _label(shown==null?'Quote unavailable':current?'Live · ${mindMarketTime(shown.exchangeAt)}':historical?'Historical · ${mindMarketTime(shown.exchangeAt)}':'Last close · ${mindMarketTime(shown.exchangeAt)}'),
              if(shown!=null)_label(switch(shown.source){'ANGEL_ONE_INDEX_DAILY_CLOSE'=>'Angel One daily close','UPSTOX_INDEX_DAILY_CLOSE'=>'Upstox daily close','UPSTOX_INDEX_SNAPSHOT'=>'Upstox live',_=>'Angel One quote'}),
            ]);
          })),
      ])),
      if(_marketFailed)_label('Market refresh unavailable'),
    ]),highlight:true);
  }
  Widget _opportunity(Map<String,dynamic> r){
    final engine=MindTradingEngine.fromCode(r['engine'])!;
    final plan=r['plan'],assessment=r['assessment'];
    final expired=_date(r['expiresAt'])?.isAfter(DateTime.now())==false;
    final recent=!expired&&DateTime.now().difference(_date(r['evaluatedAt'])!)<=const Duration(minutes:15);
    return _panel(Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Row(children:[Expanded(child:Text(_symbolLabel(r['symbol']),style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w800,fontSize:16))),
        Text(expired?'Expired setup':recent?'Candidate':'Recorded setup',style:TextStyle(color:recent?MindPalette.mint:MindPalette.muted,fontWeight:FontWeight.w600,fontSize:12)),const SizedBox(width:5),const Icon(Icons.chevron_right,color:MindPalette.muted,size:18)]),
      Text('${_strategyLabel(r['strategy'])} · ${engine.label}',style:const TextStyle(color:MindPalette.text,fontSize:13)),
      Row(children:[Expanded(child:_label('${assessment is Map&&assessment['effect']=='SUPPORTS'?'Mind + Trendlyne':'Mind'} · ${_time(r['evaluatedAt'])}')),if(plan is Map)_label('Entry ${_price(plan['entry'])}')]),
    ]),tap:()=>_showOpportunity(r));
  }
  Widget _analyst(Map<String,dynamic> r)=>_panel(Row(children:[
    Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Text(_text(r['symbol']),style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w800)),
      _label('Trendlyne · analyst opinion'),
    ])),
    Column(crossAxisAlignment:CrossAxisAlignment.end,children:[Text(_price(r['averageTarget']),style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),_label('Avg. target')]),
    const Icon(Icons.chevron_right,color:MindPalette.muted,size:18),
  ]),tap:()=>showModalBottomSheet<void>(context:context,useSafeArea:true,isScrollControlled:true,
    backgroundColor:MindPalette.card,builder:(_)=>Padding(padding:const EdgeInsets.all(16),child:Column(mainAxisSize:MainAxisSize.min,crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      Text(_text(r['symbol']),style:const TextStyle(color:MindPalette.text,fontSize:22,fontWeight:FontWeight.w800)),
      _label('External analyst consensus · Trendlyne'),const Divider(),
      _line('Average target',_price(r['averageTarget'])),_line('Provider-reported upside',r['reportedUpsidePercent']==null?'Unavailable':'${r['reportedUpsidePercent']}%'),
      _line('Analysts covering',_text(r['covering'])),_line('Buy / Hold / Sell (1y)','${_text(r['buy1y'])} / ${_text(r['hold1y'])} / ${_text(r['sell1y'])}'),
      _line('Provider updated',_time(r['providerUpdatedAt'])),_line('Acquired',_time(r['acquiredAt'])),
      _label('External research is not a Mind-qualified entry. Individual recommendations and revisions are not recorded in this snapshot.'),
    ]))));
  Widget _line(String a,String b)=>Padding(padding:const EdgeInsets.symmetric(vertical:5),child:Row(children:[Expanded(child:_label(a)),Flexible(child:Text(b,textAlign:TextAlign.end,style:const TextStyle(color:MindPalette.text,fontSize:13,fontWeight:FontWeight.w600)))]));
  Future<void> _showOpportunity(Map<String,dynamic> r) async {
    await showModalBottomSheet<void>(context:context,isScrollControlled:true,useSafeArea:true,backgroundColor:MindPalette.card,
      builder:(sheet)=>_OverviewOpportunityDetail(row:r,load:widget.load,reviewOrder:widget.reviewOrder));
  }
  @override Widget build(BuildContext context){
    final snapshot=_snapshot;
    int count(String key)=>snapshot?.engines.fold<int>(0,(a,b)=>a+((b[key]??b['candidates']) as int))??0;
    final stale=snapshot!=null&&DateTime.now().difference(snapshot.asOf)>const Duration(seconds:45);
    return RefreshIndicator(onRefresh:()=>_refresh(forceMarket:true),color:MindPalette.mint,
      child:ListView(key:const ValueKey('mind-today'),physics:const AlwaysScrollableScrollPhysics(),padding:const EdgeInsets.all(12),children:[
      Row(children:[Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        const Text('Market overview',style:TextStyle(color:MindPalette.text,fontSize:21,fontWeight:FontWeight.w800)),
        _label(snapshot==null?(_failed?'Overview unavailable':'Loading latest evidence'):(_failed||stale?'Last recorded · ':'Updated · ')+mindMarketTime(snapshot.asOf)),
      ])),IconButton(tooltip:'Refresh overview',onPressed:()=>_refresh(forceMarket:true),icon:const Icon(Icons.refresh,color:MindPalette.mint))]),
      _marketCard(),
      if(snapshot!=null)_panel(Row(children:[
        _metric('Candidates',count('recordedCandidates').toString(),color:MindPalette.mint),
        _metric('No signal',count('abstentions').toString()),_metric('Blocked',count('blocked').toString()),
      ])),
      _label('Latest recorded research · up to 7 days. Older setups require revalidation.'),
      _section('Recorded opportunities',link:'All decisions',tap:()=>widget.onNavigate('decisions-hub')),
      if(snapshot==null||snapshot.opportunities.isEmpty)_panel(_label(snapshot==null?(_failed?'$_failureMessage · pull down to retry':'Loading research evidence'):'No qualifying setup recorded in the selected period.')),
      for(final r in snapshot?.opportunities??const <Map<String,dynamic>>[])_opportunity(r),
      _section('Opportunities by engine',link:'All engines',tap:()=>widget.onNavigate('engines-hub')),
      LayoutBuilder(builder:(context,c){
        final width=(c.maxWidth-8)/2;
        return Wrap(spacing:8,runSpacing:0,children:[
          for(final engine in MindTradingEngine.values)SizedBox(width:width,child:Builder(builder:(_){
            final row=snapshot?.engines.firstWhere((r)=>r['engine']==engine.code);
            final evaluated=row?['latestAt']!=null;
            return _panel(Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
              _label(engine.label),
              Text(evaluated?'${row!['recordedCandidates']??row['candidates']}':'—',
                style:TextStyle(color:evaluated?MindPalette.mint:MindPalette.muted,fontSize:23,fontWeight:FontWeight.w800)),
              _label(evaluated?'Recorded candidates':_runtimeLabel(row?['runtimeState'])),
              if(evaluated&&row?['runtimeState']!=null)_label(_runtimeLabel(row?['runtimeState'])),
              if(evaluated && row!['recordedCandidates']!=null)_label('${row['candidates']} not expired'),
              if(evaluated)_label('${row!['abstentions']} no setup · ${row['blocked']} blocked'),
              if(evaluated)_label(_time(row!['latestAt'])),
            ]),tap:()=>widget.onNavigate('engine-${engine.name}'));
          })),
        ]);
      }),
      if(snapshot!=null&&snapshot.optionPreparation.isNotEmpty)...[
        _section('Positional preparation'),
        _panel(Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          _label('Completed daily bars · watchlist only, fresh option quotes required'),
          for(final p in snapshot.optionPreparation)Padding(padding:const EdgeInsets.symmetric(vertical:4),
            child:Row(children:[
              Expanded(child:Text(_symbolLabel(p['underlying']),style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w600))),
              Flexible(child:_label(p['state']=='WATCHLIST_ONLY'?'${_text(p['regime']).replaceAll('_',' ')} · ${p['hypotheses']} hypotheses':_text(p['state']).replaceAll('_',' '))),
            ])),
        ])),
      ],
      _section('Analyst recommendations'),
      if(snapshot==null||snapshot.analysts.isEmpty)_panel(_label(snapshot==null?(_failed?'Analyst data unavailable · retry':'Loading analyst research'):snapshot.analystState=='DISPLAY_UNVERIFIED'?'Trendlyne display permission unverified':'No verified stored consensus in the last 7 days.')),
      for(final r in snapshot?.analysts??const <Map<String,dynamic>>[])_analyst(r),
      _section('Market intelligence'),
      _panel(ListTile(dense:true,contentPadding:EdgeInsets.zero,title:const Text('Option chain',style:TextStyle(color:MindPalette.text)),trailing:const Icon(Icons.chevron_right),onTap:()=>widget.onNavigate('options-chain'))),
      _panel(ListTile(dense:true,contentPadding:EdgeInsets.zero,title:const Text('News analysis',style:TextStyle(color:MindPalette.text)),trailing:const Icon(Icons.chevron_right),onTap:()=>widget.onNavigate('news-analyzer'))),
      ]));
  }
}

class _OverviewOpportunityDetail extends StatefulWidget {
  const _OverviewOpportunityDetail({required this.row,required this.load,required this.reviewOrder});
  final Map<String,dynamic> row;
  final MindOverviewLoad load;
  final Future<void> Function(BuildContext,Map<String,dynamic>)? reviewOrder;
  @override State<_OverviewOpportunityDetail> createState()=>_OverviewOpportunityDetailState();
}
class _OverviewOpportunityDetailState extends State<_OverviewOpportunityDetail>{
  bool _busy=false;
  Map<String,dynamic>? _check;
  String? _error;
  Future<Map<String,dynamic>?> _recheck()async{
    if(_busy||widget.row['strategy'] is! String)return null;
    setState((){_busy=true;_error=null;_check=null;});
    try{
      final query=Uri(queryParameters:{for(final k in ['engine','symbol','strategy','evaluatedAt'])k:'${widget.row[k]}'}).query;
      final raw=await widget.load('analysis/overview/recheck?$query').timeout(const Duration(seconds:12));
      if(raw is! Map<String,dynamic>||raw['contractVersion']!='mind.overview.recheck.v1'||raw['readOnly']!=true)throw const FormatException('Invalid recheck');
      if(mounted)setState(()=>_check=raw);
      return raw;
    }catch(_){if(mounted)setState(()=>_error='Revalidation unavailable. No order review opened.');return null;}
    finally{if(mounted)setState(()=>_busy=false);}
  }
  Future<void> _order()async{
    final check=await _recheck();
    if(!mounted||check==null)return;
    final row=check['opportunity'];
    if(check['state']!='REVIEW_REQUIRED'||check['referenceQuote']==null||row is! Map<String,dynamic>||row['plan'] is! Map||
        row['evaluatedAt']!=widget.row['evaluatedAt']||row['symbol']!=widget.row['symbol']||row['engine']!=widget.row['engine']||row['strategy']!=widget.row['strategy']){
      setState(()=>_error='Current evidence does not permit a prefilled review.');return;
    }
    try{if(widget.reviewOrder!=null)await widget.reviewOrder!(context,row);}
    catch(_){if(mounted)setState(()=>_error='Unable to open an authorized order ticket.');}
  }
  @override Widget build(BuildContext context){
    final row=widget.row,plan=row['plan'],assessment=row['assessment'],optionPlan=row['optionPlan'];
    final expired=_date(row['expiresAt'])?.isAfter(DateTime.now())==false;
    return SafeArea(child:SingleChildScrollView(padding:const EdgeInsets.all(16),child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      Text(_symbolLabel(row['symbol']),style:const TextStyle(color:MindPalette.text,fontSize:23,fontWeight:FontWeight.w800)),
      Text('${MindTradingEngine.fromCode(row['engine'])?.label} · ${_strategyLabel(row['strategy'])}',style:const TextStyle(color:MindPalette.muted)),
      const SizedBox(height:8),
      Text('${_text(row['signal']).replaceAll('_',' ')} · ${expired?'Expired research':'Research candidate'}',style:const TextStyle(color:MindPalette.mint,fontWeight:FontWeight.w700)),
      if(plan is Map)MindPanel(child:Column(children:[
        _detailLine('Recorded entry',_price(plan['entry'])),_detailLine('Target',_price(plan['target'])),_detailLine('Invalidation',_price(plan['stop'])),
      ])) else if(optionPlan is Map && optionPlan['legs'] is List) MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        const Text('Recorded option structure',style:TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
        _detailLine('Underlying reference',_price(optionPlan['anchor'])),
        _detailLine('Indicative net debit',_price(optionPlan['indicativeNetDebit'])),
        for(final leg in (optionPlan['legs'] as List).whereType<Map>()) ...[
          const Divider(),
          Text('${leg['side']} ${leg['lots']} lot(s) · ${leg['strike']} ${leg['optionType']}',style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
          _detailLine('Expiry',_text(leg['expiry'])),
          _detailLine('Bid / ask','${_price(leg['bid'])} / ${_price(leg['ask'])}'),
          _detailLine('Quote time',_time(leg['quoteAt'])),
        ],
        const Text('Indicative premiums, not a fill or authorization. Multi-leg revalidation and basket order review are not yet available.',style:TextStyle(color:MindPalette.muted,fontSize:12)),
      ])) else const Text('Exact entry, target and stop were not retained for this observation.',style:TextStyle(color:MindPalette.muted)),
      Row(children:[
        Expanded(child:OutlinedButton(onPressed:_busy?null:_recheck,child:const Text('Revalidate'))),
        const SizedBox(width:8),
        Expanded(child:FilledButton(onPressed:_busy||expired||plan is! Map||widget.reviewOrder==null||DateTime.now().difference(_date(row['evaluatedAt'])??DateTime.fromMillisecondsSinceEpoch(0))>const Duration(hours:24)?null:_order,child:const Text('Place order'))),
      ]),
      if(_busy)const LinearProgressIndicator(),
      if(_check!=null)MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Text(_text(_check!['state']).replaceAll('_',' '),style:const TextStyle(color:MindPalette.yellow,fontWeight:FontWeight.w700)),
        Text(_text(_check!['explanation']),style:const TextStyle(color:MindPalette.text)),
        if(_check!['referenceQuote']!=null)_detailLine('Stored quote',_price(_check!['referenceQuote'])),
      ])),
      if(_error!=null)Text(_error!,style:const TextStyle(color:MindPalette.red)),
      const SizedBox(height:10),
      const Text('Why Mind identified this',style:TextStyle(color:MindPalette.text,fontSize:16,fontWeight:FontWeight.w700)),
      Text(_reason(row['reason']),style:const TextStyle(color:MindPalette.text)),
      if(assessment is Map)MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        const Text('Trendlyne evidence',style:TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
        _detailLine('Assessment',_text(assessment['effect'])),Text(_reason(assessment['reason']),style:const TextStyle(color:MindPalette.muted)),
        _detailLine('Provider date',_text(assessment['providerAsOf'])),
      ])),
      _detailLine('Evaluated',_time(row['evaluatedAt'])),_detailLine('Closed bar',_time(row['barAt'])),
      _detailLine('Expiry',_time(row['expiresAt'])),_detailLine('Source',_text(row['source'])),
      const Text('Revalidation checks the latest recorded observation and stored quote; it does not rerun the strategy or authorize execution.',style:TextStyle(color:MindPalette.muted,fontSize:12)),
    ])));
  }
  Widget _detailLine(String a,String b)=>Padding(padding:const EdgeInsets.symmetric(vertical:5),child:Row(children:[
    Expanded(child:Text(a,style:const TextStyle(color:MindPalette.muted,fontSize:13))),Flexible(child:Text(b,textAlign:TextAlign.end,style:const TextStyle(color:MindPalette.text,fontSize:13,fontWeight:FontWeight.w600))),
  ]));
}

/// Only a manual ticket handoff using an exact server instrument identity. Existing room/broker
/// safeguards still own quote validation, account readiness, confirmation and submission.
Future<void> openMindOverviewOrder(BuildContext context,AuthenticatedApiClient api,Map<String,dynamic> row)async{
  final plan=row['plan'];
  if(plan is! Map||plan['instrumentId'] is! int||plan['exchange'] is! String||!const {'LONG','SHORT','LONG_RESEARCH'}.contains(row['signal']))throw const FormatException('Exact order direction unavailable');
  final market=HttpCustomerMarketRepository(api),rooms=HttpCustomerRoomRepository(api);
  final found=await market.search(query:row['symbol'] as String,exchange:plan['exchange'] as String);
  final match=found.content.where((i)=>i.id==plan['instrumentId']&&i.exchange==plan['exchange']&&i.tradingSymbol==row['symbol']).toList();
  if(match.length!=1)throw const FormatException('Exact instrument unavailable');
  final focus=switch(row['engine']){'EQUITY_INTRADAY'=>'Intraday','EQUITY_SWING'=>'Swing','EQUITY_POSITIONAL'=>'Long-term',_=>null};
  if(focus==null)return;
  final candidates=(await rooms.list()).where((r)=>r.focus==focus&&const {'ALL','EQUITY'}.contains(r.marketScope)&&
    (r.mode=='PAPER'&&r.status=='PAPER_FUNDED'||r.mode=='LIVE'&&focus=='Intraday')).toList();
  if(!context.mounted)return;
  final selected=await showModalBottomSheet<String>(context:context,useSafeArea:true,builder:(roomContext)=>SafeArea(child:ListView(shrinkWrap:true,children:[
    const ListTile(title:Text('Select trading room'),subtitle:Text('Manual order review · no automatic submission')),
    if(candidates.isEmpty)const ListTile(title:Text('No compatible funded room')),
    for(final r in candidates)ListTile(title:Text(r.name),subtitle:Text('${r.mode} · ${r.focus}'),onTap:()=>Navigator.of(roomContext).pop(r.id)),
  ])));
  if(selected==null)return;
  final room=candidates.singleWhere((r)=>r.id==selected);
  final execution=HttpCustomerExecutionRepository(api);
  final wallet=room.mode=='PAPER'?await rooms.paperAccount(room.id):null;
  final cap=room.mode=='LIVE'?await execution.liveEquityCapability(room.id):null;
  if(!context.mounted)return;
  if(wallet!=null&&(wallet.roomId!=room.id||wallet.halted||!wallet.executionEnabled)||cap!=null&&(cap.roomId!=room.id||!cap.executionEnabled)){
    throw StateError('Room execution unavailable');
  }
  await showModalBottomSheet<void>(context:context,isScrollControlled:true,useSafeArea:true,builder:(_)=>MintTickRoomOrderSheet(
    roomId:room.id,mode:room.mode,side:row['signal']=='SHORT'?'SELL':'BUY',initialInstrument:match.single,
    market:market,wallet:wallet,paper:HttpCustomerPaperTradingRepository(api),execution:execution,
    liveEquityCapability:cap,onChanged:()async{},
  ));
}
