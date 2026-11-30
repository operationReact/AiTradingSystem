import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_portfolio_models.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_portfolio_repository.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_execution_repository.dart';

void main() {
  test('day movement uses current quantity and verified previous close', () {
    final rows = PortfolioInstrument.decode([
      {'symbol': 'ABC', 'quantity': 2, 'lastPrice': 120, 'previousClose': 100},
      {'symbol': 'DEF', 'quantity': 1, 'lastPrice': 110},
    ], broker: 'UPSTOX')!;
    expect(rows.first.dayMovement, 40);
    expect(rows.last.dayMovement, isNull);
  });

  test('history retains real dated values and rejects cross-scope data', () {
    final raw = {
      'scope': 'PAPER', 'captured': true, 'points': [
        {'date': '2026-11-27', 'observedAt': '2026-11-27T09:00:00Z', 'valueInr': 1200},
        {'date': '2026-11-30', 'observedAt': '2026-11-30T09:00:00Z', 'valueInr': 1220},
      ],
    };
    final result = PortfolioHistory.decode(raw, 'PAPER');
    expect(result.points.map((p) => p.value), [1200, 1220]);
    expect(() => PortfolioHistory.decode(raw, 'UPSTOX'), throwsFormatException);
    expect(() => PortfolioHistory.decode({
      'scope': 'PAPER', 'captured': false, 'points': [
        {'date': '2026-11-30', 'observedAt': '2026-11-30T09:00:00Z', 'valueInr': null},
      ],
    }, 'PAPER'), throwsFormatException);
  });

  test('global paper automation setting does not authorize generic execution', () {
    final read = CustomerExecutionReadiness.decode({
      'roomId': 'room', 'mode': 'PAPER', 'roomStatus': 'PAPER_FUNDED',
      'brokerConnected': false, 'virtualCashReady': true,
      'executionEnabled': false, 'blockers': ['CUSTOMER_PAPER_ORDER_ENGINE_NOT_ENABLED'],
      'globalAutomation': {'tradingMode': 'PAPER', 'orderExecutionMode': 'AUTOMATED',
        'automatedPaper': true},
    });
    expect(read.globalAutomatedPaper, isTrue);
    expect(read.executionEnabled, isFalse);
  });
}
