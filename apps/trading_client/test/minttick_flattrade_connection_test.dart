import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/trading_rooms/data/customer_flattrade_repository.dart';

void main() {
  test('invalid and unverified status cannot masquerade as connected', () {
    expect(() => FlattradeStatus.fromJson({'configured': true, 'connected': true,
      'liveExecutionEnabled': false}), throwsFormatException);
    expect(() => FlattradeStatus.fromJson({'configured': true, 'connected': false,
      'liveExecutionEnabled': true}), throwsFormatException);
    final status = FlattradeStatus.fromJson({'configured': true, 'connected': true,
      'expiresAt': '2026-12-14T00:00:00Z', 'liveExecutionEnabled': false});
    expect(status.connected, isTrue);
  });
  test('only same-origin exact HTTPS ticket launch is accepted', () {
    final base = Uri.parse('https://api.minttick.com');
    final ticket = List.filled(43, 'A').join();
    final path = '/api/customer/brokers/flattrade/launch?ticket=$ticket';
    expect(HttpCustomerFlattradeRepository.validateLaunch(base, {'launchPath': path}).host,
      'api.minttick.com');
    for (final bad in ['https://evil.example$path', '//$path', '$path&ticket=$ticket',
      '/other?ticket=$ticket', '$path#x']) {
      expect(() => HttpCustomerFlattradeRepository.validateLaunch(base, {'launchPath': bad}),
        throwsFormatException);
    }
  });
}
