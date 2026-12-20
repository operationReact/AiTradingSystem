part of 'mind_workspace_page.dart';

/// Production navigation is independent from the historical mock catalogue.
abstract final class MindProductNavigation {
  static const tabs=['overview','engines-hub','strategies-hub','decisions-hub','results-hub'];
  static const hidden={'design-gallery','design-preview','trading-rooms','room-detail','portfolio','risk','execution','risk-portfolio'};
  static const labels=<String,String>{'overview':'Overview','engines-hub':'Engines','strategies-hub':'Strategies','decisions-hub':'Decisions','results-hub':'Results'};
  static String canonical(String id)=>switch(id){
    'derivatives'||'auto-options'||'options-intraday-control'=>'auto-options-intraday',
    'options-positional-control'=>'auto-options-positional',
    'options-diagnostics'=>'engine-optionsIntraday',
    'coverage'||'runtime'||'data-readiness'||'research-engines'||'controls'=>'engines-hub',
    'daily-verdict'||'app-home'=>'overview','multibagger'=>'engine-multibagger',
    'ideas'||'thesis-detail'=>'engine-equitySwing','trade-hub'=>'engines-hub',
    'research-hub'||'strategies'||'strategy-detail'||'models'||'research'=>'strategies-hub',
    'decisions'||'decision-detail'||'journal'=>'decisions-hub',
    'track-hub'||'performance'||'signal-scorecard'=>'results-hub',_=>id,
  };
  static bool intelligenceRoute(String id)=>tabs.contains(id)||MindTradingEngine.values.any((e)=>id=='engine-${e.name}');
  static bool reachable(String id)=>intelligenceRoute(id)||const {'settings','advanced','trendlyne-status','scanner','news-analyzer','options-chain','option-builder','auto-options-intraday','auto-options-positional'}.contains(id);
  static String tab(String id)=>tabs.contains(id)?id:
    id.startsWith('engine-')||const {'scanner','options-chain','option-builder','auto-options-intraday','auto-options-positional'}.contains(id)?'engines-hub':'overview';
}

extension _CompactMindWorkspace on _MindWorkspaceState {
  AuthenticatedApiClient get _mindApi => (widget.progressRepository as HttpMindProgressRepository).api;
  void _openMindTab(String id) {
    if (_route == id) return;
    _go(id);
    _mindRouteHistory.clear();
  }

  Widget _compactWorkspace() {
    final selected=MindProductNavigation.tab(_route);
    return PopScope<void>(
      canPop:_route=='overview',
      onPopInvokedWithResult:(didPop,_) {if(!didPop&&_route!='overview')_backMindScreen();},
      child:Scaffold(backgroundColor:MindPalette.background,body:SafeArea(
        bottom:false,child:Column(children:[
          Padding(padding:const EdgeInsets.fromLTRB(12,4,8,2),child:Row(children:[
            if(!MindProductNavigation.tabs.contains(_route))
              IconButton(tooltip:'Back to Mind',onPressed:_backMindScreen,
                icon:const Icon(Icons.arrow_back,color:MindPalette.text,size:20)),
            const Icon(Icons.psychology_outlined,color:MindPalette.mint,size:23),
            const SizedBox(width:7),
            const Expanded(child:Text('MintTick Mind',maxLines:1,overflow:TextOverflow.ellipsis,
              style:TextStyle(color:MindPalette.text,fontSize:19,fontWeight:FontWeight.w800))),
            IconButton(key:const ValueKey('mind-settings-open'),tooltip:'Mind settings',onPressed:()=>_go('settings'),
              icon:const Icon(Icons.settings_outlined,color:MindPalette.muted,size:20)),
          ])),
          Padding(padding:const EdgeInsets.symmetric(horizontal:12),child:Material(
            color:MindPalette.card,borderRadius:BorderRadius.circular(10),child:Row(children:[
              for(final id in MindProductNavigation.tabs) Expanded(child:Semantics(
                selected:id==selected,button:true,child:InkWell(
                  key:ValueKey('mind-product-tab-$id'),borderRadius:BorderRadius.circular(9),
                  onTap:()=>_openMindTab(id),
                  child:Container(alignment:Alignment.center,constraints:const BoxConstraints(minHeight:44),
                    margin:const EdgeInsets.all(3),
                    decoration:BoxDecoration(
                      color:id==selected?MindPalette.mint.withValues(alpha:.18):Colors.transparent,
                      borderRadius:BorderRadius.circular(8)),
                    child:FittedBox(fit:BoxFit.scaleDown,child:Text(MindProductNavigation.labels[id]!,style:TextStyle(
                      color:id==selected?MindPalette.text:MindPalette.muted,
                      fontWeight:id==selected?FontWeight.w800:FontWeight.w600,fontSize:11))))))),
            ]))),
          const SizedBox(height:4),
          Expanded(child:KeyedSubtree(key:ValueKey(MindProductNavigation.intelligenceRoute(_route)?'mind-intelligence-workspace':'mind-product-page-$_route'),child:_compactScreen())),
        ]),
      )),
    );
  }

  Widget _compactScreen() {
    if(_route=='overview') {
      return MindOverviewScreen(
        load:(path)=>_mindApi.getJson('/api/customer/mind/v1/$path',timeout:const Duration(seconds:20)),
        loadMarket:HttpCustomerMarketRepository(_mindApi).overview,
        onNavigate:_go,reviewOrder:(context,row)=>openMindOverviewOrder(context,_mindApi,row));
    }
    if(MindProductNavigation.intelligenceRoute(_route)){
      return MindIntelligenceWorkspace(
      route:_route,load:(path)=>_mindApi.getJson('/api/customer/mind/v1/$path'),onNavigate:_go);
    }
    if(_route=='auto-options-intraday'||_route=='auto-options-positional'){
      // Open paper baskets, payoff charts, legs, adjustments and rolls for the Mind Auto F&O rooms.
      return MindAutoOptionsScreen(key:ValueKey('mind-compact-$_route'),repository:HttpMindFnoAutoPaperRepository(_mindApi),
        embedded:true,focus:_route=='auto-options-positional'?'Swing':'Intraday');
    }
    if(_route=='settings'||_route=='advanced'){
      return _surface('Mind settings','Research sources',[
      _tile('Equity scanner','Market processing evidence',Icons.monitor_heart_outlined,route:'scanner'),
      _tile('Trendlyne connection','Provider status and quota',Icons.cloud_outlined,route:'trendlyne-status'),
      _tile('Option chain','Listed contracts and quotes',Icons.table_chart_outlined,route:'options-chain'),
      _tile('Payoff builder','Hypothetical option structures',Icons.show_chart,route:'option-builder'),
    ]);
    }
    if(_route=='scanner'){
      return _surface('Equity scanner','Server processing receipts',[
      MindLiveStockScanner(load:()=>_mindApi.getJson('/api/customer/mind/v1/live-processing/stocks'),
        loadResearch:(id)=>_mindApi.getJson('/api/customer/mind/v1/live-processing/stocks/$id'),onNavigate:_go),
    ]);
    }
    if(_route=='trendlyne-status'){
      return _surface('Trendlyne connection','Diagnostics and quota',[
      MindTrendlynePanel(load:()=>_mindApi.getJson('/api/customer/mind/v1/owner-trendlyne-status'),
        verify:()=>_mindApi.postJson('/api/customer/mind/v1/owner-trendlyne-verify',timeout:const Duration(seconds:60))),
    ]);
    }
    if(_route=='options-chain'){
      return _surface('Option chain','Market data',[
      MintTickFnoDiscoveryPage(discovery:CustomerFnoDiscoveryRepository(_mindApi),key:const ValueKey('mind-listed-chain')),
    ]);
    }
    if(_route=='option-builder'){
      return _surface('Payoff builder','Hypothetical structures',[
      MindListedPayoffPanel(repository:CustomerFnoDiscoveryRepository(_mindApi)),
    ]);
    }
    if(_route=='news-analyzer'){
      return _screen();
    }
    return MindIntelligenceWorkspace(route:'overview',load:(path)=>_mindApi.getJson('/api/customer/mind/v1/$path'),onNavigate:_go);
  }
}
