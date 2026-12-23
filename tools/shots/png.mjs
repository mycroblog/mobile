// Just enough PNG to look at a screenshot and to take its alpha channel away, which both stores refuse.
import { crc32, deflateSync, inflateSync } from 'node:zlib';

const SIGNATURE = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
const CHANNELS = { 2: 3, 6: 4 };

function chunks(file) {
  if (!file.subarray(0, 8).equals(SIGNATURE)) throw new Error('not a PNG');
  const found = [];
  for (let at = 8; at < file.length; ) {
    const length = file.readUInt32BE(at);
    found.push({ type: file.toString('latin1', at + 4, at + 8), data: file.subarray(at + 8, at + 8 + length) });
    at += length + 12;
  }
  return found;
}

function chunk(type, data) {
  const body = Buffer.concat([Buffer.from(type, 'latin1'), data]);
  const [length, crc] = [Buffer.alloc(4), Buffer.alloc(4)];
  length.writeUInt32BE(data.length);
  crc.writeUInt32BE(crc32(body));
  return Buffer.concat([length, body, crc]);
}

export function describe(file) {
  const [{ type, data }] = chunks(file);
  if (type !== 'IHDR') throw new Error('not a PNG');
  return { width: data.readUInt32BE(0), height: data.readUInt32BE(4), depth: data[8], color: data[9], interlaced: data[12] !== 0 };
}

/** The rows of the image without their filters, one after the other. */
export function pixels(file) {
  const { width, height, depth, color, interlaced } = describe(file);
  if (!CHANNELS[color] || (depth !== 8 && depth !== 16) || interlaced) throw new Error('a PNG of another kind than a screenshot');
  const step = (CHANNELS[color] * depth) / 8;
  const size = width * step;
  const raw = inflateSync(Buffer.concat(chunks(file).filter(({ type }) => type === 'IDAT').map(({ data }) => data)));
  const rows = Buffer.alloc(size * height);
  for (let y = 0; y < height; y += 1) {
    const filter = raw[y * (size + 1)];
    const from = y * (size + 1) + 1;
    const to = y * size;
    for (let x = 0; x < size; x += 1) {
      const left = x >= step ? rows[to + x - step] : 0;
      const up = y > 0 ? rows[to + x - size] : 0;
      const corner = x >= step && y > 0 ? rows[to + x - size - step] : 0;
      let guess = 0;
      if (filter === 1) guess = left;
      else if (filter === 2) guess = up;
      else if (filter === 3) guess = (left + up) >> 1;
      else if (filter === 4) {
        const [a, b, c] = [Math.abs(up - corner), Math.abs(left - corner), Math.abs(left + up - 2 * corner)];
        guess = a <= b && a <= c ? left : b <= c ? up : corner;
      }
      rows[to + x] = raw[from + x] + guess;
    }
  }
  return { width, height, depth, step, rows };
}

/**
 * The same picture without an alpha channel, or with one that hides nothing. A picture that is transparent anywhere is
 * refused.
 */
export function opaque(file, channel = false) {
  if (describe(file).color === (channel ? 6 : 2)) return file;
  const { width, height, depth, step, rows } = pixels(file);
  const alpha = (3 * depth) / 8;
  const bytes = channel ? (4 * depth) / 8 : alpha;
  const out = Buffer.alloc(height * (width * bytes + 1));
  for (let y = 0; y < height; y += 1) {
    const line = y * (width * bytes + 1);
    out[line] = 1; // Each byte is written as its difference from the pixel before, which packs well.
    for (let x = 0; x < width; x += 1) {
      const from = (y * width + x) * step;
      if (step > alpha && rows[from + alpha] !== 255) throw new Error(`transparent at ${x},${y}`);
      for (let i = 0; i < alpha; i += 1) {
        out[line + 1 + x * bytes + i] = rows[from + i] - (x > 0 ? rows[from + i - step] : 0);
      }
      if (channel && x === 0) out.fill(255, line + 1 + alpha, line + 1 + bytes);
    }
  }
  const kept = chunks(file).filter(({ type }) => ['iCCP', 'sRGB', 'gAMA', 'cHRM', 'cICP'].includes(type));
  const header = Buffer.from(chunks(file)[0].data);
  header[9] = channel ? 6 : 2;
  return Buffer.concat([
    SIGNATURE,
    chunk('IHDR', header),
    ...kept.map(({ type, data }) => chunk(type, data)),
    chunk('IDAT', deflateSync(out, { level: 9 })),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

/** Whether the whole picture has one colour: a screen that was never drawn. */
export function blank(file) {
  const { step, rows } = pixels(file);
  for (let at = step; at < rows.length; at += step) if (rows.compare(rows, 0, step, at, at + step) !== 0) return false;
  return true;
}
