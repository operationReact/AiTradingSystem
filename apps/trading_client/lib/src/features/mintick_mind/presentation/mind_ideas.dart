import 'dart:async';
import 'package:flutter/material.dart';
import '../../trading_rooms/data/customer_market_repository.dart';
import 'mind_intelligence_workspace.dart';
import 'mind_live_format.dart';
import 'mind_widgets.dart';

typedef MindIdeasLoad = Future<Object?> Function(String path);

/// One ranked idea per stock and engine (server contract mind.ideas.v1). Research only.
class MindIdea {
  const MindIdea({required this.engine,required this.symbol,required this.score,required this.status,
    required this.headline,required this.strategies,required this.next,this.evaluatedAt,this.price,
    this.priceLabel,this.plan,this.trendlyneEffect,this.trendlyneReason});
  final String engine,symbol,status,headline,next;
  final int score;
  final List<MindIdeaStrategy> strategies;
  final DateTime? evaluatedAt;
  final num? price;
  final String? priceLabel,trendlyneEffect,trendlyneReason;
  final Map<String,dynamic>? plan;

  String get displaySymbol=>symbol.split('|').last.replaceFirst(RegExp(r'-(EQ|BE|SM|ST)$'),'');
  String get engineLabel=>MindTradingEngine.fromCode(engine)?.label??engine;
  String get priceText=>price!=null?'₹${price!.toStringAsFixed(2)}':(priceLabel??'');

  static MindIdea? tryParse(Object? raw){
    if(raw is! Map)return null;
    final engine=raw['engine'],symbol=raw['symbol'],score=raw['score'],status=raw['status'];
    if(engine is! String||symbol is! String||score is! int||status is! String)return null;
    final tl=raw['trendlyne'];
    final price=raw['price'];
    final plan=raw['plan'];
    return MindIdea(engine:engine,symbol:symbol,score:score.clamp(0,99),status:status,
      headline:'${raw['headline']??''}',next:'${raw['next']??''}',
      evaluatedAt:DateTime.tryParse('${raw['evaluatedAt']}'),
      price:price is num&&price>0?price:null,
      priceLabel:raw['price']==null&&raw['priceLabel'] is String?raw['priceLabel'] as String:null,
      plan:plan is Map<String,dynamic>?plan:null,
      trendlyneEffect:tl is Map&&tl['effect'] is String?tl['effect'] as String:null,
      trendlyneReason:tl is Map&&tl['reason'] is String?tl['reason'] as String:null,
      strategies:[for(final s in (raw['strategies'] is List?raw['strategies'] as List:const []))
        if(s is Map&&s['name'] is String)MindIdeaStrategy('${s['code']??''}',s['name'] as String,'${s['plain']??''}')]);
  }
}

class MindIdeaStrategy {
  const MindIdeaStrategy(this.code,this.name,this.plain);
  final String code,name,plain;
}

class MindEngineSummary {
  const MindEngineSummary(this.engine,this.activeStocks,this.expiredStocks,this.signals,this.latestAt,[this.preparedStocks=0]);
  final String engine;
  final int activeStocks,expiredStocks,signals,preparedStocks;
  final DateTime? latestAt;
}

class MindIdeasSnapshot {
  const MindIdeasSnapshot(this.asOf,this.totalStocks,this.ideas,this.engines);
  final DateTime asOf;
  final int totalStocks;
  final List<MindIdea> ideas;
  final Map<String,MindEngineSummary> engines;
  factory MindIdeasSnapshot.parse(Object? raw){
    if(raw is! Map||raw['contractVersion']!='mind.ideas.v1'||raw['readOnly']!=true)throw const FormatException('Invalid ideas');
    final asOf=DateTime.tryParse('${raw['asOf']}');
    if(asOf==null)throw const FormatException('Invalid ideas time');
    final ideas=[for(final r in (raw['ideas'] is List?raw['ideas'] as List:const []))MindIdea.tryParse(r)].whereType<MindIdea>().toList();
    final engines=<String,MindEngineSummary>{};
    for(final e in (raw['engines'] is List?raw['engines'] as List:const [])){
      if(e is Map&&e['engine'] is String){
        engines[e['engine'] as String]=MindEngineSummary(e['engine'] as String,(e['activeStocks'] as num?)?.toInt()??0,
          (e['expiredStocks'] as num?)?.toInt()??0,(e['signals'] as num?)?.toInt()??0,DateTime.tryParse('${e['latestAt']}'),(e['preparedStocks'] as num?)?.toInt()??0);
      }
    }
    return MindIdeasSnapshot(asOf,(raw['totalStocks'] as num?)?.toInt()??ideas.length,ideas,engines);
  }
}

Color mindScoreColor(int score)=>score>=72?MindPalette.mint:score>=55?MindPalette.yellow:MindPalette.muted;

({String label,Color color}) mindIdeaStatus(String status)=>switch(status){
  'READY'=>(label:'Ready',color:MindPalette.mint),
  'PASSES'=>(label:'Passes',color:MindPalette.mint),
  'WATCHING'=>(label:'Watching',color:MindPalette.yellow),
  'CLOSE'=>(label:'Close',color:MindPalette.yellow),
  'EXPIRED'=>(label:'Expired',color:MindPalette.muted),
  'PREPARED'=>(label:'For next open',color:MindPalette.yellow),
  _=>(label:status.replaceAll('_',' ').toLowerCase(),color:MindPalette.muted),
};

/// Compact market strip: four indices in one row; tap shows breadth and the source line.
class MindMarketStrip extends StatefulWidget {
  const MindMarketStrip({required this.market,required this.failed,super.key});
  final CustomerMarketOverview? market;
  final bool failed;
  @override State<MindMarketStrip> createState()=>_MindMarketStripState();
}
class _MindMarketStripState extends State<MindMarketStrip>{
  bool _open=false;
  static const _codes=[('NIFTY','NIFTY50'),('BANK NIFTY','BANKNIFTY'),('SENSEX','SENSEX'),('VIX','INDIAVIX')];
  String _fmt(num v)=>v>=1000?v.toStringAsFixed(0).replaceAllMapped(RegExp(r'(\d)(?=(\d{3})+$)'),(m)=>'${m[1]},'):v.toStringAsFixed(2);
  @override Widget build(BuildContext context){
    final market=widget.market;
    CustomerIndexRow? row(String code)=>market?.indices.where((r)=>r.indexCode.toUpperCase()==code).firstOrNull;
    final rows=[for(final c in _codes)(c.$1,row(c.$2))];
    final shown=rows.map((r)=>r.$2).whereType<CustomerIndexRow>().toList();
    final now=DateTime.now();
    final live=shown.isNotEmpty&&shown.every((r)=>r.freshness=='LIVE'&&now.difference(r.exchangeAt)<=const Duration(minutes:2));
    final at=shown.isEmpty?null:shown.map((r)=>r.exchangeAt).reduce((a,b)=>a.isAfter(b)?a:b);
    final source=shown.isEmpty?'':shown.first.source=='ANGEL_ONE_INDEX_DAILY_CLOSE'?'Angel One daily close':'Angel One';
    final breadth=market?.breadth;
    final up=breadth?.advancers??0,down=breadth?.decliners??0;
    return MindPanel(highlight:true,padding:const EdgeInsets.all(12),onTap:()=>setState(()=>_open=!_open),child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      Row(children:[
        for(final r in rows)Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Text(r.$1,style:const TextStyle(color:MindPalette.muted,fontSize:11,fontWeight:FontWeight.w600)),
          const SizedBox(height:2),
          Text(r.$2==null?'—':_fmt(r.$2!.ltp),maxLines:1,overflow:TextOverflow.ellipsis,style:const TextStyle(color:MindPalette.text,fontSize:15,fontWeight:FontWeight.w700)),
          if(r.$2!=null)Text('${r.$2!.changePct>=0?'+':'−'}${r.$2!.changePct.abs().toStringAsFixed(2)}%',
            style:TextStyle(fontSize:12,fontWeight:FontWeight.w600,color:r.$2!.changePct>=0?MindPalette.mint:MindPalette.red)),
        ])),
      ]),
      if(_open&&breadth!=null&&breadth.total>0)...[
        const SizedBox(height:12),const Divider(height:1,color:MindPalette.border),const SizedBox(height:10),
        Row(children:[const Expanded(child:Text('NIFTY 50 breadth',style:TextStyle(color:MindPalette.muted,fontSize:12))),
          Text('$up up',style:const TextStyle(color:MindPalette.mint,fontSize:12,fontWeight:FontWeight.w600)),
          const Text('  ·  ',style:TextStyle(color:MindPalette.muted,fontSize:12)),
          Text('$down down',style:const TextStyle(color:MindPalette.red,fontSize:12,fontWeight:FontWeight.w600))]),
        const SizedBox(height:6),
        ClipRRect(borderRadius:BorderRadius.circular(4),child:SizedBox(height:8,child:Row(children:[
          Expanded(flex:up==0?1:up,child:Container(color:MindPalette.mint)),
          Expanded(flex:down==0?1:down,child:Container(color:MindPalette.red)),
        ]))),
        const SizedBox(height:6),
        Text(up>down?'Market mood: positive':down>up?'Market mood: negative':'Market mood: balanced',style:const TextStyle(color:MindPalette.muted,fontSize:12)),
      ],
      const SizedBox(height:8),
      Row(children:[
        Expanded(child:Text(widget.failed?'Market refresh unavailable':at==null?'Index values unavailable':'${live?'Live':'Close'} · ${mindMarketTime(at)}${source.isEmpty?'':' · $source'}',
          style:const TextStyle(color:MindPalette.muted,fontSize:11))),
        Text(_open?'Hide breadth':'Tap for breadth',style:const TextStyle(color:MindPalette.muted,fontSize:11)),
      ]),
    ]));
  }
}

class MindIdeaTile extends StatelessWidget {
  const MindIdeaTile({required this.idea,this.rank,this.showEngine=true,super.key});
  final MindIdea idea;
  final int? rank;
  final bool showEngine;
  @override Widget build(BuildContext context){
    final st=mindIdeaStatus(idea.status),c=mindScoreColor(idea.score);
    return Padding(padding:const EdgeInsets.only(bottom:8),child:MindPanel(onTap:()=>showMindIdeaDetail(context,idea),child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      Row(children:[
        if(rank!=null)SizedBox(width:28,child:Text('#$rank',style:const TextStyle(color:MindPalette.muted,fontWeight:FontWeight.w700,fontSize:12))),
        Container(width:38,height:38,alignment:Alignment.center,decoration:BoxDecoration(color:c.withValues(alpha:0.14),borderRadius:BorderRadius.circular(10)),
          child:Text('${idea.score}',style:TextStyle(color:c,fontWeight:FontWeight.w800,fontSize:15))),
        const SizedBox(width:10),
        Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Row(children:[Flexible(child:Text(idea.displaySymbol,overflow:TextOverflow.ellipsis,style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w800,fontSize:15))),
            const SizedBox(width:6),Flexible(child:Text(idea.priceText,overflow:TextOverflow.ellipsis,style:const TextStyle(color:MindPalette.muted,fontSize:12)))]),
          const SizedBox(height:2),
          Text(idea.headline,maxLines:2,overflow:TextOverflow.ellipsis,style:const TextStyle(color:MindPalette.text,fontSize:12.5)),
        ])),
        const SizedBox(width:6),
        Text(st.label,style:TextStyle(color:st.color,fontSize:11.5,fontWeight:FontWeight.w700)),
        const Icon(Icons.chevron_right,color:MindPalette.muted,size:18),
      ]),
      const SizedBox(height:6),
      Text([if(showEngine)idea.engineLabel,
        if(idea.strategies.isNotEmpty&&idea.engine!='MULTIBAGGER')idea.strategies.map((s)=>s.name).take(3).join(' · '),
        if(idea.evaluatedAt!=null)mindMarketTime(idea.evaluatedAt)].join('  ·  '),
        maxLines:2,overflow:TextOverflow.ellipsis,style:const TextStyle(color:MindPalette.muted,fontSize:11)),
    ])));
  }
}

Future<void> showMindIdeaDetail(BuildContext context,MindIdea idea)=>showModalBottomSheet<void>(context:context,isScrollControlled:true,
  useSafeArea:true,backgroundColor:MindPalette.card,builder:(_)=>MindIdeaDetail(idea:idea));

class MindIdeaDetail extends StatelessWidget {
  const MindIdeaDetail({required this.idea,super.key});
  final MindIdea idea;
  String _p(Object? v)=>v is num?'₹${v.toStringAsFixed(2)}':'—';
  @override Widget build(BuildContext context){
    final st=mindIdeaStatus(idea.status),c=mindScoreColor(idea.score),plan=idea.plan;
    final tl=idea.trendlyneEffect;
    final tlColor=tl=='SUPPORTS'?MindPalette.mint:tl=='CAUTION'?MindPalette.red:MindPalette.yellow;
    return DraggableScrollableSheet(expand:false,initialChildSize:0.85,maxChildSize:0.95,builder:(context,controller)=>ListView(controller:controller,padding:const EdgeInsets.fromLTRB(16,8,16,24),children:[
      Center(child:Container(width:40,height:4,margin:const EdgeInsets.only(bottom:12),decoration:BoxDecoration(color:MindPalette.border,borderRadius:BorderRadius.circular(2)))),
      Row(crossAxisAlignment:CrossAxisAlignment.end,children:[
        Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Text(idea.displaySymbol,style:const TextStyle(color:MindPalette.text,fontSize:24,fontWeight:FontWeight.w800)),
          Text('${idea.engineLabel} · ${st.label}${idea.evaluatedAt==null?'':' · ${mindMarketTime(idea.evaluatedAt)}'}',style:TextStyle(color:st.color,fontSize:12.5,fontWeight:FontWeight.w600)),
          if(idea.priceText.isNotEmpty)Padding(padding:const EdgeInsets.only(top:6),child:Text(idea.priceText,style:const TextStyle(color:MindPalette.text,fontSize:18,fontWeight:FontWeight.w700))),
        ])),
        Column(crossAxisAlignment:CrossAxisAlignment.end,children:[
          Text('${idea.score}',style:TextStyle(color:c,fontSize:28,fontWeight:FontWeight.w800)),
          const Text('Mind score',style:TextStyle(color:MindPalette.muted,fontSize:11)),
        ]),
      ]),
      const SizedBox(height:12),
      Text(idea.headline,style:const TextStyle(color:MindPalette.text,fontSize:14,fontWeight:FontWeight.w600)),
      const SizedBox(height:14),
      Text(idea.engine=='MULTIBAGGER'?'What Trendlyne data shows':'Why Mind flagged it',style:const TextStyle(color:MindPalette.text,fontSize:15,fontWeight:FontWeight.w700)),
      const SizedBox(height:8),
      for(final s in idea.strategies)Padding(padding:const EdgeInsets.only(bottom:8),child:MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Row(children:[Expanded(child:Text(s.name,style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700,fontSize:13.5))),
          if(s.code.isNotEmpty&&s.code!='TRENDLYNE')Text(s.code,style:const TextStyle(color:MindPalette.muted,fontSize:10.5))]),
        if(s.plain.isNotEmpty)Padding(padding:const EdgeInsets.only(top:4),child:Text(s.plain,style:const TextStyle(color:MindPalette.muted,fontSize:12.5,height:1.4))),
      ]))),
      if(plan!=null&&(plan['entry'] is num||plan['stop'] is num||plan['target'] is num))MindPanel(child:Row(children:[
        for(final x in [('Entry',plan['entry']),('Stop',plan['stop']),('Target',plan['target'])])Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Text(x.$1,style:const TextStyle(color:MindPalette.muted,fontSize:11)),Text(_p(x.$2),style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
        ])),
      ])),
      const SizedBox(height:8),
      MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        const Text('Trendlyne view',style:TextStyle(color:MindPalette.muted,fontSize:12)),
        const SizedBox(height:3),
        Text(tl==null?'No Trendlyne data for this stock yet':switch(tl){'SUPPORTS'=>'Supports','CAUTION'=>'Caution','NEUTRAL'=>'Neutral',_=>'Missing data'},
          style:TextStyle(color:tl==null?MindPalette.muted:tlColor,fontWeight:FontWeight.w700)),
        if(idea.trendlyneReason!=null&&idea.trendlyneReason!.isNotEmpty)Text(idea.trendlyneReason!,style:const TextStyle(color:MindPalette.muted,fontSize:12)),
      ])),
      const SizedBox(height:8),
      MindPanel(highlight:true,child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        const Text('What Mind does next',style:TextStyle(color:MindPalette.muted,fontSize:12)),
        const SizedBox(height:3),
        Text(idea.next,style:const TextStyle(color:MindPalette.text,fontSize:13.5,height:1.4)),
      ])),
      const SizedBox(height:8),
      const Text('Research only. The score ranks ideas by how many strategies agree, the Trendlyne view and freshness; it is not a probability.',
        style:TextStyle(color:MindPalette.muted,fontSize:11)),
    ]));
  }
}

/// Ranked ideas for one engine, one card per stock.
class MindEngineIdeasPage extends StatefulWidget {
  const MindEngineIdeasPage({required this.engine,required this.load,this.onNavigate,super.key});
  final MindTradingEngine engine;
  final MindIdeasLoad load;
  final ValueChanged<String>? onNavigate;
  @override State<MindEngineIdeasPage> createState()=>_MindEngineIdeasPageState();
}
class _MindEngineIdeasPageState extends State<MindEngineIdeasPage>{
  MindIdeasSnapshot? _data;
  String? _error;
  String _filter='strong';
  @override void initState(){super.initState();_load();}
  Future<void> _load()async{
    try{
      final s=MindIdeasSnapshot.parse(await widget.load('analysis/ideas?engine=${widget.engine.code}&limit=60').timeout(const Duration(seconds:20)));
      if(mounted)setState((){_data=s;_error=null;});
    }catch(_){if(mounted)setState(()=>_error='Ideas unavailable · pull down to retry');}
  }
  static const _about=<String,String>{
    'EQUITY_INTRADAY':'5-minute candles. Positions are closed by 15:20, and setups expire at the close.',
    'EQUITY_SWING':'Daily candles, held for days to weeks. Each stock appears once with the strategies that agree.',
    'EQUITY_POSITIONAL':'Daily candles, held for weeks to months.',
    'OPTIONS_INTRADAY':'Nifty 50 and Bank Nifty options, paper only, closed the same day. Needs live prices, so it runs 09:15 to 15:40.',
    'OPTIONS_POSITIONAL':'Nifty 50 and Bank Nifty options held across days, paper only. While the market is closed, Mind prepares the strategies that fit the last close.',
    'FUTURES_INTRADAY':'Index and stock futures, same day.',
    'FUTURES_POSITIONAL':'Futures held across days.',
    'MULTIBAGGER':'Micro, nano and SME companies (up to ₹5,000 Cr) checked for quality and growth with Trendlyne. Research only.',
  };
  @override Widget build(BuildContext context){
    final all=_data?.ideas??const <MindIdea>[];
    final ideas=switch(_filter){
      'strong'=>all.where((i)=>i.status=='READY'||i.status=='PASSES').toList(),
      'watch'=>all.where((i)=>i.status=='WATCHING'||i.status=='CLOSE'||i.status=='PREPARED').toList(),
      'expired'=>all.where((i)=>i.status=='EXPIRED').toList(),
      _=>all,
    };
    final counts={'strong':all.where((i)=>i.status=='READY'||i.status=='PASSES').length,
      'watch':all.where((i)=>i.status=='WATCHING'||i.status=='CLOSE'||i.status=='PREPARED').length,'expired':all.where((i)=>i.status=='EXPIRED').length,'all':all.length};
    return Scaffold(backgroundColor:MindPalette.background,
      appBar:AppBar(backgroundColor:MindPalette.background,foregroundColor:MindPalette.text,title:Text(widget.engine.label)),
      body:RefreshIndicator(onRefresh:_load,color:MindPalette.mint,child:ListView(physics:const AlwaysScrollableScrollPhysics(),padding:const EdgeInsets.all(12),children:[
        MindPanel(child:Text(_about[widget.engine.code]??'',style:const TextStyle(color:MindPalette.muted,fontSize:12.5,height:1.4))),
        const SizedBox(height:10),
        if(widget.onNavigate!=null&&(widget.engine==MindTradingEngine.optionsIntraday||widget.engine==MindTradingEngine.optionsPositional))...[
          MindPanel(highlight:true,onTap:(){
            final go=widget.onNavigate!;
            Navigator.of(context).pop();
            go(widget.engine==MindTradingEngine.optionsPositional?'auto-options-positional':'auto-options-intraday');
          },child:const Row(children:[
            Icon(Icons.layers_outlined,color:MindPalette.mint),
            SizedBox(width:10),
            Expanded(child:Text('Paper positions & baskets',style:TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700))),
            Icon(Icons.chevron_right,color:MindPalette.muted),
          ])),
          const SizedBox(height:10),
        ],
        Wrap(spacing:6,runSpacing:6,children:[
          for(final f in [('strong','Strong'),('watch','Watching'),('expired','Expired'),('all','All')])
            ChoiceChip(label:Text('${f.$2} ${counts[f.$1]}'),selected:_filter==f.$1,onSelected:(_)=>setState(()=>_filter=f.$1),
              selectedColor:MindPalette.mint.withValues(alpha:0.22),backgroundColor:MindPalette.panel,
              labelStyle:TextStyle(color:_filter==f.$1?MindPalette.text:MindPalette.muted,fontWeight:FontWeight.w600,fontSize:12.5),
              side:BorderSide(color:_filter==f.$1?MindPalette.mint:MindPalette.border)),
        ]),
        const SizedBox(height:10),
        if(_data==null&&_error==null)const Padding(padding:EdgeInsets.all(24),child:Center(child:CircularProgressIndicator(color:MindPalette.mint))),
        if(_error!=null)MindPanel(child:Text(_error!,style:const TextStyle(color:MindPalette.muted))),
        if(_data!=null&&ideas.isEmpty)MindPanel(child:Text(all.isEmpty?'No ideas from this engine in the last 7 days.':'Nothing in this filter. Try All.',style:const TextStyle(color:MindPalette.muted))),
        for(var i=0;i<ideas.length;i++)MindIdeaTile(idea:ideas[i],rank:i+1,showEngine:false),
        if(_data!=null&&_data!.totalStocks>all.length)Padding(padding:const EdgeInsets.all(8),child:Text('Showing the top ${all.length} of ${_data!.totalStocks} stocks. Stocks with no signal are hidden.',
          textAlign:TextAlign.center,style:const TextStyle(color:MindPalette.muted,fontSize:12))),
      ])));
  }
}
