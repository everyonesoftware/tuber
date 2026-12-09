import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';
const [file,host]=process.argv.slice(2);
if(!file||!host)throw new Error('Provide the standalone HTML and a bind address');
createServer(async (req,res)=>{
 const path=new URL(req.url,'http://localhost').pathname;
 if(path!=='/tuber-android.html'){res.writeHead(404).end();return;}
 if(!['GET','HEAD'].includes(req.method)){res.writeHead(405).end();return;}
 try{
  const bytes=await readFile(file);
  res.writeHead(200,{'Content-Type':'text/html; charset=utf-8','Content-Length':bytes.length,'Cache-Control':'no-store'});
  res.end(req.method==='HEAD'?undefined:bytes);
 }catch{res.writeHead(500).end();}
}).listen(0,host,function(){console.log(this.address().port);});
