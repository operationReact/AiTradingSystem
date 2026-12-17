import { chromium } from 'playwright';
import { appendFileSync } from 'node:fs';

const baseUrl = process.env.WEB_RUNTIME_URL ?? 'http://127.0.0.1:4173';
const key = process.env.CONNECTED_API_KEY;
const stage = process.env.WEB_RUNTIME_STAGE;
if (!key || !['protected-startup','positive','missing','negative'].includes(stage))
  throw new Error('Connected test key and explicit stage required');
if (new URL(baseUrl).hostname !== '127.0.0.1')
  throw new Error('CI loopback only');

const browser = await chromium.launch({headless:true,args:['--lang=en-US','--force-renderer-accessibility']});
const context = await browser.newContext({viewport:{width:1440,height:900},locale:'en-US'});
const page = await context.newPage();
const errors = [];
page.on('pageerror', e => errors.push(e.message));
const apiStatuses=[];
page.on('response', r => {
  if (new URL(r.url()).pathname === '/api/operations/health') apiStatuses.push(r.status());
});

async function open() {
  const url = new URL(baseUrl);
  if (stage !== 'protected-startup') url.searchParams.set('case', stage);
  url.hash = '/operations/health';
  const response = await page.goto(url.toString(), {waitUntil:'domcontentloaded'});
  if (!response?.ok()) throw new Error('Flutter document unavailable');
  await page.locator('flt-glass-pane').waitFor({state:'attached',timeout:30000});
  const placeholder=page.locator('flt-semantics-placeholder').first();
  if(await placeholder.count()) await placeholder.evaluate(e=>e.click());
  await page.locator('flt-semantics').first().waitFor({state:'attached',timeout:15000});
}
async function exactSemantic(wanted) {
  const end=Date.now()+30000;
  while(Date.now()<end) {
    const found=await page.locator('flt-semantics').evaluateAll((nodes,expected)=>{
      const normalize=value=>(value??'').trim().replace(/\s+/g,' ');
      return nodes.some(node=>[node.getAttribute('aria-label'),node.textContent,node.innerText]
        .some(value=>normalize(value)===expected ||
          (value??'').split(/\r?\n/).some(line=>normalize(line)===expected)));
    },wanted);
    if(found) return;
    await page.waitForTimeout(250);
  }
  throw new Error('Expected exact semantic text absent: '+wanted);
}
const metric = slug => page.locator('flt-semantics[flt-semantics-identifier="health-metric-'+slug+'"]').first();
async function metricLabel(slug,label) {
  await metric(slug).waitFor({state:'attached',timeout:30000});
  // Flutter may expose a label as DOM text or accessibility attributes
  // within its shadow-root semantics node. Validate the exact normalized
  // semantic label, not merely its presence or the screenshot.
  const end=Date.now()+30000;
  while(Date.now()<end) {
    const matched=await metric(slug).evaluate((node,wanted)=>{
      const normalize=value=>(value??'').trim().replace(/\s+/g,' ');
      const values=[node.getAttribute('aria-label'),node.textContent,node.innerText,
        ...Array.from(node.querySelectorAll('[aria-label]'),n=>n.getAttribute('aria-label'))];
      return values.some(value=>normalize(value)===wanted);
    },label);
    if(matched) return;
    await page.waitForTimeout(250);
  }
  throw new Error('Expected exact semantic label absent for '+slug);
}
async function assertNoProtectedHealth() {
  if(await metric('execution').count()) throw new Error('Protected health data was exposed without valid auth');
}
try {
  await open();
  if(stage==='protected-startup') {
    await page.getByLabel('Email or username',{exact:true}).first().waitFor({state:'attached',timeout:30000});
    await page.getByLabel('Password',{exact:true}).first().waitFor({state:'attached',timeout:30000});
    await assertNoProtectedHealth();
  } else if(stage==='positive') {
    await metricLabel('execution','Execution PAPER');
    await metricLabel('live-trading','Live trading LOCKED');
    if(!apiStatuses.includes(200)) throw new Error('No genuine authorized health response');
  } else if(stage==='missing') {
    await exactSemantic('Sign in to view system health');
    await assertNoProtectedHealth();
    if(apiStatuses.length) throw new Error('Unauthenticated health UI sent a protected request');
  } else {
    await exactSemantic('System health is temporarily unavailable');
    await assertNoProtectedHealth();
    if(!apiStatuses.some(s=>s===401||s===403)) throw new Error('No genuine API rejection');
    const leaked=await page.locator('flt-semantics').evaluateAll((nodes,secret)=>nodes.some(n=>[n.textContent,n.getAttribute('aria-label'),n.getAttribute('aria-valuetext')].join(' ').includes(secret)),key+'wrong');
    if(leaked) throw new Error('Synthetic credential leaked into UI');
  }
  if(errors.length) throw new Error('Browser runtime had uncaught errors: '+errors.join('; '));
  console.log('PASS actual Flutter runtime: '+stage+'; health HTTP states '+JSON.stringify(apiStatuses));
  await page.screenshot({path:'/tmp/fc03-flutter-web-runtime-'+stage+'.png',fullPage:true});
} catch(error) {
  // Do not dump raw DOM or any operator key into CI logs.
  console.error(error.message);
  if(process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY,'Runtime failed: '+stage+' — '+error.message+'\n');
  await page.screenshot({path:'/tmp/fc03-flutter-web-runtime-'+stage+'-failure.png',fullPage:true}).catch(()=>{});
  throw error;
} finally {
  await context.close();
  await browser.close();
}
