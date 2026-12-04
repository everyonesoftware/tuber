import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export function verifyIconLibrary(ico, pe) {
  const require = (test, message = 'invalid PE icon resource') => { if (!test) throw new Error(message); };
  const u16 = (p, b = pe) => b.readUInt16LE(p);
  const u32 = (p, b = pe) => b.readUInt32LE(p);
  require(u16(0) === 0x5a4d && u32(0, ico) === 0x00010000);
  const header = u32(0x3c);
  require(u32(header) === 0x4550);
  const optional = header + 24;
  const magic = u16(optional);
  require(magic === 0x10b || magic === 0x20b);
  const directories = optional + (magic === 0x10b ? 96 : 112);
  require(u32(directories - 4) >= 3 && directories + 24 <= optional + u16(header + 20));
  const sectionTable = optional + u16(header + 20);
  const sections = Array.from({ length: u16(header + 6) }, (_, i) => sectionTable + i * 40);
  const offset = (rva, size) => {
    for (const s of sections) {
      const delta = rva - u32(s + 12);
      const start = u32(s + 20) + delta;
      if (delta >= 0 && delta + size <= u32(s + 16) && start + size <= pe.length) return start;
    }
    throw new Error('PE resource outside its section');
  };
  const size = u32(directories + 20);
  const base = offset(u32(directories + 16), size);
  const at = (relative, length) => {
    require(relative >= 0 && relative + length <= size);
    return base + relative;
  };
  const entries = (relative, childIsDirectory) => {
    const p = at(relative, 16);
    const count = u16(p + 12) + u16(p + 14);
    at(relative + 16, count * 8);
    return Array.from({ length: count }, (_, i) => {
      const entry = p + 16 + i * 8;
      const child = u32(entry + 4);
      require(Boolean(child >>> 31) === childIsDirectory);
      return [u32(entry), child & 0x7fffffff];
    });
  };
  const types = new Map(entries(0, true));
  const resources = (type) => new Map(entries(types.get(type), true).map(([id, languages]) => {
    const leaves = entries(languages, false);
    require(leaves.length === 1);
    const p = at(leaves[0][1], 16);
    const length = u32(p + 4);
    const start = offset(u32(p), length);
    return [id, pe.subarray(start, start + length)];
  }));
  const images = resources(3), groups = resources(14);
  const count = u16(4, ico);
  require(count > 0 && images.size === count && groups.size === 1);
  const group = groups.values().next().value;
  require(group.length === 6 + count * 14 && group.subarray(0, 6).equals(ico.subarray(0, 6)));
  for (let i = 0; i < count; i++) {
    const icoEntry = 6 + i * 16, groupEntry = 6 + i * 14;
    require(group.subarray(groupEntry, groupEntry + 12).equals(ico.subarray(icoEntry, icoEntry + 12)), 'icon group metadata differs from the source ICO');
    const data = u32(icoEntry + 12, ico), length = u32(icoEntry + 8, ico);
    require(length > 0 && data >= 6 + count * 16 && data + length <= ico.length);
    require(images.get(u16(groupEntry + 12, group))?.equals(ico.subarray(data, data + length)), 'embedded icon artwork differs from the source ICO');
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [ico, pe] = process.argv.slice(2);
  verifyIconLibrary(readFileSync(ico), readFileSync(pe));
}
