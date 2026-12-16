'use strict';
const test=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const vm=require('node:vm');
const {PassThrough}=require('node:stream');
const {setImmediate:turn}=require('node:timers/promises');
const template=JSON.parse(fs.readFileSync(path.join(__dirname,'mind-history-stream.json'),'utf8'));
const code=template.Resources.StreamFunction.Properties.Code.ZipFile;
function harness(enabled,status=200,type='text/event-stream'){
  const calls=[];
  const upstream=new PassThrough();
  upstream.statusCode=status;
  upstream.headers={'content-type':type};
  const output=new PassThrough();
  const chunks=[];
  output.on('data',chunk=>chunks.push(chunk.toString()));
  let meta;
  const fakeHttp={request(options,resolve){
    calls.push(options);
    const req={setTimeout(){},on(){},end(){resolve(upstream);},destroy(){}};
    return req;
  }};
  const sandbox={exports:{},Buffer,process:{env:{OWNER_QUOTE_STREAM_ENABLED:enabled?'true':'false'}},
    require:name=>name==='node:http'?fakeHttp:require(name),
    awslambda:{streamifyResponse:fn=>fn,HttpResponseStream:{from(stream,headers){meta=headers;return stream;}}}};
  vm.runInNewContext(code,sandbox);
  return {calls,upstream,output,body:()=>chunks.join(''),meta:()=>meta,
    handle:event=>sandbox.exports.handler(event,output)};
}
function event(query,extra={}){
  return {httpMethod:'GET',resource:'/quotes',headers:{authorization:'Bearer a.b.c',origin:'https://minttick.com'},
    queryStringParameters:query==null?null:{instrumentIds:query},...extra};
}
test('template keeps old API and maps optional exact GET with streaming and Cognito',()=>{
  const r=template.Resources;
  assert.equal(template.Parameters.EnableOwnerQuoteStream.Default,'false');
  assert.equal(r.QuotesResource.Condition,'OwnerQuoteStreamEnabled');
  assert.equal(r.QuotesMethod.Condition,'OwnerQuoteStreamEnabled');
  assert.equal(r.QuotesMethod.Properties.HttpMethod,'GET');
  assert.equal(r.QuotesMethod.Properties.AuthorizationType,'COGNITO_USER_POOLS');
  assert.equal(r.QuotesMethod.Properties.Integration.ResponseTransferMode,'STREAM');
  assert.equal(r.QuotesMethod.Properties.Integration.TimeoutInMillis,70000);
  assert.equal(r.StreamMapping.Properties.ApiMappingKey,'mind-stream');
  assert.deepEqual(r.StreamStage.Properties.DeploymentId['Fn::If'][2],{Ref:'StreamDeploymentV2'});
  assert.equal(r.EventsMethod.Properties.Integration.ResponseTransferMode,'STREAM');
  assert.equal(r.StartMethod.Properties.HttpMethod,'POST');
});
test('disabled route and wrong method cannot reach backend',async()=>{
  let h=harness(false);await h.handle(event('42'));assert.equal(h.meta().statusCode,404);assert.equal(h.calls.length,0);
  h=harness(true);await h.handle(event('42',{httpMethod:'POST'}));assert.equal(h.meta().statusCode,404);assert.equal(h.calls.length,0);
});
test('malformed or ambiguous rosters are rejected without upstream access',async()=>{
  const bad=[null,'','0','01','-1','1,1','1,','1&x=2','9223372036854775808',
    Array.from({length:31},(_,i)=>String(i+1)).join(',')];
  for(const raw of bad){const h=harness(true);await h.handle(event(raw));assert.equal(h.meta().statusCode,400,raw);assert.equal(h.calls.length,0);}
  for(const extra of [{queryStringParameters:{instrumentIds:'1',other:'2'}},
      {multiValueQueryStringParameters:{instrumentIds:['1','2']}},
      {multiValueQueryStringParameters:{instrumentIds:['2']}},
      {body:'{}'},{isBase64Encoded:true}]){
    const h=harness(true);await h.handle(event('1',extra));assert.equal(h.meta().statusCode,400);assert.equal(h.calls.length,0);
  }
});
test('missing bearer rejected, exact roster forwarded to existing private backend',async()=>{
  let h=harness(true);await h.handle(event('42',{headers:{}}));assert.equal(h.meta().statusCode,401);assert.equal(h.calls.length,0);
  h=harness(true);const running=h.handle(event('42,43',{multiValueQueryStringParameters:{instrumentIds:['42,43']}}));
  await turn();
  assert.equal(h.calls[0].path,'/api/customer/market-data/owner-stream-pilot?instrumentIds=42%2C43');
  assert.equal(h.calls[0].method,'GET');
  assert.equal(h.calls[0].headers.Accept,'text/event-stream');
  assert.equal(h.meta().statusCode,200);
  let finished=false;running.then(()=>finished=true);
  h.upstream.write('data: {"rows":[1]}\n\n');await turn();
  assert.match(h.body(),/rows/);assert.equal(finished,false);
  h.upstream.end('data: {"rows":[2]}\n\n');await running;
  assert.match(h.body(),/rows.*2/);
});
test('non-SSE 200 rejected; upstream denial remains denial',async()=>{
  let h=harness(true,200,'application/json');await h.handle(event('42'));assert.equal(h.meta().statusCode,502);
  h=harness(true,403,'application/json');const done=h.handle(event('42'));h.upstream.end('{"error":"FORBIDDEN"}');await done;assert.equal(h.meta().statusCode,403);
});
test('existing history events still stream with quote flag disabled',async()=>{
  const h=harness(false);const done=h.handle({httpMethod:'GET',resource:'/events',headers:{authorization:'Bearer a.b.c'}});
  await turn();assert.equal(h.calls[0].path,'/api/customer/mind/v1/history-ingestion/events');h.upstream.end('data: {}\n\n');await done;assert.equal(h.meta().statusCode,200);
});
