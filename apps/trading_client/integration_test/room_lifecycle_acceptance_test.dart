import 'package:integration_test/integration_test.dart';
import '../test/minttick_room_rename_test.dart' as room_lifecycle;

// Exercise the same existing room safety regressions on native device bindings.
// These are isolated fixture tests; no production room or broker is mutated.
void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  room_lifecycle.roomLifecycleTests(native: true);
}
