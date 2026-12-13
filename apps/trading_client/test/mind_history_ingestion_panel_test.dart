import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_history_ingestion_panel.dart';

void main() {
  testWidgets('shows pushed checkpoints and cancels subscription on disposal', (tester) async {
    final stream = StreamController<Map<String, dynamic>>.broadcast(sync: true);
    // Never await a controller's done future inside the widget fake-async zone.
    addTearDown(() { unawaited(stream.close()); });
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
      child: MindHistoryIngestionPanel(events: () => stream.stream)))));
    expect(stream.hasListener, isTrue);
    expect(find.text('DISCONNECTED'), findsOneWidget);
    Map<String, dynamic> snapshot(int requests, int candles) => {
      'state': 'RUNNING',
      'asOf': '2026-12-13T10:00:00Z',
      'stocks': [
        {'symbol': 'RELIANCE-EQ', 'stage': 'DOWNLOADING', 'completed': 1, 'windows': 24}
      ],
      'totalWindows': 2400,
      'completedWindows': 1,
      'requests': requests,
      'storedCandles': candles,
      'target': 100,
    };
    stream.add(snapshot(2, 1500));
    await tester.pump();
    expect(find.text('LIVE STREAM'), findsOneWidget);
    expect(find.text('RELIANCE-EQ'), findsOneWidget);
    expect(find.text('1500'), findsOneWidget);
    stream.add(snapshot(3, 1575));
    await tester.pump(const Duration(milliseconds: 16));
    expect(find.text('1575'), findsOneWidget);
    await tester.pumpWidget(const SizedBox.shrink());
    await tester.pump();
    expect(stream.hasListener, isFalse);
  });
}
