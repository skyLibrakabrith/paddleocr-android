const fs=require('fs');
const buf=fs.readFileSync(process.argv[2]);
const outDir=process.argv[3]; fs.mkdirSync(outDir,{recursive:true});
if(buf.slice(0,8).toString()!=='!<arch>\n') throw new Error('not ar');
let off=8;
while(off<buf.length){
  const hdr=buf.slice(off,off+60).toString();
  const name=hdr.slice(0,16).trim().replace(/\/$/,'');
  const size=parseInt(hdr.slice(48,58).trim(),10);
  const data=buf.slice(off+60,off+60+size);
  if(name && !isNaN(size) && size>0) fs.writeFileSync(`${outDir}/${name}`, data);
  console.log('entry:',name,size);
  off += 60+size+(size%2);
}
