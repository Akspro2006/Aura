#!/usr/bin/env python3
"""Rehearses start.sh with a pretend bulb and phone. Runs as root in Linux; each case has its own network and processes.
Only the radio is pretended: hostapd and iw are stand-ins, everything else is what the stick carries.
rehearse.py run <case>...   |   rehearse.py bulb <case> (used by run)"""
import hashlib, hmac, http.server, json, os, re, select, socket, struct, subprocess, sys, time, zlib, base64
from binascii import hexlify

CASES = {  # answers to give, exit code to expect, words that must appear
    'works':     (['', 'yes'], 0, 'DONE. The new software is in the bulb.'),
    'back':      (['', 'back'], 4, 'going back to its own software'),
    'newer':     ([''], 2, 'refuses a wireless install'),
    'otherchip': ([''], 2, 'different chip'),
    'silent':    (['', 'stop'], 3, "The bulb didn't answer."),
    'badcopy':   (['', 'yes', 'back'], 4, "can't be installed safely"),
    'fails':     (['', 'yes', 'back', 'yes'], 0, "can't go back any more"),
    'lost':      (['', 'yes', 'back', 'yes'], 0, 'did not confirm the install: no answer'),
    'firewall':  (['', 'yes'], 0, 'DONE. The new software is in the bulb.'),  # An installed Ubuntu with its firewall on
    'taken':     ([], 1, 'is using a network port that the bulb needs'),  # ... and with a web server
    'broken':    ([], 1, "Part of the installer didn't start"),  # A part fails later on
    'resumed':   (['', 'back', 'yes'], 0, "can't go back any more"),  # An earlier run broke off during the install
}
ID = '00112233445566778899'
ORIGINAL = b'\xe9' + hashlib.sha256(b'original').digest() * 32767 + b'\0' * 31

def note(text): print(text, flush=True)

def bulb(case):
    os.chdir('/tuya/scripts')
    import sslpsk, ssl
    from Cryptodome.Cipher import AES
    events = '/shared/ap'
    radio = os.environ.get('RADIO')  # Set by radio.sh: b0 is then a simulated Wi-Fi radio instead of a cable
    def joined(mac):
        if not radio:
            with open(events, 'a') as f: f.write('wlan9: AP-STA-CONNECTED %s\n' % mac)
            return
        os.system('ip link set b0 down; iw dev b0 set type managed; ip link set b0 up; iw dev b0 connect vtrust-flash')
        for i in range(40):
            if b'Connected' in subprocess.run(['iw', 'dev', 'b0', 'link'], stdout=subprocess.PIPE).stdout: return note('joined over the air')
            time.sleep(0.25)
        raise SystemExit('could not join')
    # Listen the way a bulb in pairing mode does: only the lengths of the broadcasts matter.
    if radio: os.system('ip link set b0 down; iw dev b0 set type monitor; ip link set b0 up; iw dev b0 set channel 1')
    raw = socket.socket(socket.AF_PACKET, socket.SOCK_RAW, socket.htons(3)); raw.bind(('b0', 3))
    if case == 'silent': time.sleep(600)
    letters, tail = '', []
    while 'vtrust-flash' not in letters:
        frame = raw.recv(4096)
        if radio:  # Radio header, then a data frame from the network to everyone, then the same packet as on a cable
            frame = frame[struct.unpack('<H', frame[2:4])[0]:]
            if frame[:1] != b'\x08' or frame[1] & 3 != 2 or frame[4:10] != b'\xff' * 6 or frame[30:32] != b'\x08\0': continue
            frame = bytes(12) + frame[30:]
        if len(frame) < 42 or frame[12:14] != b'\x08\0' or frame[23] != 17 or struct.unpack('!H', frame[36:38])[0] != 30011: continue
        size = struct.unpack('!H', frame[38:40])[0] - 8
        if size >= 256: letters += chr(size - 256)
    rude = lambda: socket.create_connection(('10.42.42.1', 443))
    note('heard the network name'); joined('84:0d:8e:00:00:01')
    subprocess.run(['/bin/busybox', 'udhcpc', '-i', 'b0', '-n', '-q', '-s', '/shared/dhcp'], check=True)
    note('address: ' + subprocess.run("ip -4 -o addr show b0 | awk '{print $4}'", shell=True, stdout=subprocess.PIPE).stdout.decode().strip())
    from_dns = subprocess.run(['/bin/busybox', 'nslookup', 'a1.example.com', '10.42.42.1'], stdout=subprocess.PIPE).stdout.decode()
    assert '10.42.42.1' in from_dns.split('Name:')[-1], from_dns
    for i in range(3): rude().close()  # What phones do with a network that has no internet
    silent = rude()

    kind = b'\x02' if case == 'newer' else b'\x01'
    def secure(port):
        def key(hint):
            identity = b'BAohbmd6aG91IFR1' + hashlib.sha256(ID.encode()).digest()
            psk = AES.new(hashlib.md5(hint[-16:]).digest(), AES.MODE_CBC, hashlib.md5(identity).digest()).encrypt(identity[:32])
            return (b'\0' * 32 if case == 'newer' else psk), kind + identity
        return sslpsk.wrap_socket(socket.create_connection(('10.42.42.1', port)), ssl_version=ssl.PROTOCOL_TLSv1_2, ciphers='PSK-AES128-CBC-SHA256', psk=key)
    def post(action, encrypted=True, who='&gwId=' + ID):
        s = secure(443); body = 'data=' + hexlify(b'{"x":1}').decode()
        s.sendall(('POST /gw.json?a=%s%s&et=%d HTTP/1.1\r\nHost: a\r\nConnection: close\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: %d\r\n\r\n%s' % (action, who, encrypted, len(body), body)).encode())
        data = b''
        while b'\r\n\r\n' not in data or not data.endswith(b'}'): data += s.recv(4096)
        return json.loads(data.split(b'\r\n\r\n', 1)[1].decode())
    if case == 'newer':
        while True:
            try: post('s.gw.token.get')
            except Exception as e: note('refused: %r' % e)
            time.sleep(3)
    if case == 'otherchip': post('s.gw.token.get', who=''); time.sleep(600)
    assert post('s.gw.token.get')['result']['mqttsPSKUrl'] == '10.42.42.1'
    secret = post('s.gw.dev.pk.active')['result']['secKey'].encode(); note('registered')
    m = secure(8886); m.sendall(b'\x10\x10\0\x04MQTT\x04\x02\0\x3c\0\x04bulb')
    topic = ('smart/device/in/' + ID).encode(); m.recv(4)
    m.sendall(bytes([0x82, len(topic) + 5, 0, 1, 0, len(topic)]) + topic + b'\0')
    data = b''
    while topic not in data[5:]: data += m.recv(4096)
    message = data[data.index(topic) + len(topic):]
    assert message[:3] == b'2.2' and struct.unpack('!I', message[3:7])[0] == zlib.crc32(message[7:]), message
    unlock = lambda b: (lambda t: t[:-t[-1]])(AES.new(secret, AES.MODE_ECB).decrypt(b))
    assert json.loads(unlock(message[15:]).decode())['protocol'] == 15; note('told to update')
    offer = json.loads(unlock(base64.b64decode(post('s.gw.upgrade.get')['result'])).decode())['result']
    fetch = lambda url: subprocess.run(['curl', '-sf', url], stdout=subprocess.PIPE, check=True).stdout
    helper = fetch(offer['pskUrl']); digest = hashlib.sha256(helper).hexdigest().upper()
    assert offer['hmac'] == hmac.new(secret, digest.encode(), 'sha256').hexdigest().upper() and int(offer['size']) == len(helper); note('helper program received')

    if radio: os.system('iw dev b0 disconnect'); time.sleep(1); joined('')  # It restarts into the helper program
    os.system('ip addr flush dev b0; ip addr add 10.42.42.42/24 dev b0')
    tries = []
    class Helper(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == '/backup': answer = ORIGINAL[:700000] if case == 'badcopy' else ORIGINAL
            elif self.path == '/undo': note('UNDO'); answer = b'ok'
            elif self.path.startswith('/flash?url='):
                tries.append(1); new = fetch(self.path[11:])
                if case == 'lost' and len(tries) == 1: self.close_connection = True; return
                if case == 'fails' and len(tries) == 1: answer = b'flash failed'
                else: note('INSTALLED ' + hashlib.sha256(new).hexdigest()); answer = b'Flashed successfully, rebooting...'
            else: answer = b'FlashMode: 1M DOUT @ 40MHz'
            self.send_response(200); self.send_header('Content-Length', str(len(answer))); self.end_headers(); self.wfile.write(answer)
        def log_message(self, *a): pass
    http.server.HTTPServer(('10.42.42.42', 80), Helper).serve_forever()

def sh(command): subprocess.run(command, shell=True, check=True, executable='/bin/bash')

def one(case, kit, work, ubuntu):
    """kit: folder with the files for the stick. ubuntu: the live system from the stick, read-only."""
    answers, code, words = CASES[case]; w = '%s/%s' % (work, case); pc, far = 'pc-' + case, 'bulb-' + case
    sh(f'''set -e; rm -rf {w}; mkdir -p {w}/{{up,tmp,root,shared,far}}; touch {w}/shared/ap
    for n in {pc} {far}; do ip netns del $n 2>/dev/null || true; ip netns add $n; done
    ip -n {pc} link add wlan9 type veth peer name b0 netns {far}; ip -n {pc} link set wlan9 up; ip -n {far} link set b0 up; ip -n {far} link set lo up
    printf '#!/bin/sh\\nip addr flush dev $interface\\n[ "$1" = bound ] && ip addr add $ip/24 dev $interface\\nexit 0\\n' >{w}/shared/dhcp; chmod +x {w}/shared/dhcp
    mount -t overlay overlay -o lowerdir={ubuntu},upperdir={w}/up,workdir={w}/tmp {w}/root
    mount -t tmpfs tmpfs {w}/root/dev; mkdir {w}/root/dev/shared; mount --bind {w}/shared {w}/root/dev/shared
    for d in null zero random urandom full; do touch {w}/root/dev/$d; mount --bind /dev/$d {w}/root/dev/$d; done; ln -s /proc/self/fd {w}/root/dev/fd
    cp {work}/stick.img {w}/stick.img; mkdir -p {w}/root/cdrom; mount -o ro $(losetup -f --show {w}/stick.img) {w}/root/cdrom  # Read-only the way Ubuntu does it: the stick itself can be written
    mount --bind /kit {w}/far; mkdir -p /kit/shared''')
    # Stand-ins for what an installed Ubuntu has: services that must run again afterwards, and a firewall
    open(f'{w}/root/usr/bin/systemctl', 'w').write('#!/bin/sh\nif [ "$1" = is-active ]; then case $3 in NetworkManager|wpa_supplicant) exit 0;; *) exit 3;; esac; fi\necho "$@" >>/dev/shared/services\n')
    sh(f'chmod +x {w}/root/usr/bin/systemctl; touch {w}/shared/services')
    if case == 'firewall':
        open(f'{w}/root/usr/sbin/ufw', 'w').write('#!/bin/sh\necho "Status: active"\n')
        sh(f'chmod +x {w}/root/usr/sbin/ufw; for r in "-P INPUT DROP" "-A INPUT -i lo -j ACCEPT" "-A INPUT -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT"; do ip netns exec {pc} chroot {w}/root iptables $r; done')
    rules = lambda: subprocess.run(['ip', 'netns', 'exec', pc, 'chroot', f'{w}/root', 'iptables', '-S', 'INPUT'], stdout=subprocess.PIPE, stderr=subprocess.STDOUT).stdout.decode()
    before = rules()
    web = None
    if case in ('taken', 'broken'):
        sh(f'ip netns exec {pc} sysctl -qw net.ipv4.ip_nonlocal_bind=1')
        web = subprocess.Popen(['ip', 'netns', 'exec', pc, 'python3', '-m', 'http.server', '80', '--bind', '0.0.0.0' if case == 'taken' else '10.42.42.1'], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for i in range(60):
            if b':80 ' in subprocess.run(['ip', 'netns', 'exec', pc, 'ss', '-Hltn'], stdout=subprocess.PIPE).stdout: break
            time.sleep(0.25)
        else: raise SystemExit('the web server did not start')
    if case == 'resumed':
        sh(f'mount -o remount,rw {w}/root/cdrom; mkdir -p {w}/root/cdrom/aura/backup/earlier')
        open(f'{w}/root/cdrom/aura/backup/earlier/original.bin', 'wb').write(ORIGINAL)
        open(f'{w}/root/cdrom/aura/backup/install-started', 'w').write('/out/earlier\n')
        sh(f'mount -o remount,ro {w}/root/cdrom')
    # The PC has a program called dnsmasq of its own, which has to survive
    open(f'{w}/shared/pc', 'w').write('bash -c "printf dnsmasq >/proc/\\$\\$/comm; while :; do sleep 1; done" & own=$!\nbash /cdrom/aura/start.sh; code=$?\nkill -0 $own && touch /dev/shared/survived; kill $own; exit $code\n')
    far_log = open(f'{w}/bulb.log', 'w')
    b = subprocess.Popen(['ip', 'netns', 'exec', far, 'unshare', '-m', 'sh', '-c', f'mount --bind {w}/shared /kit/shared; mount --bind /dev /kit/dev; mount -t proc proc /kit/proc; exec chroot /kit python3 -u /rehearse.py bulb {case}'], stdout=far_log, stderr=far_log)
    p = subprocess.Popen(['ip', 'netns', 'exec', pc, 'unshare', '-m', '-p', '-f', '--mount-proc', 'sh', '-c',
        f'mount -t proc proc {w}/root/proc; mount --rbind /sys {w}/root/sys; exec chroot {w}/root /usr/bin/env -i PATH=/usr/sbin:/usr/bin:/sbin:/bin TERM=linux AURA_WIFI=wlan9 WAIT={12 if case == "silent" else 45} bash /dev/shared/pc'],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    text, seen, end = '', 0, time.time() + 85; left = list(answers); phone = False
    while time.time() < end:
        if select.select([p.stdout], [], [], 0.3)[0]:
            got = os.read(p.stdout.fileno(), 4096)
            if not got: break
            text += got.decode(errors='replace')
        if not phone and 'Waiting for your phone' in text:
            phone = True
            with open(f'{w}/shared/ap', 'a') as f: f.write('wlan9: AP-STA-CONNECTED 02:00:00:00:00:01\n')
        prompts = len(re.findall(r'(press Enter:|type stop:|press Enter to|and press Enter:) ', text))
        if left and prompts > seen: seen = prompts; p.stdin.write((left.pop(0) + '\n').encode()); p.stdin.flush()
    try: result = p.wait(8)
    except subprocess.TimeoutExpired: p.kill(); result = 'stuck'
    b.kill(); far_log.close(); told = open(f'{w}/bulb.log').read()
    image = hashlib.sha256(open(kit + '/aura-bulb.bin', 'rb').read()).hexdigest()
    sh(f'mount -o remount,ro {w}/root/cdrom || true')
    copies = subprocess.run(f'ls {w}/root/cdrom/aura/backup/*/original.bin', shell=True, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL).stdout.decode().split()
    saved = [hashlib.sha256(open(c, 'rb').read()).hexdigest() == hashlib.sha256(ORIGINAL).hexdigest() for c in copies]
    wrong = []
    if result != code: wrong.append(f'ended with {result}, not {code}')
    if os.path.exists(f'{w}/root/cdrom/aura/backup/install-started'): wrong.append('still marked as unfinished')
    after = rules()
    if web: web.kill()
    if case == 'firewall' and 'DROP' not in before: wrong.append('the firewall was not on: ' + before)
    if before != after: wrong.append('firewall rules left behind: ' + after)
    if not os.path.exists(f'{w}/shared/survived'): wrong.append("stopped a program of the PC's own")
    services = open(f'{w}/shared/services').read().split('\n')[:-1]
    if services != ([] if case == 'taken' else ['stop NetworkManager', 'stop wpa_supplicant', 'start wpa_supplicant NetworkManager']): wrong.append(f'services {services}')
    if words not in text: wrong.append('missing words: ' + words)
    if ('INSTALLED ' + image in told) != (case in ('works', 'fails', 'lost', 'resumed', 'firewall')): wrong.append('installed when it should not, or the other way round')
    if 'INSTALLED' in told and 'INSTALLED ' + image not in told: wrong.append('a different file was installed')
    if ('UNDO' in told) != (case in ('back', 'badcopy')): wrong.append('undo')
    if saved != ([True] if case in ('works', 'back', 'fails', 'lost', 'resumed', 'firewall') else []): wrong.append(f'backup {saved}')
    if subprocess.run(f'ls -d {w}/root/tmp/aura-*', shell=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0: wrong.append('left its files in memory')
    if case != 'taken' and not os.path.exists(f'{w}/root/cdrom/aura/backup'): wrong.append('the backup folder is gone')
    open(f'{w}/screen.log', 'w').write(text)
    sh(f'cp -r {w}/root/cdrom/aura/backup {w}/logs 2>/dev/null || true')
    note(f'{"FAIL" if wrong else "ok  "} {case}: ' + ('; '.join(wrong) or 'as expected'))
    sh(f'umount -l {w}/root/cdrom {w}/root {w}/far 2>/dev/null; losetup -j {w}/stick.img | cut -d: -f1 | xargs -r losetup -d; ip netns del {pc}; ip netns del {far}; rm -rf {w}/up {w}/tmp {w}/stick.img')
    return not wrong

if __name__ == '__main__':
    if sys.argv[1] == 'bulb': bulb(sys.argv[2])
    else: sys.exit(0 if one(sys.argv[2], *sys.argv[3:6]) else 1)
