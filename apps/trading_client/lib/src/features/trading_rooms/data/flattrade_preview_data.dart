/// Synthetic, immutable fixtures for the FLATTRADE UI preview only.
/// Deliberately not an implementation of a live broker or portfolio repository.
class FlattradePreviewHolding {
  const FlattradePreviewHolding(this.symbol, this.quantity, this.average, this.last);
  final String symbol;
  final int quantity;
  final int average;
  final int last;
  int get invested => quantity * average;
  int get value => quantity * last;
  int get pnl => value - invested;
}

class FlattradePreviewPosition {
  const FlattradePreviewPosition(this.symbol, this.quantity, this.entry, this.last);
  final String symbol;
  final int quantity;
  final int entry;
  final int last;
  int get pnl => quantity * (last - entry);
}

class FlattradePreviewOrder {
  const FlattradePreviewOrder(this.symbol, this.side, this.quantity, this.limit, this.status);
  final String symbol;
  final String side;
  final int quantity;
  final int limit;
  final String status;
}

class FlattradePreviewData {
  const FlattradePreviewData();
  String get account => 'DEMO-001';
  int get openingFunds => 50000;
  int get usedMargin => 12500;
  int get availableFunds => openingFunds - usedMargin;
  List<FlattradePreviewHolding> get holdings => const [
    FlattradePreviewHolding('RELIANCE', 10, 1350, 1425),
    FlattradePreviewHolding('SBIN', 20, 780, 800),
    FlattradePreviewHolding('INFY', 5, 1600, 1560),
  ];
  List<FlattradePreviewPosition> get positions => const [
    FlattradePreviewPosition('TCS', 5, 3650, 3670),
    FlattradePreviewPosition('ITC', -10, 430, 432),
  ];
  List<FlattradePreviewOrder> get orders => const [
    FlattradePreviewOrder('TCS', 'BUY', 5, 3650, 'FILLED'),
    FlattradePreviewOrder('ITC', 'SELL', 10, 430, 'FILLED'),
    FlattradePreviewOrder('SBIN', 'BUY', 10, 790, 'OPEN'),
    FlattradePreviewOrder('INFY', 'BUY', 5, 1550, 'CANCELLED'),
  ];
  int get invested => holdings.fold(0, (sum, row) => sum + row.invested);
  int get holdingValue => holdings.fold(0, (sum, row) => sum + row.value);
  int get holdingPnl => holdingValue - invested;
  int get positionPnl => positions.fold(0, (sum, row) => sum + row.pnl);
}
