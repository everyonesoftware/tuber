import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { basename } from 'node:path';

const [file] = process.argv.slice(2);
if (!file) throw new Error('Pass the standalone HTML file.');
const server = createServer(async (req, res) => {
  const route = req.url.split('?')[0];
  if (!['GET', 'HEAD'].includes(req.method) || !['/study', '/download'].includes(route)) {
    res.writeHead(404).end(); return;
  }
  try {
    const html = await readFile(file);
    res.writeHead(200, {'Content-Type':'text/html; charset=utf-8', 'Cache-Control':'no-store',
      'Content-Disposition':route === '/study' ? 'inline' : `attachment; filename="${basename(file)}"`,
      'Content-Length': html.length});
    res.end(req.method === 'HEAD' ? undefined : html);
  } catch { res.writeHead(500).end(); }
});
server.listen(0, '127.0.0.1', () => console.log(`http://127.0.0.1:${server.address().port}/study`));
