import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_history_ingestion_panel.dart';

void main() {
  testWidgets('shows only pushed server checkpoints and stops on disposal', (tester) async {
    final stream = StreamController<Map<String,dynamic>>();
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
      child: MindHistoryIngestionPanel(events: () => stream.stream)))));
    expect(find.text('DISCONNECTED'),findsOneWidget);
    stream.add({'state':'RUNNING','asOf':'2026-12-13T10:00:00Z','stocks':[
      {'symbol':'RELIANCE-EQ','stage':'DOWNLOADING','completed':1,'windows':24}
    ],'totalWindows':2400,'completedWindows':1,'requests':2,'storedCandles':1500,'target':100});
    await tester.pump();
    expect(find.text('LIVE STREAM'),findsOneWidget);
    expect(find.text('RELIANCE-EQ'),findsOneWidget);
    expect(find.text('1500'),findsOneWidget);
    await tester.pumpWidget(const SizedBox.shrink());
    await stream.close();
  });
}
