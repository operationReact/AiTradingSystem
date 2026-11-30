import 'package:flutter_test/flutter_test.dart';
import 'support/delivery_platform_journey.dart';

void main() {
  if (const String.fromEnvironment('DELIVERY_ACCEPTANCE_FIXTURE').isNotEmpty) {
    deliveryPlatformJourney();
  } else {
    test('DB-backed platform acceptance runs only with its generated fixture', () {}, skip: 'Dedicated platform workflow');
  }
}
