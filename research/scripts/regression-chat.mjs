// Chrome regression for a hard reload at /chat?roomId=... on two isolated QA accounts.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { randomUUID } from 'node:crypto';
import { join } from 'node:path';
import { root } from './s3-data.mjs';

const require = createRequire(join(root, 'scripts/package.json'));
const puppeteer = require('puppeteer-core');
const origin = new URL(process.env.S45_FRONTEND ?? 'http://localhost:3300');
assert.ok(['localhost', '127.0.0.1'].includes(origin.hostname), 'Use a local test frontend');
const room = process.env.S45_ROOM;
assert.match(room ?? '', /^[a-f0-9-]{36}$/i, 'Set S45_ROOM to the shared QA room UUID');
const route = '/api/chat/rooms/' + room;
const observations = [];
const errors = [];

async function openRoom(browser, role) {
  const email = process.env['S45_' + role + '_EMAIL'];
  const password = process.env['S45_' + role + '_PASSWORD'];
  assert.ok(email && password, 'Configure local fixtures for ' + role);
  const context = await browser.createBrowserContext();
  const page = await context.newPage();
  page.setDefaultTimeout(30000);
  page.on('pageerror', e => errors.push(e.name));
  page.on('response', response => {
    const path = new URL(response.url()).pathname;
    const method = response.request().method();
    if (path.startsWith(route + '/') && method !== 'OPTIONS') {
      observations.push({ role, method, action: path.slice(route.length), http: response.status() });
    }
  });

  await page.goto(new URL('/login', origin).href, { waitUntil: 'networkidle2' });
  await page.type('input[type=email]', email);
  await page.type('input[type=password]', password);
  const [login] = await Promise.all([
    page.waitForResponse(r => r.request().method() === 'POST' && new URL(r.url()).pathname === '/api/auth/login'),
    page.click('button[type=submit]'),
  ]);
  assert.equal(login.status(), 200);
  await page.waitForFunction(() => location.pathname !== '/login');

  // Full navigation clears the in-memory token. A client-side link alone masks the bug.
  const read = page.waitForResponse(r => r.request().method() === 'POST' && new URL(r.url()).pathname === route + '/read');
  await page.goto(new URL('/chat?roomId=' + room, origin).href, { waitUntil: 'networkidle2' });
  assert.equal((await read).status(), 200, role + ' must mark the room read after session restore');
  await page.waitForSelector('input[placeholder*="Nhập tin nhắn"]', { visible: true });
  return page;
}

async function send(sender, recipient) {
  const text = 'S45 realtime ' + randomUUID();
  await sender.type('input[placeholder*="Nhập tin nhắn"]', text);
  const [response] = await Promise.all([
    sender.waitForResponse(r => r.request().method() === 'POST' && new URL(r.url()).pathname === route + '/messages'),
    sender.keyboard.press('Enter'),
  ]);
  assert.ok(response.ok());
  await recipient.waitForFunction(value => document.body.innerText.includes(value), {}, text);
}

const browser = await puppeteer.launch({
  executablePath: process.env.CHROME_PATH ?? 'C:/Program Files/Google/Chrome/Application/chrome.exe',
  headless: true,
});
try {
  const buyer = await openRoom(browser, 'BUYER');
  const seller = await openRoom(browser, 'SELLER');
  await send(buyer, seller);
  await send(seller, buyer);
  assert.deepEqual(errors, []);
  assert.ok(observations.every(r => r.http >= 200 && r.http < 300));
  console.log(JSON.stringify({ status: 'PASS', directions: 2, errors, observations }, null, 2));
} finally {
  await browser.close();
}
