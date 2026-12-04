// 字幕和音频共用一份 WAV。先读 LIST/INFO 注释，再把缓冲区交给 decodeAudioData。
const SpeechTimeline = (() => {
  function* chunks(view, start, end) {
    for (let p = start; p + 8 <= end;) {
      const id = view.getUint32(p);
      const size = view.getUint32(p + 4, true);
      p += 8;
      if (p + size > end) return;
      yield { id, p, size };
      p += size + (size & 1);
    }
  }

  function words(buffer) {
    const view = new DataView(buffer);
    if (view.byteLength < 12 || view.getUint32(0) !== 0x52494646 || view.getUint32(8) !== 0x57415645) return [];
    for (const chunk of chunks(view, 12, view.byteLength)) {
      if (chunk.id !== 0x4c495354 || chunk.size < 4 || view.getUint32(chunk.p) !== 0x494e464f) continue;
      for (const tag of chunks(view, chunk.p + 4, chunk.p + chunk.size)) {
        if (tag.id !== 0x49434d54 || !tag.size) continue;
        const comment = new TextDecoder().decode(new Uint8Array(buffer, tag.p, tag.size)).replace(/\0+$/, '');
        try {
          const data = JSON.parse(comment);
          if (Array.isArray(data?.words)) return data.words;
        } catch { /* 其他 WAV 的普通文字注释。 */ }
      }
    }
    return [];
  }

  // 标点、空白与大小写不影响边界。按顺序匹配全文，重复台词也只消费一次。
  // 时间使用云端合成后的秒数，换算到最终混音采样率。
  const normalize = (s) => s.normalize('NFKC').toLowerCase().replace(/[^\p{L}\p{M}\p{N}]/gu, '');

  function alignedWords(words, expected, rate, sampleCount) {
    if (!words.length || !expected) return null;
    const spans = [];
    let offset = 0, lastStart = -1;
    for (const item of words) {
      if (typeof item?.word !== 'string') return null;
      const token = normalize(item.word);
      if (!token) continue;
      const { startTime, endTime } = item;
      if (!Number.isFinite(startTime) || !Number.isFinite(endTime) || startTime < 0 || startTime < lastStart
          || endTime < startTime || endTime > sampleCount / rate + 0.025 || !expected.startsWith(token, offset)) return null;
      spans.push({ offset, length: token.length, startTime, endTime });
      lastStart = startTime;
      offset += token.length;
    }
    return offset === expected.length ? spans : null;
  }

  function cuts(words, lines, rate, sampleCount) {
    if (!lines?.length) return null;
    const text = lines.map(normalize);
    if (text.some((s) => !s)) return null;
    const spans = alignedWords(words, text.join(''), rate, sampleCount);
    if (!spans) return null;
    const starts = new Map(spans.map(s => [s.offset, Math.round(s.startTime * rate)]));
    const result = [0];
    let offset = 0;
    for (const line of text.slice(0, -1)) {
      offset += line.length;
      const start = starts.get(offset);
      if (start == null || start <= result.at(-1) || start >= sampleCount) return null;
      result.push(start);
    }
    return [...result, sampleCount];
  }

  /**
   * 把整段配音切给多句字幕（一个场景的配音是一次合成的整段，语气连贯）。
   *
   * <p>先找出音频里所有 ≥80ms 的停顿，再用动态规划从中选出 n-1 个切点，综合两点取全局最优：
   * 各句时长尽量符合按字数估算的比例（对数误差平方），且尽量切在较长的停顿（句间换气）上。
   * 切点放在停顿末尾，字幕在下一句开口前切换。实测（分段合成后拼接、接缝位置已知）7 处接缝误差均 ≤0.3 秒；
   * 逐个贪心找停顿时一处选错会连带后面整句错位。
   * @returns 长度 weights.length + 1 的样本下标
   */
  function splitAtPauses(samples, rate, weights) {
    const n = weights.length;
    const len = samples.length;
    const cuts = new Array(n + 1).fill(0);
    cuts[n] = len;
    if (n <= 1 || len === 0) return cuts;
    const w = weights.map((x) => Math.max(0.05, x));
    const totalW = w.reduce((a, b) => a + b, 0);
    const proportional = () => {
      let acc = 0;
      for (let k = 1; k < n; k++) {
        acc += w[k - 1];
        cuts[k] = Math.round((len * acc) / totalW);
      }
      return cuts;
    };

    // 每 10ms 一格的平均幅度；静音阈值 = 语音电平（70 分位）的 12%
    const hop = Math.max(1, Math.floor(rate / 100));
    const cells = Math.ceil(len / hop);
    const energy = new Float32Array(cells);
    for (let c = 0; c < cells; c++) {
      let sum = 0;
      const end = Math.min(len, (c + 1) * hop);
      for (let i = c * hop; i < end; i += 2) sum += Math.abs(samples[i]);
      energy[c] = sum / Math.max(1, (end - c * hop) / 2);
    }
    const sorted = Float32Array.from(energy).sort();
    const thr = Math.max(sorted[Math.floor(cells * 0.7)] * 0.12, 1e-4);
    const MIN_RUN = 8;
    const pos = [];
    const strength = [];
    let start = -1;
    for (let c = 0; c <= cells; c++) {
      const silent = c < cells && energy[c] < thr;
      if (silent && start < 0) start = c;
      if (!silent && start >= 0) {
        if (c - start >= MIN_RUN && start > 0 && c < cells) {
          pos.push(Math.min(len - 1, c * hop - Math.floor(0.05 * rate)));
          strength.push(Math.min((c - start) * hop / rate, 0.6) / 0.6);
        }
        start = -1;
      }
    }
    const m = pos.length;
    if (m < n - 1) return proportional();

    const BETA = 0.4;
    const per = len / totalW;   // 每单位权重的样本数（整段平均语速）
    const segCost = (a, b, wi) => {
      const r = Math.log(Math.max(1, b - a) / (wi * per));
      return r * r;
    };
    // f[i][j]：前 i 句已切完、第 i 个切点取第 j 个停顿的最小代价
    const f = Array.from({ length: n }, () => new Float64Array(m).fill(Infinity));
    const back = Array.from({ length: n }, () => new Int32Array(m).fill(-1));
    for (let j = 0; j < m; j++) f[1][j] = segCost(0, pos[j], w[0]) + BETA * (1 - strength[j]);
    for (let i = 2; i < n; i++) {
      for (let j = i - 1; j < m; j++) {
        let best = Infinity;
        let bj = -1;
        for (let p = i - 2; p < j; p++) {
          const fp = f[i - 1][p];
          if (fp === Infinity) continue;
          const c = fp + segCost(pos[p], pos[j], w[i - 1]);
          if (c < best) { best = c; bj = p; }
        }
        if (bj >= 0) {
          f[i][j] = best + BETA * (1 - strength[j]);
          back[i][j] = bj;
        }
      }
    }
    let end = Infinity;
    let j = -1;
    for (let q = 0; q < m; q++) {
      if (f[n - 1][q] === Infinity) continue;
      const c = f[n - 1][q] + segCost(pos[q], len, w[n - 1]);
      if (c < end) { end = c; j = q; }
    }
    if (j < 0) return proportional();
    for (let i = n - 1; i >= 1; i--) {
      cuts[i] = pos[j];
      j = back[i][j];
    }
    return cuts;
  }

  // Offsets are Unicode code points in the text actually sent to synthesis.
  function cueTimes(words, text, offsets, samples, rate) {
    const chars = Array.from(text);
    if (offsets.some((i, k) => !Number.isInteger(i) || i < 0 || i >= chars.length || (k && i <= offsets[k - 1])))
      throw new Error('Invalid speech cue offsets');
    const spans = alignedWords(words, normalize(text), rate, samples.length);
    if (spans) {
      const seconds = offsets.map(i => {
        const pos = normalize(chars.slice(0, i).join('')).length;
        const span = spans.find(s => pos < s.offset + s.length);
        return span ? span.startTime + (span.endTime - span.startTime) * (pos - span.offset) / span.length
                    : spans.at(-1).endTime;
      });
      return { source: 'alignment', seconds };
    }

    // Estimate punctuation-delimited clauses from real pauses, then interpolate within the clause.
    const ends = [], weights = [];
    let start = 0;
    const weight = (a, b) => Array.from(normalize(chars.slice(a, b).join(''))).length;
    for (let i = 0; i < chars.length; i++) {
      if (i + 1 !== chars.length) {
        if (!/[。！？!?；;，,、：:\n.]/u.test(chars[i])) continue;
        if (/[.,:]/.test(chars[i]) && /[0-9]/.test(chars[i-1] || '') && /[0-9]/.test(chars[i+1] || '')) continue;
      }
      const w = weight(start, i + 1);
      if (!w) continue;
      ends.push(i + 1);
      weights.push(w);
      start = i + 1;
    }
    if (!ends.length) return { source: 'estimate', seconds: offsets.map(() => 0) };
    ends[ends.length - 1] = chars.length;
    const boundaries = splitAtPauses(samples, rate, weights);
    const seconds = offsets.map(i => {
      const k = ends.findIndex(end => end > i);
      const fraction = weight(k ? ends[k - 1] : 0, i) / weights[k];
      return (boundaries[k] + fraction * (boundaries[k + 1] - boundaries[k])) / rate;
    });
    return { source: 'estimate', seconds };
  }

  function wavCues(buffer, text, offsets) {
    const view = new DataView(buffer);
    let rate = 0;
    for (const { id, p, size } of chunks(view, 12, view.byteLength)) {
      if (id === 0x666d7420 && size >= 16 && view.getUint16(p, true) === 1
          && view.getUint16(p + 2, true) === 1 && view.getUint16(p + 14, true) === 16)
        rate = view.getUint32(p + 4, true);
      if (id === 0x64617461 && rate && size > 0 && size % 2 === 0) {
        const samples = new Float32Array(size / 2);
        for (let i = 0; i < samples.length; i++) samples[i] = view.getInt16(p + i * 2, true) / 32768;
        return cueTimes(words(buffer), text, offsets, samples, rate);
      }
    }
    throw new Error('Speech cue input requires a mono PCM16 WAV');
  }

  return { words, cuts, splitAtPauses, cueTimes, wavCues };
})();

if (typeof module !== 'undefined' && module.exports) {
  module.exports = SpeechTimeline;
  if (require.main === module) {
    const fs = require('node:fs');
    const manifest = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
    const results = manifest.map(({ wav, text, offsets }) => {
      const b = fs.readFileSync(wav);
      return SpeechTimeline.wavCues(b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength), text, offsets);
    });
    fs.writeFileSync(process.argv[3], JSON.stringify(results));
  }
}
