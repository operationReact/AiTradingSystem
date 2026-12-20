import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../data/mind_fno_auto_paper_repository.dart';
import 'mind_widgets.dart';

/// Full-screen MintTick auto options (PAPER) experience. Every number comes from
/// the authenticated backend; anything missing is shown as unavailable, never zero.
/// Refreshes quietly every 12 seconds and keeps the last verified data on screen.
class MindAutoOptionsScreen extends StatefulWidget {
  const MindAutoOptionsScreen({required this.repository, super.key, this.refreshEvery=const Duration(seconds:12), this.embedded=false,this.focus});
  final MindFnoAutoPaperRepository repository;
  final Duration refreshEvery;
  final bool embedded;
  final String? focus;
  @override
  State<MindAutoOptionsScreen> createState()=>_MindAutoOptionsScreenState();
}

enum _Tab { home, positions, strategies, activity }

class _MindAutoOptionsScreenState extends State<MindAutoOptionsScreen> with WidgetsBindingObserver {
  List<FnoPaperRoom>? _rooms;
  String? _roomId;
  FnoPaperAutomationState? _state;
  List<FnoPaperCycleEvent> _events=const [];
  List<FnoOpportunityAudit>? _opportunityAudit;
  FnoOptionsIntelligence? _intel;
  FnoStrategyAnalytics? _analytics;
  List<FnoOpenBasket>? _open;
  DateTime? _verifiedAt;
  bool _loading=false, _toggling=false, _visible=true;
  String? _error;
  bool _optionalStale=false;
  _Tab _tab=_Tab.home;
  String? _expanded;
  Timer? _timer;
  int _generation=0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_loadRooms());
    _timer=Timer.periodic(widget.refreshEvery,(_){
      if(mounted && _visible && !_loading && !_toggling && _roomId!=null && ModalRoute.of(context)?.isCurrent!=false)unawaited(_load(quiet:true));
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible=state==AppLifecycleState.resumed;
    if(!_visible && mounted)setState(()=>_verifiedAt=null);
    if(_visible && _roomId!=null && !_loading && !_toggling)unawaited(_load(quiet:true));
  }

  Future<void> _loadRooms() async {
    try {
      final all=await widget.repository.rooms().timeout(const Duration(seconds:8));
      final rooms=widget.focus==null?all:all.where((r)=>r.focus==widget.focus).toList();
      if(!mounted)return;
      setState((){_rooms=rooms;_roomId=rooms.isEmpty?null:(rooms.where((r)=>r.name==(widget.focus?.toUpperCase()=='SWING'?'Mind Auto · F&O Positional':'Mind Auto · F&O Intraday')).firstOrNull??rooms.first).id;});
      if(_roomId!=null)await _load();
    } catch(_) {
      if(mounted)setState(()=>_error='PAPER rooms could not be loaded.');
    }
  }

  Future<T?> _optional<T>(Future<T> Function() call) async {
    try { return await call().timeout(const Duration(seconds:8)); } catch(_) { return null; }
  }

  Future<void> _load({bool quiet=false}) async {
    final id=_roomId;
    if(id==null || _loading || _toggling || !_visible)return;
    final generation=++_generation;
    setState((){_loading=true;if(!quiet)_error=null;});
    final repo=widget.repository;
    try {
      final results=await Future.wait<Object?>([
        repo.state(id).timeout(const Duration(seconds:8)),
        repo.history(id).timeout(const Duration(seconds:8)),
        (repo is MindFnoIntelligenceRepository)
            ? _optional(()=>(repo as MindFnoIntelligenceRepository).intelligence()) : Future<Object?>.value(null),
        (repo is MindFnoStrategyAnalyticsRepository)
            ? _optional(()=>(repo as MindFnoStrategyAnalyticsRepository).strategyAnalytics(id)) : Future<Object?>.value(null),
        (repo is MindFnoOpenBasketRepository)
            ? _optional(()=>(repo as MindFnoOpenBasketRepository).openBaskets(id)) : Future<Object?>.value(null),
        (repo is MindFnoOpportunityAuditRepository && _isDedicatedOptionsRoom())
            ? _optional(()=>(repo as MindFnoOpportunityAuditRepository).opportunityAudit(id)) : Future<Object?>.value(null),
      ]);
      if(!mounted || generation!=_generation || id!=_roomId)return;
      if(!_visible){setState(()=>_loading=false);return;}
      setState((){
        _state=results[0] as FnoPaperAutomationState;
        _events=results[1] as List<FnoPaperCycleEvent>;
        // A failed optional read keeps the last verified value instead of blanking the screen.
        _intel=(results[2] as FnoOptionsIntelligence?)??_intel;
        _analytics=(results[3] as FnoStrategyAnalytics?)??_analytics;
        _open=(results[4] as List<FnoOpenBasket>?)??_open;
        _opportunityAudit=(results[5] as List<FnoOpportunityAudit>?)??_opportunityAudit;
        _optionalStale=(repo is MindFnoIntelligenceRepository && results[2]==null)||(repo is MindFnoStrategyAnalyticsRepository && results[3]==null)||(repo is MindFnoOpenBasketRepository && results[4]==null)||(repo is MindFnoOpportunityAuditRepository && _isDedicatedOptionsRoom() && results[5]==null);
        _verifiedAt=DateTime.now();_loading=false;_error=null;
      });
    } catch(_) {
      if(!mounted || generation!=_generation)return;
      setState((){_loading=false;_verifiedAt=null;_error=quiet?'Reconnecting · showing last verified data':'Automation status could not be verified.';
        if(!quiet){_state=null;}});
    }
  }

  Future<void> _confirmToggle() async {
    final state=_state;final id=_roomId;
    if(state==null || id==null || _toggling || _stale || !_visible)return;
    final stopping=state.enabled;
    final openCount=_open?.length;
    final ok=await showModalBottomSheet<bool>(
      context:context,backgroundColor:MindPalette.card,
      shape:const RoundedRectangleBorder(borderRadius:BorderRadius.vertical(top:Radius.circular(20))),
      builder:(context)=>_ConfirmSheet(stopping:stopping,openCount:openCount));
    if(ok!=true || !mounted || !_visible || _stale || _error!=null || _roomId!=id || _state?.enabled!=stopping)return;
    ++_generation;
    _loading=false;
    setState(()=>_toggling=true);
    try {
      final next=await widget.repository.setEnabled(id,!stopping).timeout(const Duration(seconds:10));
      if(mounted)setState((){_state=next;_toggling=false;_verifiedAt=null;});
      await _load();
    } catch(_) {
      if(mounted)setState((){_toggling=false;_state=null;_verifiedAt=null;_error='Control outcome not confirmed. Refresh before retrying.';});
    }
  }

  Future<void> _pauseEntries() async {
    final repo=widget.repository;
    final state=_state; final id=_roomId;
    if(repo is! MindFnoEntryPauseRepository||state==null||!state.enabled||id==null||_stale||_toggling)return;
    ++_generation; _loading=false;
    setState(()=>_toggling=true);
    try {
      final next=await (repo as MindFnoEntryPauseRepository).pauseEntries(id,!state.entriesPaused).timeout(const Duration(seconds:10));
      if(mounted)setState((){_state=next;_toggling=false;_verifiedAt=null;});
      await _load();
    } catch(_) {
      if(mounted)setState((){_toggling=false;_state=null;_verifiedAt=null;_error='Control outcome unknown. Refresh before retrying.';});
    }
  }

  bool get _stale=>_verifiedAt==null || DateTime.now().difference(_verifiedAt!)>const Duration(seconds:45);

  @override
  Widget build(BuildContext context) {
    final content=Column(children:[
        _header(),
        if(widget.embedded) _nav(),
        if(_optionalStale) const Padding(padding:EdgeInsets.symmetric(horizontal:12,vertical:3),child:Text('Some analytics or marks unavailable · last known values',style:TextStyle(color:MindPalette.yellow,fontSize:11))),
        Expanded(child:RefreshIndicator(
          color:MindPalette.mint,backgroundColor:MindPalette.card,
          onRefresh:()=>_load(),
          child:ListView(
            key:PageStorageKey('mind-auto-options-${_tab.name}'),
            padding:EdgeInsets.fromLTRB(widget.embedded?12:16,10,widget.embedded?12:16,20),
            children:switch(_tab){
              _Tab.home=>_home(),
              _Tab.positions=>_positions(),
              _Tab.strategies=>_strategies(),
              _Tab.activity=>_activity(),
            },
          ),
        )),
        if(!widget.embedded) _nav(),
      ]);
    if(widget.embedded)return ColoredBox(key:const ValueKey('mind-auto-options-screen'),color:MindPalette.background,child:content);
    return Scaffold(key:const ValueKey('mind-auto-options-screen'),backgroundColor:MindPalette.background,body:SafeArea(bottom:false,child:content));
  }

  // ───────────────────────────── header ─────────────────────────────
  Widget _header() {
    final state=_state;
    final on=state?.enabled==true;
    final statusColor=state==null?MindPalette.yellow:on?MindPalette.mint:MindPalette.yellow;
    final status=state==null?'Status not verified':on?'Automation ON':'Automation STOPPED';
    final checked=state?.lastRunAt==null?'no cycle yet':'checked ${_ago(state!.lastRunAt!)}';
    return Container(
      padding:const EdgeInsets.fromLTRB(16,10,16,12),
      decoration:const BoxDecoration(border:Border(bottom:BorderSide(color:MindPalette.border))),
      child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Row(children:[
          if(!widget.embedded && Navigator.of(context).canPop())IconButton(
            tooltip:'Back',onPressed:()=>Navigator.of(context).maybePop(),
            icon:const Icon(Icons.arrow_back,color:MindPalette.text)),
          Container(width:32,height:32,decoration:BoxDecoration(color:MindPalette.mint,borderRadius:BorderRadius.circular(9)),
            child:const Icon(Icons.trending_up,color:MindPalette.background,size:19)),
          const SizedBox(width:10),
          Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Text(widget.embedded?'Auto Options':'MintTick Mind · Auto options',style:TextStyle(color:MindPalette.text,fontSize:15,fontWeight:FontWeight.w800)),
            Text(_roomName()??'Select a funded F&O PAPER room',overflow:TextOverflow.ellipsis,
              style:const TextStyle(color:MindPalette.muted,fontSize:11)),
          ])),
          const MindTag('PAPER',color:MindPalette.yellow),
        ]),
        if((_rooms?.length??0)>1)...[
          const SizedBox(height:8),
          DropdownButtonFormField<String>(
            key:const ValueKey('mind-auto-options-room'),
            initialValue:_roomId,isExpanded:true,dropdownColor:MindPalette.panel,
            decoration:const InputDecoration(labelText:'F&O PAPER room',isDense:true),
            items:[for(final r in _rooms!)DropdownMenuItem(value:r.id,child:Text(r.name,overflow:TextOverflow.ellipsis))],
            onChanged:_toggling?null:(id){if(id!=null&&id!=_roomId){setState((){++_generation;_loading=false;_verifiedAt=null;_roomId=id;_state=null;_events=const [];_opportunityAudit=null;_open=null;_analytics=null;_intel=null;});unawaited(_load());}},
          ),
        ],
        const SizedBox(height:10),
        Container(
          padding:const EdgeInsets.symmetric(horizontal:10,vertical:8),
          decoration:BoxDecoration(color:MindPalette.panel,borderRadius:BorderRadius.circular(10),border:Border.all(color:MindPalette.border)),
          child:Row(children:[
            Container(width:8,height:8,decoration:BoxDecoration(color:statusColor,shape:BoxShape.circle)),
            const SizedBox(width:8),
            Text(status,key:const ValueKey('mind-auto-options-status'),
              style:TextStyle(color:statusColor,fontSize:12,fontWeight:FontWeight.w800)),
            const Spacer(),
            Flexible(child:Text(_error??(_stale?'$checked · data may be stale':checked),overflow:TextOverflow.ellipsis,textAlign:TextAlign.end,
              style:TextStyle(color:_error!=null?MindPalette.red:MindPalette.muted,fontSize:11))),
          ]),
        ),
      ]),
    );
  }

  bool _isDedicatedOptionsRoom()=>const {'Mind Auto · F&O Intraday','Mind Auto · F&O Positional'}.contains(_roomName());

  String? _roomName(){
    for(final r in _rooms??const <FnoPaperRoom>[]){if(r.id==_roomId)return r.name;}
    return null;
  }

  // ───────────────────────────── home ─────────────────────────────
  List<Widget> _home() {
    if(_rooms!=null && _rooms!.isEmpty)return [const MindEmptyState('Create and fund a dedicated F&O PAPER Intraday or Swing room first.')];
    final today=DateTime.now();
    final todays=_events.where((e)=>_sameDay(e.at.toLocal(),today)).toList()..sort((a,b)=>a.at.compareTo(b.at));
    final realized=todays.fold<int>(0,(s,e)=>s+(e.action=='EXIT'?(e.realizedPnlPaise??0):0));
    final openMarks=_open;
    final unrealized=openMarks==null||openMarks.any((b)=>b.unrealizedPaise==null)?null:openMarks.fold<int>(0,(s,b)=>s+b.unrealizedPaise!);
    final total=unrealized==null?null:realized+unrealized;
    final curve=<double>[0];
    var running=0;
    for(final e in todays){if(e.action=='EXIT' && e.realizedPnlPaise!=null){running+=e.realizedPnlPaise!;curve.add(running/100);}}
    if(unrealized!=null)curve.add((running+unrealized)/100);
    final intel=_intel;
    return [
      _card(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Row(children:[
          const Expanded(child:Text('TODAY · VIRTUAL P&L',style:TextStyle(color:MindPalette.muted,fontSize:11,fontWeight:FontWeight.w800,letterSpacing:0.8))),
          if(_stale)const MindTag('STALE',color:MindPalette.yellow),
        ]),
        const SizedBox(height:6),
        Text(total==null?(openMarks==null?'—':'Mark unavailable'):_rupees(total,sign:true),
          key:const ValueKey('mind-auto-options-total'),
          style:TextStyle(color:total==null?MindPalette.muted:_pnlColor(total),fontSize:32,fontWeight:FontWeight.w700,
            fontFeatures:const [FontFeature.tabularFigures()],letterSpacing:-0.5)),
        const SizedBox(height:8),
        SizedBox(height:46,width:double.infinity,child:CustomPaint(painter:_CurvePainter(curve))),
        const SizedBox(height:10),
        Row(children:[
          Expanded(child:_stat('Realized today',_rupees(realized,sign:true))),
          Expanded(child:_stat('Open (marked)',unrealized==null?'—':_rupees(unrealized,sign:true))),
          Expanded(child:_stat('Open baskets',openMarks==null?'—':'${openMarks.length}')),
        ]),
      ])),
      const SizedBox(height:12),
      if(intel!=null)Wrap(spacing:8,runSpacing:8,children:[
        _chip(_title(intel.regime)),
        if(intel.ivVersusRealized!=null)_chip('${_title(intel.ivVersusRealized!)}${intel.atmIv==null?'':' · ${intel.atmIv!.toStringAsFixed(1)}%'}'),
        if(intel.vix!=null)_chip('VIX ${intel.vix!.toStringAsFixed(1)}'),
        if(intel.daysToExpiry!=null)_chip(intel.expiryDay?'Expiry day':'${intel.daysToExpiry} days to expiry'),
        if(intel.termStructure!=null && intel.termStructure!='INSUFFICIENT_EXPIRIES')_chip('Term: ${_title(intel.termStructure!)}'),
        if(intel.liquidityStatus!=null)_chip('Liquidity: ${_title(intel.liquidityStatus!)}'),
      ])
      else _muted('Market context unavailable.'),
      for(final e in (intel?.upcomingEvents??const <FnoMarketEvent>[]).take(2))...[
        const SizedBox(height:10),
        _banner(Icons.event_outlined,'${_title(e.kind)} · ${e.date}',
          '${e.title}. Short-premium strategies stay paused until it passes expiry.'),
      ],
      const SizedBox(height:16),
      _sectionHead('Open positions',action:openMarks==null||openMarks.isEmpty?null:'See all ${openMarks.length}',onAction:()=>setState(()=>_tab=_Tab.positions)),
      if(openMarks==null)_muted('Open baskets not verified yet.')
      else if(openMarks.isEmpty)_muted('No open baskets.')
      else for(final b in openMarks.take(2))Padding(padding:const EdgeInsets.only(bottom:8),child:_basketRow(b)),
      const SizedBox(height:10),
      _sectionHead('What the bot did',action:_events.isEmpty?null:'Full log',onAction:()=>setState(()=>_tab=_Tab.activity)),
      if(_events.isEmpty)_muted(_state==null?'History not verified.':'No cycles recorded yet.')
      else for(final e in _events.take(4))_activityLine(e),
      const SizedBox(height:16),
      if(widget.repository is MindFnoEntryPauseRepository&&_state?.enabled==true)...[
        FilledButton(onPressed:_toggling||_stale?null:_pauseEntries,
          child:Text(_state!.entriesPaused?'Resume new entries':'Pause new entries · keep exits active')),
        if(_state!.entriesPaused)_muted('New entries paused. Open-position checks continue.'),
        const SizedBox(height:8),
      ],
      _toggleButton(),
    ];
  }

  Widget _toggleButton(){
    final state=_state;
    final on=state?.enabled==true;
    return SizedBox(height:52,child:on
      ? OutlinedButton(
          key:const ValueKey('mind-auto-options-toggle'),
          onPressed:_toggling||_stale?null:_confirmToggle,
          style:OutlinedButton.styleFrom(foregroundColor:MindPalette.red,side:const BorderSide(color:MindPalette.red),
            shape:RoundedRectangleBorder(borderRadius:BorderRadius.circular(14))),
          child:Text(_toggling?'Confirming…':'Stop automation',style:const TextStyle(fontSize:15,fontWeight:FontWeight.w800)))
      : FilledButton(
          key:const ValueKey('mind-auto-options-toggle'),
          onPressed:state==null||_toggling||_stale?null:_confirmToggle,
          style:FilledButton.styleFrom(backgroundColor:MindPalette.mint,foregroundColor:MindPalette.background,
            shape:RoundedRectangleBorder(borderRadius:BorderRadius.circular(14))),
          child:Text(_toggling?'Confirming…':'Start automation',style:const TextStyle(fontSize:15,fontWeight:FontWeight.w800))));
  }

  // ───────────────────────────── positions ─────────────────────────────
  List<Widget> _positions(){
    final open=_open;
    if(open==null)return [_title2('Open positions'),_muted('Open baskets not verified yet.')];
    final marks=open.any((b)=>b.unrealizedPaise==null)?null:open.fold<int>(0,(s,b)=>s+b.unrealizedPaise!);
    final spot=_spot();
    return [
      Row(children:[
        Expanded(child:_title2('Open positions')),
        Text(marks==null?'—':_rupees(marks,sign:true),style:TextStyle(color:marks==null?MindPalette.muted:_pnlColor(marks),fontSize:15,fontWeight:FontWeight.w700)),
      ]),
      const SizedBox(height:10),
      if(open.isEmpty)_muted('No open baskets. New entries appear here as the bot opens them.'),
      for(final b in open)Padding(padding:const EdgeInsets.only(bottom:10),child:_basketCard(b,b.underlying=='NSE_INDEX|Nifty 50'?spot:null)),
    ];
  }

  num? _spot(){
    final i=_intel;
    if(i?.expectedLow==null||i?.expectedHigh==null)return null;
    return (i!.expectedLow!+i.expectedHigh!)/2;
  }

  Widget _basketRow(FnoOpenBasket b)=>Material(color:MindPalette.card,borderRadius:BorderRadius.circular(14),
    child:InkWell(borderRadius:BorderRadius.circular(14),
      onTap:()=>setState((){_tab=_Tab.positions;_expanded=b.id;}),
      child:Container(padding:const EdgeInsets.all(13),
        decoration:BoxDecoration(borderRadius:BorderRadius.circular(14),border:Border.all(color:MindPalette.border)),
        child:Row(children:[
          Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Text(_strategyName(b.strategyId),style:const TextStyle(color:MindPalette.text,fontSize:14,fontWeight:FontWeight.w700)),
            const SizedBox(height:3),
            Text(_basketMeta(b),style:const TextStyle(color:MindPalette.muted,fontSize:11)),
          ])),
          Text(b.unrealizedPaise==null?'Mark unavailable':_rupees(b.unrealizedPaise!,sign:true),
            style:TextStyle(color:b.unrealizedPaise==null?MindPalette.yellow:_pnlColor(b.unrealizedPaise!),fontSize:14,fontWeight:FontWeight.w700)),
        ]))));

  String _monitorText(FnoOpenBasket b){
    if(_state?.enabled!=true)return 'Position management stopped';
    final age=DateTime.now().difference(b.monitorCheckedAt!);
    if(age>const Duration(seconds:45))return 'Last position check: ${age.inMinutes}m ago';
    return switch(b.monitorReason){
      'BASKET_EXIT_QUOTE_UNAVAILABLE'||'BASKET_EXIT_QUOTES_STALE'=>'Waiting for fresh exit quotes · no simulated fill',
      'BASKET_TARGET_STOP_NOT_REACHED'=>'Monitoring · holding, no exit trigger',
      'BASKET_MAINTENANCE_MARGIN_UNAVAILABLE'=>'Monitoring · margin quote unavailable',
      _=>'Monitoring · ${(b.monitorReason??"checking").replaceAll("_"," ").toLowerCase()}',
    };
  }

  String _profileText(String? profile){
    final parts=profile?.split(':')??const <String>[];
    if(parts.length!=6)return 'Exit thresholds unavailable';
    final values=parts.skip(2).map(int.tryParse).toList();
    if(values.any((v)=>v==null))return 'Exit thresholds unavailable';
    String percent(int i)=>(values[i]!/100).toStringAsFixed(1);
    return 'Target ${percent(0)}% · Stop ${percent(1)}% · Trail ${percent(2)}% / ${percent(3)}%';
  }

  Widget _basketCard(FnoOpenBasket b,num? spot){
    final expanded=_expanded==b.id;
    final adjustments=(_analytics?.adjustments??const <FnoAdjustment>[]).where((a)=>a.basketId==b.id).toList();
    return AnimatedContainer(
      duration:const Duration(milliseconds:180),
      clipBehavior:Clip.antiAlias,
      decoration:BoxDecoration(color:MindPalette.card,borderRadius:BorderRadius.circular(16),
        border:Border.all(color:expanded?MindPalette.mint:MindPalette.border)),
      child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
        InkWell(
          key:ValueKey('mind-auto-options-basket-${b.id}'),
          borderRadius:BorderRadius.circular(16),
          onTap:()=>setState(()=>_expanded=expanded?null:b.id),
          child:Padding(padding:const EdgeInsets.all(14),child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Row(crossAxisAlignment:CrossAxisAlignment.start,children:[
              Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
                Text(_strategyName(b.strategyId),style:const TextStyle(color:MindPalette.text,fontSize:15,fontWeight:FontWeight.w700)),
                const SizedBox(height:3),
                Text(_basketMeta(b),style:const TextStyle(color:MindPalette.muted,fontSize:11)),
              ])),
              Column(crossAxisAlignment:CrossAxisAlignment.end,children:[
                Text(b.unrealizedPaise==null?'Mark unavailable':_rupees(b.unrealizedPaise!,sign:true),
                  style:TextStyle(color:b.unrealizedPaise==null?MindPalette.yellow:_pnlColor(b.unrealizedPaise!),fontSize:15,fontWeight:FontWeight.w700)),
                const SizedBox(height:3),
                Text('Locked ${_rupees(b.lockedPaise)}',style:const TextStyle(color:MindPalette.muted,fontSize:11)),
              ]),
            ]),
            if(b.reservedShares!=null)...[
              const SizedBox(height:8),
              Text('${b.reservedShares} paper shares reserved · option P&L shown above',style:const TextStyle(color:MindPalette.muted,fontSize:11)),
              Text(b.combinedPnlPaise==null?'Combined mark unavailable':'Stock + option P&L since hedge entry: ${_rupees(b.combinedPnlPaise!,sign:true)}',
                style:TextStyle(color:b.combinedPnlPaise==null?MindPalette.yellow:_pnlColor(b.combinedPnlPaise!),fontSize:12)),
            ],
            if(b.exitProfile!=null)...[
              const SizedBox(height:6),
              Text(_profileText(b.exitProfile),style:const TextStyle(fontSize:11,color:MindPalette.muted)),
              const Text('Fixed at entry · reserved capital basis',style:TextStyle(fontSize:10,color:MindPalette.muted)),
            ],
            if(b.monitorCheckedAt!=null)...[
              const SizedBox(height:8),
              Text(_monitorText(b),style:TextStyle(fontSize:12,color:
                b.monitorReason=='BASKET_EXIT_QUOTE_UNAVAILABLE'||b.monitorReason=='BASKET_EXIT_QUOTES_STALE'
                  ?MindPalette.yellow:MindPalette.muted)),
            ],
            const SizedBox(height:10),
            if(b.reservedShares==null) Semantics(label:'Expiry payoff of ${_strategyName(b.strategyId)}',
              child:SizedBox(height:72,width:double.infinity,child:CustomPaint(painter:_PayoffPainter(b.legs,spot)))),
            const SizedBox(height:4),
            if(b.reservedShares==null) Text(spot==null?'Payoff at expiry · tap for legs':'Payoff at expiry · yellow line = NIFTY now · tap for legs',
              style:const TextStyle(color:MindPalette.muted,fontSize:11)),
          ])),
        ),
        if(expanded)Container(
          decoration:const BoxDecoration(color:MindPalette.panel,
            border:Border(top:BorderSide(color:MindPalette.border))),
          padding:const EdgeInsets.all(14),
          child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            for(final l in b.legs)Padding(padding:const EdgeInsets.only(bottom:8),child:Row(children:[
              Container(width:40,padding:const EdgeInsets.symmetric(vertical:3),
                decoration:BoxDecoration(color:l.quantity>0?MindPalette.mint:MindPalette.red,borderRadius:BorderRadius.circular(5)),
                child:Text(l.quantity>0?'BUY':'SELL',textAlign:TextAlign.center,
                  style:const TextStyle(color:MindPalette.background,fontSize:10,fontWeight:FontWeight.w800))),
              const SizedBox(width:8),
              Expanded(child:Text('${l.quantity.abs()} × ${_strike(l.strike)} ${l.type}${l.adjustment?' · hedge':''}',
                style:const TextStyle(color:MindPalette.text,fontSize:12))),
              Text('₹${l.entryPrice.toStringAsFixed(2)} → ${l.bid==null||l.ask==null?'no quote':'₹${(l.quantity>0?l.bid!:l.ask!).toStringAsFixed(2)}'}',
                style:const TextStyle(color:MindPalette.muted,fontSize:12,fontFeatures:[FontFeature.tabularFigures()])),
            ])),
            if(b.regime!=null)Text('Entered in a ${_title(b.regime!).toLowerCase()} market',style:const TextStyle(color:MindPalette.muted,fontSize:11)),
            Text(_title(b.markStatus),style:const TextStyle(color:MindPalette.muted,fontSize:11)),
            for(final a in adjustments)Padding(padding:const EdgeInsets.only(top:6),child:Text(
              '${_title(a.kind)} ${_time(a.at)} · Δ ${a.deltaBefore?.toStringAsFixed(1)??'—'} → ${a.deltaAfter?.toStringAsFixed(1)??'—'} · charges ${_rupees(a.feesPaise)}',
              style:const TextStyle(color:MindPalette.yellow,fontSize:12))),
          ])),
      ]),
    );
  }

  // ───────────────────────────── strategies ─────────────────────────────
  List<Widget> _strategies(){
    final a=_analytics;
    if(a==null)return [_title2('Strategy scoreboard'),_muted('Strategy analytics not verified yet.')];
    final weights={for(final w in a.allocation)w.strategyId:w};
    final blocked=a.catalog.where((c)=>!c.executable).toList();
    return [
      _title2('Strategy scoreboard'),
      const SizedBox(height:4),
      Text('Closed PAPER baskets only. Under ${a.minimumSample} trades a strategy is still exploring, not proof of an edge.',
        style:const TextStyle(color:MindPalette.muted,fontSize:12)),
      const SizedBox(height:12),
      if(a.strategies.isEmpty)_muted('No closed baskets yet.'),
      for(final m in a.strategies)Padding(padding:const EdgeInsets.only(bottom:10),child:_card(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Row(children:[
          Expanded(child:Text(_strategyName(m.strategyId),style:const TextStyle(color:MindPalette.text,fontSize:14,fontWeight:FontWeight.w700))),
          Text(_rupees(m.netPnlPaise,sign:true),style:TextStyle(color:_pnlColor(m.netPnlPaise),fontSize:14,fontWeight:FontWeight.w700)),
        ]),
        const SizedBox(height:8),
        Wrap(spacing:14,runSpacing:4,children:[
          _kv('Win',m.winRate==null?'—':'${(m.winRate!*100).toStringAsFixed(0)}%'),
          _kv('PF',m.profitFactor?.toStringAsFixed(2)??'—'),
          _kv('Expectancy',m.expectancyPaise==null?'—':_rupees(m.expectancyPaise!,sign:true)),
          _kv('Max DD',_rupees(m.maxDrawdownPaise)),
          _kv('Costs',_rupees(m.feesPaise+m.slippagePaise)),
        ]),
        const SizedBox(height:10),
        Row(children:[
          Expanded(child:ClipRRect(borderRadius:BorderRadius.circular(3),child:LinearProgressIndicator(
            value:(m.closed/math.max(1,a.minimumSample)).clamp(0.0,1.0).toDouble(),minHeight:6,
            backgroundColor:MindPalette.border,color:m.exploring?MindPalette.muted:MindPalette.mint))),
          const SizedBox(width:10),
          Text(m.exploring?'Exploring ${m.closed}/${a.minimumSample}':'${m.closed} trades · reviewable',
            style:TextStyle(color:m.exploring?MindPalette.muted:MindPalette.mint,fontSize:11,fontWeight:FontWeight.w700)),
        ]),
        if(weights[m.strategyId]!=null)Padding(padding:const EdgeInsets.only(top:6),child:Text(
          'Suggested weight ${(weights[m.strategyId]!.weight*100).toStringAsFixed(0)}% (advisory, not applied)',
          style:const TextStyle(color:MindPalette.muted,fontSize:11))),
      ]))),
      if(_isDedicatedOptionsRoom())...[
        const SizedBox(height:6),
        _sectionHead('Forward evidence'),
        const Text('Reconciled trades only, grouped by market regime, underlying and entry days to expiry. After 30 training and 15 later-session validation trades, consistent results can adjust PAPER priority. Risk and exit rules stay fixed.',
          style:TextStyle(color:MindPalette.muted,fontSize:11)),
        if(a.forwardEvidence.isEmpty)
          const Text('Awaiting reconciled trades with entry-time profiles.',style:TextStyle(color:MindPalette.muted,fontSize:12)),
        for(final e in a.forwardEvidence)Padding(
          padding:const EdgeInsets.symmetric(vertical:5),
          child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Text('${_strategyName(e.strategyId)} · ${_title(e.regime)}',
              style:const TextStyle(color:MindPalette.text,fontSize:12)),
            if(e.underlying!=null && e.tenor!=null)Text('${e.underlying!.split("|").last} · ${_title(e.tenor!)} · Priority ${e.priorityAdjustment??0}',
              style:const TextStyle(color:MindPalette.muted,fontSize:11)),
            if(e.underlying==null)const Text('Legacy aggregate · not expiry-specific',style:TextStyle(color:MindPalette.muted,fontSize:11)),
            Text('Train ${e.trainingCount}/30 · Validation ${e.validationCount}/15 · ${e.status=="REVIEW_ONLY"?"Evidence eligible":"Collecting evidence"}',
              style:const TextStyle(color:MindPalette.muted,fontSize:11)),
            Text('Mean return: train ${e.trainingReturn==null?"—":"${(e.trainingReturn!*100).toStringAsFixed(2)}%"} · validation ${e.validationReturn==null?"—":"${(e.validationReturn!*100).toStringAsFixed(2)}%"}',
              style:const TextStyle(color:MindPalette.muted,fontSize:11)),
          ])),
      ],
      if(a.byRegime.isNotEmpty)...[
        const SizedBox(height:6),
        _sectionHead('By market regime'),
        for(final m in a.byRegime)Padding(padding:const EdgeInsets.only(bottom:6),child:Row(children:[
          Expanded(child:Text('${_strategyName(m.strategyId)} · ${_title(m.regime??'UNRECORDED')}',style:const TextStyle(color:MindPalette.text,fontSize:12))),
          Text('${m.closed} · ${_rupees(m.netPnlPaise,sign:true)}',style:TextStyle(color:_pnlColor(m.netPnlPaise),fontSize:12)),
        ])),
      ],
      if(blocked.isNotEmpty)...[
        const SizedBox(height:10),
        _sectionHead('Not traded automatically'),
        for(final c in blocked)Padding(padding:const EdgeInsets.only(bottom:6),child:Text(
          '${c.name}: ${_title(c.reason??'').toLowerCase()}',style:const TextStyle(color:MindPalette.muted,fontSize:12))),
      ],
    ];
  }

  // ───────────────────────────── activity ─────────────────────────────
  List<Widget> _activity()=>[
    if(_isDedicatedOptionsRoom() && widget.repository is MindFnoOpportunityAuditRepository)...[
      _title2('Opportunity → outcome'),
      const SizedBox(height:6),
      if(_opportunityAudit==null)_muted('Opportunity audit unavailable.'),
      if(_opportunityAudit?.isEmpty==true)_muted('No qualifying recorded opportunities yet.'),
      for(final decision in _opportunityAudit??const <FnoOpportunityAudit>[])
        Padding(padding:const EdgeInsets.only(bottom:7),child:_card(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Row(children:[
            Expanded(child:Text('${_underlyingName(decision.symbol)} · ${_strategyName(decision.strategy)}',
              style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700,fontSize:13))),
            Text(decision.pnl!=null?_rupees(decision.pnl!,sign:true):decision.basketId!=null?'OPEN':decision.status.replaceAll('_',' '),
              style:TextStyle(color:decision.pnl==null?MindPalette.muted:decision.pnl!>=0?MindPalette.mint:MindPalette.red,fontSize:11,fontWeight:FontWeight.w700)),
          ]),
          Text(_time(decision.at),style:const TextStyle(color:MindPalette.muted,fontSize:11)),
          Text(decision.researchReason.replaceAll('_',' '),style:const TextStyle(color:MindPalette.muted,fontSize:12)),
          if(decision.basketId==null)Text(decision.reason.replaceAll('_',' '),style:const TextStyle(color:MindPalette.yellow,fontSize:11)),
          if(decision.basketId!=null)Text('Entry audit: ${decision.entryAudit??'Unverified'} · Wallet: ${decision.walletAudit??'Unverified'}',
            style:const TextStyle(color:MindPalette.muted,fontSize:11)),
        ]))),
      const SizedBox(height:12),
    ],
    _title2('Activity'),
    const SizedBox(height:10),
    if(_events.isEmpty)_muted(_state==null?'History not verified.':'No cycles recorded yet.'),
    for(final e in _events)Padding(padding:const EdgeInsets.only(bottom:8),child:Container(
      padding:const EdgeInsets.all(12),
      decoration:BoxDecoration(color:MindPalette.card,borderRadius:BorderRadius.circular(12),border:Border.all(color:MindPalette.border)),
      child:Row(crossAxisAlignment:CrossAxisAlignment.start,children:[
        _kindTag(e),
        const SizedBox(width:10),
        Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Text(describeCycle(e),style:const TextStyle(color:MindPalette.text,fontSize:13)),
          const SizedBox(height:3),
          Text('${_time(e.at)}${e.realizedPnlPaise==null||e.action!='EXIT'?'':' · ${_rupees(e.realizedPnlPaise!,sign:true)}'}',
            style:const TextStyle(color:MindPalette.muted,fontSize:11)),
        ])),
      ]))),
  ];

  Widget _activityLine(FnoPaperCycleEvent e)=>Padding(padding:const EdgeInsets.only(bottom:8),child:Row(crossAxisAlignment:CrossAxisAlignment.start,children:[
    Container(margin:const EdgeInsets.only(top:5),width:8,height:8,decoration:BoxDecoration(color:_kindColor(e),shape:BoxShape.circle)),
    const SizedBox(width:10),
    Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Text(describeCycle(e),style:const TextStyle(color:MindPalette.text,fontSize:13)),
      Text(_time(e.at),style:const TextStyle(color:MindPalette.muted,fontSize:11)),
    ])),
  ]));

  Widget _kindTag(FnoPaperCycleEvent e)=>Container(
    padding:const EdgeInsets.symmetric(horizontal:6,vertical:3),
    decoration:BoxDecoration(color:_kindColor(e),borderRadius:BorderRadius.circular(5)),
    child:Text(_kindLabel(e),style:const TextStyle(color:MindPalette.background,fontSize:10,fontWeight:FontWeight.w800)));

  String _kindLabel(FnoPaperCycleEvent e)=>switch(e.action){
    'ENTER'=>'ENTER','EXIT'=>'EXIT','ADJUST'=>'HEDGE',
    _=>e.status=='BLOCKED'?'BLOCKED':'SKIP'};
  Color _kindColor(FnoPaperCycleEvent e)=>switch(e.action){
    'ENTER'||'EXIT'=>MindPalette.mint,'ADJUST'=>MindPalette.yellow,
    _=>e.status=='BLOCKED'?MindPalette.red:MindPalette.muted};

  // ───────────────────────────── nav ─────────────────────────────
  Widget _nav(){
    Widget item(_Tab t,IconData icon,String label){
      final selected=_tab==t;
      return Expanded(child:Semantics(selected:selected,button:true,label:label,child:InkWell(
        key:ValueKey('mind-auto-options-tab-${t.name}'),
        onTap:()=>setState(()=>_tab=t),
        child:SizedBox(height:widget.embedded?44:62,child:Column(mainAxisAlignment:MainAxisAlignment.center,mainAxisSize:MainAxisSize.min,children:[
          if(!widget.embedded) Icon(icon,size:22,color:selected?MindPalette.mint:MindPalette.muted),
          if(!widget.embedded) const SizedBox(height:3),
          Text(label,style:TextStyle(color:selected?MindPalette.mint:MindPalette.muted,fontSize:11,fontWeight:FontWeight.w700)),
        ])))));
    }
    return Container(
      decoration:const BoxDecoration(color:MindPalette.panel,border:Border(top:BorderSide(color:MindPalette.border))),
      child:SafeArea(top:false,bottom:!widget.embedded,child:Row(children:[
        item(_Tab.home,Icons.home_outlined,'Home'),
        item(_Tab.positions,Icons.view_list_outlined,'Positions'),
        item(_Tab.strategies,Icons.bar_chart,'Strategies'),
        item(_Tab.activity,Icons.timeline,'Activity'),
      ])));
  }

  // ───────────────────────────── small pieces ─────────────────────────────
  Widget _card({required Widget child})=>Container(
    padding:const EdgeInsets.all(12),
    decoration:BoxDecoration(color:MindPalette.card,borderRadius:BorderRadius.circular(12),border:Border.all(color:MindPalette.border)),
    child:child);
  Widget _stat(String label,String value)=>Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
    Text(label,style:const TextStyle(color:MindPalette.muted,fontSize:11)),
    const SizedBox(height:2),
    Text(value,style:const TextStyle(color:MindPalette.text,fontSize:14,fontWeight:FontWeight.w600,fontFeatures:[FontFeature.tabularFigures()])),
  ]);
  Widget _kv(String k,String v)=>Text.rich(TextSpan(children:[
    TextSpan(text:'$k ',style:const TextStyle(color:MindPalette.muted,fontSize:12)),
    TextSpan(text:v,style:const TextStyle(color:MindPalette.text,fontSize:12,fontWeight:FontWeight.w600)),
  ]));
  Widget _chip(String text)=>Container(
    padding:const EdgeInsets.symmetric(horizontal:11,vertical:7),
    decoration:BoxDecoration(color:MindPalette.card,borderRadius:BorderRadius.circular(999),border:Border.all(color:MindPalette.border)),
    child:Text(text,style:const TextStyle(color:MindPalette.text,fontSize:12,fontWeight:FontWeight.w600)));
  Widget _banner(IconData icon,String title,String body)=>Container(
    padding:const EdgeInsets.all(12),
    decoration:BoxDecoration(color:MindPalette.panel,borderRadius:BorderRadius.circular(12),border:Border.all(color:MindPalette.yellow)),
    child:Row(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Icon(icon,color:MindPalette.yellow,size:18),
      const SizedBox(width:10),
      Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Text(title,style:const TextStyle(color:MindPalette.yellow,fontSize:13,fontWeight:FontWeight.w700)),
        const SizedBox(height:2),
        Text(body,style:const TextStyle(color:MindPalette.muted,fontSize:12)),
      ])),
    ]));
  Widget _sectionHead(String title,{String? action,VoidCallback? onAction})=>SizedBox(height:44,child:Row(children:[
    Expanded(child:Text(title,style:const TextStyle(color:MindPalette.text,fontSize:13,fontWeight:FontWeight.w800))),
    if(action!=null)TextButton(onPressed:onAction,
      child:Text(action,style:const TextStyle(color:MindPalette.mint,fontSize:12,fontWeight:FontWeight.w700))),
  ]));
  Widget _title2(String t)=>Text(t,style:const TextStyle(color:MindPalette.text,fontSize:18,fontWeight:FontWeight.w800));
  Widget _muted(String t)=>Padding(padding:const EdgeInsets.symmetric(vertical:6),
    child:Text(t,style:const TextStyle(color:MindPalette.muted,fontSize:12)));

  String _basketMeta(FnoOpenBasket b){
    final parts=<String>[_underlyingName(b.underlying),b.expiry];
    if(b.regime!=null)parts.add(_title(b.regime!));
    parts.add('${b.legs.length} legs');
    if(b.adjustments>0)parts.add('${b.adjustments} adj');
    return parts.join(' · ');
  }
}

class _ConfirmSheet extends StatelessWidget {
  const _ConfirmSheet({required this.stopping,required this.openCount});
  final bool stopping;
  final int? openCount;
  @override
  Widget build(BuildContext context)=>SafeArea(child:Padding(
    padding:const EdgeInsets.fromLTRB(18,20,18,22),
    child:Column(mainAxisSize:MainAxisSize.min,crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      Text(stopping?'Stop PAPER automation?':'Start PAPER automation?',
        style:const TextStyle(color:MindPalette.text,fontSize:17,fontWeight:FontWeight.w800)),
      const SizedBox(height:10),
      Text(stopping
          ? 'The bot will stop opening new trades and stop auto-exiting your ${openCount==null?'open':'$openCount open'} positions. Stops, targets and hedges will not run until you start it again.'
          : 'The bot will look for setups every cycle, place virtual orders and manage exits in this PAPER room. No real money or broker orders are involved.',
        style:const TextStyle(color:MindPalette.muted,fontSize:13,height:1.45)),
      const SizedBox(height:16),
      SizedBox(height:50,child:FilledButton(
        key:const ValueKey('mind-auto-options-confirm'),
        onPressed:()=>Navigator.of(context).pop(true),
        style:FilledButton.styleFrom(backgroundColor:stopping?MindPalette.red:MindPalette.mint,foregroundColor:MindPalette.background,
          shape:RoundedRectangleBorder(borderRadius:BorderRadius.circular(12))),
        child:Text(stopping?'Stop automation':'Start automation',style:const TextStyle(fontSize:15,fontWeight:FontWeight.w800)))),
      const SizedBox(height:8),
      SizedBox(height:46,child:OutlinedButton(
        onPressed:()=>Navigator.of(context).pop(false),
        style:OutlinedButton.styleFrom(foregroundColor:MindPalette.text,side:const BorderSide(color:MindPalette.border),
          shape:RoundedRectangleBorder(borderRadius:BorderRadius.circular(12))),
        child:const Text('Cancel',style:TextStyle(fontSize:14,fontWeight:FontWeight.w700)))),
    ])));
}

/// Realized-then-open P&L path for today (rupees).
class _CurvePainter extends CustomPainter {
  _CurvePainter(this.points);
  final List<double> points;
  @override
  void paint(Canvas canvas,Size size){
    final base=Paint()..color=MindPalette.border..strokeWidth=1;
    if(points.length<2){
      canvas.drawLine(Offset(0,size.height/2),Offset(size.width,size.height/2),base);
      return;
    }
    final lo=math.min(0.0,points.reduce(math.min)),hi=math.max(0.0,points.reduce(math.max));
    final span=hi-lo==0?1.0:hi-lo;
    double y(double v)=>size.height-4-(v-lo)/span*(size.height-8);
    final zero=y(0);
    for(var x=0.0;x<size.width;x+=8){canvas.drawLine(Offset(x,zero),Offset(math.min(size.width,x+4),zero),base);}
    final path=Path();
    for(var i=0;i<points.length;i++){
      final dx=size.width*i/(points.length-1);
      if(i==0){path.moveTo(dx,y(points[i]));}else{path.lineTo(dx,y(points[i]));}
    }
    canvas.drawPath(path,Paint()..color=points.last<0?MindPalette.red:MindPalette.mint..strokeWidth=2..style=PaintingStyle.stroke);
  }
  @override
  bool shouldRepaint(_CurvePainter old)=>old.points!=points;
}

/// Expiry payoff of the open legs (entry prices included), with an optional spot marker.
class _PayoffPainter extends CustomPainter {
  _PayoffPainter(this.legs,this.spot);
  final List<FnoOpenLeg> legs;
  final num? spot;
  @override
  void paint(Canvas canvas,Size size){
    if(legs.isEmpty)return;
    final strikes=legs.map((l)=>l.strike.toDouble()).toList();
    var lo=strikes.reduce(math.min),hi=strikes.reduce(math.max);
    final pad=math.max((hi-lo)*0.6,lo*0.02);
    lo-=pad;hi+=pad;
    if(spot!=null){lo=math.min(lo,spot!.toDouble()-pad/2);hi=math.max(hi,spot!.toDouble()+pad/2);}
    double value(double s){
      var v=0.0;
      for(final l in legs){
        final intrinsic=l.type=='CE'?math.max(0.0,s-l.strike.toDouble()):math.max(0.0,l.strike.toDouble()-s);
        v+=l.quantity*(intrinsic-l.entryPrice.toDouble());
      }
      return v;
    }
    const n=90;
    final xs=[for(var i=0;i<=n;i++)lo+(hi-lo)*i/n];
    final vs=[for(final s in xs)value(s)];
    final vmin=math.min(0.0,vs.reduce(math.min)),vmax=math.max(0.0,vs.reduce(math.max));
    final span=vmax-vmin==0?1.0:vmax-vmin;
    double px(double s)=>(s-lo)/(hi-lo)*size.width;
    double py(double v)=>size.height-4-(v-vmin)/span*(size.height-8);
    canvas.drawLine(Offset(0,py(0)),Offset(size.width,py(0)),Paint()..color=MindPalette.border..strokeWidth=1);
    for(var i=0;i<n;i++){
      final paint=Paint()..strokeWidth=2..color=(vs[i]+vs[i+1])/2>=0?MindPalette.mint:MindPalette.red;
      canvas.drawLine(Offset(px(xs[i]),py(vs[i])),Offset(px(xs[i+1]),py(vs[i+1])),paint);
    }
    if(spot!=null){
      final x=px(spot!.toDouble());
      final marker=Paint()..color=MindPalette.yellow..strokeWidth=1.5;
      for(var y=2.0;y<size.height;y+=6){canvas.drawLine(Offset(x,y),Offset(x,math.min(size.height,y+3)),marker);}
      canvas.drawCircle(Offset(x,py(value(spot!.toDouble()))),4,Paint()..color=MindPalette.yellow);
    }
  }
  @override
  bool shouldRepaint(_PayoffPainter old)=>old.legs!=legs||old.spot!=spot;
}

// ───────────────────────────── formatting & plain language ─────────────────────────────
const _strategyNames=<String,String>{
  'strategy.STR-181':'Long Call','strategy.STR-182':'Long Put','strategy.STR-183':'Bull Call Spread',
  'strategy.STR-184':'Bear Put Spread','strategy.STR-185':'Bull Put Spread','strategy.STR-186':'Bear Call Spread',
  'strategy.STR-187':'Protective Put','strategy.STR-188':'Covered Call','strategy.STR-189':'Collar',
  'strategy.STR-190':'Call Ratio Spread','strategy.STR-191':'Put Ratio Spread','strategy.STR-192':'Long Straddle',
  'strategy.STR-193':'Long Strangle','strategy.STR-194':'Short Straddle','strategy.STR-195':'Short Strangle',
  'strategy.STR-196':'Iron Condor','strategy.STR-197':'Iron Butterfly','strategy.STR-198':'Long Butterfly',
  'strategy.STR-199':'Calendar Spread','strategy.STR-202':'Event Volatility Crush','strategy.STR-200':'Call Diagonal','experimental.PUT_DIAGONAL':'Put Diagonal',
  'experimental.CALL_BACKSPREAD':'Call Backspread','experimental.PUT_BACKSPREAD':'Put Backspread',
  'experimental.CALL_BROKEN_WING_BUTTERFLY':'Call Broken-Wing Butterfly','experimental.PUT_BROKEN_WING_BUTTERFLY':'Put Broken-Wing Butterfly',
};
String _strategyName(String? id)=>id==null?'Strategy':_strategyNames[id]??id.replaceFirst('strategy.','').replaceFirst('experimental.','');

String _underlyingName(String key){
  const names={'NSE_INDEX|Nifty 50':'NIFTY','NSE_INDEX|Nifty Bank':'BANKNIFTY','NSE_INDEX|Nifty Fin Service':'FINNIFTY',
    'NSE_INDEX|NIFTY MID SELECT':'MIDCPNIFTY','BSE_INDEX|SENSEX':'SENSEX','BSE_INDEX|BANKEX':'BANKEX'};
  return names[key]??key.split('|').last;
}

const _reasonText=<String,String>{
  'BASKET_ATOMIC_ENTRY':'Opened {s}.',
  'BASKET_EXPIRY_ROLL_ENTRY':'Rolled {s} to the next expiry.',
  'BASKET_ATOMIC_EXIT':'Closed {s} at its target or stop.',
  'OPTIONS_STOP_LOSS':'Closed {s}: stop-loss reached.',
  'OPTIONS_PROFIT_TARGET':'Closed {s}: profit target reached.',
  'OPTIONS_REGIME_INVALIDATED':'Closed {s}: fresh market research invalidated the setup.',
  'OPTIONS_INTRADAY_OR_EXPIRY_CUTOFF':'Closed {s}: session or expiry cutoff.',
  'OPTIONS_POSITIONAL_EVENT_RISK_EXIT':'Closed {s}: newly recorded event risk before expiry.',
  'OPTIONS_TRAILING_EXIT':'Closed {s} at the trailing stop.',
  'OPTIONS_DELTA_DRIFT_EXIT':'Closed {s}: it drifted too far from neutral.',
  'BASKET_MARGIN_LIQUIDATION':'Closed {s}: virtual margin no longer covered it.',
  'BASKET_EXIT_VIRTUAL_DEBT':'Closed {s}; the loss exceeded virtual cash.',
  'BASKET_EXPIRY_ROLL_EXIT':'Closed {s} on expiry day to roll it forward.',
  'BASKET_ATTESTED_EXPIRY_SETTLEMENT':'Settled {s} at expiry from the clearing price.',
  'BASKET_ARCHIVE_EXPIRY_SETTLEMENT':'Settled {s} at expiry from the NSE report.',
  'BASKET_MIXED_EXPIRY_CLOSE':'Closed {s}: settled and quoted legs together.',
  'OPTIONS_DELTA_HEDGE':'Hedged {s} to bring delta back toward zero.',
  'OPTIONS_ROLL_SHORT_STRIKE':'Rolled the tested short strike of {s} further out.',
  'OPTIONS_GAMMA_SCALP':'Took profit on the winning leg of {s} and re-centred it.',
  'OPTIONS_EVENT_RISK_WINDOW':'Skipped {s}: a scheduled event falls before expiry.',
  'TRENDLYNE_CAUTION_FOR_BULLISH_STOCK_OPTION':'Skipped {s}: Trendlyne research flags caution on the stock.',
  'BASKET_RISK_BUDGET_EXCEEDED':'Skipped {s}: its worst-case loss exceeds the risk budget.',
  'OPTIONS_LEG_LIQUIDITY_UNAVAILABLE':'Skipped {s}: quotes were too wide or stale.',
  'OPTIONS_INSUFFICIENT_QUOTE_DEPTH':'Skipped {s}: not enough size at the best price.',
  'OPTIONS_LEG_GREEKS_UNAVAILABLE':'Skipped {s}: Greeks were not available.',
  'OPTIONS_SHORT_IV_CONTEXT_REQUIRED':'Skipped {s}: IV rank is not high enough to sell premium.',
  'OPTIONS_NEUTRAL_DELTA_LIMIT':'Skipped {s}: it would not start delta-neutral.',
  'OPTIONS_PORTFOLIO_DELTA_LIMIT':'Skipped {s}: the room already has enough directional exposure.',
  'OPTIONS_PORTFOLIO_DELTA_UNAVAILABLE':'Skipped {s}: room delta could not be measured.',
  'OPTIONS_CALENDAR_NEAR_IV_BELOW_FAR':'Skipped {s}: near-expiry IV is below far-expiry IV.',
  'OPTIONS_ENTRY_QUOTE_CHANGED':'Skipped {s}: the quote moved before the fill.',
  'BASKET_NET_PREMIUM_INVALID':'Skipped {s}: prices made the structure uneconomic.',
  'BASKET_ENTRY_CUTOFF':'No new entries after 14:55.',
  'BASKET_SESSION_CLOSED':'Market closed; waiting for the next session.',
  'BASKET_NO_VERIFIED_REGIME_SIGNAL':'No clear setup this cycle.',
  'NO_NEW_DIRECTIONAL_CROSSOVER':'No clear setup this cycle.',
  'BASKET_TARGET_STOP_NOT_REACHED':'Holding {s}: no exit condition yet.',
  'BASKET_EXIT_QUOTE_UNAVAILABLE':'Holding {s}: waiting for a live exit quote.',
  'BASKET_EXPIRY_SETTLEMENT_REQUIRED':'Holding {s}: waiting for the expiry settlement price.',
  'OWNED_EQUITY_UNRESERVED_LOT_OR_QUOTE_UNAVAILABLE':'No matching unreserved paper equity lot or fresh equity quote for {s}.',
  'OPTIONS_EVENT_POST_WINDOW_EXIT':'Closed {s}: post-event window or changed schedule.',
  'STOCK_OPTION_PHYSICAL_SETTLEMENT_UNSUPPORTED':'{s} reached stock expiry; needs operator review.',
  'BASKET_ENTRY_DISABLED_OR_PAUSED':'Entries paused for this room.',
  'OPTIONS_INTELLIGENCE_NO_ELIGIBLE_STRATEGY':'No strategy qualified this cycle.',
  'BASKET_SIGNAL_ALREADY_TRADED':'Already traded this signal.',
};

/// Plain-language description of a server cycle; unknown codes are humanised, never hidden.
String describeCycle(FnoPaperCycleEvent e){
  final template=_reasonText[e.reason];
  final name=_strategyName(e.strategyId);
  if(template!=null)return template.replaceAll('{s}',e.strategyId==null?'the basket':name);
  final human=_title(e.reason);
  return e.strategyId==null?'$human.':'$name · $human.';
}

const _acronyms={'rbi','iv','vix','nse','bse','ce','pe','gdp','cpi','fomc','oi','pcr','otm','atm','itm','pnl'};
String _title(String code){
  final words=code.replaceAll('-',' ').split('_').where((w)=>w.isNotEmpty).map((w)=>w.toLowerCase()).toList();
  if(words.isEmpty)return code;
  for(var i=0;i<words.length;i++){
    if(_acronyms.contains(words[i])){words[i]=words[i].toUpperCase();}
    else if(i==0){words[i]='${words[i][0].toUpperCase()}${words[i].substring(1)}';}
  }
  return words.join(' ');
}

String _rupees(int paise,{bool sign=false}){
  final negative=paise<0;
  final abs=paise.abs();
  final rupees=abs~/100;
  final p=(abs%100).toString().padLeft(2,'0');
  final digits=rupees.toString();
  // Indian grouping: last three digits, then pairs.
  String grouped;
  if(digits.length<=3){grouped=digits;}else{
    final head=digits.substring(0,digits.length-3);
    final tail=digits.substring(digits.length-3);
    final pairs=<String>[];
    for(var i=head.length;i>0;i-=2){pairs.insert(0,head.substring(math.max(0,i-2),i));}
    grouped='${pairs.join(',')},$tail';
  }
  final prefix=negative?'−':sign&&paise>0?'+':'';
  return '$prefix₹$grouped.$p';
}
Color _pnlColor(int paise)=>paise<0?MindPalette.red:MindPalette.mint;
String _strike(num s)=>s==s.roundToDouble()?s.toInt().toString():s.toString();
bool _sameDay(DateTime a,DateTime b)=>a.year==b.year&&a.month==b.month&&a.day==b.day;
String _time(DateTime t){
  final l=t.toLocal();
  return '${l.hour.toString().padLeft(2,'0')}:${l.minute.toString().padLeft(2,'0')}';
}
String _ago(DateTime t){
  final d=DateTime.now().difference(t);
  if(d.inSeconds<60)return '${math.max(0,d.inSeconds)}s ago';
  if(d.inMinutes<60)return '${d.inMinutes}m ago';
  return _time(t);
}

/// Exposed for tests: Indian rupee formatting of paise.
String formatRupeesForTest(int paise,{bool sign=false})=>_rupees(paise,sign:sign);
