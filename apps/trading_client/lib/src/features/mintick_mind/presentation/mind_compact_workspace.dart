part of 'mind_workspace_page.dart';

/// Production navigation is independent from the historical mock catalogue.
abstract final class MindProductNavigation {
  static const tabs = ['overview','engines-hub','strategies-hub','decisions-hub','results-hub'];
  static const hidden = {'design-gallery','design-preview'};
  static const labels = <String,String>{
    'overview':'Overview','engines-hub':'Engines','strategies-hub':'Strategies','decisions-hub':'Decisions','results-hub':'Results',
    'auto-options':'Auto Options','options-chain':'Option chain','option-builder':'Payoff builder',
    'trading-rooms':'Trading rooms','scanner':'Equity scanner','execution':'Execution qualification',
    'ideas':'Ideas','market-research':'Market','strategies':'Strategies & models',
    'decisions':'Decisions','performance':'Performance','risk-portfolio':'Risk & portfolio',
    'settings':'Settings','advanced':'Advanced','runtime':'Scanner diagnostics',
    'trendlyne-status':'Trendlyne connection','data-readiness':'Data readiness',
    'options-diagnostics':'Options diagnostics','assistant':'Ask Mind',
  };
  static const trade = {'auto-options','options-intraday-control','options-positional-control','options-chain','option-builder','trading-rooms','room-detail','scanner','execution'};
  static const research = {'ideas','market-research','strategies','strategy-detail','models','model-detail',
    'research','charts','multibagger','thesis-detail','regimes','events','institutional-flow','news-analyzer'};
  static const track = {'decisions','decision-detail','journal','agent-evidence','intelligence-hub',
    'performance','signal-scorecard','confidence-lab','shadow-arena','experiment-detail','risk-portfolio','risk','portfolio'};
  static const advanced = {'settings','advanced','runtime','trendlyne-status','data-readiness','options-diagnostics',
    'controls','regime-weights','agent-council','research-engines','culprit-catcher','decision-lab','dependencies'};
  static String canonical(String id)=>switch(id){
    'derivatives'=>'auto-options','coverage'=>'data-readiness','daily-verdict'=>'overview',
    'app-home'=>'overview','multibagger'=>'ideas','trade-hub'=>'engines-hub',
    'research-hub'=>'strategies-hub','track-hub'=>'results-hub',_=>id,
  };
  static bool intelligenceRoute(String id)=>tabs.contains(id)||MindTradingEngine.values.any((e)=>id=='engine-${e.name}');
  static bool reachable(String id)=>intelligenceRoute(id)||id=='assistant'||trade.contains(id)||
    research.contains(id)||track.contains(id)||advanced.contains(id);
  static String tab(String id)=>tabs.contains(id)?id:
    (trade.contains(id)||id.startsWith('engine-'))?'engines-hub':research.contains(id)?'strategies-hub':
    const {'decisions','decision-detail','journal','agent-evidence','intelligence-hub'}.contains(id)?'decisions-hub':
    track.contains(id)?'results-hub':'overview';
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
            const MindTag('PAPER',color:MindPalette.yellow),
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
    if (MindProductNavigation.intelligenceRoute(_route)) {
      return MindIntelligenceWorkspace(route:_route,options:widget.fnoAutoPaperRepository,
        portfolio:widget.paperPortfolioRepository,journal:widget.paperJournalRepository,
        progress:widget.progressRepository,
        load:(path)=>_mindApi.getJson('/api/customer/mind/v1/$path'),onNavigate:_go);
    }
    if (_route=='market-research') {
      return _compactDirectory('Market',[
        ('News','Customer news feed and article analysis',Icons.newspaper_outlined,'news-analyzer'),
        ('Options market regime','Verified options intelligence and events',Icons.show_chart,'auto-options'),
        ('Charts','Stored candles and technical research',Icons.candlestick_chart_outlined,'charts'),
        ('Equity market regimes','Research status',Icons.public,'regimes'),
        ('Institutional flow','FII / DII data availability',Icons.account_balance_outlined,'institutional-flow'),
        ('Economic events','Source availability',Icons.event_outlined,'events'),
      ]);
    }
    if (_route=='risk-portfolio') {
      return _compactDirectory('Risk & portfolio',[
        ('Portfolio','Virtual room balances and positions',Icons.account_balance_wallet_outlined,'portfolio'),
        ('Risk','Server risk policy and exposure',Icons.shield_outlined,'risk'),
      ]);
    }
    if (_route=='advanced') {
      return _compactDirectory('Advanced',[
        ('Scanner diagnostics','Feed, throughput, ingestion and coverage',Icons.monitor_heart_outlined,'runtime'),
        ('Trendlyne connection','Quota, provider status and verification',Icons.cloud_outlined,'trendlyne-status'),
        ('Data readiness','Source registry and data quality',Icons.storage_outlined,'data-readiness'),
        ('Options diagnostics','Automation evidence and read-only preflight',Icons.settings_suggest_outlined,'options-diagnostics'),
        ('Engine control','Server capability and execution policy',Icons.settings_outlined,'controls'),
        ('Research engines','Capability and engine registry',Icons.extension_outlined,'research-engines'),
        ('Regime weights','Research configuration availability',Icons.tune,'regime-weights'),
        ('Agent council','Agent research status',Icons.groups_outlined,'agent-council'),
        ('Culprit catcher','Failure investigation',Icons.bug_report_outlined,'culprit-catcher'),
        ('Decision simulator','Historical research and simulator',Icons.science_outlined,'decision-lab'),
        ('Dependencies','Source and model relationships',Icons.account_tree_outlined,'dependencies'),
      ]);
    }
    if(const {'auto-options','options-intraday-control','options-positional-control'}.contains(_route)) {
      final repo=widget.fnoAutoPaperRepository;
      return repo==null?_surface('Auto Options','PAPER',[ _empty('Options repository unavailable.') ]):
        MindAutoOptionsScreen(repository:repo,embedded:true,focus: switch(_route) {
          'options-intraday-control'=>'Intraday','options-positional-control'=>'Swing',_=>null,
        });
    }
    if(_route=='options-chain') {
      return _surface('Option chain','Read-only market data',[
        MintTickFnoDiscoveryPage(discovery:CustomerFnoDiscoveryRepository(_mindApi), key:const ValueKey('mind-listed-chain')),
        const SizedBox(height:8),
        _tile('Payoff builder','Model a hypothetical basket',Icons.show_chart,route:'option-builder'),
      ]);
    }
    if(_route=='option-builder') {
      return _surface('Payoff builder','Hypothetical only · no order submission',[
        MindListedPayoffPanel(repository:CustomerFnoDiscoveryRepository(_mindApi)),
      ]);
    }
    if(_route=='ideas') {
      return _surface('Ideas','Stored research evidence · not trade instructions',[
        MindTrendlyneResearchPanel(load:(view)=>_mindApi.getJson('/api/customer/mind/v1/trendlyne/$view'),
          onOpenDashboard:()=>TrendlyneDashboardPage.open(context,HttpCustomerMarketRepository(_mindApi))),
        const SizedBox(height:8),
        _tile('Investment thesis','Evidence availability',Icons.description_outlined,route:'thesis-detail'),
      ]);
    }
    if(_route=='scanner') {
      return _surface('Equity scanner','Server processing receipts',[
        MindLiveStockScanner(load:()=>_mindApi.getJson('/api/customer/mind/v1/live-processing/stocks'),
          loadResearch:(id)=>_mindApi.getJson('/api/customer/mind/v1/live-processing/stocks/$id'),onNavigate:_go),
      ]);
    }
    if(_route=='execution') {
      return _surface('Execution qualification','Server evidence · virtual accounts',[
        MindLiveExecutionViews(view:MindLiveOperationalView.execution,broker:widget.brokerPreferenceRepository,
          portfolio:widget.paperPortfolioRepository,journal:widget.paperJournalRepository,onNavigate:_go,
          onEquityEvidence:()=>_go('runtime')),
      ]);
    }
    if(_route=='runtime') {
      return _compactRuntime();
    }
    if(_route=='trendlyne-status') {
      return _surface('Trendlyne connection','Diagnostics and quota',[
        MindTrendlynePanel(load:()=>_mindApi.getJson('/api/customer/mind/v1/owner-trendlyne-status'),
          verify:()=>_mindApi.postJson('/api/customer/mind/v1/owner-trendlyne-verify',timeout:const Duration(seconds:60))),
      ]);
    }
    if(_route=='data-readiness') {
      return _surface('Data readiness','Authenticated source registry',[
        MindDataReadinessPanel(repository:widget.progressRepository!),
      ]);
    }
    if(_route=='options-diagnostics') {
      return _realDerivativesScreen();
    }
    if(_MindWorkspaceState.noBackendSourceRoutes.contains(_route) || const {'shadow-arena','experiment-detail','decision-lab'}.contains(_route)) {
      return _surface(_label(_route),
        'Source not verified',[
        _empty('No verified backend source is connected for this view. Sample figures are not shown in the product workspace.'),
        if(_route=='events'||_route=='regimes') _tile('Options intelligence','Available option-market evidence',Icons.show_chart,route:'auto-options'),
        if(_route=='thesis-detail') _tile('Trendlyne research','Stored available stock evidence',Icons.lightbulb_outline,route:'ideas'),
      ]);
    }
    return _screen();
  }

  Widget _compactDirectory(String title,List<(String,String,IconData,String)> rows)=>
    _surface(title,'',[
      for(final r in rows) Padding(padding:const EdgeInsets.only(bottom:7),
        child:_tile(r.$1,r.$2,r.$3,route:r.$4)),
    ]);

  Widget _compactRuntime()=>MindLiveCommandCenter(
    compactNavigation:true,diagnosticsOnly:true,showLegacyPreview:false,
    load:()=>_mindApi.getJson('/api/customer/mind/v1/live-processing'),
    loadResearchEvidence:()=>_mindApi.getJson('/api/customer/mind/v1/research-runtime-evidence'),
    loadStocks:()=>_mindApi.getJson('/api/customer/mind/v1/live-processing/stocks'),
    loadStockResearch:(id)=>_mindApi.getJson('/api/customer/mind/v1/live-processing/stocks/$id'),
    ingestionEvents:()=>_mindApi.eventJson(_mindApi.baseUri.host=='api.minttick.com'?'/mind-stream/events':'/api/customer/mind/v1/history-ingestion/events'),
    loadResearchResult:(id)=>_mindApi.getJson('/api/customer/mind/v1/history-ingestion/research/$id'),
    startIngestion:()=>_mindApi.postJson(_mindApi.baseUri.host=='api.minttick.com'?'/mind-stream/start':'/api/customer/mind/v1/history-ingestion/start'),
    broker:widget.brokerPreferenceRepository,portfolio:widget.paperPortfolioRepository,journal:widget.paperJournalRepository,
    onNavigate:_go,onDesignLab:(){},
  );
}
