import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/app.dart';
import 'package:trading_client/src/data/health_repository.dart';
import 'package:trading_client/src/data/operator_session.dart';
import 'package:trading_client/src/domain/health_snapshot.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_workspace_page.dart';

class _NoHealth implements HealthRepository {
  @override
  Future<HealthSnapshot> fetch() =>
      throw StateError('Mind navigation should not fetch health.');
}

void main() {
  for (final width in [320.0, 390.0, 412.0]) {
    testWidgets('verified customer retains all six primary tabs at ${width.toInt()}dp', (tester) async {
      tester.view.devicePixelRatio = 1;
      tester.view.physicalSize = Size(width, 844);
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);

      final session = OperatorSession()..markCustomerAuthenticated();
      await tester.pumpWidget(TradingApp(
        repositoryFactory: _NoHealth.new,
        session: session,
        initialRoute: '/mind',
      ));
      await tester.pumpAndSettle();

      for (final tab in ['home', 'rooms', 'markets', 'mind', 'portfolio', 'more']) {
        expect(find.byKey(ValueKey('mobile-nav-$tab')), findsOneWidget);
      }
      expect(find.byKey(const ValueKey('product-mobile-navigation')), findsOneWidget);
      expect(find.byType(MintickMindWorkspacePage), findsOneWidget);
      expect(find.byKey(const ValueKey('mind-today')), findsOneWidget);
      for(final id in MindProductNavigation.tabs) {
        expect(find.byKey(ValueKey('mind-product-tab-$id')), findsOneWidget);
      }
      expect(find.byTooltip('Mind settings'), findsOneWidget);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('Mind tabs expose compact destinations without developer pages', (tester) async {
    tester.view.devicePixelRatio=1;
    tester.view.physicalSize=const Size(390,844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(TradingApp(repositoryFactory:_NoHealth.new,
      session:OperatorSession()..markCustomerAuthenticated(),initialRoute:'/mind'));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('mind-product-tab-engines-hub')));
    await tester.pumpAndSettle();
    expect(find.text('Equity Intraday'),findsOneWidget);
    await tester.tap(find.text('Equity Intraday'));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('mind-screen-engine-equityIntraday')),findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-product-tab-strategies-hub')));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('mind-screen-strategies-hub')),findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-product-tab-decisions-hub')));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('mind-screen-decisions-hub')),findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('mind-product-tab-results-hub')));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('mind-screen-results-hub')),findsOneWidget);
    expect(find.byKey(const ValueKey('mobile-nav-mind')),findsOneWidget);
    expect(find.text('Visual Mockup Gallery'),findsNothing);
    expect(tester.takeException(),isNull);
  });
  test('legacy developer destinations are not reachable',(){
    for(final id in MindProductNavigation.hidden) {
      expect(MindProductNavigation.reachable(id),isFalse);
    }
    expect(MindProductNavigation.canonical('derivatives'),'auto-options-intraday');
    expect(MindProductNavigation.canonical('auto-options'),'auto-options-intraday');
    expect(MindProductNavigation.canonical('options-positional-control'),'auto-options-positional');
    expect(MindProductNavigation.reachable('auto-options-intraday'),isTrue);
    expect(MindProductNavigation.reachable('auto-options-positional'),isTrue);
    expect(MindProductNavigation.tab('auto-options-positional'),'engines-hub');
    expect(MindProductNavigation.canonical('coverage'),'engines-hub');
  });
}
