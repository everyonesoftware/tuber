// Use the same approved 384px transparent RGBA masters as the live title bar.
import { readFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { deflateSync, inflateSync } from 'node:zlib';

const root = fileURLToPath(new URL('../', import.meta.url));
const args = process.argv.slice(2);
if (args.length && (args.length !== 2 || args[0] !== '--output-directory' || !args[1])) {
  throw new Error('Usage: node scripts/generate-windows-icons.mjs [--output-directory PATH]');
}
const assets = resolve(root, 'apps/windows/YourTube.App/Assets');
const output = args.length ? resolve(args[1]) : assets;
const sizes = [16, 20, 24, 32, 40, 48, 64, 96, 128, 256];
const masterSize = 384;
const signature = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
function crc32(bytes) {
  let crc = 0xffffffff;
  for (const byte of bytes) {
    crc ^= byte;
    for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  }
  return (crc ^ 0xffffffff) >>> 0;
}
function chunk(type, data) {
  const bytes = Buffer.alloc(data.length + 12);
  bytes.writeUInt32BE(data.length);
  bytes.write(type, 4);
  data.copy(bytes, 8);
  bytes.writeUInt32BE(crc32(bytes.subarray(4, -4)), bytes.length - 4);
  return bytes;
}
function paeth(left, up, diagonal) {
  const prediction = left + up - diagonal;
  const a = Math.abs(prediction - left), b = Math.abs(prediction - up), c = Math.abs(prediction - diagonal);
  return a <= b && a <= c ? left : b <= c ? up : diagonal;
}

function readMaster(filename) {
  const bytes = readFileSync(resolve(assets, filename));
  const expected = Buffer.alloc(13);
  expected.writeUInt32BE(masterSize);
  expected.writeUInt32BE(masterSize, 4);
  expected[8] = 8; expected[9] = 6;
  if (!bytes.subarray(0, 8).equals(signature) || !bytes.subarray(16, 29).equals(expected)) {
    throw new Error(`${filename}: expected a non-interlaced 384 × 384 RGBA PNG`);
  }
  const compressed = [];
  let ended = false;
  for (let offset = 8; offset < bytes.length;) {
    const length = bytes.readUInt32BE(offset);
    const end = offset + length + 12;
    if (end > bytes.length || crc32(bytes.subarray(offset + 4, end - 4)) !== bytes.readUInt32BE(end - 4)) {
      throw new Error(`${filename}: invalid PNG chunk`);
    }
    const type = bytes.toString('ascii', offset + 4, offset + 8);
    if (type === 'IDAT') compressed.push(bytes.subarray(offset + 8, end - 4));
    if (type === 'IEND') { ended = end === bytes.length && length === 0; break; }
    offset = end;
  }
  if (!ended) throw new Error(`${filename}: missing or malformed IEND`);
  const stride = masterSize * 4;
  const rows = inflateSync(Buffer.concat(compressed), { maxOutputLength: masterSize * (stride + 1) });
  if (rows.length !== masterSize * (stride + 1)) throw new Error(`${filename}: invalid scanline length`);
  const rgba = Buffer.alloc(masterSize * stride);
  for (let y = 0; y < masterSize; y++) {
    const start = y * (stride + 1), filter = rows[start];
    if (filter > 4) throw new Error(`${filename}: unsupported row filter ${filter}`);
    for (let x = 0; x < stride; x++) {
      const index = y * stride + x;
      const left = x >= 4 ? rgba[index - 4] : 0;
      const up = y > 0 ? rgba[index - stride] : 0;
      const diag = y > 0 && x >= 4 ? rgba[index - stride - 4] : 0;
      rgba[index] = rows[start + 1 + x] + (filter === 0 ? 0 : filter === 1 ? left : filter === 2 ? up
        : filter === 3 ? (left + up) >>> 1 : paeth(left, up, diag));
    }
  }
  return rgba;
}

function png(size, master) {
  const stride = 1 + size * 4;
  const raw = Buffer.alloc(size * stride);
  for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) {
    const left = x * masterSize, right = left + masterSize, top = y * masterSize, bottom = top + masterSize;
    let r = 0, g = 0, b = 0, weight = 0;
    for (let sy = Math.floor(top / size); sy * size < bottom; sy++) {
      const height = Math.min(bottom, (sy + 1) * size) - Math.max(top, sy * size);
      for (let sx = Math.floor(left / size); sx * size < right; sx++) {
        const width = Math.min(right, (sx + 1) * size) - Math.max(left, sx * size);
        const i = (sy * masterSize + sx) * 4;
        const alphaArea = master[i + 3] * width * height;
        weight += alphaArea;
        r += master[i] * alphaArea; g += master[i + 1] * alphaArea; b += master[i + 2] * alphaArea;
      }
    }
    const offset = y * stride + 1 + x * 4;
    const alpha = Math.round(weight / (masterSize * masterSize));
    // Average premultiplied coverage, then emit straight alpha for PNG.
    if (alpha > 0) {
      raw[offset] = Math.round(r / weight); raw[offset + 1] = Math.round(g / weight);
      raw[offset + 2] = Math.round(b / weight); raw[offset + 3] = alpha;
    }
  }
  const header = Buffer.alloc(13);
  header.writeUInt32BE(size);
  header.writeUInt32BE(size, 4);
  header[8] = 8;
  header[9] = 6;
  return Buffer.concat([
    signature,
    chunk('IHDR', header), chunk('IDAT', deflateSync(raw, { level: 9 })), chunk('IEND', Buffer.alloc(0)),
  ]);
}
function ico(master) {
  const images = sizes.map(size => png(size, master));
  const directory = Buffer.alloc(6 + sizes.length * 16);
  directory.writeUInt16LE(1, 2);
  directory.writeUInt16LE(sizes.length, 4);
  let position = directory.length;
  for (const [index, size] of sizes.entries()) {
    const offset = 6 + index * 16;
    directory[offset] = directory[offset + 1] = size % 256;
    directory.writeUInt16LE(1, offset + 4);
    directory.writeUInt16LE(32, offset + 6);
    directory.writeUInt32LE(images[index].length, offset + 8);
    directory.writeUInt32LE(position, offset + 12);
    position += images[index].length;
  }
  return Buffer.concat([directory, ...images]);
}
mkdirSync(output, { recursive: true });
for (const [name, master] of [['Tuber.ico', 'tuber-root-cellar.png'], ['TuberEmberYam.ico', 'tuber-ember-yam.png']]) {
  writeFileSync(resolve(output, name), ico(readMaster(master)));
  console.log(`Generated ${name} (${sizes.join(', ')}px) in ${output}`);
}
