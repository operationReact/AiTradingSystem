import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/data/mind_fno_auto_paper_repository.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_fno_worker_summary.dart';

class _Rooms implements MindFnoAutoPaperRepository {
  bool fail = false;
  int mutations = 0;
  @override
  Future<List<FnoPaperRoom>> rooms() async => const [
    FnoPaperRoom('a', 'Intraday room'), FnoPaperRoom('b', 'Swing room'),
  ];
  @override
  Future<FnoPaperAutomationState> state(String roomId) async {
    if (fail || roomId == 'b') throw StateError('unavailable');
    return FnoPaperAutomationState(true, 'NO_TRADE', 'NO_NEW_DIRECTIONAL_CROSSOVER',
      DateTime.now().toUtc(), null);
  }
  @override
  Future<FnoPaperAutomationState> setEnabled(String roomId, bool enabled) async {
    mutations++;
    throw StateError('read-only widget');
  }
  @override
  Future<List<FnoPaperStrategyPerformance>> performance(String roomId) async => const [];
  @override
  Future<List<FnoPaperCycleEvent>> history(String roomId) async =>
      throw StateError('no history reads required');
}
void main() {
  testWidgets('worker summary shows actual per-room cycles and unknown failures without mutations', (tester) async {
    final repo = _Rooms();
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: SingleChildScrollView(
      child: MindFnoWorkerSummary(repository: repo, onDetails: () {}),
    ))));
    await tester.pumpAndSettle();
    expect(find.text('Options PAPER scanner'), findsOneWidget);
    expect(find.text('1 enabled · 1 no trade'), findsOneWidget);
    await tester.tap(find.text('Room activity'));
    await tester.pump();
    expect(find.text('NO NEW DIRECTIONAL CROSSOVER'), findsOneWidget);
    expect(find.text('No recent reason'), findsOneWidget);
    expect(find.textContaining('IST'), findsWidgets);
    expect(repo.mutations, 0);
    repo.fail = true;
    await tester.pump(const Duration(seconds: 12));
    await tester.pumpAndSettle();
    expect(find.text('Last known state · reconnecting'), findsOneWidget);
    expect(find.text('1 enabled · 1 no trade'), findsOneWidget);
    expect(repo.mutations, 0);
    await tester.pumpWidget(const SizedBox());
  });
}
