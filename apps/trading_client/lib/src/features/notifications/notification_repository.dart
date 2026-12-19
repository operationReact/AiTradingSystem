import '../../data/authenticated_api_client.dart';

const notificationEngines=['EQUITY_INTRADAY','EQUITY_SWING','EQUITY_POSITIONAL','OPTIONS_INTRADAY','OPTIONS_POSITIONAL','FUTURES_INTRADAY','FUTURES_POSITIONAL','MULTIBAGGER','SYSTEM'];
const notificationKinds=['OPPORTUNITY','ENTRY','ADJUST','EXIT','MARKET','SYSTEM','DAILY'];

String notificationLabel(String code)=>switch(code){
  'EQUITY_INTRADAY'=>'Equity intraday','EQUITY_SWING'=>'Equity swing','EQUITY_POSITIONAL'=>'Equity positional',
  'OPTIONS_INTRADAY'=>'Options intraday','OPTIONS_POSITIONAL'=>'Options positional','FUTURES_INTRADAY'=>'Futures intraday',
  'FUTURES_POSITIONAL'=>'Futures positional','MULTIBAGGER'=>'Multibagger','SYSTEM'=>'System alerts',
  'OPPORTUNITY'=>'Opportunities','ENTRY'=>'Entries','ADJUST'=>'Adjustments','EXIT'=>'Exits','MARKET'=>'Market intelligence','DAILY'=>'Daily results',_=>code,
};

class MintNotification {
  MintNotification(Map<String,dynamic> j):id=j['id'] as String,engine=j['engine'] as String,kind=j['kind'] as String,
    title=j['title'] as String,message=j['message'] as String,occurredAt=DateTime.parse(j['occurredAt'] as String),
    read=j['read'] as bool,roomId=j['roomId'] as String?,entityId=j['entityId'] as String?,
    symbol=j['symbol'] as String?,strategy=j['strategy'] as String?,sourceAt=j['sourceAt'] as String?;
  final String id,engine,kind,title,message;
  final DateTime occurredAt;
  final bool read;
  final String? roomId,entityId,symbol,strategy,sourceAt;
}
class NotificationPage {
  NotificationPage(Map<String,dynamic> j):items=(j['items'] as List).map((x)=>MintNotification(x as Map<String,dynamic>)).toList(),unread=j['unread'] as int;
  final List<MintNotification> items;
  final int unread;
}
class NotificationSettings {
  NotificationSettings({required this.push,required this.details,required this.engines,required this.kinds});
  factory NotificationSettings.parse(Map<String,dynamic> j)=>NotificationSettings(push:j['pushEnabled'] as bool,details:j['detailEnabled'] as bool,
    engines:(j['engines'] as List).cast<String>().toSet(),kinds:(j['kinds'] as List).cast<String>().toSet());
  final bool push,details;
  final Set<String> engines,kinds;
  Map<String,Object> toJson()=>{'pushEnabled':push,'detailEnabled':details,'engines':engines.toList(),'kinds':kinds.toList()};
  NotificationSettings copy({bool? push,bool? details,Set<String>? engines,Set<String>? kinds})=>NotificationSettings(push:push??this.push,details:details??this.details,engines:engines??this.engines,kinds:kinds??this.kinds);
}
class MintNotificationRepository {
  MintNotificationRepository(this.api);
  final AuthenticatedApiClient api;
  static const path='/api/customer/notifications';
  Future<NotificationPage> list({String search='',String engine='',bool unread=false,int offset=0})async=>NotificationPage(
      (await api.getJson(path,query:{'search':search,'engine':engine,'unread':'$unread','offset':'$offset'})) as Map<String,dynamic>);
  Future<MintNotification> detail(String id)async=>MintNotification((await api.getJson('$path/$id')) as Map<String,dynamic>);
  Future<void> read(String id)async {await api.postJson('$path/$id/read');}
  Future<void> readAll()async {await api.postJson('$path/read-all');}
  Future<Map<String,dynamic>> deliveryStatus()async=>(await api.getJson('$path/delivery-status')) as Map<String,dynamic>;
  Future<NotificationSettings> settings()async=>NotificationSettings.parse((await api.getJson('$path/settings')) as Map<String,dynamic>);
  Future<NotificationSettings> save(NotificationSettings s)async=>NotificationSettings.parse((await api.putJson('$path/settings',body:s.toJson())) as Map<String,dynamic>);
  Future<String> register(String token,String platform)async=>
      ((await api.postJson('$path/devices',body:{'token':token,'platform':platform})) as Map<String,dynamic>)['id'] as String;
  Future<void> revoke(String id)async {await api.deleteJson('$path/devices/$id');}
  Future<Map<String,dynamic>> recheck(MintNotification n)async=>
    (await api.getJson('/api/customer/mind/v1/analysis/overview/recheck',query:{
      'engine':n.engine,'symbol':n.symbol,'strategy':n.strategy,'evaluatedAt':n.sourceAt,
    })) as Map<String,dynamic>;
}
