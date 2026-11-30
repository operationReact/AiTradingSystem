import 'customer_angel_one_repository.dart';
import 'customer_upstox_repository.dart';
import 'customer_portfolio_models.dart';

/// Read-only Home snapshot using the same protected account sources as Portfolio.
abstract interface class CustomerHomeLivePortfolioRepository {
  Future<HomeLivePortfolio> load();
}

class HomeBrokerSnapshot {
  const HomeBrokerSnapshot(this.connected, this.rows, this.cash);
  final bool? connected;
  final List<PortfolioInstrument>? rows;
  final num? cash;
  num? get value {
    final amount = portfolioHoldingValue(rows);
    return amount != null && amount.isFinite && amount >= 0 ? amount : null;
  }
  String get label => connected == null ? 'Unavailable' :
      !connected! ? 'Disconnected' : value == null ? 'Partial data' : 'Connected';
}

class HomeLivePortfolio {
  const HomeLivePortfolio(this.angelOne, this.upstox);
  final HomeBrokerSnapshot angelOne, upstox;
  List<HomeBrokerSnapshot> get _sources => [angelOne, upstox];
  List<HomeBrokerSnapshot> get _connected => _sources.where((s) => s.connected == true).toList();
  bool get complete => _connected.isNotEmpty && _sources.every((s) =>
      s.connected == false || (s.connected == true && s.value != null));
  num? get value {
    final values = _connected.map((s) => s.value).whereType<num>().toList();
    return values.isEmpty ? null : values.fold<num>(0, (a, b) => a + b);
  }
  num? get cost {
    if (!complete) return null;
    num sum = 0;
    for (final source in _connected) {
      for (final row in source.rows!) {
        final qty = row.quantity, price = row.averagePrice;
        if (qty == null || price == null || qty < 0 || price < 0) return null;
        sum += qty * price;
      }
    }
    return sum.isFinite ? sum : null;
  }
  num? get pnl => complete && cost != null && value != null ? value! - cost! : null;
  num? get dayMovement {
    if (!complete) return null;
    num sum = 0;
    for (final source in _connected) {
      for (final row in source.rows!) {
        final change = row.dayMovement;
        if (change == null) return null;
        sum += change;
      }
    }
    return sum.isFinite ? sum : null;
  }
  num? get cash {
    if (_connected.isEmpty || _sources.any((s) => s.connected == null) ||
        _connected.any((s) => s.cash == null)) {
      return null;
    }
    return _connected.fold<num>(0, (sum, source) => sum + source.cash!);
  }
}

class HttpCustomerHomeLivePortfolioRepository implements CustomerHomeLivePortfolioRepository {
  const HttpCustomerHomeLivePortfolioRepository(this.angel, this.upstox);
  final HttpCustomerAngelOneRepository angel;
  final HttpCustomerUpstoxRepository upstox;

  Future<Object?> _read(Future<Object?> Function() load) async {
    try { return await load(); } catch (_) { return null; }
  }

  Future<HomeBrokerSnapshot> _broker(String code, Future<bool> Function() status,
      Future<Object?> Function() holdings, Future<Object?> Function() funds) async {
    try {
      if (!await status()) return const HomeBrokerSnapshot(false, null, null);
    } catch (_) {
      return const HomeBrokerSnapshot(null, null, null);
    }
    final reads = await Future.wait([_read(holdings), _read(funds)]);
    return HomeBrokerSnapshot(true, PortfolioInstrument.decode(reads.first, broker: code),
        portfolioAmount(reads.last, broker: code));
  }

  @override
  Future<HomeLivePortfolio> load() async {
    final rows = await Future.wait([
      _broker('ANGEL_ONE', () async => (await angel.status()).connected, angel.holdings, angel.funds),
      _broker('UPSTOX', () async => (await upstox.status()).connected, upstox.holdings, upstox.funds),
    ]);
    return HomeLivePortfolio(rows[0], rows[1]);
  }
}
