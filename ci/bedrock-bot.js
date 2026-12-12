// A cracked Bedrock client that joins as a phone (F2).
//
// The point of this bot is the device: the login data carries DeviceOS 1
// (Android), which is what Geyser reports to Floodgate and what the plugin
// turns into "this player is on a phone". It joins without an Xbox account,
// opens the market and asks for bulk mode over chat.
//
// The Bedrock inventory protocol is server-authoritative and bedrock-protocol
// does not implement item stack requests, so the bot cannot tap a slot in a
// chest window. What it does prove is the half that only a real Bedrock client
// can prove: the phone is detected, and the market opens for it.

const { createClient } = require('bedrock-protocol');

const HOST = process.env.BEDROCK_HOST || '127.0.0.1';
const PORT = parseInt(process.env.BEDROCK_PORT || '19132', 10);
const USERNAME = process.env.BEDROCK_USERNAME || 'PhoneBot';
// 1 = Android, 2 = iOS, 7 = Windows. The plugin treats GOOGLE and IOS as phones.
const DEVICE_OS = parseInt(process.env.BEDROCK_DEVICE_OS || '1', 10);
// How long the bot waits for the server to answer before giving up.
const TIMEOUT_MS = parseInt(process.env.BEDROCK_TIMEOUT_MS || '60000', 10);

let sawMarketReply = false;
let spawned = false;

function say(line) {
    console.log('BOT: ' + line);
}

function send(message) {
    say('sending ' + message);
    client.queue('text', {
        type: 'chat',
        needs_translation: false,
        source_name: USERNAME,
        xuid: '',
        platform_chat_id: '',
        filtered_message: '',
        message: message,
    });
}

const client = createClient({
    host: HOST,
    port: PORT,
    username: USERNAME,
    // A cracked account: no Xbox Live, no Microsoft login.
    offline: true,
    // The device the plugin will see.
    deviceOS: DEVICE_OS,
});

client.on('login', () => say('logged in'));

client.on('join', () => say('joined'));

client.on('spawn', () => {
    spawned = true;
    say('spawned as ' + USERNAME + ' with deviceOS ' + DEVICE_OS);
    // Opening the market is what makes the plugin look at this player, so the
    // detection runs and the server logs the auto-enable.
    send('/market');
    setTimeout(() => send('/market bulk'), 4000);
});

client.on('text', (packet) => {
    const message = (packet && packet.message) || '';
    if (!message) {
        return;
    }
    say('text: ' + message);
    if (message.includes('Bulk buying on')) {
        sawMarketReply = true;
        say('bulk mode is on');
        finish(0);
    }
});

client.on('error', (err) => {
    say('error: ' + (err && err.message ? err.message : err));
    finish(1);
});

client.on('close', () => {
    say('closed');
    finish(sawMarketReply ? 0 : 1);
});

function finish(code) {
    if (finished) {
        return;
    }
    finished = true;
    setTimeout(() => {
        try {
            client.end();
        } catch (_) {
            /* the socket may already be gone */
        }
        process.exit(code);
    }, 250);
}

let finished = false;

setTimeout(() => {
    say('timed out after ' + TIMEOUT_MS + 'ms'
        + (spawned ? '' : ' (never spawned)')
        + (sawMarketReply ? '' : ' (no bulk reply)'));
    finish(1);
}, TIMEOUT_MS);
