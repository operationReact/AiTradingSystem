import 'dart:async';
import 'package:flutter/material.dart';
import '../data/mind_fno_auto_paper_repository.dart';
import 'mind_widgets.dart';

/// Real opt-in PAPER-only automated NIFTY F&O cycles with audited outcomes.
class MindFnoAutoPaperPanel extends StatefulWidget {
  const MindFnoAutoPaperPanel({required this.repository,super.key});
  final MindFnoAutoPaperRepository repository;
  @override
  State<MindFnoAutoPaperPanel> createState()=>_MindFnoAutoPaperPanelState();
}

class _MindFnoAutoPaperPanelState extends State<MindFnoAutoPaperPanel> with WidgetsBindingObserver {
  late final Future<List<FnoPaperRoom>> _rooms=widget.repository.rooms();
  String? _selected;
  FnoPaperAutomationState? _status;
  List<FnoPaperCycleEvent> _events=const [];
  List<FnoPaperStrategyPerformance>? _performance;
  FnoOptionsIntelligence? _intelligence;
  FnoStrategyAnalytics? _analytics;
  List<FnoOpenBasket>? _open;
  bool _loading=false;
  bool _quietRefresh=false;
  String? _error;
  Timer? _timer;
  bool _visible=true;
  int _generation=0;
  DateTime? _verifiedAt;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _timer=Timer.periodic(const Duration(seconds:12), (_) {
      final id=_selected;
      if (mounted && _visible && !_loading && id!=null && ModalRoute.of(context)?.isCurrent!=false) {
        unawaited(_load(id,quiet:true));
      }
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _visible=state==AppLifecycleState.resumed;
    if(!_visible && mounted) {
      _generation++;
      setState((){_status=null;_verifiedAt=null;_events=const [];_performance=null;_intelligence=null;_analytics=null;_open=null;});
    } else if(_visible && _selected!=null && !_loading) {
      unawaited(_load(_selected!));
    }
  }

  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  Future<void> _load(String id,{bool quiet=false}) async {
    if(_loading || !_visible) return;
    final generation=++_generation;
    setState((){_selected=id;_loading=true;_quietRefresh=quiet;_error=null;
      if(!quiet) {_status=null;_events=const [];_performance=null;_intelligence=null;_analytics=null;_open=null;_verifiedAt=null;}
    });
    if(widget.repository is MindFnoIntelligenceRepository) {
      unawaited(_loadIntelligence(generation));
    }
    if(widget.repository is MindFnoStrategyAnalyticsRepository) {
      unawaited(_loadAnalytics(id,generation));
    }
    if(widget.repository is MindFnoOpenBasketRepository) {
      unawaited(_loadOpen(id,generation));
    }
    try {
      final results=await Future.wait<Object?>([
        widget.repository.state(id).timeout(const Duration(seconds:8)),
        widget.repository.history(id).timeout(const Duration(seconds:8)),
        widget.repository.performance(id).timeout(const Duration(seconds:8))
            .then<List<FnoPaperStrategyPerformance>?>((value)=>value,onError:(_,_)=>null),
      ]);
      final state=results[0] as FnoPaperAutomationState;
      final events=results[1] as List<FnoPaperCycleEvent>;
      final performance=results[2] as List<FnoPaperStrategyPerformance>?;
      if(mounted && _selected==id) { setState((){
        final valid=_visible && generation==_generation;
        _status=valid?state:null;_events=valid?events:const [];_performance=valid?performance:null;
        _loading=false;_quietRefresh=false;
        _verifiedAt=valid?DateTime.now():null;
      }); }
    } catch(_) {
      if(mounted && _selected==id) { setState((){
        _loading=false;_quietRefresh=false;_verifiedAt=null;
        if(!quiet || !_visible || generation!=_generation) {
          _status=null;_events=const [];_performance=null;_intelligence=null;_analytics=null;_open=null;
        }
        _error=quiet?'Last known status · reconnecting':'Cannot verify PAPER automation status.';
      }); }
    }
  }

  Future<void> _loadIntelligence(int generation) async {
    try {
      final result=await (widget.repository as MindFnoIntelligenceRepository)
        .intelligence().timeout(const Duration(seconds:8));
      if(mounted&&_visible&&generation==_generation)setState(()=>_intelligence=result);
    } catch(_) {
      if(mounted&&_visible&&generation==_generation)setState(()=>_intelligence=null);
    }
  }

  Future<void> _loadOpen(String id,int generation) async {
    try {
      final result=await (widget.repository as MindFnoOpenBasketRepository).openBaskets(id).timeout(const Duration(seconds:8));
      if(mounted&&_visible&&generation==_generation&&_selected==id)setState(()=>_open=result);
    } catch(_) {
      // Keep the last verified marks; each basket shows its own mark status.
    }
  }

  /// Background refresh: a failed quiet read keeps the last verified analytics on screen.
  Future<void> _loadAnalytics(String id,int generation) async {
    try {
      final result=await (widget.repository as MindFnoStrategyAnalyticsRepository)
        .strategyAnalytics(id).timeout(const Duration(seconds:8));
      if(mounted&&_visible&&generation==_generation&&_selected==id)setState(()=>_analytics=result);
    } catch(_) {
      // Leave any previous verified analytics in place; the card labels its own absence.
    }
  }

  Future<void> _setEnabled(bool value) async {
    final id=_selected;
    if(id==null || _loading || _status==null || !_visible || _verifiedAt==null || DateTime.now().difference(_verifiedAt!)>const Duration(seconds:30)) { return; }
    setState((){_loading=true;_quietRefresh=false;_error=null;});
    try {
      final actual=await widget.repository.setEnabled(id,value).timeout(const Duration(seconds:10));
      if(mounted && id==_selected) {
        setState((){_status=_visible?actual:null;_loading=false;_verifiedAt=null;});
        await _load(id);
      }
    } catch(_) {
      if(mounted && id==_selected) { setState((){_loading=false;_status=null;_verifiedAt=null;_events=const [];_performance=null;_intelligence=null;_analytics=null;_open=null;_error=
        'Control outcome not confirmed. Refresh status before retrying.';}); }
    }
  }

  @override
  Widget build(BuildContext context)=>MindPanel(
    key:const ValueKey('mind-fno-auto-paper-panel'),
    child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      const Row(children:[
        Icon(Icons.autorenew,color:MindPalette.mint,size:19),
        SizedBox(width:8),
        Expanded(child:Text('Mintick Mind · F&O PAPER',
          style:TextStyle(color:MindPalette.text,fontSize:13,fontWeight:FontWeight.w800))),
        MindTag('VIRTUAL ONLY',color:MindPalette.yellow),
      ]),
      const SizedBox(height:5),
      const Text('Automated NIFTY options research, virtual orders and exits. '
        'Runs server-side only after you enable a funded F&O PAPER room. '
        'No LIVE broker orders. Enabled is not proof of a running cycle. Intraday exits start before close; positional rooms may carry overnight.',
        style:TextStyle(color:MindPalette.muted,fontSize:11)),
      const SizedBox(height:5),
      const Text('Wallet pause blocks new entries and manual orders. An enabled worker may close a reconciled, Mind-owned option position for protection. Stopping automation stops the worker, including exits.',
        style:TextStyle(color:MindPalette.muted,fontSize:11)),
      const SizedBox(height:10),
      FutureBuilder<List<FnoPaperRoom>>(
        future:_rooms,builder:(context,snapshot) {
          if(!snapshot.hasData) {
            return Text(snapshot.hasError?'F&O PAPER rooms unavailable':'Loading PAPER rooms…',
              style:const TextStyle(color:MindPalette.muted,fontSize:11));
          }
          final rooms=snapshot.data!;
          if(rooms.isEmpty) { return const Text(
            'Create and fund a dedicated F&O PAPER Intraday/Swing room first.',
            style:TextStyle(color:MindPalette.yellow,fontSize:11)); }
          return DropdownButtonFormField<String>(
            key:const ValueKey('mind-fno-auto-room'),
            initialValue:_selected,isExpanded:true,
            dropdownColor:MindPalette.panel,
            decoration:const InputDecoration(labelText:'F&O PAPER room',isDense:true),
            items:[for(final r in rooms)DropdownMenuItem(
              value:r.id,child:Text(r.name,overflow:TextOverflow.ellipsis))],
            onChanged:_loading?null:(id){if(id!=null)_load(id);},
          );
        },
      ),
      if(_selected!=null) ...[
        const SizedBox(height:8),
        Row(children:[
          Expanded(child:Text(
            _status==null?'Status unavailable':
            _status!.enabled?'AUTOMATION ENABLED':'AUTOMATION STOPPED',
            key:const ValueKey('mind-fno-auto-state'),
            style:TextStyle(color:_status?.enabled==true?
                MindPalette.mint:MindPalette.yellow,fontWeight:FontWeight.w800,fontSize:11))),
          IconButton(
            key:const ValueKey('mind-fno-auto-refresh'),
            onPressed:_loading?null:()=>_load(_selected!),
            icon:const Icon(Icons.refresh,color:MindPalette.muted)),
        ]),
        if(_status?.enabled==true) const Text(
          'Stopping automation stops automated exits too. Check open options positions before stopping; use the dedicated PAPER room to manage them.',
          style:TextStyle(color:MindPalette.yellow,fontSize:11)),
        FilledButton(
          key:const ValueKey('mind-fno-auto-toggle'),
          onPressed:_loading||_status==null||!_visible||_verifiedAt==null||DateTime.now().difference(_verifiedAt!)>const Duration(seconds:30)?null:()=>_setEnabled(!_status!.enabled),
          style:FilledButton.styleFrom(
            backgroundColor:_status?.enabled==true?MindPalette.red:MindPalette.mint,
            foregroundColor:Colors.black),
          child:Text(_loading&&!_quietRefresh?'Checking…':_status?.enabled==true?
              'Stop PAPER automation':'Enable PAPER automation'),
        ),
        if(_status?.lastRunAt!=null)
          Text('Last server check (UTC): ${_status!.lastRunAt!.toUtc().toIso8601String()}',
            style:const TextStyle(color:MindPalette.muted,fontSize:10)),
        if(_status?.nextRunAt!=null)
          Text('Scheduled eligibility (UTC): ${_status!.nextRunAt!.toUtc().toIso8601String()}',
            style:const TextStyle(color:MindPalette.muted,fontSize:10)),
        if(_status?.enabled==true && _status?.lastRunAt==null)
          const Text('Enabled · no recorded worker cycle yet.',style:TextStyle(color:MindPalette.yellow,fontSize:11)),
        if(_status?.lastStatus!=null)
          Text('Last: ${_status!.lastStatus!} · ${_status!.lastReason??''}',
            style:const TextStyle(color:MindPalette.muted,fontSize:10)),
        if(_error!=null)Text(_error!,style:const TextStyle(color:MindPalette.red,fontSize:11)),
        const SizedBox(height:8),
        if(widget.repository is MindFnoIntelligenceRepository)
          _OptionsIntelligenceCard(value:_intelligence),
        if(widget.repository is MindFnoOpenBasketRepository)
          _OpenBasketsCard(value:_open),
        if(widget.repository is MindFnoStrategyAnalyticsRepository)
          _StrategyAnalyticsCard(value:_analytics),
        if(_performance!=null && _performance!.isNotEmpty) ...[
          const Text('BASKET STRATEGY RESULTS · REALIZED ONLY',
            style:TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
          for(final p in _performance!) Padding(
            padding:const EdgeInsets.symmetric(vertical:3),
            child:Row(children:[
              Expanded(child:Text(
                '${p.strategyId.replaceFirst('strategy.','')} · ${p.openCount} open / ${p.closedCount} closed · ${p.wins}W ${p.losses}L',
                style:const TextStyle(color:MindPalette.text,fontSize:11))),
              Text('₹${(p.realizedPnlPaise/100).toStringAsFixed(2)}',
                style:TextStyle(color:p.realizedPnlPaise<0?MindPalette.red:MindPalette.mint,fontSize:11)),
            ])),
          const SizedBox(height:8),
        ],
        const Text('RECENT VERIFIED SERVER CYCLES',style:
            TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
        if(_events.isEmpty)Text(_status==null?'Cycle history not verified.':'No recorded F&O PAPER cycles yet.',
          style:const TextStyle(color:MindPalette.muted,fontSize:11)),
        for(final e in _events.take(8))Padding(
          padding:const EdgeInsets.only(top:5),
          child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Text('${e.at.toLocal().toIso8601String().substring(0,16)} · ${e.status} · ${e.action=='ADJUST'?'HEDGE ADJUSTMENT':e.action}',
              style:TextStyle(color:e.action=='ADJUST'?MindPalette.yellow:MindPalette.text,fontSize:10.5)),
            Text('${e.reason}${e.fillId==null?'':' · Fill ${e.fillId!}'}',
              maxLines:2,overflow:TextOverflow.ellipsis,
              style:const TextStyle(color:MindPalette.muted,fontSize:10)),
            if(e.strategyId!=null)Text(e.strategyId!.replaceFirst('strategy.',''),
              style:const TextStyle(color:MindPalette.mint,fontSize:11)),
            for(final leg in e.basketLegs)Text(
              '${leg.quantity>0?'BUY':'SELL'} ${leg.quantity.abs()} × ${leg.strike} ${leg.type}${leg.expiry==null?'':' · ${leg.expiry}'} · ₹${leg.entryPrice.toStringAsFixed(2)}${leg.exitPrice==null?'':' → ₹${leg.exitPrice!.toStringAsFixed(2)}'}${leg.settlementExpiry==null?'':' · settled'}',
              style:const TextStyle(color:MindPalette.text,fontSize:10.5)),
            if(e.realizedPnlPaise!=null)Text(
              'Virtual realized P&L: ₹${(e.realizedPnlPaise!/100).toStringAsFixed(2)}',
              style:const TextStyle(color:MindPalette.mint,fontSize:10)),
          ])),
      ],
    ]),
  );
}

class _OptionsIntelligenceCard extends StatelessWidget {
  const _OptionsIntelligenceCard({required this.value});
  final FnoOptionsIntelligence? value;
  String fmt(num? n,{String suffix=''})=>n==null?'—':'${n.toStringAsFixed(2)}$suffix';
  @override
  Widget build(BuildContext context){
    final v=value;
    final fresh=v?.at!=null && DateTime.now().difference(v!.at!).abs()<const Duration(seconds:45);
    final available=fresh&&v.status=='OBSERVED';
    return Padding(
      padding:const EdgeInsets.only(bottom:10),
      child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Row(children:[
          const Expanded(child:Text('OPTIONS INTELLIGENCE',style:TextStyle(
            color:MindPalette.text,fontSize:12,fontWeight:FontWeight.w800))),
          MindTag(available?'OBSERVED':fresh?'PARTIAL':'UNAVAILABLE',color:available?MindPalette.mint:MindPalette.yellow),
        ]),
        if(fresh) ...[
          Text('${v.regime.replaceAll('_',' ')} · ${v.expiry??'Expiry unknown'}',
            style:const TextStyle(color:MindPalette.muted,fontSize:11)),
          const SizedBox(height:5),
          Wrap(spacing:12,runSpacing:6,children:[
            _metric('ATM IV',fmt(v.atmIv,suffix:'%')),
            _metric('IV rank',fmt(v.ivRank,suffix:'%')),
            _metric('IV percentile',fmt(v.ivPercentile,suffix:'%')),
            _metric('India VIX',fmt(v.vix)),
            _metric('25Δ skew',fmt(v.skew)),
            _metric('Sample PCR',fmt(v.pcr)),
            _metric('Sample max pain',fmt(v.maxPain)),
            _metric('Max call OI strike',fmt(v.callOiStrike)),
            _metric('Max put OI strike',fmt(v.putOiStrike)),
          ]),
          Text('OI: ${v.oiRows}/${v.totalRows} observed strikes · IV history: ${v.ivSessions} sessions',
            style:const TextStyle(color:MindPalette.muted,fontSize:10)),
          const SizedBox(height:8),
          const Text('FULL CHAIN · EVERY LISTED STRIKE',style:TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
          Wrap(spacing:12,runSpacing:6,children:[
            _metric('Full PCR',fmt(v.fullPcr)),
            _metric('Full max pain',fmt(v.fullMaxPain)),
            _metric('OI coverage','${v.fullOiStrikes}/${v.fullStrikes}'),
          ]),
          if(v.fullStatus!=null)Text(v.fullStatus!.replaceAll('_',' '),style:const TextStyle(color:MindPalette.muted,fontSize:10)),
          const SizedBox(height:8),
          const Text('VOLATILITY',style:TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
          Wrap(spacing:12,runSpacing:6,children:[
            _metric('20D realized',fmt(v.realizedVol,suffix:'%')),
            _metric('IV − realized',fmt(v.ivPremium)),
            _metric('IV vs realized',(v.ivVersusRealized??'—').replaceAll('_',' ')),
            _metric('IV trend',(v.ivTrend??'—').replaceAll('_',' ')),
            _metric('Term structure',(v.termStructure??'—').replaceAll('_',' ')),
          ]),
          for(final slice in v.surface)Text(
            '${slice.expiry} · ${slice.daysToExpiry}d · ATM IV ${fmt(slice.atmIv,suffix:'%')} · 25Δ skew ${fmt(slice.skew25)}',
            style:const TextStyle(color:MindPalette.text,fontSize:10.5)),
          const SizedBox(height:8),
          const Text('EXPIRY & EXECUTION',style:TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
          Wrap(spacing:12,runSpacing:6,children:[
            _metric('Days to expiry',v.daysToExpiry==null?'—':'${v.daysToExpiry}${v.expiryDay?' · TODAY':''}'),
            _metric('Implied move',fmt(v.impliedMovePercent,suffix:'%')),
            _metric('Straddle range',v.expectedLow==null||v.expectedHigh==null?'—':'${v.expectedLow!.toStringAsFixed(0)}–${v.expectedHigh!.toStringAsFixed(0)}'),
            _metric('Liquidity',(v.liquidityStatus??'—').replaceAll('_',' ')),
            _metric('Median spread',fmt(v.medianSpreadBps,suffix:' bps')),
            _metric('Tradable legs','${v.paperEligibleLegs}/${v.quotedLegs}'),
          ]),
          Text('Events: ${(v.events??'UNAVAILABLE').replaceAll('_',' ').toLowerCase()}',
            style:const TextStyle(color:MindPalette.muted,fontSize:10)),
          for(final e in v.upcomingEvents.take(5))Text(
            '${e.date} · ${e.kind.replaceAll('_',' ')} · ${e.title}${e.underlying==null?'':' · ${e.underlying}'}',
            style:const TextStyle(color:MindPalette.yellow,fontSize:10.5)),
        ] else const Text('No fresh provider observations.',style:TextStyle(color:MindPalette.muted,fontSize:11)),
      ]),
    );
  }
  Widget _metric(String label,String data)=>SizedBox(width:105,child:Column(
    crossAxisAlignment:CrossAxisAlignment.start,children:[
      Text(label,style:const TextStyle(color:MindPalette.muted,fontSize:10)),
      Text(data,style:const TextStyle(color:MindPalette.text,fontSize:13,fontWeight:FontWeight.w700)),
    ]));
}


/// Strategy-wise realized PAPER analytics, why strategies are or are not executable,
/// hedge adjustments and advisory (not applied) virtual-capital weights.
class _StrategyAnalyticsCard extends StatelessWidget {
  const _StrategyAnalyticsCard({required this.value});
  final FnoStrategyAnalytics? value;
  static String rupees(int paise)=>'₹${(paise/100).toStringAsFixed(2)}';
  static String short(String id)=>id.replaceFirst('strategy.','').replaceFirst('experimental.','');
  @override
  Widget build(BuildContext context){
    final v=value;
    return Padding(
      padding:const EdgeInsets.only(bottom:10),
      child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Row(children:[
          const Expanded(child:Text('STRATEGY ANALYTICS · CLOSED PAPER BASKETS',style:TextStyle(
            color:MindPalette.text,fontSize:12,fontWeight:FontWeight.w800))),
          MindTag(v==null?'UNAVAILABLE':'REALIZED',color:v==null?MindPalette.yellow:MindPalette.mint),
        ]),
        if(v==null)const Text('Analytics not verified yet.',style:TextStyle(color:MindPalette.muted,fontSize:11))
        else ...[
          Text('Fewer than ${v.minimumSample} closed baskets is exploration, not evidence of an edge. Open baskets are not marked to market here.',
            style:const TextStyle(color:MindPalette.muted,fontSize:10)),
          if(v.strategies.isEmpty)const Text('No closed baskets yet.',style:TextStyle(color:MindPalette.muted,fontSize:11)),
          for(final m in v.strategies)Padding(
            key:ValueKey('mind-fno-analytics-${m.strategyId}'),
            padding:const EdgeInsets.only(top:5),
            child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
              Row(children:[
                Expanded(child:Text('${short(m.strategyId)} · ${m.closed} closed · ${m.wins}W ${m.losses}L',
                  style:const TextStyle(color:MindPalette.text,fontSize:11))),
                Text(rupees(m.netPnlPaise),style:TextStyle(color:m.netPnlPaise<0?MindPalette.red:MindPalette.mint,fontSize:11)),
              ]),
              Text('Win ${m.winRate==null?'—':'${(m.winRate!*100).toStringAsFixed(0)}%'} · PF ${m.profitFactor?.toStringAsFixed(2)??'—'}'
                ' · Exp ${m.expectancyPaise==null?'—':rupees(m.expectancyPaise!)} · Max DD ${rupees(m.maxDrawdownPaise)}'
                ' · Fees ${rupees(m.feesPaise)} · Spread cost ${rupees(m.slippagePaise)}${m.exploring?' · exploring':''}',
                style:const TextStyle(color:MindPalette.muted,fontSize:10)),
            ])),
          if(v.byRegime.isNotEmpty) ...[
            const SizedBox(height:6),
            const Text('BY ENTRY REGIME',style:TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
            for(final m in v.byRegime)Text(
              '${short(m.strategyId)} · ${(m.regime??'UNRECORDED').replaceAll('_',' ')} · ${m.closed} · ${rupees(m.netPnlPaise)}',
              style:const TextStyle(color:MindPalette.text,fontSize:10.5)),
          ],
          if(v.allocation.isNotEmpty) ...[
            const SizedBox(height:6),
            const Text('ADVISORY CAPITAL WEIGHTS · NOT APPLIED',style:TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
            Wrap(spacing:10,runSpacing:4,children:[
              for(final a in v.allocation)Text('${short(a.strategyId)} ${(a.weight*100).toStringAsFixed(0)}%${a.basis=='EXPLORATION_FLOOR'?' (explore)':''}',
                style:const TextStyle(color:MindPalette.text,fontSize:10.5)),
            ]),
          ],
          if(v.adjustments.isNotEmpty) ...[
            const SizedBox(height:6),
            const Text('HEDGE ADJUSTMENTS',style:TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
            for(final a in v.adjustments.take(6))Text(
              '${a.at.toLocal().toIso8601String().substring(0,16)} · ${short(a.strategyId)} · ${a.kind.replaceAll('_',' ')}'
              ' · Δ ${a.deltaBefore?.toStringAsFixed(1)??'—'} → ${a.deltaAfter?.toStringAsFixed(1)??'—'}'
              ' · cash ${rupees(a.flowPaise)} · charges ${rupees(a.feesPaise)}',
              style:const TextStyle(color:MindPalette.text,fontSize:10.5)),
          ],
          if(v.catalog.any((c)=>!c.executable)) ...[
            const SizedBox(height:6),
            const Text('NOT EXECUTABLE · WHY',style:TextStyle(color:MindPalette.muted,fontSize:10,fontWeight:FontWeight.w800)),
            for(final c in v.catalog.where((c)=>!c.executable))Text(
              '${c.name}: ${(c.reason??'').replaceAll('_',' ').toLowerCase()}',
              style:const TextStyle(color:MindPalette.muted,fontSize:10)),
          ],
        ],
      ]),
    );
  }
}


/// Open PAPER baskets: individual legs, live executable marks and unrealized P&L.
class _OpenBasketsCard extends StatelessWidget {
  const _OpenBasketsCard({required this.value});
  final List<FnoOpenBasket>? value;
  static String rupees(int paise)=>'₹${(paise/100).toStringAsFixed(2)}';
  @override
  Widget build(BuildContext context){
    final v=value;
    final total=v==null||v.any((b)=>b.unrealizedPaise==null)?null:v.fold<int>(0,(sum,b)=>sum+b.unrealizedPaise!);
    return Padding(
      padding:const EdgeInsets.only(bottom:10),
      child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Row(children:[
          const Expanded(child:Text('OPEN PAPER BASKETS · UNREALIZED',style:TextStyle(
            color:MindPalette.text,fontSize:12,fontWeight:FontWeight.w800))),
          if(total!=null)Text(rupees(total),key:const ValueKey('mind-fno-open-total'),
            style:TextStyle(color:total<0?MindPalette.red:MindPalette.mint,fontSize:12,fontWeight:FontWeight.w800)),
        ]),
        if(v==null)const Text('Open baskets not verified yet.',style:TextStyle(color:MindPalette.muted,fontSize:11))
        else if(v.isEmpty)const Text('No open baskets.',style:TextStyle(color:MindPalette.muted,fontSize:11))
        else for(final b in v)Padding(
          padding:const EdgeInsets.only(top:5),
          child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Row(children:[
              Expanded(child:Text('${b.strategyId.replaceFirst('strategy.','').replaceFirst('experimental.','')} · ${b.underlying.split('|').last} · ${b.expiry}'
                '${b.regime==null?'':' · ${b.regime!.replaceAll('_',' ')}'}${b.adjustments>0?' · ${b.adjustments} adj':''}',
                style:const TextStyle(color:MindPalette.text,fontSize:11))),
              Text(b.unrealizedPaise==null?'Mark unavailable':rupees(b.unrealizedPaise!),
                style:TextStyle(color:b.unrealizedPaise==null?MindPalette.yellow:b.unrealizedPaise!<0?MindPalette.red:MindPalette.mint,fontSize:11)),
            ]),
            for(final l in b.legs)Text(
              '${l.quantity>0?'BUY':'SELL'} ${l.quantity.abs()} × ${l.strike} ${l.type} · ₹${l.entryPrice.toStringAsFixed(2)}'
              ' → ${l.bid==null||l.ask==null?'no quote':'₹${l.bid!.toStringAsFixed(2)}/${l.ask!.toStringAsFixed(2)}'}${l.adjustment?' · hedge leg':''}',
              style:const TextStyle(color:MindPalette.muted,fontSize:10)),
            Text('Locked ${rupees(b.lockedPaise)} · ${b.markStatus.replaceAll('_',' ').toLowerCase()}',
              style:const TextStyle(color:MindPalette.muted,fontSize:10)),
          ])),
      ]),
    );
  }
}
