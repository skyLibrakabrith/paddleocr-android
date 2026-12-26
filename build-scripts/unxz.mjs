import { createWriteStream, readFileSync } from 'node:fs';
import pkg from './xzd/package/dist/package/xz-decompress.js';
const { XzReadableStream } = pkg;
const inp = readFileSync(process.argv[2]);
const out = createWriteStream(process.argv[3]);
let total = 0;
const src = new XzReadableStream(new ReadableStream({ start(c){ c.enqueue(inp); c.close(); } }));
src.on ? null : null;
for await (const chunk of src) {
  total += chunk.byteLength;
  if (!out.write(Buffer.from(chunk))) await new Promise(r => out.once('drain', r));
}
await new Promise(r => out.end(r));
console.log('流式解压完成', total, 'bytes');
