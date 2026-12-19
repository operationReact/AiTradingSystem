// Prototype UI source may use existing explicit string concatenation for compact mock labels.
// ignore_for_file: prefer_interpolation_to_compose_strings
import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/material.dart';
import 'package:url_launcher/url_launcher.dart';
import '../data/mind_fixtures.dart';
import '../data/mind_readiness_repository.dart';
import '../data/mind_broker_preference_repository.dart';
import 'mind_broker_settings_panel.dart';
import '../data/mind_fno_research_repository.dart';
import '../data/mind_fno_live_proposal_repository.dart';
import 'mind_fno_live_proposal_panel.dart';
import '../data/mind_fno_auto_paper_repository.dart';
import 'mind_fno_auto_paper_panel.dart';
import 'mind_auto_options_screen.dart';
import 'mind_fno_research_panel.dart';
import '../data/mind_evidence_repository.dart';
import '../data/mind_decision_history_repository.dart';
import '../data/mind_verified_news_repository.dart';
import '../data/mind_news_decision_repository.dart';
import '../data/mind_news_article_repository.dart';
import 'mind_article_assessment_page.dart';
import '../data/mind_decision_outcomes_repository.dart';
import '../data/mind_strategy_replay_repository.dart';
import '../data/mind_opening_range_replay_repository.dart';
import '../data/mind_orb_walkforward_repository.dart';
import '../data/mind_ma_walkforward_repository.dart';
import '../data/mind_prospective_cohort_repository.dart';
import '../data/mind_prospective_signals_repository.dart';
import '../data/mind_prospective_outcomes_repository.dart';
import '../data/mind_prospective_evidence_completeness_repository.dart';
import '../data/mind_progress_repository.dart';
import 'mind_progress_panel.dart';
import 'mind_live_command_center.dart';
import 'mind_data_readiness_panel.dart';
import '../data/mind_paper_cycle_repository.dart';
import 'mind_paper_cycle_panel.dart';
import '../data/mind_paper_portfolio_repository.dart';
import '../data/mind_paper_journal_repository.dart';
import '../data/mind_assistant_repository.dart';
import '../data/mind_research_engine_repository.dart';
import '../../../data/authenticated_api_client.dart';
import '../../market_intelligence/data/market_news_repository.dart';
import '../../trading_rooms/data/customer_market_repository.dart';
import '../../trading_rooms/data/customer_home_summary_repository.dart';
import 'mind_evidence_ledger_panel.dart';
import 'mind_ma_walkforward_panel.dart';
import 'mind_decision_history_panel.dart';
import 'mind_decision_outcomes_panel.dart';
import 'mind_strategy_replay_panel.dart';
import 'mind_prospective_cohort_panel.dart';
import 'mind_prospective_signals_panel.dart';
import 'mind_prospective_outcomes_panel.dart';
import '../data/mind_agent_fixtures.dart';
import '../data/mind_research_engine_fixtures.dart';
import 'mind_widgets.dart';
import 'mind_intelligence_workspace.dart';
import 'mind_listed_payoff_panel.dart';
import 'mind_trendlyne_panel.dart';
import 'mind_trendlyne_research_panel.dart';
import 'mind_live_stock_scanner.dart';
import 'mind_live_execution_views.dart';
import '../../trading_rooms/data/customer_fno_discovery_repository.dart';
import '../../trading_rooms/presentation/minttick_fno_discovery_page.dart';
import '../../trading_rooms/presentation/trendlyne_dashboard_page.dart';
import 'mintick_mind_page.dart';

part 'mind_analytics_screens.dart';
part 'mind_investment_screens.dart';
part 'mind_system_screens.dart';
part 'mind_research_screens.dart';
part 'mind_agent_screens.dart';
part 'mind_research_engine_screens.dart';
part 'mind_news_screens.dart';
part 'mind_compact_workspace.dart';

/// All prototype surfaces run inside one signed-in Flutter route. This
/// mock-only workspace does not import any broker, API or execution repository.
class MindScreenDescriptor {
  const MindScreenDescriptor(this.id, this.label, this.icon, this.group);
  final String id;
  final String label;
  final IconData icon;
  final String group;
}

abstract final class MintickMindScreens {
  static const all = <MindScreenDescriptor>[
    MindScreenDescriptor('app-home', 'MintTick Home', Icons.home_outlined, 'PRIMARY'),
    MindScreenDescriptor('overview', 'Mind Overview', Icons.psychology_outlined, 'PRIMARY'),
    MindScreenDescriptor('intelligence-hub', 'Decision Intelligence', Icons.hub_outlined, 'AGENTS'),
    MindScreenDescriptor('agent-council', 'Agent Council & Debate', Icons.groups_outlined, 'AGENTS'),
    MindScreenDescriptor('agent-evidence', 'Evidence Ledger', Icons.source_outlined, 'AGENTS'),
    MindScreenDescriptor('regime-weights', 'Regime Weight Studio', Icons.tune_outlined, 'AGENTS'),
    MindScreenDescriptor('signal-scorecard', 'Signal Scorecard', Icons.assessment_outlined, 'AGENTS'),
    MindScreenDescriptor('confidence-lab', 'Confidence Calibration', Icons.track_changes_outlined, 'AGENTS'),
    MindScreenDescriptor('shadow-arena', 'Shadow Trading Arena', Icons.science_outlined, 'AGENTS'),
    MindScreenDescriptor('institutional-flow', 'FII / DII Flow', Icons.account_balance_outlined, 'AGENTS'),
    MindScreenDescriptor('daily-verdict', 'Daily Market Verdict', Icons.event_note_outlined, 'AGENTS'),
    MindScreenDescriptor('news-analyzer', 'News Analyzer', Icons.newspaper_outlined, 'AGENTS'),
    MindScreenDescriptor('culprit-catcher', 'Culprit Catcher', Icons.bug_report_outlined, 'AGENTS'),
    MindScreenDescriptor('trading-rooms', 'Trading Rooms', Icons.meeting_room_outlined, 'PRIMARY'),
    MindScreenDescriptor('strategies', 'Strategy Universe', Icons.layers_outlined, 'PRIMARY'),
    MindScreenDescriptor('strategy-detail', 'Strategy Detail', Icons.insights_outlined, 'PRIMARY'),
    MindScreenDescriptor('charts', 'Chart Intelligence', Icons.candlestick_chart_outlined, 'PRIMARY'),
    MindScreenDescriptor('decisions', 'Decision Explorer', Icons.track_changes_outlined, 'PRIMARY'),
    MindScreenDescriptor('decision-detail', 'Decision Anatomy', Icons.account_tree_outlined, 'PRIMARY'),
    MindScreenDescriptor('decision-lab', 'Decision Simulator', Icons.tune_outlined, 'PRIMARY'),
    MindScreenDescriptor('dependencies', 'Dependency Map', Icons.hub_outlined, 'PRIMARY'),
    MindScreenDescriptor('models', 'Model Laboratory', Icons.memory_outlined, 'RESEARCH'),
    MindScreenDescriptor('model-detail', 'Model Deep Dive', Icons.biotech_outlined, 'RESEARCH'),
    MindScreenDescriptor('research', 'Research & Backtesting', Icons.science_outlined, 'RESEARCH'),
    MindScreenDescriptor('research-engines', 'Research Engines Lab', Icons.extension_outlined, 'RESEARCH'),
    MindScreenDescriptor('experiment-detail', 'Experiment Results', Icons.assessment_outlined, 'RESEARCH'),
    MindScreenDescriptor('performance', 'Performance & Learning', Icons.show_chart, 'RESEARCH'),
    MindScreenDescriptor('journal', 'Decision Journal', Icons.history_outlined, 'RESEARCH'),
    MindScreenDescriptor('multibagger', 'Multibagger Discovery', Icons.diamond_outlined, 'RESEARCH'),
    MindScreenDescriptor('thesis-detail', 'Investment Thesis', Icons.auto_graph_outlined, 'RESEARCH'),
    MindScreenDescriptor('regimes', 'Market Regimes', Icons.public, 'RESEARCH'),
    MindScreenDescriptor('events', 'Events & Knowledge Graph', Icons.schema_outlined, 'RESEARCH'),
    MindScreenDescriptor('portfolio', 'Portfolio Digital Twin', Icons.pie_chart_outline, 'CAPITAL'),
    MindScreenDescriptor('risk', 'Risk Center', Icons.shield_outlined, 'CAPITAL'),
    MindScreenDescriptor('derivatives', 'Futures & Options', Icons.layers_rounded, 'CAPITAL'),
    MindScreenDescriptor('options-chain', 'Option Chain', Icons.table_chart_outlined, 'CAPITAL'),
    MindScreenDescriptor('option-builder', 'Strategy Payoff Builder', Icons.stacked_line_chart, 'CAPITAL'),
    MindScreenDescriptor('controls', 'Engine Control', Icons.settings_outlined, 'SYSTEM'),
    MindScreenDescriptor('assistant', 'Ask MintTick Mind', Icons.forum_outlined, 'SYSTEM'),
    MindScreenDescriptor('room-detail', 'Trading Room Detail', Icons.sensors_outlined, 'SYSTEM'),
    MindScreenDescriptor('design-gallery', 'Visual Mockup Gallery', Icons.grid_view_outlined, 'SYSTEM'),
    MindScreenDescriptor('design-preview', 'Clickable Design Mode', Icons.touch_app_outlined, 'SYSTEM'),
    MindScreenDescriptor('coverage', 'Screen & Strategy Coverage', Icons.fact_check_outlined, 'SYSTEM'),
    MindScreenDescriptor('settings', 'Preferences', Icons.tune_rounded, 'SYSTEM'),
  ];
  static const primary = ['overview','strategies','models','decisions','multibagger'];
}

class MintickMindWorkspacePage extends StatefulWidget {
  const MintickMindWorkspacePage({
    this.embeddedInProductShell = false,
    this.onOpenPaperRoom,
    this.readinessRepository,
    this.brokerPreferenceRepository,
    this.fnoResearchRepository,
    this.fnoLiveProposalRepository,
    this.fnoAutoPaperRepository,
    this.evidenceRepository,
    this.strategyReplayRepository,
    this.openingRangeReplayRepository,
    this.orbWalkForwardRepository,
    this.decisionHistoryRepository,
    this.verifiedNewsRepository,
    this.newsDecisionRepository,
    this.newsArticleRepository,
    this.decisionOutcomesRepository,
    this.walkForwardRepository,
    this.prospectiveRepository,
    this.prospectiveSignalsRepository,
    this.prospectiveOutcomesRepository,
    this.prospectiveEvidenceCompletenessRepository,
    this.progressRepository,
    this.paperCycleRepository,
    this.paperPortfolioRepository,
    this.paperJournalRepository,
    this.candleRepository,
    this.homeSummaryRepository,
    this.assistantRepository,
    this.researchEngineRepository,
    this.marketNewsRepository,
    super.key,
  });

  /// Keep the app's navigation visible instead of stacking two bottom bars.
  final bool embeddedInProductShell;
  final Future<void> Function(String roomId)? onOpenPaperRoom;

  /// A production app injects authenticated evidence, never fake balances.
  final MindReadinessRepository? readinessRepository;
  final HttpMindBrokerPreferenceRepository? brokerPreferenceRepository;

  /// Backend-evaluated, authenticated NIFTY F&O research; never orders.
  final MindFnoResearchRepository? fnoResearchRepository;
  final MindFnoLiveProposalRepository? fnoLiveProposalRepository;
  final MindFnoAutoPaperRepository? fnoAutoPaperRepository;

  /// Null only in isolated prototype/golden tests. Production uses Cognito.
  final MindEvidenceRepository? evidenceRepository;
  final MindStrategyReplayRepository? strategyReplayRepository;
  final MindOpeningRangeReplayRepository? openingRangeReplayRepository;
  final MindOrbWalkForwardRepository? orbWalkForwardRepository;
  final MindDecisionHistoryRepository? decisionHistoryRepository;
  final MindVerifiedNewsRepository? verifiedNewsRepository;
  final MindNewsDecisionRepository? newsDecisionRepository;
  final MindNewsArticleRepository? newsArticleRepository;
  final MindDecisionOutcomesRepository? decisionOutcomesRepository;
  final MindMaWalkForwardRepository? walkForwardRepository;
  final MindProspectiveCohortRepository? prospectiveRepository;
  final MindProspectiveSignalsRepository? prospectiveSignalsRepository;
  final MindProspectiveOutcomesRepository? prospectiveOutcomesRepository;
  final MindProspectiveEvidenceCompletenessRepository?
      prospectiveEvidenceCompletenessRepository;

  /// Server progress registry (#998). Null renders an explicit "Not verified" state.
  final MindProgressRepository? progressRepository;

  /// Real owner-initiated PAPER strategy cycle (#998 PR C). Null in prototype tests.
  final MindPaperCycleRepository? paperCycleRepository;

  /// Virtual PAPER portfolio + enforced risk policy (#998 PR D2).
  final MindPaperPortfolioRepository? paperPortfolioRepository;

  /// Recorded Mind PAPER cycles + closed-trade performance (#998 PR D3).
  final MindPaperJournalRepository? paperJournalRepository;

  /// Stored OHLCV candles for Chart Intelligence (#998 PR D6). Needs [paperCycleRepository] for the watchlist.
  final CustomerCandleRepository? candleRepository;

  /// Real customer Home summary (#998 PR D8).
  final CustomerHomeSummaryRepository? homeSummaryRepository;

  /// Read-only grounded assistant (#998 D9).
  final MindAssistantRepository? assistantRepository;

  /// Server engine capability registry (#998 Phase 1).
  final MindResearchEngineRepository? researchEngineRepository;

  /// Customer-scoped, read-only article feed. Admin pipeline diagnostics are
  /// intentionally not injected into this customer workspace.
  final MarketNewsRepository? marketNewsRepository;
  @override
  State<MintickMindWorkspacePage> createState() => _MindWorkspaceState();
}

class _MindWorkspaceState extends State<MintickMindWorkspacePage> with WidgetsBindingObserver {
  String _route = 'overview';
  bool _legacyOverview = false;
  bool get _liveOverview => (_route == 'runtime' || (!_productNavigation && _route == 'overview' && !_legacyOverview)) &&
      widget.progressRepository is HttpMindProgressRepository;
  bool _showDataReadiness = false;
  static const _operationalRoutes = <String>{'overview','trading-rooms','decisions','derivatives','portfolio','risk','journal','performance','news-analyzer','strategies','settings'};
  bool get _productNavigation => widget.embeddedInProductShell && widget.progressRepository is HttpMindProgressRepository;

  /// Screens whose content has no backend source yet. They keep their labelled
  /// preview but are never presented as working features (DATA_BLOCKED).
  /// Layout references only. They are not product features and are labelled as such.
  static const designReferenceRoutes = <String>{'design-gallery', 'design-preview'};

  static const noBackendSourceRoutes = <String>{
    'intelligence-hub', 'agent-council', 'regime-weights', 'confidence-lab', 'institutional-flow',
    'daily-verdict', 'multibagger', 'thesis-detail', 'events', 'regimes',
  };
  final List<String> _mindRouteHistory = <String>[];
  String _agentCouncilSymbol = 'CDSL';
  String _agentCouncilView = 'All';
  String _agentEvidenceScope = 'All';
  String _agentRegime = 'Trending Up';
  String _agentSignalHorizon = 'Swing';
  String _agentCalMode = 'Swing';
  String _agentShadowTab = 'Strategies';
  String _agentShadowCompare = 'Baseline';
  String _agentFlowDate = '2026-11-09';
  String _agentVerdictDate = '2026-11-09';
  String _newsTab = 'Feed';
  String _newsFilter = 'All news';
  String _selectedNewsId = 'N-2841';
  String _newsQuery = '';
  bool _newsDetailOpen = false;
  String? _newsSymbolFilter;
  final List<MarketNewsArticle> _newsArticles = <MarketNewsArticle>[];
  List<MarketNewsSource> _newsSources = const <MarketNewsSource>[];
  String? _newsSourceHealthError;
  int _newsTotalItems = 0;
  int _newsPage = 0;
  bool _newsHasNext = false;
  bool _newsLoading = false;
  bool _newsLoadingMore = false;
  bool _newsLoaded = false;
  String? _newsError;
  bool _newsScanRunning = false;
  NewsDrivenMindScan? _newsScan;
  List<NewsDrivenMindCandidate> _newsScanCandidates = const [];
  List<NewsDrivenMindDecision> _newsScanDecisions = const [];
  String? _newsScanError;
  int _newsRequestGeneration = 0;
  Timer? _newsRefreshTimer;
  String _agentIncident = 'INC-102';
  String _selectedStrategy = 'STR-001';
  String _selectedModel = 'LightGBM';
  String _selectedDecision = 'TITAN';
  String _selectedCompany = 'TITAN';
  String _selectedExperiment = 'Momentum Breakout v3';
  String _selectedRoom = 'Intraday Room';
  String _instrument = 'RELIANCE';
  String _chartPeriod = '1D';
  String _chartStyle = 'Candlestick';
  String _family = 'All';
  String _strategyMode = 'All';
  String _strategyQuery = '';
  String _modelFilter = 'All';
  String _researchMode = 'Backtests';
  String _researchEngineFilter = 'All';
  String _selectedResearchEngine = 'VECTORBT';
  String _mbStage = 'All';
  String _decisionFilter = 'All';
  String _optionUnderlying = 'NIFTY';
  String _optionStructure = 'Bull Call Spread';
  String _reference = 'Mind Overview';
  double _strike = 25500;
  double _scenarioShock = -12;
  double _riskDaily = 2;
  double _riskPerStrategy = 25;
  double _modelWeight = 50;
  bool _dataFresh = true;
  bool _riskApproved = true;
  bool _emergencyStop = false;
  bool _graphMode = true;
  int _showStrategies = 25;
  int _chartSeed = 12;
  final Map<String,bool> _switches = {
    'Live monitoring': true,
    'Paper mode': true,
    'Shadow mode': true,
    'Allow new entries': false,
    'Auto execution': false,
    'F&O execution': false,
  };
  final Set<String> _watchlist = {'TITAN', 'CDSL'};

  // Shared audited registry (#998). Loaded once; screens show "Not verified" until it arrives.
  Map<String, MindProgressItem>? _registry;
  MindProgressSnapshot? _registrySnapshot;
  bool _registryFailed = false;
  bool _registryRequested = false;

  void _ensureRegistry() {
    final repository = widget.progressRepository;
    if (_registryRequested || repository == null) return;
    _registryRequested = true;
    repository.load().then((snapshot) {
      _updateMind(() {
        _registrySnapshot = snapshot;
        _registry = {for (final item in snapshot.items) item.id: item};
      });
    }, onError: (Object _) {
      _updateMind(() => _registryFailed = true);
    });
  }

  List<MindPaperInstrument>? _chartInstruments;
  bool _chartInstrumentsFailed = false;
  bool _chartInstrumentsRequested = false;
  int? _chartInstrumentId;
  String _chartInterval = 'FIFTEEN_MINUTE';
  Future<CustomerCandlePage>? _chartCandles;

  static const _chartIntervals = <(String, String, int)>[
    ('FIVE_MINUTE', '5m', 2), ('FIFTEEN_MINUTE', '15m', 5), ('ONE_HOUR', '1H', 20), ('ONE_DAY', '1D', 180),
  ];

  void _ensureChartInstruments() {
    final repository = widget.paperCycleRepository;
    if (repository == null || _chartInstrumentsRequested) return;
    _chartInstrumentsRequested = true;
    repository.instruments().then((list) => _updateMind(() {
      _chartInstruments = list;
      if (list.isNotEmpty) {
        _chartInstrumentId = list.first.instrumentId;
        _loadChart();
      }
    }), onError: (Object _) => _updateMind(() => _chartInstrumentsFailed = true));
  }

  void _loadChart() {
    final repository = widget.candleRepository;
    final id = _chartInstrumentId;
    if (repository == null || id == null) return;
    final days = _chartIntervals.firstWhere((i) => i.$1 == _chartInterval).$3;
    String ist(DateTime d) => d.toUtc().add(const Duration(hours: 5, minutes: 30)).toIso8601String().substring(0, 10);
    final now = DateTime.now();
    _chartCandles = repository.candles(instrumentId: id, interval: _chartInterval,
        fromDate: ist(now.subtract(Duration(days: days))), toDate: ist(now));
  }

  MindPaperJournal? _journal;
  bool _journalFailed = false;
  bool _journalRequested = false;
  String? _selectedCycleId;
  String _cycleFilter = 'All';

  bool _journalLoading=false;
  bool get _journalRoute=>const {'decisions','decision-detail','journal','performance'}.contains(_route);
  void _ensureJournal({bool force = false}) {
    final repository = widget.paperJournalRepository;
    if (repository == null || _journalLoading || !_portfolioVisible || (_journalRequested && !force)) return;
    _journalRequested = true; _journalLoading=true;
    repository.load().timeout(const Duration(seconds:10)).then((j) => _updateMind(() { _journal = j; _journalFailed = false; _journalLoading=false; }),
        onError: (Object _) => _updateMind(() { _journalFailed = true; _journalLoading=false; }));
  }

  MindPaperPortfolio? _portfolio;
  bool _portfolioFailed = false;
  bool _portfolioRequested = false, _portfolioLoading = false;
  bool _portfolioVisible = true;
  int _portfolioGeneration=0;
  Timer? _portfolioTimer;
  bool get _portfolioRoute => const {'portfolio','risk','trading-rooms','settings'}.contains(_route);
  final Set<String> _pausing = {};

  void _ensurePortfolio({bool force = false}) {
    final repository = widget.paperPortfolioRepository;
    if (repository == null || !_portfolioVisible || _portfolioLoading || (_portfolioRequested && !force)) return;
    _portfolioRequested = true;
    _portfolioLoading = true;
    final generation=++_portfolioGeneration;
    repository.load().timeout(const Duration(seconds:10)).then((p) {
      if(mounted && generation==_portfolioGeneration && _portfolioVisible) {
        _updateMind(() { _portfolio=p; _portfolioFailed=false; _portfolioLoading=false; });
      }
    },onError:(Object _) {
      if(mounted && generation==_portfolioGeneration && _portfolioVisible) {
        _updateMind(() { _portfolio=null; _portfolioFailed=true; _portfolioLoading=false; });
      }
    });
  }

  Future<void> _setRoomPaused(String roomId, bool paused) async {
    final repository = widget.paperPortfolioRepository;
    if (repository == null || _pausing.contains(roomId)) return;
    _updateMind(() => _pausing.add(roomId));
    try {
      await repository.setPaused(roomId, paused);
      _notice(paused ? 'PAPER room paused · no new virtual fills' : 'PAPER room resumed');
    } catch (_) {
      _notice('PAPER room control outcome unknown. Checking server state before changes can be retried.');
      _updateMind(() { _portfolio=null; });
    } finally {
      _updateMind(() { _pausing.remove(roomId); _portfolio=null; _portfolioFailed=false; });
      _portfolioGeneration++; _portfolioLoading=false;
      _ensurePortfolio(force: true);
    }
  }

  MindProgressItem? _capability(String id) {
    _ensureRegistry();
    return _registry?[id];
  }

  static String _modelCapabilityId(String name) =>
      'model.' + name.toLowerCase().replaceAll(RegExp(r'[^a-z0-9]+'), '-')
          .replaceAll(RegExp(r'^-+|-+$'), '');

  String get _registryState => widget.progressRepository == null
      ? 'Registry not connected'
      : _registryFailed ? 'Registry unavailable' : _registry == null ? 'Loading registry…' : 'Server registry';

  String _statusLabel(MindProgressItem? item) => item?.status.label ?? 'Not verified';

  Color _statusColor(MindProgressItem? item) =>
      item == null ? MindPalette.muted : MindStatusPill.colorFor(item.status);

  String _countOf(String kind, bool Function(MindProgressItem) test) {
    final registry = _registry;
    if (registry == null) return 'Not verified';
    return registry.values.where((i) => i.kind == kind && test(i)).length.toString();
  }
  bool _assistantBusy = false;
  final List<String> _assistantHistory = [
    'Mind: Ask about strategy evidence, model comparisons or portfolio risk. All answers use static sample data.',
  ];
  final TextEditingController _assistantController = TextEditingController();
  final TextEditingController _strategySearch = TextEditingController();
  final TextEditingController _mindNewsSearchController = TextEditingController();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    if(widget.paperPortfolioRepository!=null || widget.paperJournalRepository!=null) {
      _portfolioTimer=Timer.periodic(const Duration(seconds:15), (_) {
        if(mounted && _portfolioVisible && _journalRoute && ModalRoute.of(context)?.isCurrent!=false) _ensureJournal(force:true);
        if(mounted && _portfolioVisible && _portfolioRoute && _pausing.isEmpty &&
            ModalRoute.of(context)?.isCurrent!=false) {
          _ensurePortfolio(force:true);
        }
      });
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _portfolioVisible=state==AppLifecycleState.resumed;
    if(!_portfolioVisible) {
      _portfolioGeneration++; _portfolioLoading=false; _portfolioRequested=false;
      _updateMind(() { _portfolio=null; _portfolioFailed=false; });
    } else {
      if(_portfolioRoute && _pausing.isEmpty) _ensurePortfolio(force:true);
      if(_journalRoute) _ensureJournal(force:true);
    }
  }

  @override
  void dispose() {
    _portfolioTimer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    _portfolioGeneration++;
    _newsRefreshTimer?.cancel();
    _newsRequestGeneration++;
    _assistantController.dispose();
    _strategySearch.dispose();
    _mindNewsSearchController.dispose();
    super.dispose();
  }

  // Extensions are in the same Dart library but State.setState is protected.
  // Route all prototype-only state updates through this owner-state helper.
  void _updateMind(VoidCallback update) {
    if (mounted) setState(update);
  }

  void _go(String route) {
    if (_productNavigation) {
      route = MindProductNavigation.canonical(route);
      if (!MindProductNavigation.reachable(route)) return;
    }
    if ((!MintickMindScreens.all.any((e) => e.id == route) &&
        !(_productNavigation && MindProductNavigation.reachable(route))) || _route == route) {
      return;
    }
    setState(() {
      final previousIndex = _mindRouteHistory.lastIndexOf(route);
      if (previousIndex >= 0) {
        // Breadcrumb navigation closes the child chain instead of
        // re-opening duplicate parent screens.
        _mindRouteHistory.removeRange(previousIndex, _mindRouteHistory.length);
      } else {
        _mindRouteHistory.add(_route);
        if (_mindRouteHistory.length > 24) _mindRouteHistory.removeAt(0);
      }
      _route = route;
      if (route == 'overview') _legacyOverview = false;
      if (route != 'coverage') _showDataReadiness = false;
    });
    if (_portfolioRoute && _pausing.isEmpty) _ensurePortfolio(force:true);
    if (_journalRoute) _ensureJournal(force:true);
    if (route == 'news-analyzer') {
      _ensureMindNewsLoaded();
      _newsRefreshTimer ??= Timer.periodic(const Duration(seconds: 60), (_) {
        if (mounted && _portfolioVisible && _route == 'news-analyzer' && !_newsDetailOpen && !_newsLoading && !_newsLoadingMore) {
          // Do not reset selection, filters, or the loaded page on a quiet refresh.
          if (_newsPage == 0) unawaited(_loadMindNews(reset: true, quiet: true));
        }
      });
    } else {
      _newsRefreshTimer?.cancel();
      _newsRefreshTimer = null;
    }
  }

  void _ensureMindNewsLoaded() {
    if (widget.marketNewsRepository == null || _newsLoaded || _newsLoading) return;
    unawaited(_loadMindNews(reset: true));
  }

  Future<void> _loadMindNews({required bool reset, bool quiet = false}) async {
    final repository = widget.marketNewsRepository;
    if (repository == null ||
        (!reset && (_newsLoading || _newsLoadingMore))) {
      return;
    }
    final generation = ++_newsRequestGeneration;
    final requestedPage = reset ? 0 : _newsPage + 1;
    setState(() {
      _newsError = null;
      if (reset && !quiet) {
        _newsSources = const <MarketNewsSource>[];
        _newsSourceHealthError = null;
        _newsLoading = true;
        _newsLoadingMore = false;
        _newsLoaded = false;
        _newsDetailOpen = false;
        _newsArticles.clear();
        _newsTotalItems = 0;
        _newsHasNext = false;
        _newsPage = 0;
      } else if (!reset) {
        _newsLoadingMore = true;
      } else {
        _newsLoadingMore = true;
      }
    });
    if (reset && !quiet) unawaited(_loadMindNewsSources(repository, generation));
    try {
      final result = await repository.articles(
        page: requestedPage,
        size: 20,
        symbol: _newsSymbolFilter,
      );
      if (!mounted || generation != _newsRequestGeneration) return;
      setState(() {
        if (reset) {
          _newsArticles..clear()..addAll(result.items);
        } else {
          final known = _newsArticles.map((article) => article.id).toSet();
          for (final article in result.items) {
            if (known.add(article.id)) _newsArticles.add(article);
          }
        }
        _newsTotalItems = result.totalItems;
        _newsPage = requestedPage;
        _newsHasNext = result.hasNext;
        _newsLoaded = true;
        _newsLoading = false;
        _newsLoadingMore = false;
      });
    } on ApiFailure catch (error) {
      if (!mounted || generation != _newsRequestGeneration) return;
      setState(() {
        _newsError = switch (error.statusCode) {
          401 => 'Your session needs to be refreshed before news can load.',
          403 => 'This account is not authorized to view customer news.',
          final status? => _newsHttpFailureMessage(status, error.correlationId),
          _ => 'Could not reach the news API. Check the connection and retry.',
        };
        _newsLoaded = true;
        _newsLoading = false;
        _newsLoadingMore = false;
      });
    } catch (_) {
      if (!mounted || generation != _newsRequestGeneration) return;
      setState(() {
        _newsError = 'The news response could not be read. No sample data was substituted.';
        _newsLoaded = true;
        _newsLoading = false;
        _newsLoadingMore = false;
      });
    }
  }

  Future<void> _loadMindNewsSources(MarketNewsRepository repository, int generation) async {
    try {
      final sources = await repository.sources();
      if (mounted && generation == _newsRequestGeneration) {
        setState(() { _newsSources = sources; _newsSourceHealthError = null; });
      }
    } catch (_) {
      if (mounted && generation == _newsRequestGeneration) {
        setState(() => _newsSourceHealthError = 'Source health endpoint unavailable');
      }
    }
  }

  String _newsHttpFailureMessage(int status, String? correlationId) {
    final reference = correlationId == null || correlationId.trim().isEmpty
        ? ''
        : ' Reference: ${correlationId.trim()}.';
    return 'News API returned HTTP $status.$reference Retry in a moment.';
  }

  void _openDataReadiness() {
    if (_productNavigation) { _go('data-readiness'); return; }
    if (_route != 'coverage') _go('coverage');
    setState(() => _showDataReadiness = true);
  }

  void _backMindScreen() {
    if (_showDataReadiness) {
      setState(() => _showDataReadiness = false);
      return;
    }
    if (_mindRouteHistory.isEmpty) {
      setState(() => _route = 'overview');
      return;
    }
    final previous = _mindRouteHistory.removeLast();
    if (_productNavigation) {
      if (_route == 'news-analyzer') { _newsRefreshTimer?.cancel(); _newsRefreshTimer = null; }
      setState(() => _route = previous);
      if (_portfolioRoute && _pausing.isEmpty) _ensurePortfolio(force:true);
      if (previous == 'news-analyzer') _ensureMindNewsLoaded();
    } else {
      setState(() => _route = previous);
    }
  }

  void _selectStrategy(String id) {
    setState(() => _selectedStrategy = id);
    _go('strategy-detail');
  }
  void _selectModel(String name) {
    setState(() => _selectedModel = name);
    _go('model-detail');
  }
  void _selectDecision(String id) {
    setState(() => _selectedDecision = id);
    _go('decision-detail');
  }
  void _selectCompany(String symbol) {
    setState(() => _selectedCompany = symbol);
    _go('thesis-detail');
  }
  void _selectExperiment(String name) {
    setState(() => _selectedExperiment = name);
    _go('experiment-detail');
  }
  void _selectRoom(String name) {
    setState(() => _selectedRoom = name);
    _go('room-detail');
  }
  void _notice(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).hideCurrentSnackBar();
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(
      content: Text(message), backgroundColor: const Color(0xFF18231A),
      duration: const Duration(seconds: 3),
    ));
  }

  @override
  Widget build(BuildContext context) {
    if (_productNavigation) return _compactWorkspace();
    final wide = MediaQuery.sizeOf(context).width >= 870;
    return PopScope<void>(
      canPop: _route == 'overview',
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && _route != 'overview') _backMindScreen();
      },
      child: Scaffold(
      // Mind Live paints navy; match it so the header is not a separate black bar.
      backgroundColor: _liveOverview ? _liveCanvas : MindPalette.background,
      // The product shell owns the phone-level More navigation. Keep the Mind
      // screen switcher in its own header, but do not stack a second launcher
      // over the bottom navigation when this workspace is embedded.
      floatingActionButton: !wide && !widget.embeddedInProductShell && _route == 'overview'
        ? Padding(padding:EdgeInsets.only(bottom: widget.embeddedInProductShell ? 0 : 66),
            child:FloatingActionButton.small(
              tooltip:'All MintTick Mind screens',
              backgroundColor:MindPalette.mint,
              onPressed:_showRouteSheet,
              child:const Icon(Icons.apps_rounded,color:Colors.white)))
        : null,
      body: SafeArea(
        child: Row(children: [
          if (wide) _sidebar(),
          Expanded(child: Column(children: [
            if (_route != 'overview' || widget.embeddedInProductShell)
              _topbar(wide),
            Expanded(child: _liveOverview
                ? MindLiveCommandCenter(
                    compactNavigation: widget.embeddedInProductShell,
                    fnoAutomation: widget.fnoAutoPaperRepository,
                    load: () => (widget.progressRepository as HttpMindProgressRepository).api.getJson('/api/customer/mind/v1/live-processing'),
                    loadResearchEvidence: () => (widget.progressRepository as HttpMindProgressRepository).api.getJson('/api/customer/mind/v1/research-runtime-evidence'),
                    loadStocks: () => (widget.progressRepository as HttpMindProgressRepository).api.getJson('/api/customer/mind/v1/live-processing/stocks'),
                    loadTrendlyneStatus: () {
                      final api = (widget.progressRepository as HttpMindProgressRepository).api;
                      return api.getJson(api.session.isCustomerAuthenticated
                          ? '/api/customer/mind/v1/owner-trendlyne-status'
                          : '/api/admin/mind/trendlyne/status');
                    },
                    verifyTrendlyne: (widget.progressRepository as HttpMindProgressRepository).api.session.isCustomerAuthenticated
                        ? () => (widget.progressRepository as HttpMindProgressRepository).api.postJson('/api/customer/mind/v1/owner-trendlyne-verify', timeout: const Duration(seconds: 60))
                        : null,
                    loadStockResearch: (id) => (widget.progressRepository as HttpMindProgressRepository).api.getJson('/api/customer/mind/v1/live-processing/stocks/$id'),
                    ingestionEvents: () {
                      final api = (widget.progressRepository as HttpMindProgressRepository).api;
                      return api.eventJson(api.baseUri.host == 'api.minttick.com'
                          ? '/mind-stream/events' : '/api/customer/mind/v1/history-ingestion/events');
                    },
                    loadResearchResult: (id) => (widget.progressRepository as HttpMindProgressRepository).api.getJson('/api/customer/mind/v1/history-ingestion/research/$id'),
                    startIngestion: () {
                      final api = (widget.progressRepository as HttpMindProgressRepository).api;
                      return api.postJson(api.baseUri.host == 'api.minttick.com'
                          ? '/mind-stream/start' : '/api/customer/mind/v1/history-ingestion/start');
                    },
                    broker: widget.brokerPreferenceRepository,
                    portfolio: widget.paperPortfolioRepository,
                    journal: widget.paperJournalRepository,
                    onNavigate: _go,
                    onDesignLab: () => setState(() => _legacyOverview = true),
                  )
                : _route == 'overview'
                ? Column(children: [
                    if (_legacyOverview) TextButton.icon(
                      onPressed: () => setState(() => _legacyOverview = false),
                      icon: const Icon(Icons.arrow_back), label: const Text('Return to Mind Live')),
                    Expanded(child: MintickMindPage(
                    key: const ValueKey('mind-original-overview'),
                    readinessRepository: widget.readinessRepository,
                    strategyReplayRepository: widget.strategyReplayRepository,
                    openingRangeReplayRepository:
                        widget.openingRangeReplayRepository,
                    orbWalkForwardRepository: widget.orbWalkForwardRepository,
                    walkForwardRepository: widget.walkForwardRepository,
                    prospectiveRepository: widget.prospectiveRepository,
                    prospectiveSignalsRepository: widget.prospectiveSignalsRepository,
                    prospectiveOutcomesRepository: widget.prospectiveOutcomesRepository,
                    prospectiveEvidenceCompletenessRepository:
                        widget.prospectiveEvidenceCompletenessRepository,
                    progressRepository: widget.progressRepository,
                    onOpenProgress: () => _go('coverage'),
                  )),
                  ])
                : _screen()),
            if (!wide && !widget.embeddedInProductShell) _mobileNavigation(),
          ])),
        ]),
      ),
    ));
  }

  Widget _sidebar() => Container(
    width: 235, padding: const EdgeInsets.fromLTRB(12, 18, 12, 12),
    decoration: const BoxDecoration(color: MindPalette.background, border: Border(right: BorderSide(color: MindPalette.border))),
    child: Column(children: [
      const Row(children: [
        Icon(Icons.stacked_line_chart, color: MindPalette.mint, size: 27),
        SizedBox(width: 9),
        Expanded(child:Text('MintTick',maxLines:1,overflow:TextOverflow.ellipsis,style:TextStyle(fontSize:22,fontWeight:FontWeight.w800,color:MindPalette.text))),
      ]),
      const SizedBox(height: 7),
      Text(widget.progressRepository is HttpMindProgressRepository
          ? 'MINTTICK MIND · LIVE WORKSPACE' : 'MINTTICK MIND · MOCK WORKSPACE',
          style: const TextStyle(color: MindPalette.purple, fontSize: 9, letterSpacing: 1.0)),
      const SizedBox(height: 18),
      Expanded(child: SingleChildScrollView(child: Column(children: [
        if (_productNavigation) ...[
          for (final id in _operationalRoutes)
            _menuItem(MintickMindScreens.all.firstWhere((screen)=>screen.id==id)),
          Material(color:Colors.transparent,child:ExpansionTile(
            key:const ValueKey('mind-more-research-routes'),
            initiallyExpanded:!_operationalRoutes.contains(_route),
            title:const Text('Research & references',style:TextStyle(color:MindPalette.muted,fontSize:12)),
            iconColor:MindPalette.muted,collapsedIconColor:MindPalette.muted,
            children:[for(final screen in MintickMindScreens.all.where((s)=>!_operationalRoutes.contains(s.id))) _menuItem(screen)],
          )),
        ] else for (final group in ['PRIMARY','AGENTS','RESEARCH','CAPITAL','SYSTEM']) ...[
          Padding(padding: const EdgeInsets.fromLTRB(11, 14, 11, 6),
            child: Text(group, style: const TextStyle(color: MindPalette.muted, fontSize: 10, letterSpacing: 1.3))),
          for (final screen in MintickMindScreens.all.where((s) => s.group == group))
            _menuItem(screen),
        ],
      ]))),
      const Text('PAPER and research · LIVE requires separate controls', style: TextStyle(color: MindPalette.muted, fontSize: 11)),
    ]),
  );

  Widget _menuItem(MindScreenDescriptor screen) {
    final selected = _route == screen.id;
    return Material(color: selected ? MindPalette.panel : Colors.transparent,
      borderRadius: BorderRadius.circular(12),
      child: InkWell(
        key: ValueKey('mind-route-' + screen.id),
        onTap: () => _go(screen.id),
        child: Padding(padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 11),
          child: Row(children: [
            Icon(screen.icon, size: 19, color: selected ? MindPalette.mint : MindPalette.muted),
            const SizedBox(width: 11),
            Expanded(child: Text(screen.label, maxLines: 1, overflow: TextOverflow.ellipsis,
              style: TextStyle(fontSize: 12, color: selected ? MindPalette.mint : MindPalette.muted,
              fontWeight: selected ? FontWeight.w800 : FontWeight.w600))),
          ]),
        ),
      ),
    );
  }

  static const _liveCanvas = MindPalette.background;

  Widget _topbar(bool wide) => Container(
    padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
    // Flat header: no divider bar; same colour as the page below it.
    decoration: BoxDecoration(color: _liveOverview ? _liveCanvas : MindPalette.background),
    child: Row(children: [
      if (!wide)
        IconButton(tooltip:'All MintTick Mind screens', onPressed:_showRouteSheet,
          icon:const Icon(Icons.menu_rounded,color:MindPalette.text)),
      const Icon(Icons.stacked_line_chart, color: MindPalette.mint, size: 20),
      const SizedBox(width: 7),
      const Text('MintTick', style: TextStyle(color: MindPalette.text, fontSize: 17, fontWeight: FontWeight.w800)),
      if (!wide) ...[
        const SizedBox(width: 8),
        Flexible(child: Text(_label(_route), maxLines: 1,
          overflow: TextOverflow.ellipsis, style: const TextStyle(color: MindPalette.muted, fontSize: 14))),
      ],
      if (wide) ...[
        const SizedBox(width: 16),
        Flexible(child: Text('Mind / ' + _label(_route),
          overflow: TextOverflow.ellipsis, style: const TextStyle(color: MindPalette.muted))),
      ],
      const Spacer(),
      if (MediaQuery.sizeOf(context).width >= 480)
        _showDataReadiness
          ? MindTag(widget.progressRepository == null
              ? 'NOT VERIFIED' : 'SOURCE REGISTRY · READ ONLY')
          : _liveOverview ? const MindTag('RUNTIME EVIDENCE · READ ONLY')
          : _productNavigation && _operationalRoutes.contains(_route)
              ? const MindTag('PAPER / LABELLED RESEARCH')
              : const MindTag('DEMO DATA', color: MindPalette.yellow),
      const SizedBox(width: 4),
      if (MediaQuery.sizeOf(context).width >= 480 &&
          _route != 'news-analyzer') ...[
        IconButton(key: const ValueKey('mind-open-data-readiness'),
          tooltip: 'Data readiness', onPressed: _openDataReadiness,
          icon: const Icon(Icons.storage_outlined, color: MindPalette.muted, size: 20)),
        IconButton(tooltip:'Screen coverage',onPressed:()=>_go('coverage'),
          icon:const Icon(Icons.fact_check_outlined,color:MindPalette.muted,size:20)),
      ],
    ]),
  );

  Widget _mobileNavigation() => Container(
    padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 3),
    decoration: const BoxDecoration(color: MindPalette.background, border: Border(top: BorderSide(color: MindPalette.border))),
    height: 65,
    child: Row(children: [
      for(final (id,label,icon) in [
        ('app-home','Home',Icons.home_outlined),
        ('charts','Markets',Icons.candlestick_chart_outlined),
        ('overview','Mind',Icons.psychology_outlined),
        ('portfolio','Portfolio',Icons.account_balance_wallet_outlined),
        ('settings','Profile',Icons.person_outlined),
      ])
        Expanded(child: InkWell(
          onTap:()=>_go(id),borderRadius:BorderRadius.circular(12),
          child:Container(
            margin:const EdgeInsets.symmetric(horizontal:3),
            decoration:BoxDecoration(
              color:_route==id?MindPalette.panel:Colors.transparent,
              borderRadius:BorderRadius.circular(12)),
            child:Column(mainAxisAlignment:MainAxisAlignment.center,children:[
              Icon(icon,color:_route==id?MindPalette.mint:MindPalette.muted,size:22),
              Text(label,style:TextStyle(fontSize:10,color:_route==id?MindPalette.mint:MindPalette.muted)),
            ]),
          ),
        )),
    ]),
  );

  String _label(String id) {
    if (_productNavigation && MindProductNavigation.labels.containsKey(id)) return MindProductNavigation.labels[id]!;
    for (final screen in MintickMindScreens.all) { if (screen.id == id) return screen.label; }
    return id;
  }

  void _showRouteSheet() {
    if (_productNavigation) { _go('settings'); return; }
    var research=false;
    showModalBottomSheet<void>(
      context:context,isScrollControlled:true,showDragHandle:true,
      backgroundColor:MindPalette.panel,
      builder:(sheetContext)=>StatefulBuilder(builder:(context,setSheetState)=>
        SafeArea(child:FractionallySizedBox(heightFactor:.82,
          child:Column(children:[
            Expanded(child:ListView(
              key:ValueKey(research?'mind-research-sheet-list':'mind-route-sheet-list'),
              children:[
                if(_productNavigation) ...[
                  if(research)
                    for(final screen in MintickMindScreens.all.where((s)=>!_operationalRoutes.contains(s.id)))
                      _routeSheetTile(sheetContext,screen)
                  else
                    for(final id in _operationalRoutes)
                      _routeSheetTile(sheetContext,MintickMindScreens.all.firstWhere((screen)=>screen.id==id)),
                ] else
                  for(final screen in MintickMindScreens.all) _routeSheetTile(sheetContext,screen),
              ],
            )),
            if(_productNavigation) ...[
              const Divider(color:MindPalette.border,height:1),
              ListTile(
                key:const ValueKey('mind-mobile-more-research-routes'),
                leading:Icon(research?Icons.arrow_back:Icons.science_outlined,color:MindPalette.mint),
                title:Text(research?'Back to PAPER screens':'Research & references',
                  style:const TextStyle(color:MindPalette.text)),
                trailing:Icon(research?Icons.chevron_left:Icons.chevron_right,color:MindPalette.muted),
                onTap:()=>setSheetState(()=>research=!research),
              ),
            ],
          ]),
        )),
      ),
    );
  }

  Widget _routeSheetTile(BuildContext sheetContext,MindScreenDescriptor screen) => ListTile(
    key:ValueKey('mind-sheet-route-'+screen.id),
    leading:Icon(screen.icon,color:MindPalette.mint),
    title:Text(screen.label,style:const TextStyle(color:MindPalette.text)),
    onTap:(){ Navigator.pop(sheetContext);_go(screen.id); },
  );

  Widget _surface(String heading, String subtitle, List<Widget> children, {String? backTo}) =>
    Center(child:ConstrainedBox(constraints:const BoxConstraints(maxWidth:1120),
      child:ListView(key:ValueKey('mind-screen-' + _route),
        padding: _productNavigation ? const EdgeInsets.fromLTRB(12,10,12,20) : _route == 'news-analyzer'
            ? const EdgeInsets.fromLTRB(16, 10, 16, 20)
            : const EdgeInsets.fromLTRB(14,16,14,30),
        children:[
          if (designReferenceRoutes.contains(_route)) Padding(
            padding:const EdgeInsets.only(bottom:10),
            child:MindPanel(key:const ValueKey('mind-design-reference'),child:const Text(
              'DESIGN REFERENCE · layout and visual mockups only. Nothing on this page is a working product feature.',
              style:TextStyle(color:MindPalette.purple,fontSize:12)))),
          if (!_productNavigation && noBackendSourceRoutes.contains(_route)) Padding(
            padding:const EdgeInsets.only(bottom:10),
            child:MindPanel(key:const ValueKey('mind-no-backend-source'),child:const Text(
              'No backend data source for this screen yet. Everything shown is a labelled preview, not a signal or a result.',
              style:TextStyle(color:MindPalette.yellow,fontSize:12)))),
          if (backTo != null) Align(alignment:Alignment.centerLeft,
            child:TextButton.icon(onPressed:()=>_go(backTo),
              icon:const Icon(Icons.arrow_back,size:16),
              label:const Text('Back'),
              style:TextButton.styleFrom(foregroundColor:MindPalette.mint))),
          if (!_productNavigation) Text(_route=='news-analyzer'?'MINTTICK MIND · NEWS INTELLIGENCE':'MINTTICK MIND · PERSONAL TRADING INTELLIGENCE',
            style:const TextStyle(color:MindPalette.mint,fontSize:10,letterSpacing:1.0,fontWeight:FontWeight.w700)),
          if (!_productNavigation) const SizedBox(height:5),
          Text(heading,style:TextStyle(color:MindPalette.text,fontSize:_productNavigation?20:_route=='news-analyzer'?24:28,fontWeight:FontWeight.w800,letterSpacing:-.8)),
          if (_route!='news-analyzer' && (!_productNavigation || subtitle.trim().isNotEmpty)) ...[
            const SizedBox(height:3),
            Text(subtitle,style:const TextStyle(color:MindPalette.muted,fontSize:12)),
          ],
          SizedBox(height:_route=='news-analyzer'?7:_productNavigation&&subtitle.trim().isEmpty?8:13),
          if(_productNavigation && _journalRoute && _journalFailed && _journal!=null) const Padding(padding:EdgeInsets.only(bottom:8),child:Text('Last recorded journal snapshot · refresh unavailable',style:TextStyle(color:MindPalette.yellow,fontSize:12))),
          if (!_productNavigation && _route!='news-analyzer' && _showDataReadiness)
            const MindTag('READ-ONLY · DATASET COVERAGE NOT PROVEN')
          else if (!_productNavigation && _route!='news-analyzer')
            _productNavigation && const {'trading-rooms','portfolio','risk','room-detail'}.contains(_route)
              ? const MindTag('PAPER SERVER EVIDENCE')
              : const MindTag('ILLUSTRATIVE / OFFLINE · NO LIVE BROKER'),
          if (!_productNavigation && _route!='news-analyzer') const SizedBox(height:17),
          ...children,
        ],
      ),
    ));

  Widget _screen() => switch(_route) {
    'app-home' => homeScreen(),
    'intelligence-hub' => intelligenceHubScreen(),
    'agent-council' => agentCouncilScreen(),
    'agent-evidence' => agentEvidenceScreen(),
    'regime-weights' => regimeWeightsScreen(),
    'signal-scorecard' => signalScorecardScreen(),
    'confidence-lab' => confidenceLabScreen(),
    'shadow-arena' => shadowArenaScreen(),
    'institutional-flow' => institutionalFlowScreen(),
    'daily-verdict' => dailyVerdictScreen(),
    'news-analyzer' => newsAnalyzerScreen(),
    'culprit-catcher' => culpritCatcherScreen(),
    'trading-rooms' => roomsScreen(),
    'room-detail' => roomDetailScreen(),
    'strategies' => strategiesScreen(),
    'strategy-detail' => strategyDetailScreen(),
    'models' => modelsScreen(),
    'model-detail' => modelDetailScreen(),
    'charts' => chartIntelligenceScreen(),
    'decisions' => decisionsScreen(),
    'decision-detail' => decisionDetailScreen(),
    'decision-lab' => decisionLabScreen(),
    'dependencies' => dependenciesScreen(),
    'research' => researchScreen(),
    'research-engines' => researchEnginesScreen(),
    'experiment-detail' => experimentDetailScreen(),
    'performance' => performanceScreen(),
    'journal' => journalScreen(),
    'multibagger' => multibaggerScreen(),
    'thesis-detail' => thesisScreen(),
    'portfolio' => portfolioScreen(),
    'risk' => riskScreen(),
    'controls' => controlScreen(),
    'regimes' => regimesScreen(),
    'events' => eventsScreen(),
    'assistant' => assistantScreen(),
    'derivatives' => derivativesScreen(),
    'options-chain' => optionChainScreen(),
    'option-builder' => optionBuilderScreen(),
    'coverage' => coverageScreen(),
    'design-gallery' => galleryScreen(),
    'design-preview' => designPreviewScreen(),
    'settings' => settingsScreen(),
    _ => _surface('Not found','This screen is not in the demo catalogue',[
      TextButton(onPressed:()=>_go('coverage'),child:const Text('View screen coverage')),
    ]),
  };

  Widget _section(String title, IconData icon, List<Widget> children, {String? action}) =>
    Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      MindSectionTitle(title:title,icon:icon,onSeeAll:action==null?null:()=>_go(action)),
      ...children,
      const SizedBox(height:14),
    ]);

  Widget _tile(String title,String caption,IconData icon,{String? route, String? trailing, Color color=MindPalette.mint,VoidCallback? tap})=>
    MindPanel(onTap:tap??(route==null?null:()=>_go(route)),
      child:Row(children:[
        Container(width:39,height:39,decoration:BoxDecoration(
          color:color.withValues(alpha:.10),borderRadius:BorderRadius.circular(11)),
          child:Icon(icon,color:color,size:21)),
        const SizedBox(width:10),
        Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
          Text(title,maxLines:1,overflow:TextOverflow.ellipsis,
            style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700,fontSize:14)),
          const SizedBox(height:2),
          Text(caption,maxLines:2,overflow:TextOverflow.ellipsis,
            style:const TextStyle(color:MindPalette.muted,fontSize:11)),
        ])),
        if (trailing != null) Text(trailing,style:TextStyle(color:color,fontWeight:FontWeight.w800,fontSize:12)),
        if (route != null || tap != null) const Icon(Icons.chevron_right,color:MindPalette.muted,size:17),
      ]),
    );

  Widget _chips(List<String> options,String selected,ValueChanged<String> setSelected) =>
    SizedBox(height:42,child:ListView(scrollDirection:Axis.horizontal,children:[
      for(final value in options) Padding(padding:const EdgeInsets.only(right:7),
        child:ChoiceChip(
          label:Text(value),
          selected:selected==value,
          onSelected:(_)=>setSelected(value),
          backgroundColor:MindPalette.card,
          selectedColor:MindPalette.panel,
          side:const BorderSide(color:MindPalette.border),
          labelStyle:TextStyle(fontSize:11,color:selected==value?MindPalette.mint:MindPalette.text),
        )),
    ]));

  Widget _metricGrid(List<(String,String,String)> values) => LayoutBuilder(
    builder:(context,constraints) {
      final cols=constraints.maxWidth>=720?4:2;
      return GridView.count(
        crossAxisCount:cols,
        crossAxisSpacing:9,mainAxisSpacing:9,shrinkWrap:true,
        physics:const NeverScrollableScrollPhysics(),
        childAspectRatio:cols==4?1.08:1.0,
        children:[
          for(var i=0;i<values.length;i++) MindMetric(
            label:values[i].$1,value:values[i].$2,caption:values[i].$3,seed:i+4),
        ],
      );
    },
  );

  Widget _value(String label,String value,{Color color=MindPalette.mint}) =>
    Padding(padding:const EdgeInsets.symmetric(vertical:7),
      child:Row(children:[
        Expanded(child:Text(label,style:const TextStyle(color:MindPalette.muted,fontSize:12))),
        Flexible(child:Text(value,textAlign:TextAlign.right,maxLines:2,
          overflow:TextOverflow.ellipsis,
          style:TextStyle(color:color,fontSize:12,fontWeight:FontWeight.w700))),
      ]),
    );

  Widget _empty(String text) => MindEmptyState(text);
  Widget _split(Widget left, Widget right) => LayoutBuilder(builder:(context, constraints) =>
    constraints.maxWidth < 710
      ? Column(children:[left,const SizedBox(height:11),right])
      : Row(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Expanded(child:left),const SizedBox(width:11),Expanded(child:right),
      ]),
  );

  Widget _mockChart({int seed=7,double height=210,bool candles=false,
    String? style, Color color=MindPalette.mint}) =>
    SizedBox(height:height,width:double.infinity,
      child:CustomPaint(painter:_MindResearchChart(seed:seed,color:color,
        style:style??(candles?'Candlestick':'Line'))));

  Widget _toggle(String title,String description,{bool locked=false}) => MindPanel(
    child:Row(children:[
      Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
        Text(title,style:const TextStyle(color:MindPalette.text,fontWeight:FontWeight.w700)),
        Text(description,style:const TextStyle(color:MindPalette.muted,fontSize:11)),
      ])),
      if(locked) const MindTag('Future module',color:MindPalette.yellow)
      else Switch.adaptive(
        activeTrackColor:MindPalette.green,value:_switches[title]??false,
        onChanged:(value)=>setState(()=>_switches[title]=value)),
    ]),
  );

  void _mockAction(String message)=>_notice(message + ' · mock only, no API request');

  Widget _progress(String label,double value, {Color color=MindPalette.mint})=>
    Padding(padding:const EdgeInsets.symmetric(vertical:6),
      child:Row(children:[
        SizedBox(width:115,child:Text(label,maxLines:1,overflow:TextOverflow.ellipsis,
          style:const TextStyle(color:MindPalette.muted,fontSize:11))),
        Expanded(child:ClipRRect(borderRadius:BorderRadius.circular(5),
          child:LinearProgressIndicator(value:value.clamp(0.0,1.0),minHeight:7,
            backgroundColor:MindPalette.border,color:color))),
        const SizedBox(width:10),
        SizedBox(width:43,child:Text((value*100).round().toString()+'%',
          style:const TextStyle(color:MindPalette.text,fontSize:11))),
      ]),
    );
}

class _MindResearchChart extends CustomPainter {
  const _MindResearchChart({required this.seed,required this.color,required this.style});
  final int seed;
  final Color color;
  final String style;

  @override
  void paint(Canvas canvas, Size size) {
    final grid=Paint()..color=MindPalette.border..strokeWidth=.65;
    for(var i=0;i<=4;i++) {
      final y=size.height*i/4;
      canvas.drawLine(Offset(0,y),Offset(size.width,y),grid);
    }
    for(var i=0;i<=6;i++) {
      final x=size.width*i/6;
      canvas.drawLine(Offset(x,0),Offset(x,size.height),grid);
    }
    final points=<Offset>[];
    var y=size.height*.65;
    for(var i=0;i<65;i++) {
      final x=(size.width-8)*i/64;
      final diff=math.sin(i*1.6+seed)*size.height*.027+
        math.cos(i*.39+seed)*size.height*.026-size.height*.004;
      y=(y+diff).clamp(size.height*.10,size.height*.88).toDouble();
      points.add(Offset(x,y));
    }

    if(style=='Line'||style=='Kagi'){
      final path=Path()..moveTo(points.first.dx,points.first.dy);
      for(var i=1;i<points.length;i++){
        final p=points[i];
        if(style=='Kagi'){
          path.lineTo(p.dx,points[i-1].dy);
          path.lineTo(p.dx,p.dy);
        } else {
          path.lineTo(p.dx,p.dy);
        }
      }
      canvas.drawPath(path,Paint()
        ..color=color
        ..style=PaintingStyle.stroke
        ..strokeWidth=style=='Kagi'?2.8:2.0
        ..strokeCap=StrokeCap.round);
      return;
    }

    final cellWidth=math.max(2.0,size.width/79);
    for(var i=1;i<points.length;i++) {
      final prev=points[i-1],now=points[i];
      final up=now.dy<prev.dy;
      final positive=up?MindPalette.mint:MindPalette.red;
      final paint=Paint()..color=positive..strokeWidth=1.1;
      final high=math.min(now.dy,prev.dy);
      final low=math.max(now.dy,prev.dy);
      final bodyHeight=math.max(2.0,low-high);
      final boxWidth=cellWidth*1.65;
      switch(style) {
        case 'Volume':
          final amplitude=(.12+(.5+.5*math.sin(i*1.8+seed))*.73);
          canvas.drawRect(Rect.fromLTWH(now.dx,size.height*(1-amplitude),
            boxWidth,size.height*amplitude),paint);
          break;
        case 'Point & Figure':
          if(i%3!=0)break;
          if(up){
            canvas.drawLine(Offset(now.dx-3,now.dy-3),Offset(now.dx+4,now.dy+4),paint);
            canvas.drawLine(Offset(now.dx+4,now.dy-3),Offset(now.dx-3,now.dy+4),paint);
          } else {
            canvas.drawCircle(now,4,paint..style=PaintingStyle.stroke);
          }
          break;
        case 'Renko':
          if(i%3!=0)break;
          canvas.drawRect(Rect.fromLTWH(now.dx,now.dy,
            cellWidth*3,math.max(6.0,bodyHeight)),paint..style=PaintingStyle.stroke);
          break;
        case 'OHLC':
          canvas.drawLine(Offset(now.dx,high-4),Offset(now.dx,low+4),paint);
          canvas.drawLine(Offset(now.dx-3,prev.dy),Offset(now.dx,prev.dy),paint);
          canvas.drawLine(Offset(now.dx,now.dy),Offset(now.dx+3,now.dy),paint);
          break;
        case 'Heikin Ashi':
          final smoothed=now.dy*.5+prev.dy*.5;
          canvas.drawLine(Offset(now.dx,high-4),Offset(now.dx,low+4),paint);
          canvas.drawRect(Rect.fromLTWH(now.dx-cellWidth*.5,
            math.min(smoothed,prev.dy),cellWidth,math.max(3.0,(smoothed-prev.dy).abs())),
            paint..style=PaintingStyle.fill);
          break;
        case 'Range':
          if(i%2!=0)break;
          canvas.drawRect(Rect.fromLTWH(now.dx,high,cellWidth*2,
            math.max(7.0,bodyHeight)),paint..style=PaintingStyle.stroke);
          break;
        default:
          canvas.drawLine(Offset(now.dx,high-4),Offset(now.dx,low+4),paint);
          canvas.drawRect(Rect.fromLTWH(now.dx-cellWidth*.45,high,
            boxWidth,bodyHeight),paint..style=PaintingStyle.fill);
      }
    }
  }

  @override
  bool shouldRepaint(covariant _MindResearchChart old)=>
      old.seed!=seed||old.style!=style||old.color!=color;
}

/// Real stored-candle painter. Every mark is a stored OHLC value; nothing is interpolated.
class _StoredCandlePainter extends CustomPainter {
  _StoredCandlePainter(this.bars);
  final List<CustomerCandle> bars;

  @override
  void paint(Canvas canvas, Size size) {
    if (bars.isEmpty) return;
    final grid = Paint()..color = MindPalette.border..strokeWidth = .65;
    for (var i = 0; i <= 4; i++) {
      final y = size.height * i / 4;
      canvas.drawLine(Offset(0, y), Offset(size.width, y), grid);
    }
    final hi = bars.map((b) => b.high.toDouble()).reduce(math.max);
    final lo = bars.map((b) => b.low.toDouble()).reduce(math.min);
    final span = (hi - lo).abs() < 1e-9 ? 1.0 : hi - lo;
    double y(num v) => size.height - (v.toDouble() - lo) / span * size.height;
    final step = size.width / bars.length;
    final body = math.max(1.0, step * .6);
    for (var i = 0; i < bars.length; i++) {
      final b = bars[i];
      final x = step * i + step / 2;
      final up = b.close >= b.open;
      final paint = Paint()..color = up ? MindPalette.mint : MindPalette.red..strokeWidth = 1;
      canvas.drawLine(Offset(x, y(b.high)), Offset(x, y(b.low)), paint);
      final top = y(math.max(b.open.toDouble(), b.close.toDouble()));
      final bottom = y(math.min(b.open.toDouble(), b.close.toDouble()));
      canvas.drawRect(Rect.fromLTRB(x - body / 2, top, x + body / 2, math.max(bottom, top + 1)), paint);
    }
  }

  @override
  bool shouldRepaint(covariant _StoredCandlePainter old) => !identical(old.bars, bars);
}
