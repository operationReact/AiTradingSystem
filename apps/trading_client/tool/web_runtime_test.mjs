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
async function requireSemanticMessage(message) {
  // Flutter renders text to canvas and can combine adjacent visible text
  // into one semantic node with a longer accessible name. Require the actual
  // message in that node's text/label, not DOM layout-box visibility.
  await page.waitForFunction(expected=>{
    const norm=s=>(s??'').replace(/\s+/g,' ').trim();
    return [...document.querySelectorAll('flt-semantics')].some(node=>{
      const fields=[node.getAttribute('aria-label'),node.getAttribute('aria-valuetext'),node.textContent,node.innerText];
      const linked=(node.getAttribute('aria-labelledby')??'').split(/\s+/).filter(Boolean).map(id=>document.getElementById(id)?.textContent??'').join(' ');
      fields.push(linked);
      return fields.some(value=>norm(value).includes(expected));
    });
  },message,{timeout:15000}).catch(async error=>{
    // Record whether semantics were present, never raw auth identifiers.
    console.error('Missing expected accessibility message; semantic node count '+await page.locator('flt-semantics').count());
    throw error;
  });
}
const metric = slug => page.locator('flt-semantics[flt-semantics-identifier="health-metric-'+slug+'"]').first();
async function metricLabel(slug,label) {
  await metric(slug).waitFor({state:'attached',timeout:30000});
  const selector='flt-semantics[flt-semantics-identifier="health-metric-'+slug+'"]';
  // Flutter Web can expose a live-region label through a child text node,
  // aria-label, or inner text depending on the engine's semantics mapping.
  // Retain the stable metric identifier and require its exact accessible text.
  await page.waitForFunction(({selector,label})=>{
    const node=document.querySelector(selector);
    if(!node)return false;
    const normalize=s=>(s??'').replace(/\s+/g,' ').trim();
    const sources=[node.getAttribute('aria-label'),node.getAttribute('aria-valuetext'),node.innerText,node.textContent];
    for(const child of node.querySelectorAll('*'))sources.push(child.getAttribute('aria-label'),child.getAttribute('aria-valuetext'),child.innerText,child.textContent);
    return sources.some(s=>normalize(s)===label)||normalize([...node.querySelectorAll('[aria-label]')].map(e=>e.getAttribute('aria-label')).join(' '))===label;
  },{selector,label},{timeout:15000}).catch(async error=>{
    const evidence=await metric(slug).evaluate(node=>({
      role: node.getAttribute('role'), label: node.getAttribute('aria-label'),
      text: node.textContent, children: [...node.querySelectorAll('*')].map(e=>({tag:e.tagName,role:e.getAttribute('role'),label:e.getAttribute('aria-label'),text:e.textContent})).slice(0,15)
    })).catch(()=>null);
    // Only print bounded non-secret metric evidence from the known metrics.
    console.error('Accessible metric evidence '+slug+': '+JSON.stringify(evidence));
    throw error;
  });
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
    await metricLabel('overall','Overall DEGRADED');
    await metricLabel('execution','Execution PAPER');
    await metricLabel('live-trading','Live trading LOCKED');
    if(!apiStatuses.includes(200)) throw new Error('No genuine authorized health response');
  } else if(stage==='missing') {
    await requireSemanticMessage('Sign in to view system health');
    await assertNoProtectedHealth();
    if(apiStatuses.length) throw new Error('Unauthenticated health UI sent a protected request');
  } else {
    await requireSemanticMessage('System health is temporarily unavailable');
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
