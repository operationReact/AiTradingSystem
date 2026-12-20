import '../../../data/authenticated_api_client.dart';
import '../../trading_rooms/data/customer_room_repository.dart';

class FnoPaperRoom {
  const FnoPaperRoom(this.id,this.name,{this.focus});
  final String id,name;
  final String? focus;
}

class FnoPaperAutomationState {
  const FnoPaperAutomationState(this.enabled,this.lastStatus,this.lastReason,
      this.lastRunAt,this.nextRunAt,{this.entriesPaused=false});
  final bool enabled,entriesPaused;
  final String? lastStatus,lastReason;
  final DateTime? lastRunAt,nextRunAt;
  factory FnoPaperAutomationState.parse(Object? raw) {
    if(raw is! Map<String,dynamic> || raw['liveMoney']!=false ||
        raw['enabled'] is! bool ||
        (raw['lastStatus']!=null && raw['lastStatus'] is! String) ||
        (raw['lastReason']!=null && raw['lastReason'] is! String)) {
      throw const FormatException('Unsafe PAPER automation state');
    }
    DateTime? time(Object? v) => v is String ? DateTime.tryParse(v) : null;
    if((raw['lastRunAt']!=null && time(raw['lastRunAt'])==null) ||
        (raw['nextRunAt']!=null && time(raw['nextRunAt'])==null)) {
      throw const FormatException('Invalid PAPER timestamp');
    }
    return FnoPaperAutomationState(raw['enabled'] as bool,
      raw['lastStatus'] as String?,raw['lastReason'] as String?,
      time(raw['lastRunAt']),time(raw['nextRunAt']),entriesPaused:raw['entriesPaused']==true);
  }
}

class FnoPaperBasketLeg {
  const FnoPaperBasketLeg(this.instrument,this.type,this.strike,this.quantity,
      this.entryPrice,this.exitPrice,{this.expiry,this.settlementExpiry});
  final String instrument,type;
  final num strike,entryPrice;
  final int quantity;
  final num? exitPrice;
  final String? expiry,settlementExpiry;
  factory FnoPaperBasketLeg.parse(Object? raw) {
    if(raw is! Map<String,dynamic> || raw['instrumentKey'] is! String ||
        !const {'CE','PE'}.contains(raw['optionType']) || raw['strike'] is! num ||
        raw['signedQuantity'] is! int || raw['entryPrice'] is! num ||
        (raw['exitPrice']!=null && raw['exitPrice'] is! num) ||
        (raw['expiry']!=null && raw['expiry'] is! String) ||
        (raw['settlementExpiry']!=null && raw['settlementExpiry'] is! String)) {
      throw const FormatException('Invalid PAPER basket leg');
    }
    return FnoPaperBasketLeg(raw['instrumentKey'] as String, raw['optionType'] as String,
      raw['strike'] as num, raw['signedQuantity'] as int, raw['entryPrice'] as num,
      raw['exitPrice'] as num?,expiry:raw['expiry'] as String?,settlementExpiry:raw['settlementExpiry'] as String?);
  }
}

class FnoPaperCycleEvent {
  const FnoPaperCycleEvent(this.at,this.status,this.reason,this.action,
      this.instrument,this.fillId,this.realizedPnlPaise,this.cashPaise,
      {this.strategyId,this.basketLegs=const []});
  final DateTime at;
  final String status,reason,action;
  final String? instrument,fillId,strategyId;
  final List<FnoPaperBasketLeg> basketLegs;
  final int? realizedPnlPaise,cashPaise;
  factory FnoPaperCycleEvent.parse(Object? raw) {
    if(raw is! Map<String,dynamic> || raw['liveMoney']!=false ||
        raw['status'] is! String || raw['reasonCode'] is! String ||
        !const {'NONE','ENTER','EXIT','ADJUST'}.contains(raw['action']) ||
        raw['evaluatedAt'] is! String ||
        (raw['fillId']!=null && raw['fillId'] is! String) ||
        (raw['strategyId']!=null && raw['strategyId'] is! String) ||
        (raw['basketLegs']!=null && raw['basketLegs'] is! List) ||
        (raw['realizedPnlDeltaPaise']!=null &&
            raw['realizedPnlDeltaPaise'] is! int)) {
      throw const FormatException('Unrecognized PAPER F&O cycle event');
    }
    final at=DateTime.tryParse(raw['evaluatedAt'] as String);
    if(at==null)throw const FormatException('PAPER event has no time');
    if(raw['action']!='NONE' && raw['fillId']==null &&
        (raw['status'] as String).startsWith('FILLED')) {
      throw const FormatException('PAPER fill without audit identity');
    }
    return FnoPaperCycleEvent(at,raw['status'] as String,
        raw['reasonCode'] as String,raw['action'] as String,
        raw['instrumentKey'] as String?,raw['fillId'] as String?,
        raw['realizedPnlDeltaPaise'] as int?,raw['cashAfterPaise'] as int?,
        strategyId:raw['strategyId'] as String?,
        basketLegs:[for(final leg in (raw['basketLegs'] as List? ?? const []))
          FnoPaperBasketLeg.parse(leg)]);
  }
}

class FnoPaperStrategyPerformance {
  const FnoPaperStrategyPerformance(this.strategyId,this.openCount,this.closedCount,
    this.wins,this.losses,this.realizedPnlPaise,this.closedFeesPaise);
  final String strategyId;
  final int openCount,closedCount,wins,losses,realizedPnlPaise,closedFeesPaise;
  factory FnoPaperStrategyPerformance.parse(Object? raw) {
    if(raw is! Map<String,dynamic> || raw['liveMoney']!=false ||
        raw['strategyId'] is! String ||
        ['openCount','closedCount','wins','losses','closedFeesPaise'].any(
          (key)=>raw[key] is! int || (raw[key] as int)<0) ||
        raw['realizedPnlPaise'] is! int ||
        (raw['wins'] as int)+(raw['losses'] as int)>(raw['closedCount'] as int)) {
      throw const FormatException('Invalid virtual strategy performance');
    }
    return FnoPaperStrategyPerformance(raw['strategyId'] as String,
      raw['openCount'] as int,raw['closedCount'] as int,raw['wins'] as int,
      raw['losses'] as int,raw['realizedPnlPaise'] as int,raw['closedFeesPaise'] as int);
  }
}

/// Operator-attested market or corporate event (each recorded with an https source).
class FnoMarketEvent {
  const FnoMarketEvent(this.date,this.kind,this.title,this.underlying);
  final String date,kind,title;
  final String? underlying;
}

class FnoOpenLeg {
  const FnoOpenLeg(this.instrument,this.type,this.strike,this.quantity,this.entryPrice,this.bid,this.ask,this.adjustment);
  final String instrument,type;
  final num strike,entryPrice;
  final int quantity;
  final num? bid,ask;
  final bool adjustment;
}

/// Open PAPER basket marked to what closing it now would realise; null mark when any quote is missing.
class FnoOpenBasket {
  const FnoOpenBasket(this.id,this.strategyId,this.underlying,this.expiry,this.lockedPaise,
    this.adjustments,this.legs,this.unrealizedPaise,this.markStatus,{this.regime,this.monitorCheckedAt,this.monitorStatus,this.monitorReason,this.exitProfile,this.reservedShares,this.combinedPnlPaise});
  final String id,strategyId,underlying,expiry,markStatus;
  final String? regime,monitorStatus,monitorReason,exitProfile;
  final DateTime? monitorCheckedAt;
  final int lockedPaise,adjustments;
  final List<FnoOpenLeg> legs;
  final int? unrealizedPaise,reservedShares,combinedPnlPaise;
  factory FnoOpenBasket.parse(Object? raw){
    if(raw is! Map<String,dynamic> || raw['liveMoney']!=false || raw['id'] is! String ||
        raw['strategyId'] is! String || raw['underlyingKey'] is! String || raw['expiry'] is! String ||
        raw['lockedPaise'] is! int || raw['markStatus'] is! String || raw['legs'] is! List ||
        (raw['unrealizedPaise']!=null && raw['unrealizedPaise'] is! int)) {
      throw const FormatException('Invalid open PAPER basket');
    }
    num? value(Object? x)=>x is num && x.isFinite?x:null;
    final legs=<FnoOpenLeg>[];
    for(final l in raw['legs'] as List){
      if(l is! Map<String,dynamic> || l['instrumentKey'] is! String || !const {'CE','PE'}.contains(l['type']) ||
          l['strike'] is! num || l['quantity'] is! int || l['entryPrice'] is! num) {
        throw const FormatException('Invalid open PAPER leg');
      }
      legs.add(FnoOpenLeg(l['instrumentKey'] as String,l['type'] as String,l['strike'] as num,l['quantity'] as int,
        l['entryPrice'] as num,value(l['bid']),value(l['ask']),l['openedByAdjustment']==true));
    }
    final overlay=raw['equityOverlay'];
    return FnoOpenBasket(raw['id'] as String,raw['strategyId'] as String,raw['underlyingKey'] as String,
      raw['expiry'] as String,raw['lockedPaise'] as int,raw['adjustments'] is int?raw['adjustments'] as int:0,
      legs,raw['unrealizedPaise'] as int?,raw['markStatus'] as String,
      regime:raw['entryRegime'] is String?raw['entryRegime'] as String:null,
      monitorCheckedAt:raw['monitorCheckedAt'] is String?DateTime.tryParse(raw['monitorCheckedAt'] as String):null,
      monitorStatus:raw['monitorStatus'] as String?,monitorReason:raw['monitorReason'] as String?,exitProfile:raw['exitProfile'] as String?,
      reservedShares:overlay is Map && overlay['reservedShares'] is int?overlay['reservedShares'] as int:null,
      combinedPnlPaise:overlay is Map && overlay['combinedPnlPaise'] is int?overlay['combinedPnlPaise'] as int:null);
  }
}

/// One expiry of the IV surface: ATM IV and 25-delta skew from provider Greeks.
class FnoSurfaceSlice {
  const FnoSurfaceSlice(this.expiry,this.daysToExpiry,this.atmIv,this.skew25);
  final String expiry;
  final int daysToExpiry;
  final num? atmIv,skew25;
}

class FnoOptionsIntelligence {
  const FnoOptionsIntelligence({required this.regime,required this.status,
    this.at,this.expiry,this.atmIv,this.ivRank,this.ivPercentile,this.skew,
    this.pcr,this.maxPain,this.callOiStrike,this.putOiStrike,this.vix,this.oiRows=0,
    this.totalRows=0,this.ivSessions=0,this.fullPcr,this.fullMaxPain,this.fullStatus,
    this.fullStrikes=0,this.fullOiStrikes=0,this.termStructure,this.surface=const [],
    this.daysToExpiry,this.expiryDay=false,this.impliedMovePercent,this.expectedLow,this.expectedHigh,
    this.liquidityStatus,this.medianSpreadBps,this.paperEligibleLegs=0,this.quotedLegs=0,
    this.realizedVol,this.ivPremium,this.ivVersusRealized,this.ivTrend,this.events,this.upcomingEvents=const []});
  final String regime,status;
  final DateTime? at;
  final String? expiry;
  final num? atmIv,ivRank,ivPercentile,skew,pcr,maxPain,callOiStrike,putOiStrike,vix;
  final int oiRows,totalRows,ivSessions;
  /// Full-chain statistics over every listed strike, distinct from the sampled values above.
  final num? fullPcr,fullMaxPain;
  final String? fullStatus;
  final int fullStrikes,fullOiStrikes;
  final String? termStructure;
  final List<FnoSurfaceSlice> surface;
  final int? daysToExpiry;
  final bool expiryDay;
  final num? impliedMovePercent,expectedLow,expectedHigh;
  final String? liquidityStatus;
  final num? medianSpreadBps;
  final int paperEligibleLegs,quotedLegs;
  final num? realizedVol,ivPremium;
  final String? ivVersusRealized,ivTrend,events;
  final List<FnoMarketEvent> upcomingEvents;
  factory FnoOptionsIntelligence.parse(Object? raw){
    if(raw is! Map<String,dynamic> || raw['liveMoney']!=false ||
        raw['regime'] is! String) {
      throw const FormatException('Invalid options intelligence');
    }
    final m=raw['market'];
    if(m==null)return FnoOptionsIntelligence(regime:raw['regime'] as String,status:'UNAVAILABLE');
    if(m is! Map<String,dynamic> || m['liveMoney']!=false ||
        m['status'] is! String || m['evaluatedAt'] is! String) {
      throw const FormatException('Invalid market intelligence');
    }
    final at=DateTime.tryParse(m['evaluatedAt'] as String);
    if(at==null)throw const FormatException('Invalid intelligence timestamp');
    final iv=m['normalizedIv'];
    final vix=raw['indiaVix'];
    num? value(Object? x)=>x is num && x.isFinite?x:null;
    int count(Object? x)=>x is int && x>=0?x:0;
    String? text(Object? x)=>x is String?x:null;
    final full=raw['fullChain'];
    final exp=raw['expiryDay'];
    final liq=raw['liquidity'];
    final vol=raw['volatility'];
    final slices=<FnoSurfaceSlice>[
      for(final item in (raw['surface'] is List?raw['surface'] as List:const []))
        if(item is Map<String,dynamic> && item['expiry'] is String && item['daysToExpiry'] is int)
          FnoSurfaceSlice(item['expiry'] as String,item['daysToExpiry'] as int,value(item['atmIv']),value(item['skew25'])),
    ];
    return FnoOptionsIntelligence(regime:raw['regime'] as String,status:m['status'] as String,
      fullPcr:full is Map?value(full['pcr']):null,fullMaxPain:full is Map?value(full['maxPain']):null,
      fullStatus:full is Map?text(full['status']):null,fullStrikes:full is Map?count(full['strikes']):0,
      fullOiStrikes:full is Map?count(full['strikesWithOi']):0,termStructure:text(raw['termStructure']),
      surface:slices,daysToExpiry:exp is Map && exp['daysToExpiry'] is int?exp['daysToExpiry'] as int:null,
      expiryDay:exp is Map && exp['expiryDay']==true,
      impliedMovePercent:exp is Map?value(exp['impliedMovePercent']):null,
      expectedLow:exp is Map?value(exp['expectedLow']):null,expectedHigh:exp is Map?value(exp['expectedHigh']):null,
      liquidityStatus:liq is Map?text(liq['status']):null,medianSpreadBps:liq is Map?value(liq['medianSpreadBps']):null,
      paperEligibleLegs:liq is Map?count(liq['paperEligible']):0,quotedLegs:liq is Map?count(liq['legs']):0,
      realizedVol:vol is Map?value(vol['realized20dPercent']):null,ivPremium:vol is Map?value(vol['ivPremium']):null,
      ivVersusRealized:vol is Map?text(vol['ivVersusRealized']):null,ivTrend:vol is Map?text(vol['ivTrend']):null,
      events:text(raw['events']),
      upcomingEvents:[for(final e in (raw['upcomingEvents'] is List?raw['upcomingEvents'] as List:const []))
        if(e is Map<String,dynamic> && e['eventDate'] is String && e['kind'] is String && e['title'] is String)
          FnoMarketEvent(e['eventDate'] as String,e['kind'] as String,e['title'] as String,
            e['underlyingKey'] is String?e['underlyingKey'] as String:null)],
      at:at,expiry:m['expiry'] is String?m['expiry'] as String:null,
      atmIv:value(m['atmIv']),skew:value(m['putCallSkew']),pcr:value(m['sampledPcr']),
      maxPain:value(m['sampledMaxPain']),callOiStrike:value(m['maxCallOiStrike']),
      putOiStrike:value(m['maxPutOiStrike']),oiRows:count(m['completeOiStrikes']),
      totalRows:count(m['listedSampleStrikes']),ivRank:iv is Map?value(iv['rank']):null,
      ivPercentile:iv is Map?value(iv['percentile']):null,ivSessions:iv is Map?count(iv['sessions']):0,
      vix:vix is Map?value(vix['value']):null);
  }
}

class FnoStrategyMetric {
  const FnoStrategyMetric(this.strategyId,this.closed,this.wins,this.losses,this.netPnlPaise,
    this.feesPaise,this.slippagePaise,this.maxDrawdownPaise,this.sampleStatus,
    {this.regime,this.winRate,this.profitFactor,this.expectancyPaise,this.sharpe});
  final String strategyId,sampleStatus;
  final String? regime;
  final int closed,wins,losses,netPnlPaise,feesPaise,slippagePaise,maxDrawdownPaise;
  final num? winRate,profitFactor,sharpe;
  final int? expectancyPaise;
  bool get exploring=>sampleStatus!='SAMPLE_SUFFICIENT_FOR_REVIEW';
  factory FnoStrategyMetric.parse(Object? raw){
    if(raw is! Map<String,dynamic> || raw['liveMoney']!=false || raw['strategyId'] is! String ||
        raw['sampleStatus'] is! String ||
        ['closed','wins','losses','netPnlPaise','feesPaise','maxDrawdownPaise'].any((k)=>raw[k] is! int) ||
        (raw['closed'] as int)<0 || (raw['wins'] as int)+(raw['losses'] as int)>(raw['closed'] as int)) {
      throw const FormatException('Invalid virtual strategy analytics');
    }
    num? value(Object? x)=>x is num && x.isFinite?x:null;
    return FnoStrategyMetric(raw['strategyId'] as String,raw['closed'] as int,raw['wins'] as int,
      raw['losses'] as int,raw['netPnlPaise'] as int,raw['feesPaise'] as int,
      raw['slippagePaise'] is int?raw['slippagePaise'] as int:0,raw['maxDrawdownPaise'] as int,
      raw['sampleStatus'] as String,regime:raw['regime'] is String?raw['regime'] as String:null,
      winRate:value(raw['winRate']),profitFactor:value(raw['profitFactor']),
      expectancyPaise:raw['expectancyPaise'] is int?raw['expectancyPaise'] as int:null,
      sharpe:value(raw['perTradeSharpe']));
  }
}

class FnoAllocation {
  const FnoAllocation(this.strategyId,this.weight,this.basis);
  final String strategyId,basis;
  final num weight;
}

class FnoAdjustment {
  const FnoAdjustment(this.strategyId,this.underlying,this.kind,this.reason,this.at,
    this.deltaBefore,this.deltaAfter,this.flowPaise,this.feesPaise,{this.basketId});
  final String strategyId,underlying,kind,reason;
  final String? basketId;
  final DateTime at;
  final num? deltaBefore,deltaAfter;
  final int flowPaise,feesPaise;
}

class FnoCatalogEntry {
  const FnoCatalogEntry(this.strategyId,this.name,this.status,this.reason);
  final String strategyId,name,status;
  final String? reason;
  bool get executable=>status!='NOT_EXECUTABLE';
}

class FnoForwardEvidence {
  const FnoForwardEvidence(this.strategyId,this.regime,this.exitProfile,this.trainingCount,
      this.validationCount,this.trainingReturn,this.validationReturn,this.status,this.excludedSameDay,
      {this.underlying,this.tenor,this.priorityAdjustment});
  final String strategyId,regime,exitProfile,status;
  final int trainingCount,validationCount,excludedSameDay;
  final num? trainingReturn,validationReturn;
  final String? underlying,tenor;
  final int? priorityAdjustment;
}

class FnoStrategyAnalytics {
  const FnoStrategyAnalytics({this.strategies=const [],this.byRegime=const [],
    this.allocation=const [],this.adjustments=const [],this.catalog=const [],this.minimumSample=30,this.forwardEvidence=const []});
  final List<FnoForwardEvidence> forwardEvidence;
  final List<FnoStrategyMetric> strategies,byRegime;
  final List<FnoAllocation> allocation;
  final List<FnoAdjustment> adjustments;
  final List<FnoCatalogEntry> catalog;
  final int minimumSample;
  factory FnoStrategyAnalytics.parse(Object? raw){
    if(raw is! Map<String,dynamic> || raw['liveMoney']!=false || raw['strategies'] is! List) {
      throw const FormatException('Invalid virtual strategy analytics');
    }
    List<Object?> list(Object? x)=>x is List?x:const [];
    num? value(Object? x)=>x is num && x.isFinite?x:null;
    FnoForwardEvidence? evidence(Object? item,{String? underlying,String? tenor,int? priority}){
      if(item is! Map<String,dynamic> || item['strategyId'] is! String || item['regime'] is! String ||
          item['exitProfile'] is! String || item['trainingCount'] is! int || item['validationCount'] is! int ||
          item['status'] is! String || item['excludedSameDay'] is! int){
        return null;
      }
      return FnoForwardEvidence(item['strategyId'] as String,item['regime'] as String,item['exitProfile'] as String,
          item['trainingCount'] as int,item['validationCount'] as int,value(item['trainingReturn']),
          value(item['validationReturn']),item['status'] as String,item['excludedSameDay'] as int,
          underlying:underlying,tenor:tenor,priorityAdjustment:priority);
    }
    final forward=<FnoForwardEvidence>[];
    if(raw['expiryEvidence'] is List){
      for(final item in list(raw['expiryEvidence'])){
        if(item is Map<String,dynamic> && item['underlying'] is String && item['tenor'] is String &&
            item['priorityAdjustment'] is int){
          final entry=evidence(item['evidence'],underlying:item['underlying'] as String,
              tenor:item['tenor'] as String,priority:item['priorityAdjustment'] as int);
          if(entry!=null)forward.add(entry);
        }
      }
    }else{
      for(final item in list(raw['forwardEvidence'])){
        final entry=evidence(item);
        if(entry!=null)forward.add(entry);
      }
    }
    return FnoStrategyAnalytics(
      strategies:[for(final m in list(raw['strategies']))FnoStrategyMetric.parse(m)],
      byRegime:[for(final m in list(raw['byRegime']))FnoStrategyMetric.parse(m)],
      allocation:[for(final a in list(raw['advisoryAllocation']))
        if(a is Map<String,dynamic> && a['strategyId'] is String && a['weight'] is num && a['basis'] is String)
          FnoAllocation(a['strategyId'] as String,a['weight'] as num,a['basis'] as String)],
      adjustments:[for(final a in list(raw['recentAdjustments']))
        if(a is Map<String,dynamic> && a['strategyId'] is String && a['kind'] is String && a['reason'] is String &&
            a['decidedAt'] is String && DateTime.tryParse(a['decidedAt'] as String)!=null &&
            a['flowPaise'] is int && a['feesPaise'] is int)
          FnoAdjustment(a['strategyId'] as String,a['underlyingKey'] is String?a['underlyingKey'] as String:'',
            a['kind'] as String,a['reason'] as String,DateTime.parse(a['decidedAt'] as String),
            value(a['deltaBefore']),value(a['deltaAfter']),a['flowPaise'] as int,a['feesPaise'] as int,
            basketId:a['basketId'] is String?a['basketId'] as String:null)],
      catalog:[for(final c in list(raw['catalog']))
        if(c is Map<String,dynamic> && c['strategyId'] is String && c['name'] is String && c['status'] is String)
          FnoCatalogEntry(c['strategyId'] as String,c['name'] as String,c['status'] as String,
            c['reason'] is String?c['reason'] as String:null)],
      forwardEvidence:forward,
      minimumSample:raw['minimumSample'] is int?raw['minimumSample'] as int:30,
    );
  }
}

/// Optional read-only capability; existing test doubles need not implement it.
abstract interface class MindFnoStrategyAnalyticsRepository {
  Future<FnoStrategyAnalytics> strategyAnalytics(String roomId);
}

/// Optional read-only capability for open baskets and their unrealized P&L.
abstract interface class MindFnoOpenBasketRepository {
  Future<List<FnoOpenBasket>> openBaskets(String roomId);
}

/// Optional capability so existing test doubles and older clients need no new
/// mutation surface. Intelligence is a read-only authenticated snapshot.
abstract interface class MindFnoIntelligenceRepository {
  Future<FnoOptionsIntelligence> intelligence();
}

class FnoOpportunityAudit {
  const FnoOpportunityAudit(this.at,this.symbol,this.strategy,this.researchReason,this.status,this.reason,
      this.basketId,this.closedAt,this.pnl,this.entryAudit,this.walletAudit);
  final DateTime at;
  final String symbol,strategy,researchReason,status,reason;
  final String? basketId,entryAudit,walletAudit;
  final DateTime? closedAt;
  final int? pnl;
  factory FnoOpportunityAudit.parse(Object? raw){
    if(raw is! Map<String,dynamic>||raw['liveMoney']!=false||
        ['symbol','strategy','researchReason','executionStatus','executionReason'].any((k)=>raw[k] is! String)||
        (raw['realizedPnlPaise']!=null&&raw['realizedPnlPaise'] is! int)){
      throw const FormatException('Invalid virtual opportunity audit');
    }
    final at=DateTime.tryParse('${raw['evaluatedAt']}');
    if(at==null)throw const FormatException('Invalid decision timestamp');
    return FnoOpportunityAudit(at,raw['symbol'] as String,raw['strategy'] as String,raw['researchReason'] as String,
        raw['executionStatus'] as String,raw['executionReason'] as String,raw['basketId'] as String?,
        DateTime.tryParse('${raw['closedAt']}'),raw['realizedPnlPaise'] as int?,raw['entryAudit'] as String?,raw['walletAudit'] as String?);
  }
}
abstract interface class MindFnoOpportunityAuditRepository {
  Future<List<FnoOpportunityAudit>> opportunityAudit(String roomId);
}

abstract interface class MindFnoEntryPauseRepository {
  Future<FnoPaperAutomationState> pauseEntries(String roomId,bool paused);
}

abstract interface class MindFnoAutoPaperRepository {
  Future<List<FnoPaperRoom>> rooms();
  Future<FnoPaperAutomationState> state(String roomId);
  Future<FnoPaperAutomationState> setEnabled(String roomId,bool enabled);
  Future<List<FnoPaperCycleEvent>> history(String roomId);
  Future<List<FnoPaperStrategyPerformance>> performance(String roomId);
}

class HttpMindFnoAutoPaperRepository implements MindFnoAutoPaperRepository, MindFnoIntelligenceRepository,
    MindFnoStrategyAnalyticsRepository, MindFnoOpenBasketRepository, MindFnoOpportunityAuditRepository, MindFnoEntryPauseRepository {
  const HttpMindFnoAutoPaperRepository(this.api);
  final AuthenticatedApiClient api;
  static String path(String id) {
    if(!RegExp(r'^[0-9a-fA-F-]{36}$').hasMatch(id)) {
      throw const FormatException('Invalid F&O PAPER room');
    }
    return '/api/customer/trading-rooms/$id/mind/fno/paper-automation';
  }

  @override
  Future<List<FnoOpportunityAudit>> opportunityAudit(String roomId) async {
    final response=await api.getJson('${path(roomId)}/opportunity-audit');
    if(response is! List||response.length>100)throw const FormatException('Invalid opportunity audit');
    return [for(final item in response)FnoOpportunityAudit.parse(item)];
  }

  @override
  Future<List<FnoOpenBasket>> openBaskets(String roomId) async {
    final response=await api.getJson('${path(roomId)}/open-baskets');
    if(response is! List)throw const FormatException('Invalid open PAPER baskets');
    return [for(final item in response)FnoOpenBasket.parse(item)];
  }

  @override
  Future<FnoStrategyAnalytics> strategyAnalytics(String roomId) async =>
    FnoStrategyAnalytics.parse(await api.getJson('${path(roomId)}/strategy-analytics'));

  @override
  Future<FnoOptionsIntelligence> intelligence() async =>
    FnoOptionsIntelligence.parse(await api.getJson('/api/customer/mind/v1/fno-intelligence'));

  @override
  Future<List<FnoPaperRoom>> rooms() async => [
    for (final room in await HttpCustomerRoomRepository(api).list())
      if(room.mode=='PAPER' && room.status=='PAPER_FUNDED' &&
          room.marketScope=='FNO' &&
          const ['Intraday','Swing'].contains(room.focus))
        FnoPaperRoom(room.id,room.name,focus:room.focus),
  ];

  @override
  Future<FnoPaperAutomationState> state(String roomId) async =>
    FnoPaperAutomationState.parse(await api.getJson(path(roomId)));

  @override
  Future<FnoPaperAutomationState> pauseEntries(String roomId,bool paused) async =>
    FnoPaperAutomationState.parse(await api.postJson(
        '${path(roomId)}/entry-pause',body:{'paused':paused}));

  @override
  Future<FnoPaperAutomationState> setEnabled(String roomId,bool enabled) async =>
    FnoPaperAutomationState.parse(await api.postJson(
        '${path(roomId)}/control',body:{'enabled':enabled}));

  @override
  Future<List<FnoPaperCycleEvent>> history(String roomId) async {
    final response=await api.getJson('${path(roomId)}/history');
    if(response is! List)throw const FormatException('Invalid F&O PAPER history');
    return [for(final item in response)FnoPaperCycleEvent.parse(item)];
  }
  @override
  Future<List<FnoPaperStrategyPerformance>> performance(String roomId) async {
    final response=await api.getJson('${path(roomId)}/performance');
    if(response is! List)throw const FormatException('Invalid PAPER strategy performance');
    return [for(final item in response)FnoPaperStrategyPerformance.parse(item)];
  }
}
