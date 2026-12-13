import 'package:flutter/material.dart';
import '../data/mind_broker_preference_repository.dart';

class MindBrokerSettingsPanel extends StatefulWidget {
  const MindBrokerSettingsPanel({required this.repository, super.key});
  final HttpMindBrokerPreferenceRepository repository;
  @override
  State<MindBrokerSettingsPanel> createState() => _MindBrokerSettingsPanelState();
}

class _MindBrokerSettingsPanelState extends State<MindBrokerSettingsPanel> {
  MindBrokerPreference? _preference;
  MindBrokerContext? _context;
  MindExecutionRouting? _routing;
  bool _busy = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _load();
  }

  String _name(String broker) => switch (broker) {
    'FLATTRADE' => 'Flattrade', 'ANGEL_ONE' => 'Angel One',
    'UPSTOX' => 'Upstox', _ => 'None',
  };

  Future<void> _run(Future<void> Function() action) async {
    if (_busy) return;
    setState(() { _busy=true; _error=null; });
    try {
      await action();
    } catch (_) {
      if (mounted) setState(() => _error='Account settings could not be verified. Retry.');
    } finally {
      if (mounted) setState(() => _busy=false);
    }
  }

  Future<void> _load() => _run(() async {
    final p=await widget.repository.load();
    if (mounted) setState(() { _preference=p; _context=null; _routing=null; });
  });

  Future<void> _save(MindBrokerPreference p) => _run(() async {
    final saved=await widget.repository.save(p);
    if (mounted) setState(() { _preference=saved; _context=null; _routing=null; });
  });

  Future<void> _verify() => _run(() async {
    if (mounted) setState(() => _context=null);
    final result=await widget.repository.context();
    if (mounted) {
      setState(() {
        if (result.broker == _preference?.defaultBroker) {
          _context=result;
        } else {
          _error='Account preference changed. Refresh settings.';
        }
      });
    }
  });

  Future<void> _checkRouting() => _run(() async {
    if (mounted) setState(() => _routing=null);
    final result=await widget.repository.routing();
    if (mounted) {
      setState(() {
        if (result.selectedBroker == _preference?.defaultBroker) {
          _routing=result;
        } else {
          _error='Account preference changed. Refresh settings.';
        }
      });
    }
  });

  @override
  Widget build(BuildContext context) {
    final p=_preference, verified=_context;
    return Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      Text('Mind trading account',style:Theme.of(context).textTheme.titleMedium),
      const Text('Choose which connected account Mind may read. No automatic broker fallback or order authorization.'),
      if (_busy) const LinearProgressIndicator(),
      if (_error != null) Text(_error!,style:TextStyle(color:Theme.of(context).colorScheme.error)),
      if (p != null) ...[
        for (final broker in MindBrokerPreference.brokers)
          SwitchListTile.adaptive(
            dense:true, contentPadding:EdgeInsets.zero,
            key:ValueKey('mind-broker-enabled-$broker'),
            title:Text(_name(broker)),
            subtitle:Text(p.defaultBroker==broker?'Default account':'Account access preference'),
            value:p.enabled(broker),
            onChanged:_busy?null:(value)=>_save(p.toggle(broker,value))),
        DropdownButton<String>(
          key:const ValueKey('mind-default-broker'),
          isExpanded:true,value:p.defaultBroker,
          items:[
            const DropdownMenuItem(value:'NONE',child:Text('No default account')),
            for(final broker in MindBrokerPreference.brokers)
              if(p.enabled(broker)) DropdownMenuItem(value:broker,child:Text('Default: ${_name(broker)}')),
          ],
          onChanged:_busy?null:(value){if(value!=null) _save(p.select(value));}),
        if (verified!=null) Text(
          verified.status=='READ_VERIFIED'
            ? '${_name(verified.broker)} · ${verified.holdingsCount} broker-reported holdings'
            : '${_name(verified.broker)} · ${verified.status.replaceAll('_',' ')}'),
        if (_routing != null) ...[
          Text('Execution route: ${_routing!.destination.replaceAll('_', ' ')}'),
          Text('${_routing!.tradingMode} · ${_routing!.executionMode} · '
              '${_routing!.fundedIntradayPaperRooms} funded intraday equity rooms'),
          const Text('Routing preview only. Order dispatch is not authorized.'),
        ],
        OutlinedButton(onPressed:_busy?null:_checkRouting,
          child:const Text('Check execution route')),
        OutlinedButton(onPressed:_busy||p.defaultBroker=='NONE'?null:_verify,
          child:const Text('Verify selected account')),
      ],
      TextButton(onPressed:_busy?null:_load,child:const Text('Refresh account settings')),
    ]);
  }
}
