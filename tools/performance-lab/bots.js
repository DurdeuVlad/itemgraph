// Player bots for lab.py. Started as: node bots.js <port>, with mineflayer on NODE_PATH.
// Reads one JSON order per line on stdin and answers each with one JSON line on stdout.
'use strict';
const mineflayer = require('mineflayer');
const { Vec3 } = require('vec3');
const port = Number(process.argv[2]);
const FLOOR = -60;
const COMMANDS = [
  '/ig lookup radius.20',
  '/ig near',
  '/ig lookup user.Worker1 time.1h',
  '/ig lookup include.diamond radius.20',
  '/ig trace item diamond',
  '/ig audit',
  '/ig trace player Worker1',
];
const bots = {};
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
let playing = null;

function join(name) {
  return new Promise((resolve, reject) => {
    const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: name, version: '1.21.1', auth: 'offline' });
    bot.on('error', reject);
    bot.on('kicked', reason => reject(new Error(`${name} was kicked: ${JSON.stringify(reason)}`)));
    bot.once('spawn', () => { bots[name] = bot; resolve(); });
  });
}

/** Moves the same diamonds from one chest to the other and drops one now and then. */
async function work(bot, row, state) {
  let from = 0;
  while (!state.stop) {
    try {
      const chest = bot.blockAt(new Vec3(from ? 2 : 0, FLOOR, row));
      const window = await bot.openBlock(chest);
      for (let slot = 0; slot < window.inventoryStart; slot++) {
        if (window.slots[slot]) { await bot.clickWindow(slot, 0, 1); await sleep(50); }
      }
      bot.closeWindow(window);
      await sleep(150);
      const diamonds = bot.inventory.items().find(item => item.name === 'diamond');
      if (diamonds) { await bot.toss(diamonds.type, null, 1); state.drops++; }
      await sleep(150);
      const other = await bot.openBlock(bot.blockAt(new Vec3(from ? 0 : 2, FLOOR, row)));
      for (let slot = other.inventoryStart; slot < other.slots.length; slot++) {
        if (other.slots[slot]) { await bot.clickWindow(slot, 0, 1); await sleep(50); }
      }
      bot.closeWindow(other);
      from = 1 - from;
      state.trips++;
    } catch (error) {
      state.errors++;
    }
    await sleep(150);
  }
}

/** Sends one command, waits for the first line of the result, and starts the next one a second after the last. */
async function moderate(bot, offset, state) {
  for (let i = offset; !state.stop; i++) {
    const command = COMMANDS[i % COMMANDS.length];
    const started = process.hrtime.bigint();
    const answered = await new Promise(resolve => {
      const timer = setTimeout(() => done(false), 10000);
      let searching = false;
      const listen = text => {
        if (/Searching\.\.\./.test(text)) searching = true;
        else if (searching) done(text);
        else if (/Incorrect argument|Unknown or incomplete/.test(text)) done(false);
      };
      function done(value) { clearTimeout(timer); bot.removeListener('messagestr', listen); resolve(value); }
      bot.on('messagestr', listen);
      bot.chat(command);
    });
    const ms = Number(process.hrtime.bigint() - started) / 1e6;
    (state.answers[command] ??= { ms: [], unanswered: 0, sample: '' });
    if (answered === false) state.answers[command].unanswered++;
    else { state.answers[command].ms.push(Math.round(ms * 10) / 10); state.answers[command].sample = answered.slice(0, 120); }
    await sleep(Math.max(100, 1000 - ms));
  }
}

const orders = {
  async join({ names }) { for (const name of names) await join(name); return {}; },
  async play({ workers, moderators, seconds }) {
    const state = { stop: false, trips: 0, drops: 0, errors: 0, answers: {} };
    playing = [
      ...workers.map((name, i) => work(bots[name], 1 + 3 * i, state)),
      ...moderators.map((name, i) => moderate(bots[name], i * 2, state)),
    ];
    await sleep(seconds * 1000);
    state.stop = true;
    await Promise.all(playing);
    return state;
  },
  async quit() { for (const bot of Object.values(bots)) bot.quit(); setTimeout(() => process.exit(0), 300); return {}; },
};
require('readline').createInterface({ input: process.stdin }).on('line', async line => {
  const order = JSON.parse(line);
  try { process.stdout.write(JSON.stringify({ ok: true, result: await orders[order.do](order) }) + '\n'); }
  catch (error) { process.stdout.write(JSON.stringify({ ok: false, error: String(error && error.stack) }) + '\n'); }
});
