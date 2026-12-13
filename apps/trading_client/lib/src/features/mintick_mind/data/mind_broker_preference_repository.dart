import '../../../data/authenticated_api_client.dart';

class MindBrokerPreference {
  const MindBrokerPreference(this.defaultBroker, this.flattradeEnabled,
      this.angelOneEnabled, this.upstoxEnabled);
  final String defaultBroker;
  final bool flattradeEnabled, angelOneEnabled, upstoxEnabled;
  static const brokers = ['FLATTRADE', 'ANGEL_ONE', 'UPSTOX'];

  bool enabled(String broker) => switch (broker) {
    'FLATTRADE' => flattradeEnabled,
    'ANGEL_ONE' => angelOneEnabled,
    'UPSTOX' => upstoxEnabled,
    _ => false,
  };

  Map<String, Object> toJson() => {
    'defaultBroker': defaultBroker,
    'flattradeEnabled': flattradeEnabled,
    'angelOneEnabled': angelOneEnabled,
    'upstoxEnabled': upstoxEnabled,
  };

  MindBrokerPreference toggle(String broker, bool on) => MindBrokerPreference(
      !on && defaultBroker == broker ? 'NONE' : defaultBroker,
      broker == 'FLATTRADE' ? on : flattradeEnabled,
      broker == 'ANGEL_ONE' ? on : angelOneEnabled,
      broker == 'UPSTOX' ? on : upstoxEnabled);

  MindBrokerPreference select(String broker) => MindBrokerPreference(
      broker, flattradeEnabled, angelOneEnabled, upstoxEnabled);

  factory MindBrokerPreference.decode(Object? raw) {
    if (raw is! Map || raw['defaultBroker'] is! String ||
        raw['flattradeEnabled'] is! bool || raw['angelOneEnabled'] is! bool ||
        raw['upstoxEnabled'] is! bool) {
      throw const FormatException('Invalid Mind broker preference');
    }
    final p = MindBrokerPreference(raw['defaultBroker'] as String,
      raw['flattradeEnabled'] as bool, raw['angelOneEnabled'] as bool,
      raw['upstoxEnabled'] as bool);
    if (p.defaultBroker != 'NONE' && !p.enabled(p.defaultBroker)) {
      throw const FormatException('Invalid Mind broker selection');
    }
    return p;
  }
}

class MindBrokerContext {
  const MindBrokerContext(this.broker, this.status, this.holdingsCount);
  final String broker, status;
  final int? holdingsCount;
  factory MindBrokerContext.decode(Object? raw) {
    if (raw is! Map || raw['broker'] is! String || raw['status'] is! String ||
        raw['executionAuthorized'] != false ||
        (raw['holdingsCount'] != null && raw['holdingsCount'] is! int)) {
      throw const FormatException('Invalid Mind account context');
    }
    return MindBrokerContext(raw['broker'] as String, raw['status'] as String,
      raw['holdingsCount'] as int?);
  }
}

class MindExecutionRouting {
  const MindExecutionRouting(this.selectedBroker, this.tradingMode,
      this.executionMode, this.destination, this.fundedIntradayPaperRooms);
  final String selectedBroker, tradingMode, executionMode, destination;
  final int fundedIntradayPaperRooms;
  factory MindExecutionRouting.decode(Object? raw) {
    if (raw is! Map || raw['selectedBroker'] is! String ||
        raw['tradingMode'] is! String || raw['executionMode'] is! String ||
        raw['destination'] is! String ||
        raw['fundedIntradayPaperRooms'] is! int ||
        raw['automaticBrokerFallback'] != false ||
        raw['orderDispatchAuthorized'] != false) {
      throw const FormatException('Invalid Mind routing status');
    }
    return MindExecutionRouting(raw['selectedBroker'] as String,
        raw['tradingMode'] as String, raw['executionMode'] as String,
        raw['destination'] as String, raw['fundedIntradayPaperRooms'] as int);
  }
}

class HttpMindBrokerPreferenceRepository {
  const HttpMindBrokerPreferenceRepository(this.api);
  final AuthenticatedApiClient api;
  static const root = '/api/customer/mind/v1';
  Future<MindBrokerPreference> load() async =>
      MindBrokerPreference.decode(await api.getJson('$root/broker-preference'));
  Future<MindBrokerPreference> save(MindBrokerPreference p) async =>
      MindBrokerPreference.decode(await api.postJson('$root/broker-preference', body:p.toJson()));
  Future<MindExecutionRouting> routing() async =>
      MindExecutionRouting.decode(await api.getJson('$root/execution-routing'));
  Future<MindBrokerContext> context() async =>
      MindBrokerContext.decode(await api.getJson('$root/broker-context'));
}
