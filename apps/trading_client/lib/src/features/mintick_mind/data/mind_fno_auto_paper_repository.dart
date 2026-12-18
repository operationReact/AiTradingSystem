import '../../../data/authenticated_api_client.dart';
import '../../trading_rooms/data/customer_room_repository.dart';

class FnoPaperRoom {
  const FnoPaperRoom(this.id,this.name);
  final String id,name;
}

class FnoPaperAutomationState {
  const FnoPaperAutomationState(this.enabled,this.lastStatus,this.lastReason,
      this.lastRunAt,this.nextRunAt);
  final bool enabled;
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
      time(raw['lastRunAt']),time(raw['nextRunAt']));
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
        !const {'NONE','ENTER','EXIT'}.contains(raw['action']) ||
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

class FnoOptionsIntelligence {
  const FnoOptionsIntelligence({required this.regime,required this.status,
    this.at,this.expiry,this.atmIv,this.ivRank,this.ivPercentile,this.skew,
    this.pcr,this.maxPain,this.callOiStrike,this.putOiStrike,this.vix,this.oiRows=0,
    this.totalRows=0,this.ivSessions=0});
  final String regime,status;
  final DateTime? at;
  final String? expiry;
  final num? atmIv,ivRank,ivPercentile,skew,pcr,maxPain,callOiStrike,putOiStrike,vix;
  final int oiRows,totalRows,ivSessions;
  factory FnoOptionsIntelligence.parse(Object? raw){
    if(raw is! Map<String,dynamic> || raw['liveMoney']!=false ||
        raw['regime'] is! String)throw const FormatException('Invalid options intelligence');
    final m=raw['market'];
    if(m==null)return FnoOptionsIntelligence(regime:raw['regime'] as String,status:'UNAVAILABLE');
    if(m is! Map<String,dynamic> || m['liveMoney']!=false ||
        m['status'] is! String || m['evaluatedAt'] is! String)
      throw const FormatException('Invalid market intelligence');
    final at=DateTime.tryParse(m['evaluatedAt'] as String);
    if(at==null)throw const FormatException('Invalid intelligence timestamp');
    final iv=m['normalizedIv'];
    final vix=raw['indiaVix'];
    num? value(Object? x)=>x is num && x.isFinite?x:null;
    int count(Object? x)=>x is int && x>=0?x:0;
    return FnoOptionsIntelligence(regime:raw['regime'] as String,status:m['status'] as String,
      at:at,expiry:m['expiry'] is String?m['expiry'] as String:null,
      atmIv:value(m['atmIv']),skew:value(m['putCallSkew']),pcr:value(m['sampledPcr']),
      maxPain:value(m['sampledMaxPain']),callOiStrike:value(m['maxCallOiStrike']),
      putOiStrike:value(m['maxPutOiStrike']),oiRows:count(m['completeOiStrikes']),
      totalRows:count(m['listedSampleStrikes']),ivRank:iv is Map?value(iv['rank']):null,
      ivPercentile:iv is Map?value(iv['percentile']):null,ivSessions:iv is Map?count(iv['sessions']):0,
      vix:vix is Map?value(vix['value']):null);
  }
}

/// Optional capability so existing test doubles and older clients need no new
/// mutation surface. Intelligence is a read-only authenticated snapshot.
abstract interface class MindFnoIntelligenceRepository {
  Future<FnoOptionsIntelligence> intelligence();
}

abstract interface class MindFnoAutoPaperRepository {
  Future<List<FnoPaperRoom>> rooms();
  Future<FnoPaperAutomationState> state(String roomId);
  Future<FnoPaperAutomationState> setEnabled(String roomId,bool enabled);
  Future<List<FnoPaperCycleEvent>> history(String roomId);
  Future<List<FnoPaperStrategyPerformance>> performance(String roomId);
}

class HttpMindFnoAutoPaperRepository implements MindFnoAutoPaperRepository, MindFnoIntelligenceRepository {
  const HttpMindFnoAutoPaperRepository(this.api);
  final AuthenticatedApiClient api;
  static String path(String id) {
    if(!RegExp(r'^[0-9a-fA-F-]{36}$').hasMatch(id)) {
      throw const FormatException('Invalid F&O PAPER room');
    }
    return '/api/customer/trading-rooms/$id/mind/fno/paper-automation';
  }

  @override
  Future<FnoOptionsIntelligence> intelligence() async =>
    FnoOptionsIntelligence.parse(await api.getJson('/api/customer/mind/v1/fno-intelligence'));

  @override
  Future<List<FnoPaperRoom>> rooms() async => [
    for (final room in await HttpCustomerRoomRepository(api).list())
      if(room.mode=='PAPER' && room.status=='PAPER_FUNDED' &&
          room.marketScope=='FNO' &&
          const ['Intraday','Swing'].contains(room.focus))
        FnoPaperRoom(room.id,room.name),
  ];

  @override
  Future<FnoPaperAutomationState> state(String roomId) async =>
    FnoPaperAutomationState.parse(await api.getJson(path(roomId)));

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
