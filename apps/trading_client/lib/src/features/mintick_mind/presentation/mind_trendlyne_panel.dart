import 'package:flutter/material.dart';
import 'mind_widgets.dart';

/// Owner-only local quota evidence. Missing/error results never display zero.
class MindTrendlynePanel extends StatefulWidget {
  const MindTrendlynePanel({required this.load, this.verify, super.key});
  final Future<Object?> Function() load;
  final Future<Object?> Function()? verify;
  @override
  State<MindTrendlynePanel> createState() => _MindTrendlynePanelState();
}

class _MindTrendlynePanelState extends State<MindTrendlynePanel> {
  late Future<Object?> _pending;
  bool _verifying = false;
  String? _verificationMessage;

  Future<void> _verify() async {
    if (_verifying || widget.verify == null) return;
    setState(() { _verifying = true; _verificationMessage = null; });
    String message;
    try {
      final receipt = await widget.verify!().timeout(const Duration(seconds: 60));
      message = receipt is Map<String, dynamic> && receipt['numericResponseVerified'] == true && receipt['state'] == 'NUMERIC_RESPONSE_VERIFIED'
          ? 'Provider numeric response verified' : 'Provider response not verified';
    } catch (_) {
      message = 'Verification unavailable; refresh status before retrying';
    }
    if (!mounted) return;
    setState(() { _verifying = false; _verificationMessage = message; _pending = _load(); });
  }
  @override
  void initState() {
    super.initState();
    _pending = _load();
  }

  Future<Object?> _load() async =>
      await widget.load().timeout(const Duration(seconds: 10));

  @override
  Widget build(BuildContext context) => FutureBuilder<Object?>(
    future: _pending,
    builder: (context, snap) {
      final raw = snap.data;
      final data = snap.connectionState == ConnectionState.done &&
          !snap.hasError && raw is Map<String, dynamic> &&
          raw['usageScope'] == 'MINTTICK_LOCAL_ROLLING' &&
          raw['state'] is String ? raw : null;
      String count(String key) {
        final value = data?[key];
        return value is int && value >= 0 ? '$value' : '—';
      }
      final state = switch (data?['state']) {
        'DISABLED' => 'Disabled',
        'NO_ALLOCATION' => 'No local allocation',
        'QUOTA_EXHAUSTED' => 'Local quota exhausted',
        'LEDGER_UNAVAILABLE' => 'Quota ledger unavailable',
        'CONNECTIVITY_UNVERIFIED' => 'Connectivity unverified',
        'CONNECTIVITY_VERIFIED' => data?['providerConnectivityVerified'] == true
            ? 'Recent response verified' : 'Connectivity unverified',
        _ => 'Status unavailable',
      };
      final loading = snap.connectionState != ConnectionState.done;
      final plan = data?['plan'];
      const muted = MindPalette.muted;
      const text = MindPalette.text;
      return Container(
        key: const ValueKey('mind-trendlyne-panel'),
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: MindPalette.card,
          border: Border.all(color: MindPalette.border),
          borderRadius: BorderRadius.circular(16),
        ),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            const Icon(Icons.hub_outlined, color: MindPalette.mint),
            const SizedBox(width: 8),
            const Expanded(child: Text('Trendlyne research',
                style: TextStyle(color: text, fontWeight: FontWeight.w800, fontSize: 16))),
            IconButton(
              tooltip: 'Refresh Trendlyne status',
              onPressed: loading ? null : () => setState(() { _pending = _load(); }),
              icon: const Icon(Icons.refresh, color: muted),
            ),
          ]),
          Text(loading ? 'Loading owner status…' : state,
              style: const TextStyle(color: MindPalette.yellow, fontWeight: FontWeight.w700)),
          if (!loading && data == null)
            const Text('Owner status is unavailable. No usage or connection is verified.',
                style: TextStyle(color: muted)),
          if (data != null) ...[
            const SizedBox(height: 8),
            Text('Plan: ${plan == 'PRO' || plan == 'MAX' ? plan : '—'}',
                style: const TextStyle(color: text)),
            Text(data['providerConnectivityVerified'] == true
                ? 'Recent numeric provider response verified (not data freshness)'
                : 'Provider connectivity not verified',
                style: const TextStyle(color: muted)),
            const SizedBox(height: 8),
            for (final entry in <(String,String)>[
              ('Reserved / 24h', "${count('reserved24h')} / ${count('dailyAllocation')}"),
              ('Reserved / 31d', "${count('reserved31d')} / ${count('monthlyAllocation')}"),
              ('Remaining local calls', count('remainingLocalCalls')),
            ])
              Padding(padding: const EdgeInsets.symmetric(vertical: 4),
                child: Row(children: [
                  Expanded(child: Text(entry.$1, style: const TextStyle(color: muted))),
                  Text(entry.$2, style: const TextStyle(color: text, fontWeight: FontWeight.w700)),
                ])),
            if (widget.verify != null) ...[
              const SizedBox(height: 8),
              OutlinedButton(
                onPressed: _verifying || loading || data['enabled'] != true ||
                    data['remainingLocalCalls'] is! int || (data['remainingLocalCalls'] as int) <= 0
                    ? null : _verify,
                child: Text(_verifying ? 'Verifying…' : 'Verify provider (up to 1 call)'),
              ),
              if (_verificationMessage != null)
                Text(_verificationMessage!, style: const TextStyle(color: muted)),
            ],
            const Text('MintTick-local rolling reservations, not the provider account balance.',
                style: TextStyle(color: muted, fontSize: 11)),
          ],
        ]),
      );
    },
  );
}
