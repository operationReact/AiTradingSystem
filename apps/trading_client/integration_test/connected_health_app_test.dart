import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:trading_client/src/app.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_live_command_center.dart';
import 'package:trading_client/src/data/health_repository.dart';
import 'package:trading_client/src/data/operator_session.dart';

const connectedApiBaseUrl = String.fromEnvironment('API_BASE_URL');
const connectedApiKey = String.fromEnvironment('CONNECTED_API_KEY');

Future<void> waitForFinder(WidgetTester tester, Finder finder) async {
  final deadline = DateTime.now().add(const Duration(seconds: 60));
  while (finder.evaluate().isEmpty && DateTime.now().isBefore(deadline)) {
    await tester.pump(const Duration(milliseconds: 500));
  }
  expect(finder, findsOneWidget);
}

Future<void> openSystemHealth(WidgetTester tester, OperatorSession session) async {
  await tester.pumpWidget(TradingApp(
    repositoryFactory: () => HttpHealthRepository(
      session: session, baseUri: Uri.parse(connectedApiBaseUrl)),
    session: session,
    initialRoute: '/operations/health',
  ));
  await tester.pump();
}

Future<void> disposeApp(WidgetTester tester) async {
  await tester.pumpWidget(const SizedBox.shrink());
  await tester.pump();
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('connected native health uses real authorized API and remains PAPER/LOCKED', (tester) async {
    addTearDown(() => disposeApp(tester));
    expect(connectedApiKey, isNotEmpty);
    expect(connectedApiBaseUrl, isNotEmpty);
    final session = OperatorSession()..setOperatorKey(connectedApiKey);
    await openSystemHealth(tester, session);
    await waitForFinder(tester, find.byKey(const ValueKey('health-summary')));
    expect(find.descendant(of: find.byKey(const ValueKey('health-metric-execution')),
      matching: find.text('PAPER')), findsOneWidget);
    expect(find.descendant(of: find.byKey(const ValueKey('health-metric-live-trading')),
      matching: find.text('LOCKED')), findsOneWidget);
    expect(find.textContaining(connectedApiKey), findsNothing);
  });

  testWidgets('native scanner view distinguishes waiting worker from incoming data (fixture)', (tester) async {
    addTearDown(() => disposeApp(tester));
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: MindLiveCommandCenter(
      load: () async => {'state':'STOPPED','asOf':DateTime.now().toUtc().toIso8601String(),
        'automaticResearch':{'enabled':true,'state':'WAITING_FOR_SESSION',
          'checkedAt':DateTime.now().toUtc().toIso8601String()}},
      onNavigate: (_){}, onDesignLab: (){},
    ))));
    await waitForFinder(tester, find.byKey(const ValueKey('mind-auto-research-state')));
    expect(find.text('Automatic research · waiting for market session'), findsOneWidget);
    expect(find.text('No recent flow demonstrated'), findsOneWidget);
    expect(find.text('Measured incoming activity'), findsNothing);
  });

  testWidgets('native missing authentication keeps health details locked', (tester) async {
    addTearDown(() => disposeApp(tester));
    await openSystemHealth(tester, OperatorSession());
    await waitForFinder(tester, find.byKey(const ValueKey('health-sign-in-required')));
    expect(find.byKey(const ValueKey('health-summary')), findsNothing);
  });

  testWidgets('native real API rejects invalid synthetic credential and hides health', (tester) async {
    addTearDown(() => disposeApp(tester));
    final badKey = '${connectedApiKey}wrong';
    final session = OperatorSession()..setOperatorKey(badKey);
    await openSystemHealth(tester, session);
    await waitForFinder(tester, find.byKey(const ValueKey('health-error')));
    expect(find.text('System health is temporarily unavailable'), findsOneWidget);
    expect(find.byKey(const ValueKey('health-summary')), findsNothing);
    expect(find.textContaining(badKey), findsNothing);
  });
}
