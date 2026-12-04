const { test } = require('node:test');
const assert = require('node:assert/strict');
const { cueTimes } = require('../../main/resources/static/evernight-video/speech-timeline.js');

test('native WAV words locate repeated numbers after emoji in code-point coordinates', () => {
  const text = '🔭看＃7，再看12和7。';
  const words = ['看', '7', '再看', '12', '和', '7'].map((word, i) => ({
    word, startTime: (i + 1) * 0.5, endTime: (i + 1) * 0.5 + 0.2
  }));
  assert.deepEqual(cueTimes(words, text, [3, 7, 10], new Float32Array(4000), 1000),
                   { source: 'alignment', seconds: [1, 2, 3] });
});

test('timing fallback follows silence, retains the order within one clause, and covers an old WAV', () => {
  const samples = new Float32Array(5000).fill(0.5);
  samples.fill(0, 2400, 3000);
  const text = '先看，7和12。';
  const { seconds, source } = cueTimes([{ word: '不同', startTime: 0, endTime: 1 }], text, [3, 5], samples, 1000);
  assert.equal(source, 'estimate');
  assert.deepEqual(seconds, [2.95, 3.975]);
  assert.deepEqual(cueTimes([], text, [3, 5], samples, 1000).seconds, seconds);
});
