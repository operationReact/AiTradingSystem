import 'dart:async';

import 'package:flutter/material.dart';

/// Shown in a LIVE room when the server reports BROKER_NOT_CONNECTED.
///
/// Broker sessions are held by the server and are cleared when the service
/// restarts or a connection expires, so this is an expected state that needs
/// the customer to authorize again. The action opens authorization for the
/// broker selected for this room. Reconnecting never places an order.
class MintTickBrokerReconnectPanel extends StatelessWidget {
  const MintTickBrokerReconnectPanel({
    required this.selectedBroker,
    required this.onReconnect,
    required this.onRefresh,
    super.key,
  });

  /// 'ANGEL_ONE', 'UPSTOX', or null when no broker is assigned to the room.
  final String? selectedBroker;

  /// Opens authorization for [selectedBroker]. Null hides the action.
  final Future<void> Function(String broker)? onReconnect;

  /// Reloads readiness and capability after the customer has authorized.
  final Future<void> Function() onRefresh;

  static String brokerName(String broker) =>
      broker == 'UPSTOX' ? 'Upstox' : 'Angel One';

  static String actionLabel(String broker) =>
      broker == 'UPSTOX' ? 'Authorize Upstox' : 'Reconnect Angel One';

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final broker = selectedBroker;
    final reconnect = onReconnect;
    final hasBroker = broker == 'ANGEL_ONE' || broker == 'UPSTOX';
    final title = broker != null && hasBroker
        ? 'Reconnect ${brokerName(broker)} to enable live orders'
        : 'Choose a broker for this room to enable live orders';
    const body = 'Broker sessions end when MintTick restarts or when the '
        'connection expires. Reconnecting only refreshes broker access. No '
        'order is placed.';

    return Semantics(
      container: true,
      liveRegion: true,
      label: '$title. $body',
      child: Container(
        key: const ValueKey('broker-reconnect-panel'),
        margin: const EdgeInsets.only(top: 8),
        padding: const EdgeInsets.all(12),
        decoration: BoxDecoration(
          color: theme.colorScheme.surfaceContainerHighest,
          borderRadius: BorderRadius.circular(8),
          border: Border.all(color: theme.colorScheme.outline),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(title, style: theme.textTheme.titleSmall),
            const SizedBox(height: 4),
            Text(body, style: theme.textTheme.bodySmall),
            const SizedBox(height: 10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                if (broker != null && hasBroker && reconnect != null)
                  FilledButton(
                    key: const ValueKey('broker-reconnect-action'),
                    onPressed: () => unawaited(reconnect(broker)),
                    child: Text(actionLabel(broker)),
                  ),
                OutlinedButton(
                  key: const ValueKey('broker-refresh-action'),
                  onPressed: () => onRefresh(),
                  child: const Text('I have reconnected: refresh status'),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
