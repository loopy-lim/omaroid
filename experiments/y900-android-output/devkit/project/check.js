const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');

const budget = 16667;
const fixtures = [[], [budget - 1, budget, budget + 1], [4294967295, 2],
  Array.from({ length: 4096 }, (_, i) => (i * 7919) % 33000)];
for (const samples of fixtures) {
  const run = spawnSync('./frame-stats', [String(budget)], {
    input: samples.join('\n'), encoding: 'utf8', timeout: 15000,
  });
  assert.ifError(run.error);
  assert.equal(run.status, 0, run.stderr);
  const total = samples.reduce((sum, value) => sum + value, 0);
  const late = samples.filter(value => value > budget).length;
  assert.equal(run.stdout, `${samples.length} ${total} ${late}\n`);
}
console.log(`frame-stats: ${fixtures.length} fixtures passed`);
