// 把文件追加进 APK(zip), 支持 stored/deflate
const fs = require('fs'), zlib = require('zlib');

function readZipEntries(buf) {
  // 解析中央目录, 返回已有条目 (用于重写)
  const eocd = buf.lastIndexOf(Buffer.from([0x50,0x4b,0x05,0x06]));
  if (eocd < 0) throw new Error('no EOCD');
  const count = buf.readUInt16LE(eocd + 10);
  let off = buf.readUInt32LE(eocd + 16);
  const entries = [];
  for (let i = 0; i < count; i++) {
    if (buf.readUInt32LE(off) !== 0x02014b50) break;
    const nameLen = buf.readUInt16LE(off + 28);
    const extraLen = buf.readUInt16LE(off + 30);
    const cmtLen = buf.readUInt16LE(off + 32);
    const name = buf.slice(off + 46, off + 46 + nameLen).toString();
    const lhOff = buf.readUInt32LE(off + 42);
    const method = buf.readUInt16LE(off + 10);
    // 从局部头取数据
    const lNameLen = buf.readUInt16LE(lhOff + 26);
    const lExtraLen = buf.readUInt16LE(lhOff + 28);
    const dataStart = lhOff + 30 + lNameLen + lExtraLen;
    const compSize = buf.readUInt32LE(off + 20);
    const data = buf.slice(dataStart, dataStart + compSize);
    entries.push({ name, method, data, crc: buf.readUInt32LE(off + 16), usize: buf.readUInt32LE(off + 24) });
    off += 46 + nameLen + extraLen + cmtLen;
  }
  return entries;
}

function crc32(buf) {
  let c, t = [];
  for (let n = 0; n < 256; n++) { c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; }
  let crc = 0xffffffff;
  for (const b of buf) crc = t[(crc ^ b) & 0xff] ^ (crc >>> 8);
  return (crc ^ 0xffffffff) >>> 0;
}

function buildZip(entries) {
  const locals = [], centrals = [];
  let offset = 0;
  for (const e of entries) {
    const nameBuf = Buffer.from(e.name, 'utf8');
    const lh = Buffer.alloc(30);
    lh.writeUInt32LE(0x04034b50, 0);
    lh.writeUInt16LE(20, 4);
    lh.writeUInt16LE(0, 6);
    lh.writeUInt16LE(e.method, 8);
    lh.writeUInt32LE(e.crc, 14);
    lh.writeUInt32LE(e.data.length, 18);
    lh.writeUInt32LE(e.usize, 22);
    lh.writeUInt16LE(nameBuf.length, 26);
    const local = Buffer.concat([lh, nameBuf, e.data]);
    locals.push(local);
    const ch = Buffer.alloc(46);
    ch.writeUInt32LE(0x02014b50, 0);
    ch.writeUInt16LE(20, 4);
    ch.writeUInt16LE(20, 6);
    ch.writeUInt16LE(e.method, 10);
    ch.writeUInt32LE(e.crc, 16);
    ch.writeUInt32LE(e.data.length, 20);
    ch.writeUInt32LE(e.usize, 24);
    ch.writeUInt16LE(nameBuf.length, 28);
    ch.writeUInt32LE(offset, 42);
    centrals.push(Buffer.concat([ch, nameBuf]));
    offset += local.length;
  }
  const cd = Buffer.concat(centrals);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(cd.length, 12);
  eocd.writeUInt32LE(locals.reduce((a,b)=>a+b.length,0), 16);
  return Buffer.concat([...locals, cd, eocd]);
}

const [,, apkPath, ...addSpecs] = process.argv;
let entries = readZipEntries(fs.readFileSync(apkPath));
console.log('原有条目:', entries.map(e=>e.name).join(', '));

for (const spec of addSpecs) {
  const [name, file] = spec.split('=');
  const data = fs.readFileSync(file);
  const comp = zlib.deflateRawSync(data, { level: 9 });
  const useDeflate = comp.length < data.length;
  entries = entries.filter(e => e.name !== name);
  entries.push({
    name, method: useDeflate ? 8 : 0,
    data: useDeflate ? comp : data,
    crc: crc32(data), usize: data.length
  });
  console.log('+', name, data.length, 'bytes', useDeflate ? '(deflate)' : '(stored)');
}
fs.writeFileSync(apkPath, buildZip(entries));
console.log('写出', apkPath, fs.statSync(apkPath).size, 'bytes');
