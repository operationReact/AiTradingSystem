import 'dart:async';
import 'package:flutter/material.dart';
import '../../../data/authenticated_api_client.dart';
import '../../trading_rooms/data/customer_execution_repository.dart';
import '../../trading_rooms/data/customer_market_repository.dart';
import '../../trading_rooms/data/customer_paper_trading_repository.dart';
import '../../trading_rooms/data/customer_room_repository.dart';
import '../../trading_rooms/presentation/minttick_room_order_sheet.dart';
import 'mind_ideas.dart';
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

String _symbolLabel(Object? value)=>_text(value).split('|').last;
String _text(Object? value)=>value==null?'Unavailable':'$value';
String _price(Object? value)=>value is num?'₹${value.toStringAsFixed(2)}':'Not recorded';
DateTime? _date(Object? v)=>DateTime.tryParse('$v');
String _time(Object? v)=>mindMarketTime(_date(v));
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
  MindIdeasSnapshot? _ideas;
  bool _ideasFailed=false;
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
      ()async{
        try{
          final ideas=MindIdeasSnapshot.parse(await widget.load('analysis/ideas?engine=ALL&limit=5').timeout(const Duration(seconds:22)));
          if(mounted&&_visible&&generation==_generation)setState((){_ideas=ideas;_ideasFailed=false;});
        }catch(_){if(mounted&&_visible&&generation==_generation)setState(()=>_ideasFailed=true);}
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
  Widget _engineCard(MindTradingEngine engine,MindOverviewSnapshot? snapshot){
    final summary=_ideas?.engines[engine.code];
    final row=snapshot?.engines.where((r)=>r['engine']==engine.code).firstOrNull;
    final active=summary?.activeStocks??0,expired=summary?.expiredStocks??0;
    final String count,sub;
    if(engine==MindTradingEngine.multibagger&&summary!=null){
      count='$active';sub='${active==1?'company passes':'companies pass'} · $expired close';
    }else if(active>0){
      count='$active';sub='${active==1?'stock':'stocks'} with a live idea${expired>0?' · $expired expired':''}';
    }else if((summary?.preparedStocks??0)>0){
      count='${summary!.preparedStocks}';sub='${summary.preparedStocks==1?'index':'indices'} prepared for the next open';
    }else if(expired>0){
      count='0';sub='$expired expired setups · last ${mindMarketTime(summary!.latestAt)}';
    }else{
      count='—';sub=row?['runtimeState']!=null?_runtimeLabel(row!['runtimeState']):'No ideas in the last 7 days';
    }
    final dim=count=='—';
    return MindPanel(padding:const EdgeInsets.all(12),onTap:()=>Navigator.of(context).push(MaterialPageRoute<void>(
        builder:(_)=>MindEngineIdeasPage(engine:engine,load:widget.load,onNavigate:widget.onNavigate))),
      child:ConstrainedBox(constraints:const BoxConstraints(minHeight:84),child:Column(crossAxisAlignment:CrossAxisAlignment.start,mainAxisSize:MainAxisSize.min,children:[
        Text(engine.label,style:const TextStyle(color:MindPalette.text,fontSize:12.5,fontWeight:FontWeight.w600)),
        const SizedBox(height:4),
        Text(count,style:TextStyle(color:dim?MindPalette.muted:active>0?MindPalette.mint:MindPalette.text,fontSize:22,fontWeight:FontWeight.w800)),
        const SizedBox(height:4),
        Text(sub,maxLines:2,overflow:TextOverflow.ellipsis,style:const TextStyle(color:MindPalette.muted,fontSize:11.5)),
      ])));
  }
  @override Widget build(BuildContext context){
    final snapshot=_snapshot;
    final stale=snapshot!=null&&DateTime.now().difference(snapshot.asOf)>const Duration(seconds:45);
    return RefreshIndicator(onRefresh:()=>_refresh(forceMarket:true),color:MindPalette.mint,
      child:ListView(key:const ValueKey('mind-today'),physics:const AlwaysScrollableScrollPhysics(),padding:const EdgeInsets.all(12),children:[
      Row(children:[Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        const Text('Market overview',style:TextStyle(color:MindPalette.text,fontSize:21,fontWeight:FontWeight.w800)),
        _label(snapshot==null?(_failed?'Overview unavailable':'Loading latest evidence'):(_failed||stale?'Last recorded · ':'Updated · ')+mindMarketTime(snapshot.asOf)),
      ])),IconButton(tooltip:'Refresh overview',onPressed:()=>_refresh(forceMarket:true),icon:const Icon(Icons.refresh,color:MindPalette.mint))]),
      MindMarketStrip(market:_market,failed:_marketFailed),
      _section('Best ideas right now',link:'All decisions',tap:()=>widget.onNavigate('decisions-hub')),
      if(_ideas==null)_panel(_label(_ideasFailed?'Ideas unavailable · pull down to retry':_failed?'$_failureMessage · pull down to retry':'Loading ideas'))
      else if(_ideas!.ideas.isEmpty)_panel(_label('No live ideas right now. Open an engine below to see recent and expired setups.'))
      else for(var i=0;i<_ideas!.ideas.length;i++)MindIdeaTile(idea:_ideas!.ideas[i],rank:i+1),
      _section('Engines'),
      LayoutBuilder(builder:(context,c){
        final width=(c.maxWidth-8)/2;
        return Wrap(spacing:8,runSpacing:8,children:[
          for(final engine in MindTradingEngine.values)SizedBox(width:width,child:_engineCard(engine,snapshot)),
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
