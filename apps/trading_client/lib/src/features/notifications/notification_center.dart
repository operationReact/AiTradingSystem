import 'dart:async';
import 'package:flutter/material.dart';
import 'notification_repository.dart';
import 'push_registration.dart';

class MintNotificationCenter extends StatefulWidget {
  const MintNotificationCenter({super.key,required this.repository,required this.push,required this.openItem});
  final MintNotificationRepository repository;
  final MintPushRegistration push;
  final ValueChanged<String> openItem;
  @override State<MintNotificationCenter> createState()=>_MintNotificationCenterState();
}
class _MintNotificationCenterState extends State<MintNotificationCenter> with WidgetsBindingObserver {
  final _search=TextEditingController();
  List<MintNotification>? _items;
  String _engine='';
  bool _unreadOnly=false,_loading=false,_error=false,_more=false;
  int _unread=0,_generation=0;
  Timer? _debounce,_refresh;
  @override void initState(){super.initState();WidgetsBinding.instance.addObserver(this);unawaited(_load());_refresh=Timer.periodic(const Duration(seconds:20),(_){if(mounted&&ModalRoute.of(context)?.isCurrent==true&&!_loading&&(_items?.length??0)<=50)unawaited(_load());});}
  @override void dispose(){WidgetsBinding.instance.removeObserver(this);_search.dispose();_debounce?.cancel();_refresh?.cancel();super.dispose();}
  @override void didChangeAppLifecycleState(AppLifecycleState state){if(state==AppLifecycleState.resumed)unawaited(_load());}
  Future<void> _load({bool append=false})async{
    final generation=++_generation;
    setState(()=>_loading=true);
    try{
      final p=await widget.repository.list(search:_search.text.trim(),engine:_engine,unread:_unreadOnly,offset:append?(_items?.length??0):0);
      if(!mounted||generation!=_generation)return;
      setState((){_items=append?[...?_items,...p.items]:p.items;_unread=p.unread;_more=p.items.length==50;_error=false;});
    }catch(_){if(mounted&&generation==_generation)setState(()=>_error=true);}
    finally{if(mounted&&generation==_generation)setState(()=>_loading=false);}
  }
  Future<void> _allRead()async{
    try{await widget.repository.readAll();await _load();}catch(_){if(mounted)ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content:Text('Read status could not be saved.')));}
  }
  @override Widget build(BuildContext context){
    final theme=Theme.of(context);
    return Scaffold(appBar:AppBar(title:Text('Notifications${_unread>0?' · $_unread':''}'),actions:[
      IconButton(tooltip:'Notification preferences',icon:const Icon(Icons.tune_rounded),onPressed:()=>Navigator.of(context).push(MaterialPageRoute<void>(builder:(_)=>MintNotificationPreferences(repository:widget.repository,push:widget.push)))),
      IconButton(tooltip:'Mark all as read',icon:const Icon(Icons.done_all),onPressed:_unread>0?_allRead:null),
    ]),body:Column(children:[
      Padding(padding:const EdgeInsets.fromLTRB(16,8,16,4),child:TextField(controller:_search,maxLength:100,decoration:const InputDecoration(prefixIcon:Icon(Icons.search),hintText:'Search notifications',counterText:''),
        onChanged:(_){_debounce?.cancel();++_generation;_debounce=Timer(const Duration(milliseconds:350),()=>unawaited(_load()));})),
      Padding(padding:const EdgeInsets.symmetric(horizontal:16),child:Row(children:[
        Expanded(child:DropdownButton<String>(value:_engine,isExpanded:true,items:[const DropdownMenuItem(value:'',child:Text('All engines')),for(final e in notificationEngines)DropdownMenuItem(value:e,child:Text(notificationLabel(e)))],
          onChanged:(v){setState(()=>_engine=v??'');unawaited(_load());})),
        const SizedBox(width:12),FilterChip(label:const Text('Unread'),selected:_unreadOnly,onSelected:(v){setState(()=>_unreadOnly=v);unawaited(_load());}),
      ])),
      if(_error)MaterialBanner(content:const Text('Could not refresh. Showing last available data.'),actions:[TextButton(onPressed:()=>_load(),child:const Text('Retry'))]),
      if(_items==null&&_loading)const Expanded(child:Center(child:CircularProgressIndicator()))
      else Expanded(child:RefreshIndicator(onRefresh:()=>_load(),child:ListView.builder(physics:const AlwaysScrollableScrollPhysics(),padding:const EdgeInsets.all(12),itemCount:(_items?.length??0)+1,itemBuilder:(context,i){
        if(i==(_items?.length??0))return _more?TextButton(onPressed:_loading?null:()=>_load(append:true),child:const Text('Load more')):(_items?.isEmpty??true)?const Padding(padding:EdgeInsets.all(32),child:Center(child:Text('No notifications found.'))):const SizedBox(height:8);
        final n=_items![i];final alert=n.kind=='SYSTEM';
        return Card(margin:const EdgeInsets.only(bottom:8),child:ListTile(
          leading:CircleAvatar(backgroundColor:theme.colorScheme.surfaceContainerHighest,child:Icon(alert?Icons.warning_amber_rounded:n.kind=='EXIT'?Icons.check_circle_outline:Icons.notifications_none,color:alert?theme.colorScheme.error:theme.colorScheme.primary)),
          title:Text(n.title,style:TextStyle(fontWeight:n.read?FontWeight.w500:FontWeight.w700)),
          subtitle:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[Text(n.message,maxLines:2,overflow:TextOverflow.ellipsis),const SizedBox(height:4),Text('${notificationLabel(n.engine)} · ${_time(n.occurredAt)}',style:theme.textTheme.labelSmall)]),
          trailing:n.read?const Icon(Icons.chevron_right):Icon(Icons.circle,size:9,color:theme.colorScheme.primary),
          onTap:(){widget.openItem(n.id);},
        ));
      }))),
    ]));
  }
}
String _time(DateTime value){final d=value.toLocal();return '${d.day}/${d.month} ${d.hour.toString().padLeft(2,'0')}:${d.minute.toString().padLeft(2,'0')}';}

class MintNotificationDetail extends StatefulWidget{
  const MintNotificationDetail({super.key,required this.id,required this.repository,required this.openMind,required this.openRoom});
  final String id;
  final MintNotificationRepository repository;
  final VoidCallback openMind;
  final ValueChanged<String> openRoom;
  @override State<MintNotificationDetail> createState()=>_MintNotificationDetailState();
}
class _MintNotificationDetailState extends State<MintNotificationDetail>{
  MintNotification? _item;bool _failed=false,_checking=false;
  String? _validation;
  @override void initState(){super.initState();unawaited(_load());}
  Future<void> _load()async{
    try{final n=await widget.repository.detail(widget.id);if(!mounted)return;setState(()=>_item=n);await widget.repository.read(n.id);}
    catch(_){if(mounted)setState(()=>_failed=true);}
  }
  Future<void> _recheck()async{
    setState(()=>_checking=true);
    try{final r=await widget.repository.recheck(_item!);if(mounted)setState(()=>_validation=[r['state']?.toString().replaceAll('_',' ')??'Revalidation complete',if(r['explanation'] is String)r['explanation'] as String].join(' · '));}
    catch(_){if(mounted)setState(()=>_validation='Could not verify current research.');}
    finally{if(mounted)setState(()=>_checking=false);}
  }
  @override Widget build(BuildContext context){
    final n=_item;
    return Scaffold(appBar:AppBar(title:const Text('Notification')),body:n==null?Center(child:_failed?const Text('Notification unavailable for this account.'):const CircularProgressIndicator()):ListView(padding:const EdgeInsets.all(16),children:[
      Text(notificationLabel(n.engine),style:Theme.of(context).textTheme.labelLarge),
      const SizedBox(height:8),Text(n.title,style:Theme.of(context).textTheme.headlineSmall),const SizedBox(height:8),
      Text(_time(n.occurredAt)),const SizedBox(height:16),Text(n.message),const SizedBox(height:16),
      if(n.kind=='OPPORTUNITY'&&n.symbol!=null&&n.strategy!=null&&n.sourceAt!=null)...[
        OutlinedButton(onPressed:_checking?null:_recheck,child:Text(_checking?'Validating…':'Revalidate opportunity')),
        if(_validation!=null)Text(_validation!),
      ],
      if(n.roomId!=null)FilledButton(onPressed:()=>widget.openRoom(n.roomId!),child:const Text('Open trading room')),
      OutlinedButton(onPressed:widget.openMind,child:const Text('Open Mind')),
    ]));
  }
}

class MintNotificationPreferences extends StatefulWidget{
  const MintNotificationPreferences({super.key,required this.repository,required this.push});
  final MintNotificationRepository repository;final MintPushRegistration push;
  @override State<MintNotificationPreferences> createState()=>_MintNotificationPreferencesState();
}
class _MintNotificationPreferencesState extends State<MintNotificationPreferences>{
  NotificationSettings? _state;bool _saving=false,_failed=false;String? _notice;
  Map<String,dynamic>? _delivery;
  @override void initState(){super.initState();unawaited(_load());}
  Future<void> _load()async{try{final s=await widget.repository.settings();if(mounted)setState(()=>_state=s);await _loadDelivery();}catch(_){if(mounted)setState(()=>_failed=true);}}
  Future<void> _loadDelivery()async{try{final d=await widget.repository.deliveryStatus();if(mounted)setState(()=>_delivery=d);}catch(_){}}
  Future<void> _save(NotificationSettings s,{bool permission=false})async{
    if(_saving)return;setState(()=>_saving=true);
    try{
      if(!s.push)await widget.push.disable();
      final saved=await widget.repository.save(s);
      if(mounted)setState(()=>_state=saved);
      if(permission&&s.push){
        final ok=await widget.push.enable(requestPermission:true);
        if(mounted)setState(()=>_notice=ok?'Device registered. Delivery requires configured server push.':'Device push permission or Firebase setup unavailable. Inbox remains available.');
      }
      await _loadDelivery();
    }catch(_){if(mounted)setState(()=>_notice='Change could not be confirmed. Refresh before retrying.');}
    finally{if(mounted)setState(()=>_saving=false);}
  }
  @override Widget build(BuildContext context){
    final s=_state;
    return Scaffold(appBar:AppBar(title:const Text('Notification preferences')),body:s==null?Center(child:_failed?TextButton(onPressed:_load,child:const Text('Retry')):const CircularProgressIndicator()):ListView(padding:const EdgeInsets.all(12),children:[
      SwitchListTile(title:const Text('Push notifications'),subtitle:Text(widget.push.configured?'Receive alerts when the app is closed.':'Firebase is not configured for this build. Inbox still works.'),value:s.push,onChanged:_saving||!widget.push.configured?null:(v)=>_save(s.copy(push:v),permission:v)),
      if(_delivery!=null)ListTile(dense:true,title:Text(_delivery!['configured']==true?'Server push configured':'Server push not configured'),
        subtitle:Text("${_delivery!['registeredDevices']} registered device(s) · ${_delivery!['providerAccepted']} provider accepted · ${_delivery!['failed']} failed (24h)"),
        trailing:IconButton(tooltip:'Refresh delivery status',icon:const Icon(Icons.refresh),onPressed:_loadDelivery)),
      if(s.push&&widget.push.configured)TextButton(onPressed:_saving?null:()=>_save(s,permission:true),child:const Text('Enable on this device')),
      SwitchListTile(title:const Text('Show trade details on lock screen'),subtitle:const Text('Off keeps push messages private. Details are always available in the signed-in inbox.'),value:s.details,onChanged:_saving?null:(v)=>_save(s.copy(details:v))),
      if(_notice!=null)Padding(padding:const EdgeInsets.all(12),child:Text(_notice!)),
      const ListTile(title:Text('Push by engine')),
      for(final e in notificationEngines)CheckboxListTile(dense:true,title:Text(notificationLabel(e)),value:s.engines.contains(e),onChanged:_saving?null:(v){final next={...s.engines};v==true?next.add(e):next.remove(e);_save(s.copy(engines:next));}),
      const ListTile(title:Text('Push by event')),
      for(final k in notificationKinds)CheckboxListTile(dense:true,title:Text(notificationLabel(k)),value:s.kinds.contains(k),onChanged:_saving?null:(v){final next={...s.kinds};v==true?next.add(k):next.remove(k);_save(s.copy(kinds:next));}),
    ]));
  }
}
