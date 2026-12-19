import 'dart:async';
import 'dart:ui' show ImageFilter;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'auth/customer_identity.dart';

import 'brand/minttick_brand.dart';
import 'data/authenticated_api_client.dart';
import 'data/backtest_repository.dart';
import 'data/health_repository.dart';
import 'data/home_quote_repository.dart';
import 'data/instrument_repository.dart';
import 'data/market_data_repository.dart';
import 'data/model_control_center_repository.dart';
import 'data/model_emergency_control_repository.dart';
import 'data/operator_session.dart';
import 'data/operations_evidence_repository.dart';
import 'data/paper_trading_repository.dart';
import 'data/research_repository.dart';
import 'data/research_experiment_job_repository.dart';
import 'data/risk_approval_repository.dart';
import 'data/scenario_evidence_repository.dart';
import 'features/trading_control/data/trading_control_repository.dart';
import 'features/trading_rooms/domain/trading_room_draft.dart';
import 'features/mintick_mind/presentation/mind_workspace_page.dart';
import 'features/market_data_ingestion/data/market_ingestion_repository.dart';
import 'features/market_data_ingestion/presentation/market_ingestion_dashboard_page.dart';
import 'features/mintick_mind/data/mind_readiness_repository.dart';
import 'features/mintick_mind/data/mind_broker_preference_repository.dart';
import 'features/mintick_mind/data/mind_fno_research_repository.dart';
import 'features/mintick_mind/data/mind_fno_live_proposal_repository.dart';
import 'features/mintick_mind/data/mind_fno_auto_paper_repository.dart';
import 'features/mintick_mind/data/mind_evidence_repository.dart';
import 'features/mintick_mind/data/mind_decision_history_repository.dart';
import 'features/mintick_mind/data/mind_verified_news_repository.dart';
import 'features/mintick_mind/data/mind_news_decision_repository.dart';
import 'features/mintick_mind/data/mind_news_article_repository.dart';
import 'features/mintick_mind/data/mind_decision_outcomes_repository.dart';
import 'features/mintick_mind/data/mind_strategy_replay_repository.dart';
import 'features/mintick_mind/data/mind_opening_range_replay_repository.dart';
import 'features/mintick_mind/data/mind_orb_walkforward_repository.dart';
import 'features/mintick_mind/data/mind_ma_walkforward_repository.dart';
import 'features/mintick_mind/data/mind_prospective_cohort_repository.dart';
import 'features/mintick_mind/data/mind_prospective_signals_repository.dart';
import 'features/mintick_mind/data/mind_prospective_outcomes_repository.dart';
import 'features/mintick_mind/data/mind_prospective_evidence_completeness_repository.dart';
import 'features/mintick_mind/data/mind_progress_repository.dart';
import 'features/trading_delivery/trading_delivery_progress_page.dart';
import 'features/mintick_mind/data/mind_paper_cycle_repository.dart';
import 'features/mintick_mind/data/mind_paper_portfolio_repository.dart';
import 'features/mintick_mind/data/mind_paper_journal_repository.dart';
import 'features/mintick_mind/data/mind_assistant_repository.dart';
import 'features/mintick_mind/data/mind_research_engine_repository.dart';
import 'features/trading_rooms/domain/trading_workspace_mode.dart';
import 'features/trading_rooms/data/customer_execution_repository.dart';
import 'features/trading_rooms/presentation/minttick_customer_portfolio.dart';
import 'features/trading_rooms/data/customer_room_repository.dart';
import 'features/trading_rooms/data/customer_paper_fno_repository.dart';
import 'features/trading_rooms/data/customer_upstox_fno_live_repository.dart';
import 'features/trading_rooms/data/customer_fno_discovery_repository.dart';
import 'features/trading_rooms/data/customer_paper_trading_repository.dart';
import 'features/trading_rooms/data/customer_trade_intent_repository.dart';
import 'features/trading_rooms/data/customer_angel_one_repository.dart';
import 'features/trading_rooms/data/customer_broker_auto_restore.dart';
import 'features/trading_rooms/data/customer_portfolio_repository.dart';
import 'features/trading_rooms/data/customer_market_repository.dart';
import 'features/trading_rooms/data/customer_upstox_repository.dart';
import 'features/trading_rooms/data/customer_flattrade_repository.dart';
import 'features/trading_rooms/presentation/minttick_flattrade_page.dart';
import 'features/trading_rooms/presentation/minttick_upstox_page.dart';
import 'features/trading_rooms/presentation/minttick_broker_hub_page.dart';
import 'features/trading_rooms/presentation/minttick_customer_broker_page.dart';
import 'features/trading_rooms/data/customer_home_summary_repository.dart';
import 'features/trading_rooms/data/customer_home_live_portfolio.dart';
import 'features/trading_rooms/data/customer_home_activity_repository.dart';
import 'features/trading_rooms/presentation/minttick_home_activity_page.dart';
import 'features/trading_rooms/presentation/minttick_home_command_centre.dart';
import 'features/trading_rooms/presentation/minttick_customer_market_page.dart';
import 'features/market_intelligence/data/market_news_repository.dart';
import 'features/market_intelligence/data/news_admin_health_repository.dart';
import 'features/market_intelligence/data/historical_news_coverage_repository.dart';
import 'features/market_intelligence/presentation/news_admin_health_page.dart';
import 'features/market_intelligence/data/market_event_repository.dart';
import 'features/market_intelligence/data/market_event_detail_repository.dart';
import 'features/trading_rooms/presentation/minttick_customer_states.dart';
import 'features/trading_rooms/presentation/minttick_rooms_pages.dart';
import 'presentation/backtests_page.dart';
import 'presentation/instruments_page.dart';
import 'presentation/market_data_page.dart';
import 'presentation/model_control_center_page.dart';
import 'presentation/model_emergency_controls_page.dart';
import 'presentation/operations_evidence_page.dart';
import 'presentation/operations_health_page.dart';
import 'presentation/overview_page.dart';
import 'presentation/paper_orders_page.dart';
import 'presentation/paper_portfolio_page.dart';
import 'presentation/research_page.dart';
import 'presentation/research_experiment_jobs_page.dart';
import 'presentation/risk_approvals_page.dart';
import 'presentation/scenario_lookup_page.dart';
import 'presentation/settings_page.dart';
import 'features/upstox_analytics/presentation/upstox_analytics_progress_page.dart';
import 'features/upstox_analytics/data/upstox_analytics_progress_repository.dart';
import 'presentation/historical_data_monitor_page.dart';
import 'presentation/intraday_coverage_page.dart';
import 'data/intraday_coverage_repository.dart';
import 'data/history_monitor_repository.dart';
import 'data/fno_history_progress_repository.dart';
import 'presentation/create_account_page.dart';
import 'presentation/cognito_test_page.dart';
import 'presentation/customer_account_page.dart';
import 'presentation/password_recovery_page.dart';
import 'presentation/welcome_page.dart';
import 'theme/app_theme.dart';
import 'features/notifications/notification_center.dart';
import 'features/notifications/notification_repository.dart';
import 'features/notifications/push_registration.dart';

class TradingApp extends StatefulWidget {
  const TradingApp({
    required this.repositoryFactory,
    required this.session,
    this.initialRoute = '/',
    super.key,
  });

  final HealthRepository Function() repositoryFactory;
  final OperatorSession session;
  final String initialRoute;

  @override
  State<TradingApp> createState() => _TradingAppState();
}

class _TradingAppState extends State<TradingApp> {
  final GlobalKey<NavigatorState> _navigatorKey = GlobalKey<NavigatorState>();
  late final NavigatorObserver _routeObserver = _MintTickRouteObserver((name) {
    if (!mounted || _selectedRoute == name) return;
    setState(() => _selectedRoute = name);
  });
  late final TradingRoomDraftStore _roomDrafts;
  late final MintNotificationRepository _notificationRepository;
  late final MintPushRegistration _push;
  final GlobalKey<ScaffoldMessengerState> _notificationMessenger=GlobalKey<ScaffoldMessengerState>();
  late final TradingWorkspaceMode _workspaceMode;
  String? _brokerRestoreCustomerId;
  ThemeMode _themeMode = ThemeMode.dark;
  String _selectedRoute = '/';
  bool _exitDialogOpen = false;
  bool _moreSheetOpen = false;

  AuthenticatedApiClient get _api => AuthenticatedApiClient(session: widget.session);
  HttpOperationsEvidenceRepository get _operationsEvidence => HttpOperationsEvidenceRepository(_api);

  @override
  void initState() {
    super.initState();
    _roomDrafts = TradingRoomDraftStore(repository: HttpCustomerRoomRepository(_api));
    _workspaceMode = TradingWorkspaceMode();
    _selectedRoute = widget.initialRoute;
    _notificationRepository=MintNotificationRepository(_api);
    _push=MintPushRegistration(_notificationRepository,
      active:()=>mounted&&widget.session.isCustomerAuthenticated,
      onOpen:_openNotification,
      onForeground:(id){
        if(!mounted||!widget.session.isCustomerAuthenticated)return;
        _notificationMessenger.currentState?.showSnackBar(SnackBar(
          content:const Text('New MintTick notification'),
          action:SnackBarAction(label:'View',onPressed:()=>_openNotification(id))));
      });
    WidgetsBinding.instance.addPostFrameCallback((_){if(mounted&&widget.session.isCustomerAuthenticated)unawaited(_push.restore());});
  }

  @override
  void dispose() {
    _push.dispose();
    _notificationRepository.api.client.close();
    _roomDrafts.dispose();
    _workspaceMode.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      navigatorKey: _navigatorKey,
      scaffoldMessengerKey: _notificationMessenger,
      navigatorObservers: [_routeObserver],
      title: MintTickBrand.appName,
      debugShowCheckedModeBanner: false,
      themeMode: _themeMode,
      theme: buildTheme(Brightness.light),
      darkTheme: buildTheme(Brightness.dark),
      initialRoute: widget.initialRoute,
      builder: (context, child) => LayoutBuilder(
        builder: (context, constraints) {
          // Sign-in is a focused account experience. Never overlay the product
          // bottom bar or desktop trading rail on authentication pages.
          if (_selectedRoute == '/auth-test' || _selectedRoute == '/sign-in' || _selectedRoute == '/sign-up' || _selectedRoute == '/welcome' || _selectedRoute == '/welcome-replay' || _selectedRoute == '/forgot-password' || _selectedRoute == '/account' || _selectedRoute.startsWith('/rooms/')) {
            return child ?? const SizedBox.shrink();
          }
          if (constraints.maxWidth >= 900) {
            return Row(
              children: [
                _DesktopProductRail(selectedRoute: _selectedRoute, onNavigate: _navigate, isCustomer: widget.session.isCustomerAuthenticated),
                Expanded(child: child ?? const SizedBox.shrink()),
              ],
            );
          }
          return Stack(
            children: [
              // SafeArea adds the phone's gesture/home-indicator inset to the
              // bar. Reserve it here as well so scroll content cannot sit
              // underneath the bottom navigation.
              Positioned.fill(
                bottom: 64 + MediaQuery.paddingOf(context).bottom,
                child: child ?? const SizedBox.shrink(),
              ),
              Positioned(
                left: 0,
                right: 0,
                bottom: 0,
                child: _MobileProductNavigation(
                  selectedRoute: _selectedRoute,
                  onNavigate: _navigate,
                  onMore: _openMoreNavigation,
                  isCustomer: widget.session.isCustomerAuthenticated,
                ),
              ),
              // The product navigation sits outside the Navigator overlay.
              // Blur and block it separately while More is open, so every
              // visible element behind the sheet is treated consistently.
              if (_moreSheetOpen)
                Positioned(
                  left: 0,
                  right: 0,
                  bottom: 0,
                  child: ClipRect(
                    child: BackdropFilter(
                      key: const ValueKey('more-navigation-blur'),
                      filter: ImageFilter.blur(sigmaX: 7, sigmaY: 7),
                      child: GestureDetector(
                        behavior: HitTestBehavior.opaque,
                        onTap: () => _navigatorKey.currentState?.maybePop(),
                        child: ColoredBox(
                          color: Colors.black54,
                          child: SizedBox(
                            height: 64 + MediaQuery.paddingOf(context).bottom,
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
            ],
          );
        },
      ),
      routes: {
        '/': (_) => _guardedOverviewPage(),
        '/trading-progress': (_) => widget.session.isCustomerAuthenticated
            ? TradingDeliveryProgressPage(repository: HttpTradingDeliveryProgressRepository(_api))
            : _overviewPage(),
        '/mind': (_) => widget.session.isCustomerAuthenticated
            ? MintickMindWorkspacePage(
                embeddedInProductShell: true,
                onOpenPaperRoom: _openMindPaperRoom,
                brokerPreferenceRepository: HttpMindBrokerPreferenceRepository(_api),
                readinessRepository: HttpMindReadinessRepository(_api),
                fnoResearchRepository: HttpMindFnoResearchRepository(_api),
                fnoLiveProposalRepository: HttpMindFnoLiveProposalRepository(_api),
                fnoAutoPaperRepository: HttpMindFnoAutoPaperRepository(_api),
                evidenceRepository: HttpMindEvidenceRepository(_api),
                strategyReplayRepository: HttpMindStrategyReplayRepository(_api),
                openingRangeReplayRepository:
                    HttpMindOpeningRangeReplayRepository(_api),
                orbWalkForwardRepository:
                    HttpMindOrbWalkForwardRepository(_api),
                decisionHistoryRepository: HttpMindDecisionHistoryRepository(_api),
                verifiedNewsRepository: HttpMindVerifiedNewsRepository(_api),
                newsDecisionRepository: HttpMindNewsDecisionRepository(_api),
                newsArticleRepository: HttpMindNewsArticleRepository(_api),
                decisionOutcomesRepository: HttpMindDecisionOutcomesRepository(_api),
                walkForwardRepository: HttpMindMaWalkForwardRepository(_api),
                prospectiveRepository: HttpMindProspectiveCohortRepository(_api),
                prospectiveSignalsRepository: HttpMindProspectiveSignalsRepository(_api),
                prospectiveOutcomesRepository:
                    HttpMindProspectiveOutcomesRepository(_api),
                prospectiveEvidenceCompletenessRepository:
                    HttpMindProspectiveEvidenceCompletenessRepository(_api),
                progressRepository: HttpMindProgressRepository(_api),
                paperCycleRepository: HttpMindPaperCycleRepository(_api),
                paperPortfolioRepository: HttpMindPaperPortfolioRepository(_api),
                paperJournalRepository: HttpMindPaperJournalRepository(_api),
                candleRepository: HttpCustomerMarketRepository(_api),
                homeSummaryRepository: HttpCustomerHomeSummaryRepository(_api),
                assistantRepository: HttpMindAssistantRepository(_api),
                researchEngineRepository: HttpMindResearchEngineRepository(_api),
                marketNewsRepository: HttpMarketNewsRepository(_api),
              )
            : _overviewPage(),
        '/rooms': (_) => widget.session.isCustomerAuthenticated
            ? MintTickTradingRoomsPage(
                store: _roomDrafts,
                mode: _workspaceMode,
                metricsRepository: HttpCustomerRoomRepository(_api),
                onCreate: _openCreateRoom,
                onOpen: _openRoom,
              )
            : _overviewPage(),
        '/brokers': (_) => widget.session.isCustomerAuthenticated
            ? MintTickBrokerHubPage(
                angelOne: HttpCustomerAngelOneRepository(_api),
                upstox: HttpCustomerUpstoxRepository(_api),
                onAngelOne: () => _navigate('/broker/angel-one'),
                onUpstox: () => _navigate('/broker/upstox'),
                flattrade: HttpCustomerFlattradeRepository(_api),
                onFlattrade: () => _navigate('/broker/flattrade'),
              )
            : _overviewPage(),
        '/broker/flattrade': (_) => widget.session.isCustomerAuthenticated
            ? MintTickFlattradePage(repository: HttpCustomerFlattradeRepository(_api))
            : _overviewPage(),
        '/broker/upstox': (_) => widget.session.isCustomerAuthenticated
            ? MintTickUpstoxPage(
                repository: HttpCustomerUpstoxRepository(_api),
              )
            : _overviewPage(),
        '/broker/angel-one': (_) => widget.session.isCustomerAuthenticated
            ? MintTickCustomerBrokerPage(
                repository: HttpCustomerAngelOneRepository(_api),
                onBack: _backToPreviousScreen,
              )
            : _overviewPage(),
        '/activity': (_) => widget.session.isCustomerAuthenticated
            ? MintTickHomeActivityPage(
                repository: HttpCustomerHomeActivityRepository(_api),
                mode: _workspaceMode,
                onRoom: _openRoomById,
                onRooms: () => _navigate('/rooms'),
              )
            : _overviewPage(),
        '/account': (_) => CustomerAccountPage(
          loadAccount: () async {
            final data = await _api.getJson('/api/auth/cognito/me');
            if (data is! Map<String, dynamic>) {
              throw const FormatException('Invalid account profile');
            }
            return data;
          },
          onSignOut: _signOut,
        ),
        '/auth-test': (_) => const MintTickCognitoTestPage(),
        '/sign-in': (_) => MintTickWelcomePage(onAuthenticated: _onCustomerAuthenticated),
        '/sign-up': (_) => const CreateAccountPage(),
        '/forgot-password': (_) => const PasswordRecoveryPage(),
        '/welcome': (_) => MintTickWelcomePage(onAuthenticated: _onCustomerAuthenticated),
        '/welcome-replay': (_) => const MintTickWelcomePage(replayFromSettings: true),
        '/instruments': (_) => InstrumentsPage(repository: HttpInstrumentRepository(_api)),
        '/market': (_) => widget.session.isCustomerAuthenticated
            ? MintTickCustomerMarketPage(
                repository: HttpCustomerMarketRepository(_api),
                marketNewsRepository: HttpMarketNewsRepository(_api),
                mindNewsArticleRepository: HttpMindNewsArticleRepository(_api),
                mindNewsDecisionRepository: HttpMindNewsDecisionRepository(_api),
                marketEventRepository: HttpMarketEventRepository(_api),
                marketEventDetailRepository: HttpMarketEventDetailRepository(_api),
                onConnectBroker: () => _navigate('/broker/angel-one'),
                rooms: _roomDrafts,
                fnoDiscovery: CustomerFnoDiscoveryRepository(_api),
                onOpenFnoRoom: _openRoom,
                onCreateFnoRoom: _openCreateRoom,
              )
            : MarketDataPage(repository: HttpMarketDataRepository(_api), isAuthenticated: widget.session.isAuthenticated),
        '/market-data': (_) => widget.session.isCustomerAuthenticated
            ? MintTickCustomerMarketPage(
                repository: HttpCustomerMarketRepository(_api),
                marketNewsRepository: HttpMarketNewsRepository(_api),
                mindNewsArticleRepository: HttpMindNewsArticleRepository(_api),
                mindNewsDecisionRepository: HttpMindNewsDecisionRepository(_api),
                marketEventRepository: HttpMarketEventRepository(_api),
                marketEventDetailRepository: HttpMarketEventDetailRepository(_api),
                rooms: _roomDrafts,
                fnoDiscovery: CustomerFnoDiscoveryRepository(_api),
                onOpenFnoRoom: _openRoom,
                onCreateFnoRoom: _openCreateRoom,
              )
            : MarketDataPage(repository: HttpMarketDataRepository(_api), isAuthenticated: widget.session.isAuthenticated),
        '/backtests': (_) => BacktestsPage(repository: HttpBacktestRepository(_api)),
        '/signals': (_) => ResearchPage(repository: HttpResearchRepository(_api), isAuthenticated: widget.session.isAuthenticated),
        '/research': (_) => ResearchPage(repository: HttpResearchRepository(_api), isAuthenticated: widget.session.isAuthenticated),
        '/scenarios': (_) => ScenarioLookupPage(repository: HttpScenarioEvidenceRepository(_api)),
        '/portfolio': (_) => widget.session.isCustomerAuthenticated
            ? MintTickCustomerPortfolioPage(
                mode: _workspaceMode,
                rooms: _roomDrafts,
                paperRepository: HttpCustomerRoomRepository(_api),
                brokerRepository: HttpCustomerAngelOneRepository(_api),
                upstoxRepository: HttpCustomerUpstoxRepository(_api),
                flattradeRepository: HttpCustomerFlattradeRepository(_api),
                portfolioRepository: HttpCustomerPortfolioRepository(_api),
                paperTradingRepository: HttpCustomerPaperTradingRepository(_api),
                marketRepository: HttpCustomerMarketRepository(_api),
                fnoRepository: CustomerPaperFnoRepository(_api),
                executionRepository: HttpCustomerExecutionRepository(_api),
                liveFnoRepository: CustomerUpstoxFnoLiveRepository(_api),
                onRooms: () => _navigate('/rooms'),
                onBroker: () => _navigate('/brokers'),
              )
            : PaperPortfolioPage(repository: HttpPaperTradingRepository(_api), isAuthenticated: widget.session.isAuthenticated),
        '/orders': (_) => PaperOrdersPage(
              repository: HttpPaperTradingRepository(_api),
              trailingProtectionPreviewEnabled: true,
            ),
        '/paper-orders': (_) => PaperOrdersPage(
              repository: HttpPaperTradingRepository(_api),
              trailingProtectionPreviewEnabled: true,
            ),
        '/risk': (_) => RiskApprovalsPage(repository: HttpRiskApprovalRepository(_api)),
        '/approvals': (_) => RiskApprovalsPage(repository: HttpRiskApprovalRepository(_api)),
        '/news': (_) => OperationsEvidencePage(
          repository: _operationsEvidence,
          section: OperationsEvidenceSection.news,
          onOpenNewsHealth: () => _navigate('/admin/news-health'),
        ),
        '/admin/news-health': (_) => widget.session.isCustomerAuthenticated
          ? _overviewPage()
          : NewsAdminHealthPage(
              repository: HttpNewsAdminHealthRepository(_api),
              coverageRepository: HttpHistoricalNewsCoverageRepository(_api),
            ),
        '/admin/market-ingestion': (_) => widget.session.isCustomerAuthenticated
            ? _overviewPage()
            : MarketIngestionDashboardPage(repository: HttpMarketIngestionRepository(_api)),
        '/notifications': (_) => widget.session.isCustomerAuthenticated ? MintNotificationCenter(repository:_notificationRepository,push:_push,openItem:_openNotification) : OperationsEvidencePage(repository: _operationsEvidence, section: OperationsEvidenceSection.notifications),
        '/audit': (_) => OperationsEvidencePage(repository: _operationsEvidence, section: OperationsEvidenceSection.audit),
        '/history-monitor': (_) => widget.session.isCustomerAuthenticated
            ? HistoricalDataMonitorPage(
                repository: HttpHistoryMonitorRepository(_api),
                fnoRepository: HttpFnoHistoryProgressRepository(_api),
              )
            : _overviewPage(),
        '/upstox-analytics-progress': (_) => widget.session.isCustomerAuthenticated
            ? UpstoxAnalyticsProgressPage(
                repository: HttpUpstoxAnalyticsProgressRepository(_api),
              )
            : _overviewPage(),
        '/intraday-coverage': (_) => widget.session.isCustomerAuthenticated
            ? IntradayCoveragePage(
                repository: HttpIntradayCoverageRepository(_api),
              )
            : _overviewPage(),
        '/settings': (_) => SettingsPage(
              themeMode: _themeMode,
              onThemeModeChanged: _setThemeMode,
              onSignOut: _signOut,
              onHistoryMonitor: widget.session.isCustomerAuthenticated
                  ? () => _navigate('/history-monitor') : null,
              onIntradayCoverage: widget.session.isCustomerAuthenticated
                  ? () => _navigate('/intraday-coverage') : null,
              onMarketIngestion: widget.session.isCustomerAuthenticated
                  ? null : () => _navigate('/admin/market-ingestion'),
              onUpstoxAnalyticsProgress: widget.session.isCustomerAuthenticated
                  ? () => _navigate('/upstox-analytics-progress') : null,
              tradingControlRepository: widget.session.isCustomerAuthenticated ? null : HttpTradingControlRepository(_api),
            ),
        '/operations': (_) => _healthPage(),
        '/operations/health': (_) => _healthPage(),
        '/admin/experiments': (_) => ResearchExperimentJobsPage(
              repository: HttpResearchExperimentJobRepository(_api),
            ),
        '/admin/model-emergency': (_) => ModelEmergencyControlsPage(
              repository: HttpModelEmergencyControlRepository(_api),
            ),
        '/admin/models': (_) => ModelControlCenterPage(
              repository: HttpModelControlCenterRepository(_api),
            ),
      },
      onUnknownRoute: (_) => MaterialPageRoute<void>(builder: (_) => _overviewPage()),
    );
  }

  Future<void> _signOut() async {
    if(widget.session.isCustomerAuthenticated){try{await _push.disable();}catch(_){}}
    // A new Cognito sign-in can attempt owner-only broker restoration again.
    _brokerRestoreCustomerId = null;
    // Best-effort server-side disconnect while the customer JWT is still
    // available. A network failure must never block local sign-out; the
    // server also expires all broker sessions automatically.
    if (widget.session.isCustomerAuthenticated) {
      try {
        await _api.postJson(
          '/api/customer/brokers/angel-one/disconnect',
          query: {'signOut': 'true'},
          timeout: const Duration(seconds: 3),
        );
      } catch (_) {
        // Bounded session expiry still applies when offline.
      }
    }
    // An owner session stays bound to the same verified Cognito customer and
    // can be resumed on their next login until Upstox's daily token expiry.
    // Other customers continue to revoke their broker session at sign-out.
    bool verifiedOwner = false;
    if (widget.session.isCustomerAuthenticated) {
      try {
        verifiedOwner = await HttpCustomerAngelOneRepository(_api)
            .configuredLoginAvailable()
            .timeout(const Duration(seconds: 2));
      } catch (_) {
        // Fail closed; sign-out must never assume the user is the owner.
      }
    }
    if (widget.session.isCustomerAuthenticated && !verifiedOwner) {
      try {
        await _api.postJson(
          '/api/customer/brokers/upstox/disconnect',
          query: {'signOut': 'true'},
          timeout: const Duration(seconds: 3),
        );
      } catch (_) {
        // Server session still expires at Upstox's daily cutoff.
      }
    }
    _roomDrafts.clear();
    _workspaceMode.reset();
    widget.session.clear();
    try {
      await SharedPreferencesAsync().setBool('minttick.auth.remember_me.v1', false);
    } catch (_) {
      // Never depend on a stored preference to revoke local access.
    }
    try {
      await MintTickIdentity.current.signOut();
    } catch (_) {
      // User must still return to login. Access JWTs expire on the server.
    }
    if (!mounted) return;
    _resetNavigation('/welcome');
  }

  void _onCustomerAuthenticated() {
    widget.session.markCustomerAuthenticated();
    _resetNavigation('/');
    WidgetsBinding.instance.addPostFrameCallback((_){if(mounted)unawaited(_push.restore());});
  }

  void _openNotification(String id){
    if(!mounted||!widget.session.isCustomerAuthenticated)return;
    final nav=_navigatorKey.currentState;
    if(nav==null)return;
    nav.push(MaterialPageRoute<void>(settings:const RouteSettings(name:'/notifications/detail'),
      builder:(_)=>MintNotificationDetail(id:id,repository:_notificationRepository,
        openMind:()=>_navigate('/mind'),
        openRoom:(room)=>unawaited(_openNotificationRoom(room)))));
  }

  Future<void> _openNotificationRoom(String id) async {
    try{
      final rooms=await HttpCustomerRoomRepository(_api).list();
      if(!mounted||!widget.session.isCustomerAuthenticated)return;
      for(final room in rooms){if(room.id==id){_openRoom(room);return;}}
    }catch(_){}
    if(mounted)_notificationMessenger.currentState?.showSnackBar(const SnackBar(content:Text('Trading room not available.')));
  }

  /// Only authentication boundaries clear history. Normal navigation must
  /// preserve Android's back stack for system gestures and predictive back.
  void _resetNavigation(String route) {
    if (!mounted) return;
    setState(() => _selectedRoute = route);
    _navigatorKey.currentState?.pushNamedAndRemoveUntil(
      route, (candidate) => false,
    );
  }

  void _backToPreviousScreen() {
    final navigator = _navigatorKey.currentState;
    if (navigator != null && navigator.canPop()) {
      navigator.pop();
    } else {
      _navigate('/brokers');
    }
  }

  /// Primary navigation and feature links share one coherent route history.
  /// Re-selecting the same tab returns to its root rather than stacking copies.
  Future<void> _navigate(String route) async {
    if (!mounted) return;
    final navigator = _navigatorKey.currentState;
    if (navigator == null) return;

    if (route == _selectedRoute) {
      navigator.popUntil((candidate) =>
          candidate.settings.name == route || candidate.isFirst);
      return;
    }
    if (route == '/' && widget.session.isCustomerAuthenticated) {
      // Home is the anchored destination of a signed-in workspace.
      // Returning there must not create duplicate Home routes.
      bool foundHome = false;
      navigator.popUntil((candidate) {
        if (candidate.settings.name == '/') {
          foundHome = true;
          return true;
        }
        return candidate.isFirst;
      });
      if (foundHome) {
        setState(() => _selectedRoute = '/');
        return;
      }
    }
    setState(() => _selectedRoute = route);
    // Completes when the broker page is popped, so the room can refresh on return.
    await navigator.pushNamed(route);
  }

  /// A root-level gesture should never silently terminate a trading session.
  /// Nested routes and dialogs pop normally; only Home needs this safeguard.
  Widget _guardedOverviewPage() => PopScope<void>(
    key: const ValueKey('minttick-home-exit-guard'),
    canPop: false,
    onPopInvokedWithResult: (didPop, _) {
      if (!didPop) _confirmAppExit();
    },
    child: _overviewPage(),
  );

  Future<void> _confirmAppExit() async {
    if (_exitDialogOpen || !mounted) return;
    final context = _navigatorKey.currentContext;
    if (context == null || !context.mounted) return;
    _exitDialogOpen = true;
    try {
      final confirmed = await showDialog<bool>(
        context: context,
        builder: (dialogContext) => AlertDialog(
          title: const Text('Exit MintTick?'),
          content: const Text(
            'Leave the app? Your trading account remains protected. '
            'No live orders will be placed by closing MintTick.',
          ),
          actions: [
            TextButton(
              key: const ValueKey('navigation-stay'),
              onPressed: () => Navigator.of(dialogContext).pop(false),
              child: const Text('Stay'),
            ),
            FilledButton(
              key: const ValueKey('navigation-exit'),
              onPressed: () => Navigator.of(dialogContext).pop(true),
              child: const Text('Exit app'),
            ),
          ],
        ),
      );
      if (confirmed == true && mounted && !kIsWeb) {
        await SystemNavigator.pop();
      }
    } finally {
      _exitDialogOpen = false;
    }
  }

  Future<void> _openMoreNavigation() async {
    final navContext = _navigatorKey.currentContext;
    if (navContext == null || _moreSheetOpen) return;
    final previousRoute = _selectedRoute;
    setState(() {
      _selectedRoute = '/more';
      _moreSheetOpen = true;
    });
    // showModalBottomSheet only dims the page. A dedicated route supplies a
    // blurred modal barrier without filtering the More menu itself.
    final route = await Navigator.of(navContext).push<String>(
      _BlurredMoreBottomSheetRoute<String>(
        showDragHandle: true,
        isScrollControlled: true,
        useSafeArea: true,
        modalBarrierColor:
            Theme.of(navContext).bottomSheetTheme.modalBarrierColor ??
            Colors.black54,
        backgroundColor: Theme.of(navContext).colorScheme.surfaceContainer,
        builder: (context) =>
            _MoreProductSheet(isCustomer: widget.session.isCustomerAuthenticated),
      ),
    );
    if (!mounted) return;
    setState(() {
      _moreSheetOpen = false;
      if (route == null) _selectedRoute = previousRoute;
    });
    if (route != null) _navigate(route);
  }

  void _setThemeMode(ThemeMode value) {
    if (_themeMode == value) return;
    setState(() => _themeMode = value);
  }

  Future<Map<String, dynamic>> _loadCustomerProfile() async {
    final result = await _api.getJson('/api/auth/cognito/me');
    if (result is! Map<String, dynamic>) {
      throw const FormatException('Invalid customer profile');
    }
    // Run only after a real authenticated backend identity has been verified,
    // once per customer login. Never block Home on a third-party broker.
    final userId = result['userId'];
    if (widget.session.isCustomerAuthenticated &&
        result['role'] == 'CUSTOMER' && userId is String &&
        userId.isNotEmpty && result['email'] is String &&
        (result['email'] as String).isNotEmpty &&
        _brokerRestoreCustomerId != userId) {
      _brokerRestoreCustomerId = userId;
      unawaited(_restoreBrokerSessions());
    }
    return result;
  }

  Future<void> _restoreBrokerSessions() async {
    try {
      await CustomerBrokerAutoRestore(
        angelOne: HttpCustomerAngelOneRepository(_api),
        upstox: HttpCustomerUpstoxRepository(_api),
        flattrade: HttpCustomerFlattradeRepository(_api),
        useRestoreEndpoint: true,
      ).restore();
    } catch (_) {
      // Broker outage never blocks Cognito sign-in, Home or Paper Rooms.
    }
  }

  Widget _customerState(String section) => MintTickCustomerUnavailablePage(
        section: section,
        drafts: _roomDrafts,
        onRooms: () => _navigate('/rooms'),
        onBroker: () => _navigate('/brokers'),
      );

  Widget _overviewPage() => widget.session.isCustomerAuthenticated
      ? MintTickHomeCommandCentre(
          loadProfile: _loadCustomerProfile,
          summaryRepository: HttpCustomerHomeSummaryRepository(_api),
          livePortfolioRepository: HttpCustomerHomeLivePortfolioRepository(HttpCustomerAngelOneRepository(_api), HttpCustomerUpstoxRepository(_api)),
          marketRepository: HttpCustomerMarketRepository(_api),
          paperPortfolioRepository: HttpMindPaperPortfolioRepository(_api),
          mindHistoryRepository: HttpMindDecisionHistoryRepository(_api),
          mindProgressRepository: HttpMindProgressRepository(_api),
          drafts: _roomDrafts,
          mode: _workspaceMode,
          onCreateRoom: _openCreateRoom,
          onOpenRoom: _openRoom,
          onRooms: () => _navigate('/rooms'),
          onMarkets: () => _navigate('/market'),
          onMind: () => _navigate('/mind'),
          onPortfolio: () => _navigate('/portfolio'),
          onActivity: () => _navigate('/activity'),
          onBroker: () => _navigate('/brokers'),
          onAccount: () => _navigate('/account'),
          onNotifications: () => _navigate('/notifications'),
        )
      : OverviewPage(
          session: widget.session,
          dashboardRepository: HttpDashboardRepository(session: widget.session),
          marketQuoteRepository: HttpHomeQuoteRepository(_api),
        );

  Future<void> _openCreateRoom() async {
    if (!widget.session.isCustomerAuthenticated) return;
    final navContext = _navigatorKey.currentContext;
    if (navContext == null) return;
    final room = await Navigator.of(navContext).push<TradingRoomDraft>(
      MaterialPageRoute(
        settings: const RouteSettings(name: '/rooms/create'),
        builder: (_) => MintTickRoomCreationPage(initialMode: _workspaceMode.selected),
      ),
    );
    if (!mounted || room == null) return;
    try {
      await _roomDrafts.create(room);
      // A Paper room's planned budget is already confirmed in the creation
      // wizard. Allocate virtual cash only, exactly once per saved Paper room.
      // This does NOT unlock paper order execution or any LIVE money.
      if (room.mode == TradingWorkspaceMode.paper) {
        try {
          final saved = _roomDrafts.drafts.first;
          if (saved.mode != TradingWorkspaceMode.paper) {
            throw const FormatException('Created Paper room mismatch');
          }
          await HttpCustomerRoomRepository(_api).activatePaper(saved.id);
          await _roomDrafts.load();
        } catch (_) {
          // Preserve the saved room; the user can retry funding in Details.
          final current = _navigatorKey.currentContext;
          if (mounted && current != null && current.mounted) {
            ScaffoldMessenger.of(current).showSnackBar(
              const SnackBar(content: Text(
                'Paper Room saved, but virtual funding could not be verified. '
                'Open the room to retry. No real money was used.',
              )),
            );
          }
        }
      }
      if (mounted) _navigate('/rooms');
    } catch (_) {
      // Never add a phantom room when the server write failed.
      final current = _navigatorKey.currentContext;
      if (mounted && current != null && current.mounted) {
        ScaffoldMessenger.of(current).showSnackBar(
          const SnackBar(content: Text(
            'Could not save your Trading Room. Verify the connection and try again.',
          )),
        );
      }
    }
  }

  bool _openingMindPaperRoom = false;

  Future<void> _openMindPaperRoom(String id) async {
    if (_openingMindPaperRoom) return;
    _openingMindPaperRoom = true;
    try {
      final rooms = await HttpCustomerRoomRepository(_api).list();
      if (!mounted || !widget.session.isCustomerAuthenticated || _selectedRoute != '/mind') return;
      for (final room in rooms) {
        if (room.id == id && room.mode == 'PAPER' && room.status == 'PAPER_FUNDED') {
          _openRoom(room);
          return;
        }
      }
    } catch (_) {
      // A failed read is not permission to open a different room.
    } finally {
      _openingMindPaperRoom = false;
    }
    final current = _navigatorKey.currentContext;
    if (mounted && current != null && current.mounted && _selectedRoute == '/mind') {
      ScaffoldMessenger.of(current).showSnackBar(const SnackBar(
        content: Text('Unable to verify this PAPER room. Refresh and try again.')));
    }
  }

  void _openRoomById(String id) {
    for (final room in _roomDrafts.drafts) {
      if (room.id == id) {
        _openRoom(room);
        return;
      }
    }
    _navigate('/rooms');
  }

  void _openRoom(TradingRoomDraft room) {
    if (!widget.session.isCustomerAuthenticated) return;
    final navContext = _navigatorKey.currentContext;
    if (navContext == null) return;
    Navigator.of(navContext).push<void>(
      MaterialPageRoute(
        settings: const RouteSettings(name: '/rooms/detail'),
        builder: (_) => MintTickRoomDetailPage(
          room: room,
          repository: HttpCustomerRoomRepository(_api),
          executionRepository: HttpCustomerExecutionRepository(_api),
          paperTradingRepository: HttpCustomerPaperTradingRepository(_api),
          paperFnoRepository: CustomerPaperFnoRepository(_api),
          marketRepository: HttpCustomerMarketRepository(_api),
          intentsRepository: HttpCustomerTradeIntentRepository(_api),
          onBroker: () => _navigate('/brokers'),
          onBrokerSession: (broker) => _navigate(switch(broker) {
            'UPSTOX' => '/broker/upstox', 'ANGEL_ONE' => '/broker/angel-one',
            'FLATTRADE' => '/broker/flattrade', _ => '/brokers',
          }),
          onRoomChanged: _roomDrafts.load,
        ),
      ),
    );
  }

  Widget _healthPage() => OperationsHealthPage(
        key: const ValueKey('operations-health-page'),
        repository: widget.repositoryFactory(),
        session: widget.session,
      );
}

class _MobileProductNavigation extends StatelessWidget {
  const _MobileProductNavigation({required this.selectedRoute, required this.onNavigate, required this.onMore, required this.isCustomer});

  final String selectedRoute;
  final ValueChanged<String> onNavigate;
  final VoidCallback onMore;
  final bool isCustomer;

  int get _index {
    if (isCustomer) {
      if (selectedRoute == '/') return 0;
      if (selectedRoute == '/rooms' || selectedRoute.startsWith('/rooms/')) return 1;
      if (selectedRoute == '/market' || selectedRoute == '/market-data' || selectedRoute == '/instruments') return 2;
      if (selectedRoute == '/mind') return 3;
      if (selectedRoute == '/portfolio' || selectedRoute == '/orders' || selectedRoute == '/paper-orders') return 4;
      return 5;
    }
    if (selectedRoute == '/') return 0;
    if (selectedRoute == '/market' || selectedRoute == '/market-data' || selectedRoute == '/instruments') return 1;
    if (selectedRoute == '/research' || selectedRoute == '/signals' || selectedRoute == '/backtests' || selectedRoute == '/scenarios') return 2;
    if (selectedRoute == '/portfolio' || selectedRoute == '/orders' || selectedRoute == '/paper-orders') return 3;
    return 4;
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    // Customer navigation retains every primary destination. MintTick Mind
    // must never be hidden behind More after adding Trading Rooms.
    final items = <(IconData, IconData, String)>[
      (Icons.space_dashboard_outlined, Icons.space_dashboard_rounded, 'Home'),
      if (isCustomer)
        (Icons.layers_outlined, Icons.layers_rounded, 'Rooms'),
      (Icons.candlestick_chart_outlined, Icons.candlestick_chart_rounded, 'Markets'),
      isCustomer
          ? (Icons.psychology_outlined, Icons.psychology_rounded, 'Mind')
          : (Icons.auto_awesome_outlined, Icons.auto_awesome_rounded, 'AI'),
      (Icons.account_balance_wallet_outlined, Icons.account_balance_wallet_rounded, 'Portfolio'),
      (Icons.grid_view_outlined, Icons.grid_view_rounded, 'More'),
    ];

    return Material(
      key: const ValueKey('product-mobile-navigation'),
      color: theme.colorScheme.surface,
      elevation: 0,
      shape: const RoundedRectangleBorder(
        borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
      ),
      clipBehavior: Clip.antiAlias,
      child: SafeArea(
        top: false,
        child: SizedBox(
          height: 64,
          child: Row(
            children: List.generate(items.length, (index) {
              final item = items[index];
              final selected = _index == index;
              return Expanded(
                child: InkWell(
                  key: ValueKey('mobile-nav-${!isCustomer && index == 2 ? 'research' : item.$3.toLowerCase()}'),
                  onTap: () {
                    if (index == items.length - 1) {
                      onMore();
                    } else if (isCustomer) {
                      onNavigate(switch (index) {
                        0 => '/',
                        1 => '/rooms',
                        2 => '/market',
                        3 => '/mind',
                        4 => '/portfolio',
                        _ => '/',
                      });
                    } else {
                      onNavigate(switch (index) {
                        0 => '/',
                        1 => '/market',
                        2 => '/research',
                        3 => '/portfolio',
                        _ => '/',
                      });
                    }
                  },
                  // Flat selection: green icon, white label; no filled pill,
                  // gradient, halo or glow. Matches the owner-approved reference.
                  child: Semantics(
                    selected: selected,
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 1, vertical: 5),
                      child: Column(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          Icon(selected ? item.$2 : item.$1, size: 22, color: selected ? theme.colorScheme.primary : theme.colorScheme.onSurfaceVariant),
                          const SizedBox(height: 2),
                          Text(item.$3, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: isCustomer ? 10.5 : 11.5, fontWeight: selected ? FontWeight.w800 : FontWeight.w600, color: selected ? theme.colorScheme.onSurface : theme.colorScheme.onSurfaceVariant)),
                        ],
                      ),
                    ),
                  ),
                ),
              );
            }),
          ),
        ),
      ),
    );
  }
}

class _DesktopProductRail extends StatelessWidget {
  const _DesktopProductRail({required this.selectedRoute, required this.onNavigate, required this.isCustomer});

  final String selectedRoute;
  final ValueChanged<String> onNavigate;
  final bool isCustomer;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Container(
      width: 224,
      margin: const EdgeInsets.all(16),
      padding: const EdgeInsets.fromLTRB(16, 20, 16, 14),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(20),
        color: theme.colorScheme.surfaceContainerLow,
        border: Border.all(color: theme.colorScheme.outlineVariant),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const MintTickLockup(markWidth: 36, fontSize: 18),
          const SizedBox(height: 8),
          Text(isCustomer ? 'TRADING WORKSPACE' : 'AI TRADING PLATFORM · PAPER', style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.onSurfaceVariant, fontSize: 10.5, letterSpacing: 0.7)),
          const SizedBox(height: 22),
          _RailAction(label: 'Home', icon: Icons.space_dashboard_rounded, active: selectedRoute == '/', onTap: () => onNavigate('/')),
          if (isCustomer)
            _RailAction(label: 'Trading Rooms', icon: Icons.layers_rounded, active: selectedRoute == '/rooms', onTap: () => onNavigate('/rooms')),
          _RailAction(label: 'Markets', icon: Icons.candlestick_chart_rounded, active: selectedRoute == '/market', onTap: () => onNavigate('/market')),
          if (isCustomer) _RailAction(label: 'MintTick Mind', icon: Icons.psychology_outlined, active: selectedRoute == '/mind', onTap: () => onNavigate('/mind')),
          if (isCustomer) _RailAction(label: 'Trading Progress', icon: Icons.analytics_outlined, active: selectedRoute == '/trading-progress', onTap: () => onNavigate('/trading-progress')),
          if (!isCustomer)
            _RailAction(label: 'AI Research', icon: Icons.auto_awesome_rounded, active: selectedRoute == '/research', onTap: () => onNavigate('/research')),
          _RailAction(label: 'Portfolio', icon: Icons.account_balance_wallet_rounded, active: selectedRoute == '/portfolio', onTap: () => onNavigate('/portfolio')),
          if (isCustomer)
            _RailAction(label: 'Mind activity', icon: Icons.history_rounded, active: selectedRoute == '/activity', onTap: () => onNavigate('/activity')),
          if (isCustomer)
            _RailAction(label: 'Account', icon: Icons.person_outline_rounded, active: selectedRoute == '/account', onTap: () => onNavigate('/account')),
          if (!isCustomer) _RailAction(label: 'Model control', icon: Icons.hub_rounded, active: selectedRoute == '/admin/models', onTap: () => onNavigate('/admin/models')),
          if (!isCustomer) _RailAction(label: 'Experiments', icon: Icons.science_outlined, active: selectedRoute == '/admin/experiments', onTap: () => onNavigate('/admin/experiments')),
          if (!isCustomer) _RailAction(label: 'Market ingestion', icon: Icons.cloud_sync_outlined, active: selectedRoute == '/admin/market-ingestion', onTap: () => onNavigate('/admin/market-ingestion')),
          if (!isCustomer) _RailAction(label: 'Emergency controls', icon: Icons.shield_rounded, active: selectedRoute == '/admin/model-emergency', onTap: () => onNavigate('/admin/model-emergency')),
          const Spacer(),
          _RailAction(label: 'Settings', icon: Icons.settings_rounded, active: selectedRoute == '/settings', onTap: () => onNavigate('/settings')),
        ],
      ),
    );
  }
}

class _RailAction extends StatelessWidget {
  const _RailAction({required this.label, required this.icon, required this.active, required this.onTap});
  final String label;
  final IconData icon;
  final bool active;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.extension<TradingColors>()!;
    final foreground = active ? colors.neonCyan : theme.colorScheme.onSurfaceVariant;
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: Material(
        color: active ? colors.neonCyan.withValues(alpha: 0.07) : Colors.transparent,
        borderRadius: BorderRadius.circular(12),
        child: InkWell(
          borderRadius: BorderRadius.circular(12),
          onTap: onTap,
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 11),
            child: Row(children: [Icon(icon, size: 19, color: foreground), const SizedBox(width: 10), Expanded(child: Text(label, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: foreground, fontSize: 12.5, fontWeight: FontWeight.w700)))]),
          ),
        ),
      ),
    );
  }
}

/// Keeps Flutter's native modal-sheet interactions (drag, scrim and Back)
/// while blurring only the screen behind its barrier.
class _BlurredMoreBottomSheetRoute<T> extends ModalBottomSheetRoute<T> {
  _BlurredMoreBottomSheetRoute({
    required super.builder,
    required super.isScrollControlled,
    super.backgroundColor,
    super.modalBarrierColor,
    super.showDragHandle,
    super.useSafeArea,
  });

  @override
  Widget buildModalBarrier() => ClipRect(
    child: BackdropFilter(
      key: const ValueKey('more-background-blur'),
      filter: ImageFilter.blur(sigmaX: 7, sigmaY: 7),
      child: super.buildModalBarrier(),
    ),
  );
}

class _MoreProductSheet extends StatelessWidget {
  const _MoreProductSheet({required this.isCustomer});

  final bool isCustomer;

  static const _destinations = <(String, IconData, String, String)>[
    ('/orders', Icons.receipt_long_rounded, 'PAPER orders', 'Create and review simulated trades'),
    ('/risk', Icons.shield_rounded, 'Risk controls', 'Trading limits and safety controls'),
    ('/backtests', Icons.science_rounded, 'Backtests', 'Review strategy simulations'),
    ('/admin/models', Icons.hub_rounded, 'Model control', 'ADMIN model registry and PAPER/SHADOW evidence'),
    ('/admin/experiments', Icons.science_outlined, 'Experiments', 'Review immutable research specs and queued jobs'),
    ('/admin/market-ingestion', Icons.cloud_sync_outlined, 'Market ingestion', 'Live daily candle import status for Nifty cap stocks'),
    ('/admin/model-emergency', Icons.shield_rounded, 'Emergency model controls', 'Reduce model influence with audited confirmation'),
    ('/notifications', Icons.notifications_rounded, 'Notifications', 'Important account and trading updates'),
    ('/settings', Icons.tune_rounded, 'Settings', 'Trading mode, execution mode and appearance'),
  ];

  static const _customerDestinations = <(String, IconData, String, String)>[
    ('/rooms', Icons.layers_outlined, 'Trading Rooms', 'Your room plans'),
    ('/trading-progress', Icons.analytics_outlined, 'Trading Progress', 'Equity, F&O and shared delivery evidence'),
    ('/brokers', Icons.account_balance_outlined, 'Connected brokers', 'Angel One, Upstox and Flattrade'),
    ('/mind', Icons.psychology_outlined, 'MintTick Mind', 'Prototype UI with mock-only strategy data'),
    ('/activity', Icons.history_rounded, 'Mind activity', 'Decisions and audit history'),
    ('/notifications', Icons.notifications_none_rounded, 'Notifications', 'Account updates'),
    ('/account', Icons.person_outline_rounded, 'Account', 'Profile and sign out'),
    ('/settings', Icons.tune_rounded, 'Settings', 'Appearance and preferences'),
  ];

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.extension<TradingColors>()!;
    final maxHeight = MediaQuery.sizeOf(context).height * 0.72;
    return ConstrainedBox(
      constraints: BoxConstraints(maxHeight: maxHeight),
      child: SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(14, 0, 14, 16),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('More', style: theme.textTheme.headlineSmall?.copyWith(fontWeight: FontWeight.w800)),
            const SizedBox(height: 3),
            Text('Trading tools and settings', style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
            const SizedBox(height: 10),
            ...(isCustomer ? _customerDestinations : _destinations).map(
              (destination) => Padding(
                padding: const EdgeInsets.only(bottom: 6),
                child: Material(
                  color: theme.colorScheme.surfaceContainerHigh,
                  borderRadius: BorderRadius.circular(14),
                  child: InkWell(
                    borderRadius: BorderRadius.circular(14),
                    onTap: () => Navigator.of(context).pop(destination.$1),
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 9),
                      child: Row(
                        children: [
                          Container(
                            width: 36,
                            height: 36,
                            decoration: BoxDecoration(borderRadius: BorderRadius.circular(11), color: colors.neonCyan.withValues(alpha: 0.10)),
                            child: Icon(destination.$2, color: colors.neonCyan, size: 19),
                          ),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(destination.$3, style: const TextStyle(fontWeight: FontWeight.w800, fontSize: 14)),
                                const SizedBox(height: 1),
                                Text(destination.$4, maxLines: 1, overflow: TextOverflow.ellipsis, style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
                              ],
                            ),
                          ),
                          const Icon(Icons.chevron_right_rounded, size: 20),
                        ],
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _MintTickRouteObserver extends NavigatorObserver {
  _MintTickRouteObserver(this.onRouteChanged);

  final ValueChanged<String> onRouteChanged;

  void _track(Route<dynamic>? route) {
    final name = route?.settings.name;
    if (name == null || name.isEmpty) return;
    WidgetsBinding.instance.addPostFrameCallback((_) => onRouteChanged(name));
  }

  @override
  void didPush(Route<dynamic> route, Route<dynamic>? previousRoute) {
    super.didPush(route, previousRoute);
    _track(route);
  }

  @override
  void didPop(Route<dynamic> route, Route<dynamic>? previousRoute) {
    super.didPop(route, previousRoute);
    _track(previousRoute);
  }

  @override
  void didReplace({Route<dynamic>? newRoute, Route<dynamic>? oldRoute}) {
    super.didReplace(newRoute: newRoute, oldRoute: oldRoute);
    _track(newRoute);
  }
}
