import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';

const study = new URL('./index.html', import.meta.url);
const server = createServer(async (request, response) => {
  const method = request.method;
  if (method !== 'GET' && method !== 'HEAD') {
    response.writeHead(405, {Allow: 'GET, HEAD'}).end();
    return;
  }
  if (request.url.split('?')[0] !== '/index.html') {
    response.writeHead(404).end();
    return;
  }
  try {
    const page = await readFile(study);
    response.writeHead(200, {
      'Content-Type': 'text/html; charset=utf-8',
      'Content-Length': page.length,
      'Cache-Control': 'no-store',
    }).end(method === 'HEAD' ? undefined : page);
  } catch {
    response.writeHead(500).end();
  }
});
server.listen(0, '127.0.0.1', () => console.log(`http://127.0.0.1:${server.address().port}/index.html`));
