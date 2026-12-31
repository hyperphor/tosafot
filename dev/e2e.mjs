// End-to-end check: load the built extension in Chrome for Testing, point it at a mock
// Anthropic SSE server, and drive select -> Ask -> streamed sidenote. Run via `bb e2e`.
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import puppeteer from 'puppeteer';

const extPath = path.resolve(process.env.EXT_DIR ?? path.join(path.dirname(fileURLToPath(import.meta.url)), '../ext'));
const requests = [];
let aborted = false;

// Page variants for re-anchoring tests: the target paragraph shifted, its text changed,
// or rendered late by script.
let variant = 'normal';
const TARGET = '<p id="target">The Curry-Howard correspondence says that implication corresponds to function types.</p>';
const pageHtml = () => PAGE
  .replace(TARGET, {
    normal: TARGET,
    shifted: '<p>An inserted paragraph that moves everything down.</p>' + TARGET,
    changed: '<p id="target">The correspondence says implication is a function type.</p>',
    late: '<div id="slot"></div><script>setTimeout(() => { document.getElementById("slot").outerHTML = '
          + JSON.stringify(TARGET) + '; }, 800);</script>',
  }[variant]);

const PAGE = `<!DOCTYPE html><html><head><meta charset="utf-8"><title>Lean tutorial</title></head>
<body style="max-width:560px;margin:40px">
<h1>Propositions as types</h1>
<p id="intro">In Lean, a proof of a proposition is a term whose type is that proposition.</p>
<p id="target">The Curry-Howard correspondence says that implication corresponds to function types.</p>
<p>So a proof of p → q is a function taking proofs of p to proofs of q.</p>
</body></html>`;

const chunks = ['The **Curry-Howard** ', 'correspondence maps:\n\n', '- propositions to types\n', '- proofs to programs\n'];

function sse(res, type, data) {
  res.write(`event: ${type}\ndata: ${JSON.stringify({ type, ...data })}\n\n`);
}

// A blog whose home page shows a post (with a heading link to it) until the post scrolls off,
// and a page that links to the post; for notes that end up on the wrong page.
let blogMoved = false, linkGone = false, postGone = false;
const doc = (title, body) => `<!DOCTYPE html><html><head><meta charset="utf-8"><title>${title}</title></head>
<body style="max-width:560px;margin:40px">${body}</body></html>`;
const routes = {
  '/blog': () => doc('Blog', blogMoved
    ? '<article><h2><a href="/post/other">Newer post</a></h2><p>Something newer.</p></article>'
    : `<article><h2><a href="/post/ch">Curry-Howard</a></h2>${TARGET}</article>`),
  '/post/ch': () => doc('Curry-Howard post', `<article><h1>Curry-Howard</h1>${
    postGone ? '<p id="target">Rewritten entirely.</p>' : TARGET}<p>More.</p></article>`),
  // A post with an unlinked title and a related-post link, whose page has the same phrase.
  '/post/rel': () => doc('Unlinked post', `<article><h1>Unlinked</h1>${TARGET}<h3><a href="/post/related">Related</a></h3></article>`),
  '/post/related': () => doc('Related', '<article><h1>Related</h1><p>Elsewhere, Curry-Howard correspondence comes up too.</p></article>'),
  '/post/other': () => doc('Newer post', '<p>Something newer.</p>'),
  '/links': () => doc('Links', '<p><a href="/post/other">Newer</a> and <a href="/post/ch">the post</a></p>'
    + (linkGone ? '<p id="target">Nothing to see here any more.</p>' : TARGET)),
};

const server = http.createServer((req, res) => {
  if (req.method === 'GET') {
    res.writeHead(200, { 'content-type': 'text/html' });
    const route = routes[new URL(req.url, 'http://x').pathname];
    return res.end(route ? route() : pageHtml());
  }
  let body = '';
  req.on('data', d => (body += d));
  req.on('end', async () => {
    const parsed = JSON.parse(body);
    requests.push({ headers: req.headers, body: parsed });
    const q = parsed.messages.at(-1).content;
    const slow = q.endsWith('slow');
    const refuse = q.endsWith('refuse');
    res.on('close', () => { if (!res.writableEnded) aborted = true; });
    res.writeHead(200, { 'content-type': 'text/event-stream' });
    sse(res, 'message_start', { message: { model: parsed.model } });
    sse(res, 'content_block_start', { index: 0, content_block: { type: 'text', text: '' } });
    for (const text of slow ? Array(50).fill('tick ') : refuse ? ['Partial '] : chunks) {
      if (res.destroyed) return;
      sse(res, 'content_block_delta', { index: 0, delta: { type: 'text_delta', text } });
      await new Promise(r => setTimeout(r, slow ? 200 : 40));
    }
    sse(res, 'content_block_stop', { index: 0 });
    sse(res, 'message_delta', { delta: { stop_reason: refuse ? 'refusal' : 'end_turn' } });
    sse(res, 'message_stop', {});
    res.end();
  });
});

await new Promise(r => server.listen(0, '127.0.0.1', r));
const base = `http://127.0.0.1:${server.address().port}`;

let failures = 0;
let viewerBrowser = null;
function check(label, ok, detail = '') {
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${label}${ok ? '' : '  ' + detail}`);
  if (!ok) failures++;
}

const browser = await puppeteer.launch({
  headless: true,
  enableExtensions: [extPath],
  args: ['--no-first-run'],
});

try {
  const swTarget = await browser.waitForTarget(t => t.type() === 'service_worker');
  const sw = await swTarget.worker();
  const extId = new URL(swTarget.url()).host;

  // Options page renders, and saving writes settings.
  const opts = await browser.newPage();
  await opts.goto(`chrome-extension://${extId}/options.html`);
  await opts.waitForSelector('fieldset input[type=password]');
  await opts.click('#save');
  await opts.waitForFunction(() => document.querySelector('.status')?.textContent === 'Saved.');
  const saved = await sw.evaluate(() => chrome.storage.local.get('snapdragon/settings'));
  check('options page saves settings', saved['snapdragon/settings']?.providers?.length === 1);
  await opts.close();

  const setProvider = key => sw.evaluate((base, key) => chrome.storage.local.set({
    'snapdragon/settings': {
      providers: [{ id: 'p1', name: 'Anthropic', api: 'anthropic', 'base-url': base,
                    'api-key': key, model: 'claude-opus-5-5', effort: 'low' }],
      active: 'p1', 'system-prompt': 'Be brief.', 'show-bubble?': true,
    },
  }), base, key);
  await setProvider('test-key');

  const page = await browser.newPage();
  page.on('console', m => { if (m.type() === 'error') console.log('  [page]', m.text()); });
  await page.setViewport({ width: 1280, height: 800 });
  await page.goto(`${base}/page`);
  await page.waitForFunction(() => window.getComputedStyle(document.body)); // content script idle

  // Helpers: everything in the extension UI lives in an open shadow root.
  const $ = sel => page.evaluateHandle(
    s => document.querySelector('tosafot-host')?.shadowRoot?.querySelector(s), sel);
  const has = sel => page.evaluate(
    s => !!document.querySelector('tosafot-host')?.shadowRoot?.querySelector(s), sel);
  const waitFor = (sel, text, timeout = 10000) => page.waitForFunction((s, t) => {
    const el = document.querySelector('tosafot-host')?.shadowRoot?.querySelector(s);
    return el && (!t || el.textContent.includes(t));
  }, { timeout }, sel, text);
  const select = () => page.evaluate(() => {
    const t = document.querySelector('#target').firstChild;
    const r = document.createRange();
    r.setStart(t, 4);                       // "Curry-Howard correspondence"
    r.setEnd(t, 31);
    getSelection().removeAllRanges();
    getSelection().addRange(r);
    document.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }));
  });
  const openNote = async () => {
    await select();
    await waitFor('.toolbar');
    if (process.env.SHOT_BUBBLE && !shotBubble) { shotBubble = true; await page.screenshot({ path: process.env.SHOT_BUBBLE }); }
    await (await $('.toolbar .item.ask')).click();
    await waitFor('.note .composer textarea');
    if (process.env.SHOT_EMPTY && !shotEmpty) { shotEmpty = true; await page.screenshot({ path: process.env.SHOT_EMPTY }); }
  };
  let shotBubble = false, shotEmpty = false;
  // Submit text from whichever textarea has focus. mod=true sends Cmd+Enter (comment).
  const submit = async (text, mod = false) => {
    await page.keyboard.type(text);
    if (mod) await page.keyboard.down('Meta');
    await page.keyboard.press('Enter');
    if (mod) await page.keyboard.up('Meta');
  };
  const follow = async (text, mod = false) => {
    await (await $('.note .composer textarea')).focus();
    await submit(text, mod);
  };
  const turns = () => page.evaluate(() =>
    [...document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.note .turn')].map(t => ({
      cls: t.className, meta: t.querySelector('.meta').textContent,
      html: t.querySelector('.text').innerHTML, status: t.querySelector('.status').textContent,
    })));
  const lastLlmDone = () => page.waitForFunction(() => {
    const n = document.querySelector('tosafot-host').shadowRoot.querySelector('.note');
    const ts = n?.querySelectorAll('.turn.llm');
    return ts?.length && n.querySelector('button.ask') && !n.querySelector('button.ask').disabled;
  }, { timeout: 10000 });
  const closeNote = async () => (await $('.note-head button.close')).click();

  // First ask
  await openNote();
  await submit('What is this?');
  await waitFor('.turn.llm .text', 'proofs to programs');
  await lastLlmDone();
  let ts = await turns();
  check('question and answer appear as turns',
        ts.length === 2 && ts[0].cls.includes('human') && ts[1].cls.includes('llm'), JSON.stringify(ts));
  check('answer streamed and rendered as markdown',
        ts[1].html.includes('<strong>Curry-Howard</strong>') && ts[1].html.includes('<li>'), ts[1].html);
  check('answer labelled with model', ts[1].meta.startsWith('claude-opus-5-5 · '), ts[1].meta);
  check('status cleared after completion', ts[1].status === '', ts[1].status);
  const placed = await page.evaluate(() => {
    const n = document.querySelector('tosafot-host').shadowRoot.querySelector('.note');
    return n.getBoundingClientRect().left > document.querySelector('#target').getBoundingClientRect().right;
  });
  check('note placed in the right margin', placed);
  check('selection highlighted', (await page.evaluate(() => CSS.highlights.get('tosafot')?.size)) === 1);

  let req = requests.at(-1);
  check('sends API key and browser-access header',
        req.headers['x-api-key'] === 'test-key' && req.headers['anthropic-dangerous-direct-browser-access'] === 'true');
  check('requests streaming with effort and fallbacks',
        req.body.stream === true && req.body.output_config?.effort === 'low' && req.body.fallbacks === 'default');
  const content = req.body.messages[0].content;
  check('prompt has selection in context and question',
        content.includes('The <selection>Curry-Howard correspondence</selection> says') &&
        content.includes('proof of a proposition') && content.endsWith('What is this?'), content);
  check('extra system prompt appended', req.body.system.endsWith('Be brief.'));

  // Comment, then follow-up: comment adds no request, and both reach the next prompt
  const n = requests.length;
  await follow('I think this is about Lean specifically', true);
  await waitFor('.turn.comment .text', 'Lean specifically');
  check('comment adds a turn without calling the LLM', requests.length === n);
  check('comment is labelled as a note', (await turns()).at(-1).meta.startsWith('Note · '));
  await follow('Who named it?');
  await page.waitForFunction(n => {
    const ts = document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.turn.llm');
    return ts.length === 2 && ts[1].textContent.includes('proofs to programs');
  }, { timeout: 10000 }, n);
  await lastLlmDone();
  req = requests.at(-1);
  const msgs = req.body.messages;
  check('follow-up sends the thread as alternating turns',
        msgs.map(m => m.role).join() === 'user,assistant,user', msgs.map(m => m.role).join());
  check('first turn keeps the page context', msgs[0].content.includes('<selection>'));
  check('prior answer is sent back', msgs[1].content.includes('proofs to programs'));
  check('comment is merged into the follow-up as a note',
        msgs[2].content === '[note] I think this is about Lean specifically\n\nWho named it?', msgs[2].content);
  check('composer is cleared after submit',
        (await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
          .querySelector('.note .composer textarea').value)) === '');

  // Copy puts the thread on the clipboard as Markdown
  const ctx = browser.defaultBrowserContext();
  await ctx.overridePermissions(base, ['clipboard-read', 'clipboard-write', 'clipboard-sanitized-write']);
  await (await $('.note-head .share-btn')).click();
  await (await $('.share .menu button[title^="Copy"]')).click();
  const clip = await page.evaluate(() => navigator.clipboard.readText());
  check('copy exports the thread as Markdown',
        clip.startsWith('> Curry-Howard correspondence') && clip.includes('**Q:** What is this?') &&
        clip.includes('**Note:** I think') && clip.includes('**claude-opus-5-5:** The **Curry-Howard**'), clip);

  check('share menu closes after a pick', await page.evaluate(() => document.querySelector('tosafot-host')
    .shadowRoot.querySelector('.share .menu').style.display === 'none'));

  await (await $('.note-head .share-btn')).click();
  await (await $('.share .menu .copy-all')).click();
  const clipAll = await page.evaluate(() => navigator.clipboard.readText());
  check('copy all exports the page link and every note as Markdown',
        clipAll.startsWith(`# [Lean tutorial](${base}/page)\n\n---\n\n> Curry-Howard correspondence`) &&
        clipAll.includes('**Note:** I think'), clipAll);

  // Post to Bluesky opens its compose page with the quote, note, and page link
  await (await $('.note-head .share-btn')).click();
  if (process.env.SHOT_SHARE) await page.screenshot({ path: process.env.SHOT_SHARE });
  const [bsky] = await Promise.all([
    browser.waitForTarget(t => t.url().startsWith('https://bsky.app/intent/compose'), { timeout: 5000 }),
    (await $('.share .menu button[title*="Bluesky"]')).click(),
  ]);
  const post = new URL(bsky.url()).searchParams.get('text');
  check('bluesky post has quote, then note, then plain page link',
        post.startsWith('“Curry-Howard correspondence”\n\nI think this is about Lean') &&
        post.endsWith('/page') && post.length <= 300, post);
  await (await bsky.page())?.close();

  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT });

  // Stop mid-stream: aborts the request, keeps the partial, re-enables Ask
  await follow('slow');
  await waitFor('.turn.llm:last-child .text', 'tick');
  check('Ask is disabled while streaming', await page.evaluate(() =>
    document.querySelector('tosafot-host').shadowRoot.querySelector('.note button.ask').disabled));
  const nTurns = (await turns()).length;
  await follow('typed while busy');
  const kept = await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
    .querySelector('.note .composer textarea').value);
  check('Enter while streaming keeps the typed text', kept === 'typed while busy' && (await turns()).length === nTurns, kept);
  await page.evaluate(() => { document.querySelector('tosafot-host').shadowRoot
    .querySelector('.note .composer textarea').value = ''; });
  await (await $('.note button.stop')).click();
  await new Promise(r => setTimeout(r, 500));
  check('Stop aborts the fetch', aborted);
  ts = await turns();
  check('stopped answer is kept and marked', ts.at(-1).status === 'Stopped.' && ts.at(-1).html.includes('tick'));
  check('Ask is re-enabled after stopping', await page.evaluate(() =>
    !document.querySelector('tosafot-host').shadowRoot.querySelector('.note button.ask').disabled));

  // Close removes note and highlight
  await closeNote();
  check('close removes the note', !(await has('.note')));
  check('close removes highlight', (await page.evaluate(() => CSS.highlights.get('tosafot')?.size)) === 0);

  // Closing mid-stream aborts the request
  aborted = false;
  await openNote();
  await submit('slow');
  await waitFor('.turn.llm .text', 'tick');
  await closeNote();
  await new Promise(r => setTimeout(r, 500));
  check('closing mid-stream aborts the fetch', aborted);

  // A note can start as a comment, with no LLM call
  const before = requests.length;
  await openNote();
  await submit('Remember to check the HoTT book', true);
  await waitFor('.turn.comment .text', 'HoTT book');
  ts = await turns();
  check('Cmd+Enter in a new note comments without calling the LLM',
        ts.length === 1 && requests.length === before, JSON.stringify(ts));
  await closeNote();

  // Esc dismisses a note that was opened but not used, even with focus in its textarea
  await openNote();
  check('note title links to the home page', await page.evaluate(() => {
    const l = document.querySelector('tosafot-host').shadowRoot.querySelector('.note-head a.home');
    return l?.href === 'https://github.com/hyperphor/tosafot' && l.target === '_blank' && l.textContent === 'Tosafot';
  }));
  check('Ask… opens an empty note with its composer focused',
        (await turns()).length === 0 && await page.evaluate(() =>
          document.querySelector('tosafot-host').shadowRoot.activeElement?.tagName === 'TEXTAREA'));
  await page.keyboard.press('Escape');
  check('Esc dismisses an unused note', !(await has('.note')));
  check('...and its highlight', (await page.evaluate(() => CSS.highlights.get('tosafot')?.size)) === 0);
  await openNote();
  await page.mouse.click(1000, 700);
  check('clicking elsewhere dismisses an unused note', !(await has('.note')));

  // Keyboard-command path: background -> content "open-note"
  await select();
  await page.bringToFront();
  const sendOpen = () => sw.evaluate(async () => {
    const [t] = await chrome.tabs.query({ active: true, currentWindow: true });
    return chrome.tabs.sendMessage(t.id, { type: 'open-note' });
  });
  const opened = await sendOpen();
  check('open-note message opens a note',
        await waitFor('.note .composer textarea', null, 3000).then(() => true, () => false));
  check('open-note replies true with a selection', opened === true);
  await page.keyboard.press('Escape');
  await page.evaluate(() => getSelection().removeAllRanges());
  check('open-note replies false without a selection',
        (await sendOpen()) === false && !(await has('.note')));

  // Selection toolbar and configurable actions
  await sw.evaluate(async () => {
    const r = await chrome.storage.local.get('snapdragon/settings');
    const s = r['snapdragon/settings'];
    s.actions = [
      { id: 'explain', label: 'Explain', place: 'toolbar', prompt: 'Explain this.', instructions: '' },
      { id: 'mine', label: 'Mine', place: 'menu', prompt: 'Do mine.', instructions: 'SECRET-INSTR' },
      { id: 'argue', label: 'Argue', place: 'off', prompt: 'Argue with this.', instructions: '' },
    ];
    await chrome.storage.local.set({ 'snapdragon/settings': s });
  });
  await new Promise(r => setTimeout(r, 300));
  const texts = sel => page.evaluate(s => [...document.querySelector('tosafot-host').shadowRoot
    .querySelectorAll(s)].map(e => e.textContent), sel);
  await select();
  await waitFor('.toolbar');
  const tbItems = await texts('.toolbar > .item');
  check('toolbar icon links to the home page', await page.evaluate(() =>
    document.querySelector('tosafot-host').shadowRoot.querySelector('.toolbar a.home')?.href
      === 'https://github.com/hyperphor/tosafot'));
  check('toolbar shows Comment, Ask…, toolbar actions, and ⋯',
        JSON.stringify(tbItems) === JSON.stringify(['Comment', 'Ask…', 'Explain', '⋯']), JSON.stringify(tbItems));
  await (await $('.toolbar .more')).click();
  if (process.env.SHOT_MENU) {
    await page.screenshot({ path: process.env.SHOT_MENU });
    await page.emulateMediaFeatures([{ name: 'prefers-color-scheme', value: 'light' }]);
    await page.screenshot({ path: process.env.SHOT_MENU.replace(/\.png$/, '-light.png') });
    await page.emulateMediaFeatures([]);
  }
  const menuItems = await texts('.toolbar .menu .item');
  check('⋯ menu lists every enabled prompt (stored first, new built-ins appended), not "off" ones',
        menuItems[0] === 'Explain' && menuItems[1] === 'Mine' && menuItems.includes('Define')
        && !menuItems.includes('Argue') && menuItems.at(-2) === 'Edit prompts…' && menuItems.at(-1) === 'All my notes…', JSON.stringify(menuItems));
  await (await $('.toolbar .menu .item.action:nth-child(2)')).click();
  await waitFor('.note');
  const ta = () => page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
    .querySelector('.note .composer textarea').value);
  check('a menu prompt opens a note with it in the box, not asked',
        (await has('.note')) && !(await has('.toolbar')) && (await ta()) === 'Do mine.'
        && !(await has('.turn')), await ta());
  await page.keyboard.press('Enter');
  await lastLlmDone();
  const actReq = requests.at(-1).body.messages.at(-1).content;
  check('action instructions are sent to the model', actReq.endsWith('Do mine.\n<instructions>SECRET-INSTR</instructions>'), actReq);
  ts = await turns();
  check('action instructions are not shown in the thread',
        ts[0].html.includes('Do mine.') && !ts.some(t => t.html.includes('SECRET')), JSON.stringify(ts[0]));
  await closeNote();

  let nreq = requests.length;
  await select();
  await waitFor('.toolbar');
  await (await $('.toolbar > .item.action')).click();
  await waitFor('.note');
  check('a toolbar button fills the box without asking', requests.length === nreq && (await ta()) === 'Explain this.');
  await page.keyboard.press('Enter');
  await lastLlmDone();
  check('Enter then asks its question', requests.length === nreq + 1 &&
        requests.at(-1).body.messages.at(-1).content.endsWith('Explain this.'));
  check('a toolbar-started note highlights its text', (await page.evaluate(() => CSS.highlights.get('tosafot')?.size)) === 1);
  await closeNote();
  check('closing it removes the highlight', (await page.evaluate(() => CSS.highlights.get('tosafot')?.size)) === 0);

  nreq = requests.length;
  await select();
  await waitFor('.toolbar');
  await (await $('.toolbar .item.comment')).click();
  await waitFor('.note .composer textarea');
  check('Comment opens an empty note in comment mode',
        (await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
          .querySelector('.note .composer textarea').placeholder)) === 'Write a comment…');
  await submit('Toolbar comment');
  await waitFor('.turn.comment .text', 'Toolbar comment');
  check('Enter in comment mode comments without calling the LLM', requests.length === nreq);
  await follow('Then a question');
  await lastLlmDone();
  check('after the first comment, Enter asks again', requests.length === nreq + 1);
  await (await $('.note-head button.delete')).click();

  // A note's Prompts menu fills the composer; Save prompt… adds to the menus.
  await openNote();
  const composer = () => page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
    .querySelector('.note .composer textarea').value);
  await (await $('.note .prompts-btn')).click();
  if (process.env.SHOT_PROMPTS) await page.screenshot({ path: process.env.SHOT_PROMPTS });
  const pItems = await texts('.note .prompts .menu .item');
  check('Prompts menu: Save prompt…, enabled prompts, Edit prompts…',
        pItems[0] === 'Save prompt…' && pItems[1] === 'Explain' && pItems[2] === 'Mine'
        && !pItems.includes('Argue') && pItems.at(-1) === 'Edit prompts…', JSON.stringify(pItems));
  check('Save prompt… is disabled with an empty composer',
        await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
          .querySelector('.note .prompts .save-prompt').disabled));
  nreq = requests.length;
  await page.evaluate(() => [...document.querySelector('tosafot-host').shadowRoot
    .querySelectorAll('.note .prompts .item.action')].find(b => b.textContent === 'Mine').click());
  check('picking a prompt fills the composer without asking',
        (await composer()) === 'Do mine.' && requests.length === nreq, await composer());
  await page.keyboard.type(' Briefly.');
  await page.keyboard.press('Enter');
  await lastLlmDone();
  const pReq = requests.at(-1).body.messages.at(-1).content;
  check('the edited prompt is asked with its instructions',
        pReq.endsWith('Do mine. Briefly.\n<instructions>SECRET-INSTR</instructions>'), pReq);
  check('no starter buttons in the note', !(await has('.note .starters')));
  await page.evaluate(() => navigator.clipboard.writeText(''));
  await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
    .querySelector('.turn.llm .copy-turn').click());
  const copied = await page.evaluate(() => navigator.clipboard.readText());
  check('an answer copies as Markdown', copied.length > 0 && !copied.includes('<'), copied);

  await (await $('.note .composer textarea')).focus();
  await page.keyboard.type('Give me quiz answers.');
  await (await $('.note .prompts-btn')).click();
  await (await $('.note .prompts .save-prompt')).click();
  await page.keyboard.type('Answers');
  await page.keyboard.press('Enter');
  await new Promise(r => setTimeout(r, 300));
  const savedActs = await sw.evaluate(async () =>
    (await chrome.storage.local.get('snapdragon/settings'))['snapdragon/settings'].actions);
  const mineNew = savedActs.find(a => a.label === 'Answers');
  check('Save prompt… stores the composer text as a menu prompt',
        mineNew?.prompt === 'Give me quiz answers.' && mineNew?.place === 'menu', JSON.stringify(mineNew));
  await closeNote();
  await select();
  await waitFor('.toolbar');
  await (await $('.toolbar .more')).click();
  check('a saved prompt shows in the toolbar menu', (await texts('.toolbar .menu .item')).includes('Answers'));
  await page.keyboard.press('Escape');
  await page.evaluate(() => getSelection().removeAllRanges());

  // Refusal is reported and excluded from later history
  await openNote();
  await submit('refuse');
  check('refusal is reported',
        await waitFor('.turn.llm .status', 'declined').then(() => true, () => false));
  await follow('Try again');
  await waitFor('.turn.llm:last-child .text', 'proofs to programs');
  const roles = requests.at(-1).body.messages.map(m => m.role).join();
  check('refused answer is left out of the history', roles === 'user', roles);
  await lastLlmDone();
  await closeNote();

  // ---- Saved notes (milestone 3); a separate URL keeps them apart from the notes above
  const savedSize = () => page.evaluate(() => CSS.highlights.get('tosafot-saved')?.size ?? 0);
  const savedText = () => page.evaluate(() =>
    [...(CSS.highlights.get('tosafot-saved') || [])].map(r => r.toString()));
  const reload = async () => {
    await page.reload();
    await page.waitForFunction(() => document.readyState === 'complete');
  };
  const clickTarget = async () => {
    const pt = await page.evaluate(() => {
      const t = [...document.querySelectorAll('p')].find(p => p.textContent.includes('Curry-Howard')).firstChild;
      const i = t.data.indexOf('Curry-Howard');
      const r = document.createRange(); r.setStart(t, i); r.setEnd(t, i + 27);
      const b = r.getBoundingClientRect();
      return { x: b.left + b.width / 2, y: b.top + b.height / 2 };
    });
    await page.mouse.click(pt.x, pt.y);
  };
  const persistUrl = `${base}/page?persist`;
  await page.goto(persistUrl);
  await openNote();
  await submit('What is this?');
  await waitFor('.turn.llm .text', 'proofs to programs');
  await lastLlmDone();
  check('there is no Save button', !(await has('.note-head button.save')));
  check('a note with a message is saved (Delete shows)',
        await (await $('.note-head button.delete')).evaluate(b => b.style.display !== 'none'));

  await reload();
  check('saved notes open on load', await waitFor('.note', null, 5000).then(() => true, () => false));
  ts = await turns();
  check('auto-opened note has its thread', ts.length === 2 && ts[1].html.includes('proofs to programs'), JSON.stringify(ts));
  await closeNote();
  check('closing a saved note leaves a saved highlight', (await savedSize()) === 1);

  await reload();
  await page.waitForFunction(() => (CSS.highlights.get('tosafot-saved')?.size ?? 0) === 1, { timeout: 5000 })
    .catch(() => {});
  check('saved note is highlighted after reload', (await savedSize()) === 1);
  check('saved highlight covers the original text', (await savedText())[0] === 'Curry-Howard correspondence',
        JSON.stringify(await savedText()));
  await new Promise(r => setTimeout(r, 300));
  check('a note you closed stays closed on load', !(await has('.note')));
  await clickTarget();
  check('clicking the highlight opens the note', await waitFor('.note', null, 3000).then(() => true, () => false));
  ts = await turns();
  check('reopened note has its thread', ts.length === 2 && ts[1].html.includes('proofs to programs'), JSON.stringify(ts));
  await new Promise(r => setTimeout(r, 300));
  await reload();
  check('a reopened note opens on load again', await waitFor('.note', null, 5000).then(() => true, () => false));
  const notePos = () => page.evaluate(() => {
    const n = document.querySelector('tosafot-host').shadowRoot.querySelector('.note');
    return { x: n.offsetLeft, y: n.offsetTop };
  });
  const p0 = await notePos();
  const head = await page.evaluate(() => {
    const r = document.querySelector('tosafot-host').shadowRoot.querySelector('.note-head .title').getBoundingClientRect();
    return { x: r.right + 30, y: r.top + r.height / 2 };
  });
  await page.mouse.move(head.x, head.y);
  await page.mouse.down();
  await page.mouse.move(head.x - 120, head.y + 90, { steps: 5 });
  await page.mouse.up();
  const p1 = await notePos();
  check('dragging moves the note', p1.x === p0.x - 120 && p1.y === p0.y + 90, JSON.stringify([p0, p1]));
  await new Promise(r => setTimeout(r, 300));
  await reload();
  await waitFor('.note', null, 5000);
  check('a dragged note reopens where it was left', JSON.stringify(await notePos()) === JSON.stringify(p1),
        JSON.stringify([p1, await notePos()]));
  await closeNote();
  await new Promise(r => setTimeout(r, 300));
  await clickTarget();
  await waitFor('.note', null, 3000);
  await follow('Who named it?');
  await page.waitForFunction(() =>
    document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.turn.llm').length === 2);
  await lastLlmDone();
  await closeNote();
  await reload();
  await page.waitForFunction(() => (CSS.highlights.get('tosafot-saved')?.size ?? 0) === 1, { timeout: 5000 });
  await clickTarget();
  await waitFor('.note', null, 3000);
  check('follow-up on a saved note persists', (await turns()).length === 4);
  const followReq = requests.at(-1).body.messages[0].content;
  check('follow-up on a reopened note still sends page context',
        followReq.includes('<selection>Curry-Howard correspondence</selection>') && followReq.includes('proof of a proposition'),
        followReq);
  await closeNote();

  variant = 'shifted';
  await reload();
  await page.waitForFunction(() => (CSS.highlights.get('tosafot-saved')?.size ?? 0) === 1, { timeout: 5000 })
    .catch(() => {});
  check('note re-anchors after the text moves', JSON.stringify(await savedText()) === '["Curry-Howard correspondence"]',
        JSON.stringify(await savedText()));

  variant = 'changed';
  await reload();
  check('note whose text is gone is listed as an orphan',
        await waitFor('.orphans .badge', '1 note not found on this page', 5000).then(() => true, () => false));
  check('orphan is not highlighted', (await savedSize()) === 0);
  await (await $('.orphans .badge')).click();
  if (process.env.SHOT_ORPHANS) await page.screenshot({ path: process.env.SHOT_ORPHANS });
  check('the orphan row offers open, move, find, and delete',
        JSON.stringify(await page.evaluate(() => [...document.querySelector('tosafot-host').shadowRoot
          .querySelectorAll('.orphans li .row-actions button')].map(b => b.className)))
          === '["open","move","find","delete"]');
  // Pages that keep changing re-run anchoring; the open list must stay open.
  await page.evaluate(() => document.body.append(Object.assign(document.createElement('p'), { textContent: 'tick' })));
  await new Promise(r => setTimeout(r, 700));
  check('orphan list stays open while the page changes',
        await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
          .querySelector('.orphans ul').style.display !== 'none'));
  await (await $('.orphans li')).click();
  await waitFor('.note', null, 3000);
  check('orphan opens with its thread', (await turns()).length === 4);
  await (await $('.note-head button.delete')).click();
  check('delete removes the note and the orphan badge', !(await has('.note')) && !(await has('.orphans')));
  variant = 'normal';
  await reload();
  await new Promise(r => setTimeout(r, 800));
  check('deleted note stays gone after reload', (await savedSize()) === 0 && !(await has('.orphans')));

  // A note made on a blog's home page remembers its post; once the post scrolls off the home
  // page, the orphan offers it, and visiting the post moves the note there.
  const orphanRows = () => page.evaluate(() => [...(document.querySelector('tosafot-host').shadowRoot
    .querySelectorAll('.orphans li') || [])].map(li => ({
      text: li.textContent,
      suggest: [...li.querySelectorAll('.suggest button')].map(b => b.title),
    })));
  const notesOpen = () => page.evaluate(() =>
    document.querySelector('tosafot-host')?.shadowRoot?.querySelectorAll('.note').length ?? 0);
  await page.goto(`${base}/blog`);
  await openNote();
  await submit('Blog thought', true);
  await waitFor('.turn.comment .text', 'Blog thought');
  await closeNote();
  blogMoved = true;
  await reload();
  await waitFor('.orphans .badge', '1 note', 5000);
  let rows = await orphanRows();
  check('a note made in a post on a listing page suggests the post',
        rows.length === 1 && rows[0].suggest[0] === `${base}/post/ch`, JSON.stringify(rows));
  await page.goto(`${base}/post/ch`);
  await page.waitForFunction(() => (CSS.highlights.get('tosafot-saved')?.size ?? 0) === 1, { timeout: 5000 })
    .catch(() => {});
  check('visiting the post shows the note there', (await savedSize()) === 1 && !(await has('.orphans')));
  await new Promise(r => setTimeout(r, 300));
  await page.goto(`${base}/blog`);
  await new Promise(r => setTimeout(r, 800));
  check('the note moved to the post: no orphan left on the listing', !(await has('.orphans')));
  blogMoved = false;
  await reload();
  await new Promise(r => setTimeout(r, 800));
  check('a moved note no longer shows on its old page', (await savedSize()) === 0);

  // Find its page: an orphan with no post looks for its text on the pages this one links to.
  await page.goto(`${base}/links?a`);
  await openNote();
  await submit('Linked thought', true);
  await waitFor('.turn.comment .text', 'Linked thought');
  await closeNote();
  await page.goto(`${base}/links?b`);
  await openNote();
  await submit('Typed-move thought', true);
  await waitFor('.turn.comment .text', 'Typed-move thought');
  await closeNote();
  linkGone = true;
  await page.goto(`${base}/links?a`);
  await waitFor('.orphans .badge', '1 note', 5000);
  await (await $('.orphans .badge')).click();
  check('no suggestion before searching', (await orphanRows())[0]?.suggest.length === 0);
  await (await $('.orphans li .find')).click();
  await waitFor('.orphans li .suggest button', 'Move to Curry-Howard post', 5000).catch(() => {});
  rows = await orphanRows();
  check('Find its page offers the linked page that has the text',
        rows[0]?.suggest.length === 1 && rows[0].suggest[0] === `${base}/post/ch`, JSON.stringify(rows));
  if (process.env.SHOT_ORPHANS) await page.screenshot({ path: process.env.SHOT_ORPHANS.replace(/\.png$/, '-find.png') });
  await (await $('.orphans li .suggest button')).click();
  check('moving the note takes it off this page', !(await has('.orphans')));

  // Move… with a typed address; a bad one is refused.
  await page.goto(`${base}/links?b`);
  await waitFor('.orphans .badge', '1 note', 5000);
  await (await $('.orphans .badge')).click();
  await (await $('.orphans li .move')).click();
  await page.keyboard.type('not a url');
  await page.keyboard.press('Enter');
  check('a bad address is refused', await waitFor('.orphans .move-form .err', 'https://', 2000).then(() => true, () => false));
  await page.evaluate(() => { document.querySelector('tosafot-host').shadowRoot.querySelector('.orphans .move-form input').value = ''; });
  await page.keyboard.type(`${base}/post/ch`);
  await page.keyboard.press('Enter');
  check('moving by address takes it off this page', !(await has('.orphans')));
  linkGone = false;
  await page.goto(`${base}/post/ch`);
  await page.waitForFunction(() => document.querySelector('tosafot-host')?.shadowRoot
    ?.querySelectorAll('.note').length === 2, { timeout: 5000 }).catch(() => {});
  // The blog note was closed before it moved, so it stays closed; moved orphans open.
  check('moved notes show on their new page', (await notesOpen()) === 2 && (await savedSize()) === 1,
        JSON.stringify([await notesOpen(), await savedSize()]));
  await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
    .querySelectorAll('.note-head button.delete').forEach(b => b.click()));

  // The moved blog note no longer points at a post: if its text goes, it suggests nothing.
  postGone = true;
  await reload();
  await waitFor('.orphans .badge', '1 note', 5000);
  rows = await orphanRows();
  check('a moved note whose text goes suggests no page', rows.length === 1 && rows[0].suggest.length === 0,
        JSON.stringify(rows));
  await (await $('.orphans .badge')).click();
  await (await $('.orphans li .delete')).click();
  await (await $('.orphans li .delete')).click();
  check('an orphan can be deleted from the list', !(await has('.orphans')));
  postGone = false;

  // A post's own page: its unlinked title gives no permalink, so a related post's page that
  // happens to share the phrase doesn't take the note.
  await page.goto(`${base}/post/rel`);
  await openNote();
  await submit('Rel thought', true);
  await waitFor('.turn.comment .text', 'Rel thought');
  await closeNote();
  await page.goto(`${base}/post/related`);
  await new Promise(r => setTimeout(r, 800));
  check('a related post does not take the note', (await savedSize()) === 0 && (await notesOpen()) === 0);
  await page.goto(`${base}/post/rel`);
  await page.waitForFunction(() => (CSS.highlights.get('tosafot-saved')?.size ?? 0) === 1, { timeout: 5000 })
    .catch(() => {});
  check('the note stays on its post', (await savedSize()) === 1);
  await clickTarget();
  await waitFor('.note', null, 3000);
  await (await $('.note-head button.delete')).click();

  // Comments save automatically; notes still anchor when the page renders their text late
  await page.goto(`${base}/page?late`);
  await openNote();
  await submit('Check against the HoTT book', true);
  await waitFor('.turn.comment .text', 'HoTT book');
  check('commenting saves the note',
        await (await $('.note-head button.delete')).evaluate(b => b.style.display !== 'none'));
  await closeNote();
  variant = 'late';
  await reload();
  check('late-rendered text: note placed once it appears',
        await page.waitForFunction(() => (CSS.highlights.get('tosafot-saved')?.size ?? 0) === 1, { timeout: 5000 })
          .then(() => true, () => false));
  check('late-rendered text: no orphan badge left', !(await has('.orphans')));
  variant = 'normal';

  // Comments can be edited, and the edit is saved.
  await page.goto(`${base}/page`);
  await openNote();
  await submit('Frist draft', true);
  await waitFor('.turn.comment .text', 'Frist');
  check('a comment has an edit button', await has('.turn.comment .edit-turn'));
  await (await $('.turn.comment .edit-turn')).click();
  await waitFor('.turn.comment .editor textarea');
  check('the editor holds the comment text', await page.evaluate(() => document.querySelector('tosafot-host')
    .shadowRoot.querySelector('.turn.comment .editor textarea').value === 'Frist draft'));
  await page.keyboard.down('Meta'); await page.keyboard.press('a'); await page.keyboard.up('Meta');
  await page.keyboard.type('First draft');
  await page.keyboard.press('Enter');
  await waitFor('.turn.comment .text', 'First draft');
  check('saving the edit shows the new text, marked edited',
        !(await has('.turn.comment .editor')) && (await turns()).at(-1).meta.includes('edited'));
  await new Promise(r => setTimeout(r, 300));
  await closeNote();
  await reload();
  await clickTarget();
  await waitFor('.note .turn.comment', null, 5000);
  const et = (await turns()).at(-1);
  check('the edit survives a reload', et.html.includes('First draft') && et.meta.includes('edited'), JSON.stringify(et));
  await (await $('.note-head button.delete')).click();

  // Export to notebook: hidden until a folder is set; then writes the latest journal.
  // Headless Chrome has no folder picker, so the graph is an OPFS folder (always writable).
  await page.goto(`${base}/page`);
  await openNote();
  await submit('Worth a journal entry', true);
  await waitFor('.turn.comment .text', 'journal entry');
  check('no notebook export until a folder is set', !(await has('.share .menu .export')));
  await closeNote();
  await sw.evaluate(async () => {
    const root = await navigator.storage.getDirectory();
    const g = await root.getDirectoryHandle('graph', { create: true });
    const j = await g.getDirectoryHandle('journals', { create: true });
    for (const [n, t] of [['2026_11_14.md', '- older\n'], ['2026_11_15.md', '- earlier block\n\t- kid\n']]) {
      const w = await (await j.getFileHandle(n, { create: true })).createWritable();
      await w.write(t); await w.close();
    }
    const db = await new Promise((ok, no) => {
      const r = indexedDB.open('tosafot-files', 1);
      r.onupgradeneeded = () => r.result.createObjectStore('handles');
      r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error);
    });
    await new Promise((ok, no) => {
      const t = db.transaction('handles', 'readwrite');
      t.objectStore('handles').put(g, 'graph');
      t.oncomplete = ok; t.onerror = () => no(t.error);
    });
    const k = 'snapdragon/settings';
    const s = (await chrome.storage.local.get(k))[k];
    await chrome.storage.local.set({ [k]: { ...s, 'pkg-folder': 'graph', 'pkg-tag': 'tosafot',
                                            'pkg-label': 'Into my notes' } });
  });
  await new Promise(r => setTimeout(r, 300));
  await clickTarget();
  await waitFor('.note', null, 3000);
  check('export menu item uses the configured name',
        (await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
          .querySelector('.share .menu .export')?.textContent)) === 'Into my notes');
  check('page export item says it goes to Logseq',
        (await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
          .querySelector('.share .menu .export-pkg-page')?.textContent)) === 'All notes to a Logseq page');
  const journal = () => sw.evaluate(async () => {
    const j = await (await (await navigator.storage.getDirectory()).getDirectoryHandle('graph'))
      .getDirectoryHandle('journals');
    return (await (await j.getFileHandle('2026_11_15.md')).getFile()).text();
  });
  const exportNote = async () => {
    await page.evaluate(() => { document.querySelector('tosafot-host').shadowRoot.querySelector('.note-msg').textContent = ''; });
    await (await $('.note-head .share-btn')).click();
    await (await $('.share .menu .export')).click();
    await waitFor('.note-msg', 'Added to 2026_11_15.md');
  };
  await exportNote();
  let jt = await journal();
  check('export appends the note to the latest journal',
        jt.startsWith('- earlier block\n\t- kid\n- [') && jt.includes(') #tosafot\n  id:: ')
        && jt.includes('\t- > Curry-Howard correspondence\n'), jt);
  await follow('Second thought', true);
  await waitFor('.note .thread', 'Second thought');
  await exportNote();
  jt = await journal();
  check('re-export updates the block in place',
        (jt.match(/id:: /g) || []).length === 1 && jt.includes('\t- Second thought\n'), jt);

  // Export all of the page's notes to a page of their own.
  const pages = () => sw.evaluate(async () => {
    const p = await (await (await navigator.storage.getDirectory()).getDirectoryHandle('graph'))
      .getDirectoryHandle('pages');
    const out = {};
    for await (const [n, h] of p.entries()) out[n] = await (await h.getFile()).text();
    return out;
  });
  const exportPage = async () => {
    await page.evaluate(() => { document.querySelector('tosafot-host').shadowRoot.querySelector('.note-msg').textContent = ''; });
    await (await $('.note-head .share-btn')).click();
    await (await $('.share .menu .export-pkg-page')).click();
    await waitFor('.note-msg', 'on tosafot/');
  };
  await exportPage();
  let pg = await pages();
  let [pname, ptext] = Object.entries(pg)[0] ?? [];
  check('page export writes one page, named with the tag as namespace',
        Object.keys(pg).length === 1 && pname.startsWith('tosafot%2F'), JSON.stringify(Object.keys(pg)));
  check('the page has url:: and the note keyed by tosafot-id::',
        ptext?.includes(`url:: ${base}/page\n`) && ptext.includes('- > Curry-Howard correspondence\n  tosafot-id:: ')
        && !/^\s*id:: /m.test(ptext), ptext);
  const nNotes = (ptext.match(/tosafot-id:: /g) || []).length;
  await follow('Third thought', true);
  await waitFor('.note .thread', 'Third thought');
  await exportPage();
  pg = await pages();
  ptext = pg[pname];
  check('page re-export updates the note in place',
        Object.keys(pg).length === 1 && (ptext.match(/tosafot-id:: /g) || []).length === nNotes
        && (ptext.match(/Third thought/g) || []).length === 1, ptext);
  await closeNote();

  // ---- Export page with notes: one HTML file that shows the notes without the extension
  await sw.evaluate(async () => {
    const k = 'snapdragon/settings';
    const s = (await chrome.storage.local.get(k))[k];
    await chrome.storage.local.set({ [k]: { ...s, 'author-name': 'Test Author' } });
  });
  await page.goto(`${base}/page?export`);
  await new Promise(r => setTimeout(r, 300));
  // Everything below finds a note by the text of its quote.
  const selectText = (sel, text) => page.evaluate((sel, text) => {
    const t = document.querySelector(sel).firstChild;
    const r = document.createRange();
    r.setStart(t, t.data.indexOf(text)); r.setEnd(t, t.data.indexOf(text) + text.length);
    getSelection().removeAllRanges(); getSelection().addRange(r);
    document.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }));
  }, sel, text);
  const notesIn = p => p.evaluate(() =>
    [...document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.note')].map(n => ({
      quote: n.querySelector('.quote').textContent, x: n.offsetLeft, y: n.offsetTop,
      compact: n.classList.contains('compact'),
      metas: [...n.querySelectorAll('.turn .meta')].map(m => m.textContent),
      html: [...n.querySelectorAll('.turn .text')].map(m => m.innerHTML),
    })));
  const dragNote = async (p, quote, dx, dy) => {
    const h = await p.evaluate(q => {
      const n = [...document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.note')]
        .find(n => n.querySelector('.quote').textContent.includes(q));
      const r = n.querySelector('.note-head .title').getBoundingClientRect();
      return { x: r.right + 30, y: r.top + r.height / 2 };
    }, quote);
    await p.mouse.move(h.x, h.y);
    await p.mouse.down();
    await p.mouse.move(h.x + dx, h.y + dy, { steps: 5 });
    await p.mouse.up();
  };
  await selectText('#intro', 'proof of a proposition');
  await waitFor('.toolbar');
  await (await $('.toolbar .item.ask')).click();
  await waitFor('.note .composer textarea');
  await submit('Key idea of the page', true);
  await waitFor('.turn.comment .text', 'Key idea');
  await openNote();
  await submit('What is this?');
  await page.waitForFunction(() => [...document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.note')]
    .some(n => n.textContent.includes('proofs to programs') && !n.querySelector('button.ask').disabled),
  { timeout: 10000 });
  await dragNote(page, 'Curry-Howard', -100, 60);
  await new Promise(r => setTimeout(r, 300));
  // The page changes its URL after load; its notes must still export.
  await page.evaluate(() => history.replaceState(null, '', location.pathname + '?after-load'));
  // A script the page ran; the export must not carry it.
  await page.evaluate(() => document.body.append(
    Object.assign(document.createElement('script'), { textContent: 'window.__pageScriptRan = true;' })));
  const inExtension = await notesIn(page);

  const dlDir = fs.mkdtempSync(path.join(os.tmpdir(), 'tosafot-e2e-'));
  await (await browser.target().createCDPSession())
    .send('Browser.setDownloadBehavior', { behavior: 'allow', downloadPath: dlDir });
  // From the ask note: the compact comment note hides its header until hovered.
  await page.evaluate(() => {
    const n = [...document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.note')]
      .find(n => n.querySelector('.quote').textContent.includes('Curry-Howard'));
    n.querySelector('.note-head .share-btn').click();
    n.querySelector('.share .menu .export-page').click();
  });
  let dlName;
  for (let i = 0; i < 100 && !dlName; i++) {
    await new Promise(r => setTimeout(r, 100));
    dlName = fs.readdirSync(dlDir).find(f => f.endsWith('.html'));
  }
  check('export downloads an HTML file named for the page', dlName === 'lean-tutorial-tosafot.html', String(dlName));

  if (dlName) {
    viewerBrowser = await puppeteer.launch({ headless: true, args: ['--no-first-run'] });
    const vp = await viewerBrowser.newPage();
    const extRequests = [], pageErrors = [];
    vp.on('request', r => { if (r.url().startsWith('chrome-extension:')) extRequests.push(r.url()); });
    vp.on('pageerror', e => pageErrors.push(e.message));
    await vp.setViewport({ width: 1280, height: 800 });
    await vp.goto(pathToFileURL(path.join(dlDir, dlName)).href);
    const vWait = (sel, timeout = 5000) => vp.waitForFunction(
      s => document.querySelector('tosafot-host')?.shadowRoot?.querySelector(s), { timeout }, sel)
      .then(() => true, () => false);
    check('exported page shows its header card without the extension', await vWait('.card'));
    check('header card names the author',
          (await vp.evaluate(() => document.querySelector('tosafot-host').shadowRoot.querySelector('.card .by')
            .textContent)) === 'Annotated by Test Author with Tosafot');
    check('page scripts are stripped; only the data and viewer remain',
          await vp.evaluate(() => document.scripts.length === 2 && !window.__pageScriptRan
                            && document.getElementById('tosafot-export')?.type === 'application/json'));
    const vNotes = await notesIn(vp);
    check('exported page shows both notes', vNotes.length === 2, JSON.stringify(vNotes));
    check('both passages highlighted', (await vp.evaluate(() => CSS.highlights.get('tosafot')?.size)) === 2);
    const byQuote = (ns, q) => ns.find(n => n.quote.includes(q));
    const ask = byQuote(vNotes, 'Curry-Howard'), cmt = byQuote(vNotes, 'proof of a proposition');
    check('turns are labelled with the author, model, and Note',
          ask?.metas[0].startsWith('Test Author · ') && ask?.metas[1].startsWith('claude-opus-5-5 · ')
          && cmt?.metas[0].startsWith('Note · '), JSON.stringify(vNotes.map(n => n.metas)));
    check('answers keep their rendered Markdown', ask?.html[1].includes('<strong>Curry-Howard</strong>'), ask?.html[1]);
    check('a note ending in a comment opens compact', cmt?.compact === true);
    check('notes sit where they were in the extension, dragged one included',
          inExtension.every(e => { const v = byQuote(vNotes, e.quote.slice(0, 12));
                                   return v && Math.abs(v.x - e.x) <= 1 && Math.abs(v.y - e.y) <= 1; }),
          JSON.stringify([inExtension.map(({ quote, x, y }) => ({ quote, x, y })),
                          vNotes.map(({ quote, x, y }) => ({ quote, x, y }))]));

    await dragNote(vp, 'Curry-Howard', 50, 40);
    const moved = byQuote(await notesIn(vp), 'Curry-Howard');
    check('notes can be dragged', moved?.x === ask?.x + 50 && moved?.y === ask?.y + 40, JSON.stringify([ask, moved]));
    await vp.evaluate(() => [...document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.note')]
      .find(n => n.querySelector('.quote').textContent.includes('Curry-Howard'))
      .querySelector('.note-head button.close').click());
    check('× closes a note, leaving its text highlighted',
          (await notesIn(vp)).length === 1 && (await vp.evaluate(() => CSS.highlights.get('tosafot-saved')?.size)) === 1);
    const pt = await vp.evaluate(() => {
      const t = document.querySelector('#target').firstChild;
      const r = document.createRange(); r.setStart(t, 4); r.setEnd(t, 31);
      const b = r.getBoundingClientRect();
      return { x: b.left + b.width / 2, y: b.top + b.height / 2 };
    });
    await vp.mouse.click(pt.x, pt.y);
    check('clicking the highlight reopens the note', (await notesIn(vp)).length === 2);
    const toggle = () => vp.evaluate(() =>
      document.querySelector('tosafot-host').shadowRoot.querySelector('.card .actions button').click());
    await toggle();
    const hidden = (await notesIn(vp)).length;
    await toggle();
    check('Hide/Show notes toggles them all', hidden === 0 && (await notesIn(vp)).length === 2);

    // ---- A reader without the extension replies, starts a note, and saves a copy to send back
    const vShadow = fn => vp.evaluate(fn);
    vp.on('dialog', d => d.accept('Reader Bob'));
    check('no Save button before any reply',
          await vShadow(() => document.querySelector('tosafot-host').shadowRoot
            .querySelector('.card .save').style.display === 'none'));
    await vp.evaluate(() => {
      const n = [...document.querySelector('tosafot-host').shadowRoot.querySelectorAll('.note')]
        .find(n => n.querySelector('.quote').textContent.includes('Curry-Howard'));
      n.querySelector('.composer textarea').value = 'I disagree <b>strongly</b>.';
      n.querySelector('.composer button.reply').click();
    });
    const afterReply = byQuote(await notesIn(vp), 'Curry-Howard');
    check('a reply shows under the reader\'s name, as plain text',
          afterReply?.metas.at(-1).startsWith('Reader Bob · ')
          && afterReply?.html.at(-1) === 'I disagree &lt;b&gt;strongly&lt;/b&gt;.'
          && afterReply?.metas[0].startsWith('Test Author · '), JSON.stringify(afterReply));
    check('the card lists who replied',
          (await vShadow(() => document.querySelector('tosafot-host').shadowRoot.querySelector('.card .replies')
            .textContent)) === 'Replies from Reader Bob');
    await vp.evaluate(() => {
      const t = document.querySelector('#target').nextElementSibling.firstChild;
      const i = t.data.indexOf('a function');
      const r = document.createRange(); r.setStart(t, i); r.setEnd(t, i + 'a function'.length);
      getSelection().removeAllRanges(); getSelection().addRange(r);
      document.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }));
    });
    check('selecting text offers a Comment button', await vWait('.bubble'));
    await vp.evaluate(() => document.querySelector('tosafot-host').shadowRoot.querySelector('.bubble').click());
    await vp.keyboard.type('Why a function?');
    await vp.keyboard.press('Enter');
    const fresh = byQuote(await notesIn(vp), 'a function');
    check('a reader can start a note on selected text',
          fresh?.metas.length === 1 && fresh.metas[0].startsWith('Reader Bob · '), JSON.stringify(fresh));
    check('a reader\'s note is highlighted in its own color',
          (await vp.evaluate(() => CSS.highlights.get('tosafot-reply')?.size)) === 1);

    const vDl = fs.mkdtempSync(path.join(os.tmpdir(), 'tosafot-e2e-reply-'));
    await (await viewerBrowser.target().createCDPSession())
      .send('Browser.setDownloadBehavior', { behavior: 'allow', downloadPath: vDl });
    await vShadow(() => document.querySelector('tosafot-host').shadowRoot.querySelector('.card .save').click());
    let replyName;
    for (let i = 0; i < 100 && !replyName; i++) {
      await new Promise(r => setTimeout(r, 100));
      replyName = fs.readdirSync(vDl).find(f => f.endsWith('.html'));
    }
    check('Save with replies downloads a copy named for the reader',
          replyName === 'lean-tutorial-tosafot-reader-bob.html', String(replyName));
    if (replyName) {
      const rp = await viewerBrowser.newPage();
      rp.on('pageerror', e => pageErrors.push(e.message));
      await rp.setViewport({ width: 1280, height: 800 });
      await rp.goto(pathToFileURL(path.join(vDl, replyName)).href);
      await rp.waitForFunction(() => document.querySelector('tosafot-host')?.shadowRoot?.querySelector('.card'),
                               { timeout: 5000 });
      const rNotes = await notesIn(rp);
      check('the saved copy has the notes and the replies',
            rNotes.length === 3
            && byQuote(rNotes, 'Curry-Howard')?.metas.at(-1).startsWith('Reader Bob · ')
            && byQuote(rNotes, 'a function')?.html[0] === 'Why a function?', JSON.stringify(rNotes));
      const left = await rp.evaluate(() => ({ scripts: document.scripts.length,
                                              hosts: document.querySelectorAll('tosafot-host').length,
                                              styles: document.querySelectorAll('style[data-tosafot]').length }));
      check('the saved copy carries one viewer and no leftover UI',
            left.scripts === 2 && left.hosts === 1 && left.styles <= 4, JSON.stringify(left));
      await rp.close();
    }
    fs.rmSync(vDl, { recursive: true, force: true });
    check('the exported page makes no requests to the extension', extRequests.length === 0, extRequests.join(' '));
    check('the exported page raises no errors', pageErrors.length === 0, pageErrors.join(' | '));
    await viewerBrowser.close();
    viewerBrowser = null;
  }
  fs.rmSync(dlDir, { recursive: true, force: true });
  await page.evaluate(() => document.querySelector('tosafot-host').shadowRoot
    .querySelectorAll('.note-head button.close').forEach(b => b.click()));

  // Notes index: the toolbar's ⋯ menu opens it; it lists, searches, and deletes saved notes.
  await select();
  await waitFor('.toolbar');
  await (await $('.toolbar .more')).click();
  const [idxTarget] = await Promise.all([
    browser.waitForTarget(t => t.url().endsWith('/notes.html'), { timeout: 5000 }).catch(() => null),
    (await $('.toolbar .menu .index')).click(),
  ]);
  check('toolbar menu opens the notes index', !!idxTarget);
  if (idxTarget) await (await idxTarget.page())?.close();
  const idx = await browser.newPage();
  await idx.goto(`chrome-extension://${extId}/notes.html`);
  await idx.waitForSelector('.page');
  if (process.env.SHOT_INDEX) {
    await idx.click('li.note summary');
    await idx.screenshot({ path: process.env.SHOT_INDEX, fullPage: true });
    await idx.click('li.note summary');
  }
  const idxState = () => idx.evaluate(() => ({
    pages: document.querySelectorAll('.page').length,
    notes: document.querySelectorAll('li.note').length,
    count: document.querySelector('#count').textContent,
    sites: [...document.querySelectorAll('#site option')].map(o => o.value),
  }));
  let is = await idxState();
  check('notes index groups saved notes by page', is.pages >= 2 && is.notes >= 2, JSON.stringify(is));
  check('notes index offers a site filter', is.sites.includes('127.0.0.1'), JSON.stringify(is.sites));
  await idx.type('#q', 'third thought');
  is = await idxState();
  check('notes index search narrows to the matching note', is.notes === 1, JSON.stringify(is));
  const goHref = await idx.$eval('li.note a', a => a.href);
  check('a note links to its passage with a text fragment', goHref.includes('#:~:text=Curry%2DHoward'), goHref);
  await idx.click('li.note summary');
  check('opening a note shows its thread',
        await idx.$eval('li.note .thread', t => t.textContent.includes('Third thought')));
  const nBefore = (await idx.evaluate(() => document.querySelector('#count').textContent)).split(' of ')[1];
  await idx.click('li.note .delete');
  check('delete asks for a second click', (await idx.$eval('li.note .delete', b => b.textContent)) === 'Really delete?');
  await idx.click('li.note .delete');
  await idx.waitForFunction(() => document.querySelectorAll('li.note').length === 0);
  await idx.reload();
  await idx.waitForSelector('.page');
  const nAfter = (await idx.evaluate(() => document.querySelector('#count').textContent)).split(' of ')[1];
  check('deleted note is gone from the store', parseInt(nAfter) === parseInt(nBefore) - 1, `${nBefore} -> ${nAfter}`);
  await idx.close();

  // Missing key -> settings prompt
  await setProvider('');
  await openNote();
  await submit('Explain');
  check('missing key shows settings prompt',
        await waitFor('.turn.llm .status.error', 'Open settings').then(() => true, () => false));
} finally {
  await viewerBrowser?.close();
  await browser.close();
  server.close();
}

console.log(failures ? `\n${failures} check(s) failed` : '\nAll checks passed');
process.exit(failures ? 1 : 0);
