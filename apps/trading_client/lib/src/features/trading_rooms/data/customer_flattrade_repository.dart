import '../../../data/authenticated_api_client.dart';

class FlattradeStatus {
  const FlattradeStatus(this.configured, this.connected, this.expiresAt);
  final bool configured;
  final bool connected;
  final DateTime? expiresAt;

  factory FlattradeStatus.fromJson(Object? raw) {
    if (raw is! Map<String, dynamic> ||
        raw['configured'] is! bool || raw['connected'] is! bool ||
        raw['liveExecutionEnabled'] != false) {
      throw const FormatException('Invalid Flattrade status');
    }
    final connected = raw['connected'] as bool;
    final configured = raw['configured'] as bool;
    final expiry = raw['expiresAt'] is String
        ? DateTime.tryParse(raw['expiresAt'] as String) : null;
    if (connected && (!configured || expiry == null)) {
      throw const FormatException('Invalid Flattrade session');
    }
    return FlattradeStatus(configured, connected, expiry);
  }
}

class HttpCustomerFlattradeRepository {
  HttpCustomerFlattradeRepository(this.api);
  final AuthenticatedApiClient api;
  static const root = '/api/customer/brokers/flattrade';

  Future<FlattradeStatus> status() async =>
      FlattradeStatus.fromJson(await api.getJson('$root/status'));

  static Uri validateLaunch(Uri base, Object? raw) {
    if (raw is! Map<String, dynamic> || raw['launchPath'] is! String) {
      throw const FormatException('Invalid Flattrade login link');
    }
    final path = Uri.parse(raw['launchPath'] as String);
    final fields = path.queryParametersAll;
    if (base.scheme != 'https' || base.host.isEmpty ||
        path.hasScheme || path.hasAuthority || path.hasFragment ||
        path.path != '$root/launch' ||
        fields.length != 1 || fields['ticket']?.length != 1 ||
        !RegExp(r'^[A-Za-z0-9_-]{43}$').hasMatch(fields['ticket']!.single)) {
      throw const FormatException('Untrusted Flattrade login link');
    }
    return base.resolveUri(path);
  }

  Future<Uri> start() async => validateLaunch(
      api.baseUri, await api.postJson('$root/start'));

  Future<void> disconnect() async {
    await api.postJson('$root/disconnect');
  }

  Future<Object?> read(String section) async {
    if (!{'funds', 'holdings', 'positions', 'orders', 'trades'}.contains(section)) {
      throw ArgumentError('Unsupported Flattrade account section');
    }
    final data = await api.getJson('$root/$section');
    if (section == 'funds' ? data is! Map<String, dynamic>
        : data is! List || data.any((row) => row is! Map<String, dynamic>)) {
      throw const FormatException('Invalid Flattrade account response');
    }
    return data;
  }
}
