import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/trading_rooms/data/flattrade_preview_data.dart';
import 'package:trading_client/src/features/trading_rooms/presentation/minttick_flattrade_preview_page.dart';
import 'package:trading_client/src/theme/app_theme.dart';

void main() {
  test('mock balances and P&L reconcile', () {
    const data = FlattradePreviewData();
    expect(data.invested, 37100);
    expect(data.holdingValue, 38050);
    expect(data.holdingPnl, 950);
    expect(data.availableFunds, 37500);
    expect(data.positionPnl, 80);
  });

  testWidgets('preview is labeled, navigable, and cannot connect on a narrow screen', (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(320, 740);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.view.resetPhysicalSize);
    var back = false;
    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(Brightness.dark),
      home: MintTickFlattradePreviewPage(onBack: () => back = true),
    ));
    await tester.pumpAndSettle();
    expect(find.text('MOCK DATA'), findsOneWidget);
    expect(find.textContaining('Not connected to FLATTRADE'), findsOneWidget);
    expect(find.text('₹38,050'), findsOneWidget);
    expect(find.text('RELIANCE'), findsOneWidget);
    for (final section in ['Positions', 'Funds', 'Orders', 'Holdings']) {
      final chip = find.byKey(ValueKey('flattrade-preview-$section'));
      await tester.ensureVisible(chip);
      await tester.tap(chip);
      await tester.pumpAndSettle();
      expect(find.text('Sample ${section.toLowerCase()}'), findsOneWidget);
      expect(tester.takeException(), isNull);
    }
    final connect = find.widgetWithText(OutlinedButton, 'Connect FLATTRADE · Not available yet');
    await tester.dragUntilVisible(connect, find.byType(ListView), const Offset(0, -180));
    expect(tester.widget<OutlinedButton>(connect).onPressed, isNull);
    final scrollable = tester.state<ScrollableState>(find.byType(Scrollable).first);
    scrollable.position.jumpTo(0);
    await tester.pumpAndSettle();
    final backButton = find.byWidgetPredicate((widget) => widget is IconButton && widget.tooltip == 'Back to brokers');
    expect(backButton.hitTestable(), findsOneWidget);
    await tester.tap(backButton);
    await tester.pumpAndSettle();
    expect(back, isTrue);
  });
}
