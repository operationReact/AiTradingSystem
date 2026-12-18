import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_listed_payoff_panel.dart';
void main(){
  test('expiry payoff uses actual leg quantity and direction',(){
    expect(mindExpiryPayoff(call:true,buy:true,strike:100,premium:5,quantity:50,spot:110),250);
    expect(mindExpiryPayoff(call:true,buy:false,strike:100,premium:5,quantity:50,spot:110),-250);
    expect(mindExpiryPayoff(call:false,buy:true,strike:100,premium:5,quantity:50,spot:90),250);
    expect(mindExpiryPayoff(call:false,buy:true,strike:100,premium:5,quantity:50,spot:110),-250);
  });
}
