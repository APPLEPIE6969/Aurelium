// Tests the dashboard logout button.
//
// The POST /logout endpoint existed and worked, but nothing in the frontend
// ever called it, so a player had no way to revoke the session their link
// carried. This suite pulls the real logout() out of app.js and checks that it
// asks the server to revoke the session, forgets the token and stops the
// timers that keep asking for data.
const fs = require('fs');

const src = fs.readFileSync('src/main/resources/web/app.js', 'utf8');

/** Pull a named function's full source out of the file by brace matching. */
function fn(name) {
    // An async function has to keep its "async" keyword, or the await inside
    // it is a syntax error.
    const asyncStart = src.indexOf(`async function ${name}(`);
    const start = asyncStart >= 0 ? asyncStart : src.indexOf(`function ${name}(`);
    if (start < 0) throw new Error(`no function ${name}`);
    let i = src.indexOf('{', start);
    let depth = 0;
    for (let j = i; j < src.length; j++) {
        if (src[j] === '{') depth++;
        else if (src[j] === '}') {
            depth--;
            if (depth === 0) return src.slice(start, j + 1);
        }
    }
    throw new Error(`unbalanced braces in ${name}`);
}

const posted = [];
const toasts = [];
const cleared = [];

const button = { disabled: false };
const fakeDocument = {
    getElementById: (id) => (id === 'logout-button' ? button : null),
};
const fakePost = async (endpoint, body) => {
    posted.push({ endpoint, body });
    return { success: true };
};
const fakeToast = (type, message) => {
    toasts.push({ type, message });
};
const fakeClearInterval = (id) => cleared.push(id);

const S = new Function(
    'document', 'post', 'toast', 'clearInterval',
    'let TOKEN = "secret-token";\n'
    + 'let balanceTimer = 11;\nlet refreshTimer = 22;\nlet countdownTimer = 33;\n'
    + fn('logout')
    + '\nreturn { logout, token: () => TOKEN, timers: () => [balanceTimer, refreshTimer, countdownTimer] };'
)(fakeDocument, fakePost, fakeToast, fakeClearInterval);

let fails = 0;
function eq(label, actual, expected) {
    if (actual === expected) {
        console.log(`ok   ${label}`);
    } else {
        fails++;
        console.log(`FAIL ${label}\n       expected: ${JSON.stringify(expected)}`);
        console.log(`       actual:   ${JSON.stringify(actual)}`);
    }
}
function ok(label, condition, detail) {
    eq(label + (detail ? ` (${detail})` : ''), !!condition, true);
}

(async () => {
    await S.logout();

    console.log('logout() asks the server to revoke the session');
    eq('posts to the logout route', posted.length, 1);
    eq('the route', posted[0] && posted[0].endpoint, '/logout');

    console.log('\nlogout() forgets the token');
    eq('the token is gone', S.token(), '');

    console.log('\nlogout() stops the timers');
    const timers = S.timers();
    eq('the balance timer is stopped', timers[0], null);
    eq('the refresh timer is stopped', timers[1], null);
    eq('the countdown timer is stopped', timers[2], null);

    console.log('\nlogout() tells the player what to do next');
    ok('a toast was shown', toasts.length === 1, JSON.stringify(toasts));
    ok('it names /web', toasts[0] && toasts[0].message.includes('/web'),
        toasts[0] && toasts[0].message);

    console.log('\nlogout() disables the button while it runs');
    eq('the button is disabled', button.disabled, true);

    console.log(fails === 0 ? '\nRESULT: PASS' : `\nRESULT: FAIL (${fails})`);
    process.exit(fails === 0 ? 0 : 1);
})();
