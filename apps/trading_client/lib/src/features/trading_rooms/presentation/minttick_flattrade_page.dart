import 'package:flutter/material.dart';
import 'package:url_launcher/url_launcher.dart';
import '../data/customer_flattrade_repository.dart';
import 'minttick_customer_widgets.dart';

class MintTickFlattradePage extends StatefulWidget {
  const MintTickFlattradePage({required this.repository, this.launchAuthentication, super.key});
  final HttpCustomerFlattradeRepository repository;
  final Future<bool> Function(Uri)? launchAuthentication;

  @override
  State<MintTickFlattradePage> createState() => _MintTickFlattradePageState();
}

class _MintTickFlattradePageState extends State<MintTickFlattradePage>
    with WidgetsBindingObserver {
  FlattradeStatus? _status;
  bool _busy = false;
  String? _error;
  String? _section;
  Object? _data;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _run(Future<void> Function() task) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      await task();
    } catch (_) {
      if (mounted) {
        setState(() {
          _data = null;
          _error = 'Flattrade request could not be verified. Refresh or reconnect.';
        });
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _refresh() => _run(() async {
    if (mounted) setState(() { _status = null; _data = null; _section = null; });
    final status = await widget.repository.status();
    if (mounted) setState(() => _status = status);
  });

  Future<void> _connect() => _run(() async {
    final uri = await widget.repository.start();
    if (!mounted) return;
    final launched = await (widget.launchAuthentication?.call(uri) ??
        launchUrl(uri, mode: LaunchMode.externalApplication));
    if (!launched) throw StateError('Browser could not be opened');
  });

  Future<void> _disconnect() => _run(() async {
    if (mounted) setState(() { _status = null; _data = null; _section = null; });
    await widget.repository.disconnect();
    final status = await widget.repository.status();
    if (mounted) setState(() => _status = status);
  });

  Future<void> _read(String section) => _run(() async {
    if (mounted) setState(() { _section = section; _data = null; });
    final status = await widget.repository.status();
    if (mounted) setState(() => _status = status);
    if (!status.connected) return;
    final data = await widget.repository.read(section);
    if (mounted) setState(() => _data = data);
  });

  @override
  Widget build(BuildContext context) {
    final connected = _status?.connected == true;
    final data = _data;
    final rows = data is List ? data : data is Map ? [data] : const [];
    return MintTickCustomerScaffold(showHeader: false, children: [
      const SizedBox(height: 18),
      const MintTickEyebrow('MintTick / Accounts'),
      const SizedBox(height: 8),
      Text('Flattrade', style: Theme.of(context).textTheme.headlineSmall),
      const SizedBox(height: 8),
      Text(connected ? 'Connected' : _status == null ? 'Status unverified'
          : _status!.configured ? 'Not connected' : 'Broker setup required'),
      const SizedBox(height: 8),
      const Text('Sign in on the official Flattrade website, then return and refresh. '
          'Account access only; live order placement is not enabled here.'),
      if (_busy) const LinearProgressIndicator(),
      if (_error != null) Padding(
        padding: const EdgeInsets.symmetric(vertical: 8),
        child: Text(_error!),
      ),
      const SizedBox(height: 12),
      if (_status?.configured == true && !connected)
        FilledButton(onPressed: _busy ? null : _connect,
          child: const Text('Connect Flattrade')),
      OutlinedButton(onPressed: _busy ? null : _refresh,
        child: const Text('Refresh connection')),
      if (connected) ...[
        OutlinedButton(onPressed: _busy ? null : _disconnect,
          child: const Text('Disconnect')),
        const SizedBox(height: 12),
        Wrap(spacing: 8, runSpacing: 6, children: [
          for (final section in ['funds', 'holdings', 'positions', 'orders', 'trades'])
            ChoiceChip(label: Text(section), selected: _section == section,
              onSelected: _busy ? null : (_) => _read(section)),
        ]),
        if (data != null) ...[
          const SizedBox(height: 12),
          Text(_section == 'funds' ? 'Funds' : '${rows.length} records'),
          for (final row in rows.take(100))
            if (row is Map) Card(child: Padding(
              padding: const EdgeInsets.all(12),
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                for (final entry in row.entries)
                  if (entry.value is String || entry.value is num || entry.value is bool)
                    Text('${entry.key}: ${entry.value}'),
                if (row['exch_tsym'] is List)
                  for (final symbol in row['exch_tsym'] as List)
                    if (symbol is Map) Text('${symbol["exch"] ?? ""} ${symbol["tsym"] ?? ""}'),
              ]),
            )),
          if (rows.length > 100) const Text('Showing first 100 records.'),
        ],
      ],
    ]);
  }
}
