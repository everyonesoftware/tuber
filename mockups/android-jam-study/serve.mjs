import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';

const file = new URL('./index.html', import.meta.url);
const server = createServer(async (request, response) => {
  const {method, url} = request;
  if (method !== 'GET' && method !== 'HEAD') return response.writeHead(405, {Allow:'GET, HEAD'}).end();
  const path = url.split('?')[0];
  if (path !== '/index.html' && path !== '/download.html') return response.writeHead(404).end();
  try {
    const page = await readFile(file);
    response.writeHead(200, {
      'Content-Type':'text/html; charset=utf-8', 'Content-Length':page.length, 'Cache-Control':'no-store',
      'Content-Disposition':`${path === '/download.html' ? 'attachment' : 'inline'}; filename="Tuber-Android-Jam-study.html"`
    }).end(method === 'HEAD' ? undefined : page);
  } catch {
    response.writeHead(500).end();
  }
});
server.listen(0, '127.0.0.1', () => console.log(`http://127.0.0.1:${server.address().port}/index.html`));
