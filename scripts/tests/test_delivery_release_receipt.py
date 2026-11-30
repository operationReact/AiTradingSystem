import contextlib
import io
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

SOURCE=Path(__file__).resolve().parents[2]/'infra/ec2-paper/ssm_apply_release.sh'
SCRIPT=SOURCE.read_text().split("<<'DELIVERY_RECEIPT_PY'\n",1)[1].split('\nDELIVERY_RECEIPT_PY',1)[0]
REV='a'*40

class DeliveryReleaseReceiptTest(unittest.TestCase):
    def execute(self,response=None,error=None):
        out=io.StringIO()
        with patch.object(sys,'argv',['receipt',REV]),patch.object(Path,'read_text',return_value='APP_API_KEY=fixture-only-key\n'), \
             patch('urllib.request.urlopen') as transport,contextlib.redirect_stdout(out):
            if error: transport.side_effect=error
            else: transport.return_value.__enter__.return_value=io.StringIO(json.dumps(response))
            exec(compile(SCRIPT,str(SOURCE),'exec'),{})
            return out.getvalue(),transport.call_args.args[0]

    def test_real_producer_uses_exact_sha_authenticated_ingress_and_progress_only(self):
        output,request=self.execute({'ticketId':'SH-06','state':'IN_PROGRESS','revision':REV})
        body=json.loads(request.data)
        self.assertEqual(body['revision'],REV)
        self.assertEqual(body['state'],'IN_PROGRESS')
        self.assertEqual(body['receiptKind'],'RUNTIME')
        self.assertEqual(body['expectedSequence'],0)
        self.assertEqual(body['evidenceRef'],'https://github.com/operationReact/AiTradingSystem/commit/'+REV)
        self.assertIn('/api/operator/trading-delivery/tickets/SH-06/evidence',request.full_url)
        self.assertIn('DELIVERY_RELEASE_PROGRESS_RECORDED',output)
        self.assertNotIn('fixture-only-key',output)
        _,again=self.execute({'ticketId':'SH-06','state':'IN_PROGRESS','revision':REV})
        self.assertEqual(json.loads(again.data)['receiptKey'],body['receiptKey'])

    def test_existing_human_receipt_conflict_is_preserved(self):
        output,_=self.execute(error=HTTPError('http://localhost',409,'conflict',{},None))
        self.assertEqual(output.strip(),'DELIVERY_EXISTING_RECEIPT_PRESERVED')

    def test_auth_failure_and_unverified_response_cannot_claim_progress(self):
        with self.assertRaisesRegex(SystemExit,'DELIVERY_RECEIPT_HTTP_UNAVAILABLE'):
            self.execute(error=HTTPError('http://localhost',401,'private detail',{},None))
        with self.assertRaisesRegex(SystemExit,'DELIVERY_RECEIPT_RESPONSE_UNVERIFIED'):
            self.execute({'ticketId':'SH-06','state':'VERIFIED','revision':REV})

if __name__=='__main__': unittest.main()
