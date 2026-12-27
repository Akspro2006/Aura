// Sends new software to a bulb that already runs Aura's software.
// node send-update.js <bulb address> <firmware.bin> [port]
const net = require('net'), fs = require('fs'), crypto = require('crypto');
const [address, file, port = 7780] = process.argv.slice(2);
if (!address || !file) { console.error('Usage: node send-update.js <bulb address> <firmware.bin> [port]'); process.exit(2); }
const image = fs.readFileSync(file);
const md5 = crypto.createHash('md5').update(image).digest('hex');
const stop = (code, text) => { console.log(text); process.exit(code); };
const socket = net.connect(Number(port), address);
let rest = '', finished = false;
socket.setTimeout(30000, () => stop(1, 'The bulb stopped answering. It keeps its old software.'));
socket.on('error', e => stop(1, `Could not reach the bulb: ${e.code}`));
socket.on('close', () => finished || stop(1, 'The bulb closed the connection. It keeps its old software.'));
socket.on('data', chunk => {
  const lines = (rest + chunk).split('\n');
  rest = lines.pop();
  for (const line of lines) {
    const m = JSON.parse(line);
    if (m.hello) {
      if (m.hello !== 'aura-bulb') stop(1, 'That is not an Aura bulb.');
      console.log(`Bulb ${m.id} runs version ${m.version}. Sending ${image.length} bytes.`);
      socket.write(JSON.stringify({ update: { size: image.length, md5 } }) + '\n');
    } else if (m.update === 'ready') socket.write(image);
    else if (m.update === 'done') { finished = true; stop(0, 'Installed. The bulb restarts now.'); }
    else if (m.error === 'locked') stop(1, 'Switch the bulb off and on at the wall, then try again within five minutes.');
    else if (m.error) stop(1, `The bulb refused it: ${m.error}. It keeps its old software.`);
  }
});
