// SPDX-License-Identifier: GPL-2.0-or-later
// Controls VLCCraft on an Android TV through its optional remote control service.
const net = require('node:net');
const crypto = require('node:crypto');

const REPLY_LINE = 96 * 1024;

function settings(address, token) {
    const match = /^([A-Za-z0-9.-]+|\[[0-9A-Fa-f:.%a-z]+\]):(\d{1,5})$/.exec(address || '');
    if (!match || +match[2] < 1 || +match[2] > 65535) throw Error('Set VLCCRAFT_REMOTE to the address shown on the TV, such as 10.0.0.5:47821');
    const key = String(token || '').toUpperCase().replace(/[^A-Z0-9]/g,'');
    if (key.length < 20) throw Error('Set VLCCRAFT_TOKEN to the token shown on the TV');
    return {host:match[1].replace(/^\[|\]$/g,''),port:+match[2],key};
}

// Only plain network streams. The TV refuses everything else as well.
function streamURL(value) {
    let url;
    try { url = new URL(value); } catch { throw Error('Expected an http, https or rtsp address'); }
    if (!['http:','https:','rtsp:'].includes(url.protocol) || url.username || url.password || /[\x00-\x20]/.test(value))
        throw Error('Expected an http, https or rtsp address without a login');
    return value;
}

class RemotePlayer {
    constructor(address, token) {
        Object.assign(this,settings(address,token));
        this.busy = false;
    }

    // Same property that the local player uses to tell whether it is connected.
    get child() { return this.socket ? {pid:undefined} : null; }

    sign(text) { return crypto.createHmac('sha256',this.key).update(text,'utf8').digest('hex'); }

    line() {
        return new Promise((resolve,reject) => { this.waiting = {resolve,reject}; this.deliver(); });
    }

    deliver() {
        const end = this.buffer.indexOf(10);
        if (!this.waiting || end > REPLY_LINE || (end >= 0 && end !== this.buffer.length - 1))
            return this.fail(Error('Invalid answer from the TV'));
        if (end < 0) {
            if (this.buffer.length > REPLY_LINE) this.fail(Error('Invalid answer from the TV'));
            return;
        }
        const text = this.buffer.toString('latin1',0,end);
        this.buffer = this.buffer.subarray(end+1);
        const {resolve} = this.waiting;
        this.waiting = null;
        resolve(text);
    }

    fail(error) {
        const {waiting,socket} = this;
        this.waiting = this.socket = null;
        this.buffer = Buffer.alloc(0);
        socket?.destroy();
        waiting?.reject(error);
    }

    async open() {
        if (this.socket) return;
        this.buffer = Buffer.alloc(0);
        this.number = 0;
        const socket = this.socket = net.connect({host:this.host,port:this.port});
        const lost = () => { if (this.socket === socket) this.fail(Error('No connection to the TV. Open VLCCraft there and check remote control, address and token.')); };
        socket.setNoDelay(true);
        socket.setTimeout(20000,() => { if (this.waiting) lost(); });
        socket.on('error',lost);
        socket.on('close',lost);
        socket.on('data',chunk => {
            if (this.socket !== socket) return;
            if (!this.waiting || this.buffer.length + chunk.length > REPLY_LINE + 1)
                return this.fail(Error('Invalid answer from the TV'));
            this.buffer = Buffer.concat([this.buffer,chunk]);
            this.deliver();
        });
        const greeting = /^VLCCRAFT-REMOTE 1 ([0-9a-f]{32})$/.exec(await this.line());
        if (!greeting) { this.fail(Error('')); throw Error('This is not a VLCCraft TV with the same remote control version'); }
        this.challenge = greeting[1];
    }

    async run(words, signal) {
        if (this.busy) throw Error('Player busy. Retry after the current command.');
        const line = words.join('\t');
        if (words.some(w => /[\x00-\x1f\x7f-\x9f]/.test(w)) || Buffer.byteLength(line) > 8191) throw Error('Invalid or oversized command');
        this.busy = true;
        try {
            signal?.throwIfAborted();
            await this.open();
            signal?.throwIfAborted();
            const number = ++this.number;
            const body = Buffer.from(line,'utf8').toString('base64');
            const mac = this.sign(`C|${this.challenge}|${number}|${body}`);
            this.socket.write(`${mac} ${number} ${body}\n`);
            const answer = await this.line();
            const match = /^([0-9a-f]{64}) (\d+) (-?\d+) ([A-Za-z0-9+/=]*)$/.exec(answer);
            const expected = match && this.sign(`S|${this.challenge}|${match[2]}|${match[3]}|${match[4]}`);
            if (!match || +match[2] !== number || !crypto.timingSafeEqual(Buffer.from(expected),Buffer.from(match[1]))) {
                this.close();
                throw Error(answer === 'DENIED' ? 'The TV refused the token' : 'Invalid answer from the TV');
            }
            const text = Buffer.from(match[4],'base64').toString('utf8');
            if (+match[3]) throw Error(text || 'Player rejected command or media is unavailable');
            if (words[0] === 'quit') this.close();
            return text || 'Accepted';
        } finally { this.busy = false; }
    }

    async history(limit, signal) {
        const text = await this.run(['sessions',String(limit)],signal);
        return JSON.parse(text === 'Accepted' ? '[]' : text);
    }

    // The TV player belongs to the person in front of it, so logging out only disconnects.
    async shutdown() { this.close(); }
    close() { this.fail(Error('Disconnected')); }
}
module.exports = {RemotePlayer,streamURL};
