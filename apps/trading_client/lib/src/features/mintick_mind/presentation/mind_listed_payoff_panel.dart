import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../../trading_rooms/data/customer_fno_discovery_repository.dart';
import '../../trading_rooms/data/customer_paper_fno_repository.dart';
import 'mind_widgets.dart';

/// Expiry intrinsic payoff, not valuation before expiry or a broker order.
double mindExpiryPayoff({required bool call,required bool buy,
  required double strike,required double premium,required int quantity,required double spot}) {
  final intrinsic=math.max(0.0,call?spot-strike:strike-spot);
  return (intrinsic-premium)*quantity*(buy?1:-1);
}

class MindListedPayoffPanel extends StatefulWidget {
  const MindListedPayoffPanel({required this.repository,super.key});
  final CustomerFnoDiscoveryRepository repository;
  @override
  State<MindListedPayoffPanel> createState()=>_MindListedPayoffPanelState();
}

class _DraftLeg {
  _DraftLeg(this.contract,this.strike,this.buy,this.lots,this.premium);
  final CustomerFnoLeg contract;
  final double strike,premium;
  final bool buy;
  final int lots;
  double payoff(double spot)=>mindExpiryPayoff(call:contract.side=='CE',buy:buy,
    strike:strike,premium:premium,quantity:lots*contract.lotSize,spot:spot);
}

class _MindListedPayoffPanelState extends State<MindListedPayoffPanel> {
  List<DateTime> _expiries=[];
  DateTime? _expiry;
  CustomerFnoMarket? _market;
  String? _contract;
  bool _buy=true,_busy=true;
  String? _error;
  int _generation=0;
  final _legs=<_DraftLeg>[];
  final _premium=TextEditingController(),_lots=TextEditingController(text:'1');
  @override
  void initState(){super.initState();unawaited(_loadExpiries());}
  @override
  void dispose(){_generation++;_premium.dispose();_lots.dispose();super.dispose();}
  Future<void> _loadExpiries() async {
    final g=++_generation;
    setState((){_busy=true;_error=null;});
    try {
      final data=await widget.repository.expiries().timeout(const Duration(seconds:10));
      if(!mounted||g!=_generation)return;
      setState((){_expiries=data.verified?data.expiries:[];_busy=false;});
      if(_expiries.isNotEmpty)await _selectExpiry(_expiries.first);
    }catch(_){if(mounted&&g==_generation)setState((){_busy=false;_error='Listed expiries unavailable.';});}
  }
  Future<void> _selectExpiry(DateTime date) async {
    final g=++_generation;
    setState((){_expiry=date;_market=null;_contract=null;_legs.clear();_premium.clear();_busy=true;_error=null;});
    try{
      final market=await widget.repository.market(date).timeout(const Duration(seconds:10));
      if(!mounted||g!=_generation)return;
      if(market.expiry.year!=date.year||market.expiry.month!=date.month||market.expiry.day!=date.day){
        throw const FormatException('Expiry mismatch');
      }
      setState((){_market=market;_busy=false;});
    }catch(_){if(mounted&&g==_generation)setState((){_busy=false;_error='Listed contracts unavailable.';});}
  }
  List<(CustomerFnoLeg,double)> get _contracts=>[
    for(final strike in _market?.strikes??const <CustomerFnoStrike>[]) ...[
      if(strike.call!=null)(strike.call!,strike.strikePrice.toDouble()),
      if(strike.put!=null)(strike.put!,strike.strikePrice.toDouble()),
    ],
  ];
  void _add(){
    final matches=_contracts.where((c)=>c.$1.instrumentKey==_contract);
    final premium=double.tryParse(_premium.text.trim()),lots=int.tryParse(_lots.text.trim());
    if(matches.length!=1||premium==null||!premium.isFinite||premium<0||lots==null||lots<1||lots>100||_legs.length>=4)return;
    if(_legs.any((l)=>l.contract.instrumentKey==_contract))return;
    final match=matches.single;
    setState((){_legs.add(_DraftLeg(match.$1,match.$2,_buy,lots,premium));_premium.clear();_contract=null;});
  }
  String _date(DateTime d)=>'${d.day.toString().padLeft(2,'0')}/${d.month.toString().padLeft(2,'0')}/${d.year}';
  String _money(double v)=>'${v<0?'-':''}₹${v.abs().toStringAsFixed(2)}';
  @override
  Widget build(BuildContext context){
    final contracts=_contracts;
    final premium=double.tryParse(_premium.text.trim()),lots=int.tryParse(_lots.text.trim());
    final valid=_contract!=null&&premium!=null&&premium.isFinite&&premium>=0&&lots!=null&&lots>=1&&lots<=100&&_legs.length<4&&!_legs.any((l)=>l.contract.instrumentKey==_contract);
    final center=_legs.isEmpty?null:_legs.map((l)=>l.strike).reduce((a,b)=>a+b)/_legs.length;
    return Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
        const Text('Single expiry · up to four listed option legs',style:TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
        const SizedBox(height:8),
        if(_busy) const Text('Loading contract list…',style:TextStyle(color:MindPalette.muted)),
        if(_error!=null) Text(_error!,style:const TextStyle(color:MindPalette.yellow)),
        if(!_busy&&(_error!=null||_expiries.isEmpty)) TextButton(onPressed:_loadExpiries,child:const Text('Retry listing')),
        if(_expiries.isNotEmpty)
          DropdownButtonFormField<DateTime>(key:ValueKey(_expiry),initialValue:_expiry,isExpanded:true,
            decoration:const InputDecoration(labelText:'Listed expiry'),
            items:[for(final d in _expiries)DropdownMenuItem(value:d,child:Text(_date(d)))],
            onChanged:_busy?null:(d){if(d!=null&&d!=_expiry)unawaited(_selectExpiry(d));}),
        if(!_busy&&_market!=null&&contracts.isEmpty)const Text('No listed contracts returned.'),
        if(contracts.isNotEmpty)...[
          const SizedBox(height:8),
          DropdownButtonFormField<String>(key:ValueKey('payoff-$_expiry-$_contract-${_legs.length}'),initialValue:_contract,isExpanded:true,
            decoration:const InputDecoration(labelText:'Contract'),
            items:[for(final c in contracts)DropdownMenuItem(value:c.$1.instrumentKey,child:Text(c.$1.tradingSymbol,overflow:TextOverflow.ellipsis))],
            onChanged:(v)=>setState(()=>_contract=v)),
          const SizedBox(height:8),
          SegmentedButton<bool>(segments:const [ButtonSegment(value:true,label:Text('Buy')),ButtonSegment(value:false,label:Text('Sell'))],
            selected:{_buy},onSelectionChanged:(v)=>setState(()=>_buy=v.single)),
          const SizedBox(height:8),
          Row(children:[
            Expanded(child:TextField(controller:_lots,keyboardType:TextInputType.number,decoration:const InputDecoration(labelText:'Lots'),onChanged:(_)=>setState((){}))),
            const SizedBox(width:8),
            Expanded(child:TextField(controller:_premium,keyboardType:const TextInputType.numberWithOptions(decimal:true),decoration:const InputDecoration(labelText:'Assumed premium ₹'),onChanged:(_)=>setState((){}))),
          ]),
          const SizedBox(height:8),
          FilledButton(onPressed:valid?_add:null,child:const Text('Add hypothetical leg')),
        ],
      ])),
      const SizedBox(height:8),
      for(final (index,leg) in _legs.indexed)Padding(padding:const EdgeInsets.only(bottom:6),
        child:MindPanel(child:Row(children:[
          Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            Text('${leg.buy?'BUY':'SELL'} ${leg.contract.tradingSymbol}',style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
            Text('${leg.lots} × ${leg.contract.lotSize} · premium ${_money(leg.premium)}',style:const TextStyle(color:MindPalette.muted,fontSize:12)),
          ])),
          IconButton(tooltip:'Remove leg',onPressed:()=>setState(()=>_legs.removeAt(index)),icon:const Icon(Icons.close,size:18)),
        ]))),
      if(center!=null)MindPanel(child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
        const Text('Hypothetical expiry P&L',style:TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
        const Text('Strike-centered scenarios, not a market forecast. Fees and margin excluded.',style:TextStyle(color:MindPalette.muted,fontSize:12)),
        for(final factor in [.90,.95,1.0,1.05,1.10])Row(children:[
          Expanded(child:Text('Spot ${(center*factor).toStringAsFixed(2)}')),
          Text(_money(_legs.fold<double>(0,(total,leg)=>total+leg.payoff(center*factor))),
            style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
        ]),
        const SizedBox(height:6),
        const Text('Short options can incur substantial losses outside these scenarios. This calculator cannot submit orders.',style:TextStyle(color:MindPalette.yellow,fontSize:12)),
      ])),
    ]);
  }
}
