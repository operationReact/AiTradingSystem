// CI-only entrypoint. Never used by the production build or distributed APK.
import 'package:flutter/material.dart';
import 'package:trading_client/src/app.dart';
import 'package:trading_client/src/data/health_repository.dart';
import 'package:trading_client/src/data/operator_session.dart';

const apiKey = String.fromEnvironment('CONNECTED_API_KEY');
const apiBase = String.fromEnvironment('API_BASE_URL');

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  if (Uri.base.host != '127.0.0.1' ||
      Uri.parse(apiBase).host != '127.0.0.1' ||
      apiKey.isEmpty) {
    throw StateError('Local CI operator-health harness only');
  }
  final session = OperatorSession();
  switch (Uri.base.queryParameters['case']) {
    case 'positive':
      session.setOperatorKey(apiKey);
    case 'negative':
      session.setOperatorKey('${apiKey}wrong');
    case 'missing':
      break;
    default:
      throw StateError('Unknown CI health case');
  }
  runApp(TradingApp(
    repositoryFactory: () => HttpHealthRepository(
      session: session, baseUri: Uri.parse(apiBase)),
    session: session,
    initialRoute: '/operations/health',
  ));
}
