import 'package:flutter_test/flutter_test.dart';
import 'package:trading_client/src/features/mintick_mind/presentation/mind_live_qualification_panel.dart';

void main() {
  const signal='12345678-1234-1234-1234-123456789012';
  const room='12345678-1234-1234-1234-123456789013';
  const now='2026-12-14T04:00:00Z';
  test('qualification preserves blockers and rejects dispatch claims',(){
    final raw=<String,dynamic>{
      'signalId':signal,'roomId':room,'selectedBroker':'FLATTRADE',
      'destination':'PAPER_SIMULATOR','paperCertificationPresent':true,
      'blockers':['SIGNAL_TO_ORDER_CONTRACT_NOT_CERTIFIED'],
      'orderDispatchAuthorized':false,'asOf':now,
    };
    final result=MindQualificationReceipt.parse(raw,signal,room);
    expect(result.certified,isTrue);
    expect(result.reasons,['SIGNAL_TO_ORDER_CONTRACT_NOT_CERTIFIED']);
    expect(()=>MindQualificationReceipt.parse(raw,signal,signal),throwsFormatException);
    raw['orderDispatchAuthorized']=true;
    expect(()=>MindQualificationReceipt.parse(raw,signal,room),throwsFormatException);
  });
  test('decision ledger accepts only research posture and explicit no dispatch',(){
    final raw=<String,dynamic>{
      'asOf':now,'orderDispatchAuthorized':false,'decisions':[
        {'posture':'RESEARCH_ONLY','orderDispatchAuthorized':false,'freshness':'EXPIRED',
          'observation':{'signalId':signal,'symbol':'TEST','strategyId':'STR-002',
            'direction':'LONG','provider':'UPSTOX','expiresAt':now}},
      ],
    };
    expect(MindDecisionReceipt.parse(raw).single.freshness,'EXPIRED');
    (raw['decisions'] as List).first['posture']='EXECUTABLE';
    expect(()=>MindDecisionReceipt.parse(raw),throwsFormatException);
  });
}
