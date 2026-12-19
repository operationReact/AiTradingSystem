import 'dart:async';
import 'dart:convert';
import 'package:firebase_core/firebase_core.dart';
import 'package:firebase_messaging/firebase_messaging.dart';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'notification_repository.dart';

/// Opt-in per customer. Firebase config contains public project identifiers,
/// never server service-account credentials. Unconfigured builds retain inbox.
class MintPushRegistration {
  MintPushRegistration(this.repository,{required this.active,required this.onOpen,required this.onForeground});
  final MintNotificationRepository repository;
  final bool Function() active;
  final void Function(String) onOpen,onForeground;
  static const _deviceKey='minttick.push.device.v1';
  static const _config=String.fromEnvironment('MINTTICK_FIREBASE_OPTIONS');
  static const _vapid=String.fromEnvironment('MINTTICK_FIREBASE_VAPID_KEY');
  static final _id=RegExp(r'^[0-9a-fA-F-]{36}$');
  StreamSubscription<String>? _tokens;
  StreamSubscription<RemoteMessage>? _messages,_opened;
  bool _disposed=false,_accept=false;
  int _generation=0;
  bool get configured=>_config.isNotEmpty&&(kIsWeb?_vapid.isNotEmpty:
    defaultTargetPlatform==TargetPlatform.android||defaultTargetPlatform==TargetPlatform.iOS);
  String get _platform=>kIsWeb?'WEB':defaultTargetPlatform==TargetPlatform.iOS?'IOS':'ANDROID';
  Future<bool> _initialize()async{
    if(!configured||_disposed)return false;
    if(Firebase.apps.isEmpty){
      final all=jsonDecode(_config) as Map<String,dynamic>;
      final p=all[_platform.toLowerCase()] as Map<String,dynamic>;
      await Firebase.initializeApp(options:FirebaseOptions(apiKey:p['apiKey'] as String,appId:p['appId'] as String,
        messagingSenderId:p['messagingSenderId'] as String,projectId:p['projectId'] as String,
        iosBundleId:p['iosBundleId'] as String?,authDomain:p['authDomain'] as String?,storageBucket:p['storageBucket'] as String?));
    }
    _messages??=FirebaseMessaging.onMessage.listen((m){final id=_messageId(m);if(id!=null&&active()&&_accept)onForeground(id);});
    _opened??=FirebaseMessaging.onMessageOpenedApp.listen((m){final id=_messageId(m);if(id!=null&&active())onOpen(id);});
    return true;
  }
  String? _messageId(RemoteMessage? m){final id=m?.data['notificationId'];return id is String&&_id.hasMatch(id)?id:null;}
  /// Restored signed-in sessions renew tokens quietly; only the settings action requests permission.
  Future<void> restore()async{
    if(!active()||_disposed)return;
    final webId=kIsWeb?Uri.base.queryParameters['minttickNotification']:null;
    if(webId!=null&&_id.hasMatch(webId))onOpen(webId);
    try{
      if(!await _initialize()||!active())return;
      final initial=kIsWeb?null:_messageId(await FirebaseMessaging.instance.getInitialMessage());
      if(initial!=null&&active())onOpen(initial);
      if((await repository.settings()).push&&active())await enable(requestPermission:false);
    }catch(_){/* Inbox still works, no false delivery claim. */}
  }
  Future<bool> enable({required bool requestPermission})async{
    if(!active()||!await _initialize())return false;
    final generation=++_generation;
    final messaging=FirebaseMessaging.instance;
    final settings=requestPermission?await messaging.requestPermission():await messaging.getNotificationSettings();
    if(settings.authorizationStatus!=AuthorizationStatus.authorized&&settings.authorizationStatus!=AuthorizationStatus.provisional)return false;
    if(!active()||generation!=_generation)return false;
    if(!kIsWeb)await messaging.setAutoInitEnabled(true);
    final token=await messaging.getToken(vapidKey:kIsWeb?_vapid:null);
    if(token==null||!active()||generation!=_generation)return false;
    await _register(token,generation);
    if(!active()||generation!=_generation)return false;
    _accept=true;
    await _tokens?.cancel();
    _tokens=messaging.onTokenRefresh.listen((next){
      if(active()&&_accept)unawaited(_register(next,generation).catchError((_){ }));
    });
    return true;
  }
  Future<void> _register(String token,int generation)async{
    if(!active()||generation!=_generation)return;
    final prefs=SharedPreferencesAsync();
    final old=await prefs.getString(_deviceKey);
    final id=await repository.register(token,_platform);
    if(!active()||generation!=_generation){try{await repository.revoke(id);}catch(_){}return;}
    if(old!=null&&old!=id)await repository.revoke(old);
    await prefs.setString(_deviceKey,id);
  }
  Future<void> disable()async{
    ++_generation;_accept=false;
    await _tokens?.cancel();_tokens=null;
    final prefs=SharedPreferencesAsync();
    final id=await prefs.getString(_deviceKey);
    if(id!=null){try{await repository.revoke(id).timeout(const Duration(seconds:3));}catch(_){}}
    if(configured&&Firebase.apps.isNotEmpty){
      try{if(!kIsWeb)await FirebaseMessaging.instance.setAutoInitEnabled(false);await FirebaseMessaging.instance.deleteToken().timeout(const Duration(seconds:3));}catch(_){}
    }
    await prefs.remove(_deviceKey);
  }
  void dispose(){_disposed=true;++_generation;_accept=false;unawaited(_tokens?.cancel()??Future<void>.value());unawaited(_messages?.cancel()??Future<void>.value());unawaited(_opened?.cancel()??Future<void>.value());}
}
