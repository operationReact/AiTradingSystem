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
async function waitForSemanticText(expected) {
  const deadline = Date.now() + 30000;
  while (Date.now() < deadline) {
    // CanvasKit text can be exposed as an accessible label rather than visible DOM text.
    // Match the actual rendered semantics; keep the independent API and no-metric assertions.
    const matched = await page.locator('flt-semantics').evaluateAll((nodes, phrase) =>
      nodes.some(node => [node.textContent, node.getAttribute('aria-label'),
        node.getAttribute('aria-valuetext'), node.getAttribute('aria-description')]
        .some(raw => {
          const value = (raw ?? '').replace(/\s+/g, ' ').trim();
          return value === phrase || value.startsWith(phrase+' ');
        })), expected);
    if (matched) return;
    await page.waitForTimeout(250);
  }
  throw new Error('Missing expected rendered semantic text: '+expected);
}
const metric = slug => page.locator('flt-semantics[flt-semantics-identifier="health-metric-'+slug+'"]').first();
async function metricLabel(slug,label) {
  await metric(slug).waitFor({state:'attached',timeout:30000});
  // Flutter exposes a metric through different semantic properties depending on
  // renderer/runtime. Require the exact normalized label on the identified node;
  // do not accept a matching label elsewhere on the page.
  const normalize = value => (value ?? '').replace(/\s+/g, ' ').trim();
  const deadline = Date.now() + 30000;
  let observedFields = [];
  while (Date.now() < deadline) {
    observedFields = await metric(slug).evaluate(node => [
      node.getAttribute('aria-label'), node.textContent,
      node.getAttribute('aria-valuetext'),
      [node.getAttribute('aria-label'), node.getAttribute('aria-valuetext')].filter(Boolean).join(' '),
      node.getAttribute('aria-description'),
    ]).catch(() => []);
    if (observedFields.some(value => normalize(value) === label)) return;
    // Playwright's accessibility snapshot includes renderer-specific name mappings.
    const snapshot = await metric(slug).ariaSnapshot().catch(() => '');
    if (snapshot.split('\n').some(line => {
      const match = line.match(/^\s*-\s+[\w-]+\s+"([^"]+)"\s*:?\s*$/);
      return match && normalize(match[1]) === label;
    })) return;
    await page.waitForTimeout(250);
  }
  throw new Error('Metric '+slug+' did not expose exact expected semantic value '+label+
    ' (nonempty semantic fields: '+observedFields.filter(Boolean).length+')');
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
    await waitForSemanticText('Sign in to view system health');
    await assertNoProtectedHealth();
    if(apiStatuses.length) throw new Error('Unauthenticated health UI sent a protected request');
  } else {
    await waitForSemanticText('System health is temporarily unavailable');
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
