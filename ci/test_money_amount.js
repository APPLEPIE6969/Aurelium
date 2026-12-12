// Tests that money() renders a value it cannot read as zero instead of NaN.
//
// The dashboard showed "$NaN" whenever the server sent something the page could
// not turn into a number, because Number('abc') is NaN and NaN.toLocaleString()
// is "NaN". A missing value had the same shape. The fix is in the guard, and
// this suite pulls the real function out of app.js, so it fails on the old one.
const fs = require('fs');

const src = fs.readFileSync('src/main/resources/web/app.js', 'utf8');

/** Pull a named function's full source out of the file by brace matching. */
function fn(name) {
    const start = src.indexOf(`function ${name}(`);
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

const S = new Function(`return { money: ${fn('money')} };`)();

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

// toLocaleString groups and separates digits per the viewer's locale, so the
// checks look at the shape of the number rather than at one separator.
const ZERO = /(^|\D)0[.,]00$/;
const TWO_DECIMALS = /[.,](\d\d)($|\s)/;

console.log('money() renders a value it cannot read as zero');
const unreadable = [
    ['a non-numeric string', 'abc'],
    ['undefined', undefined],
    ['NaN', NaN],
    ['null', null],
    ['Infinity', Infinity],
    ['an empty string', ''],
    ['a string with a thousands separator', '1,234.50'],
];
for (const [label, value] of unreadable) {
    const rendered = S.money(value, 'coins', '$');
    ok(`${label} is zero`, ZERO.test(rendered), rendered);
    ok(`${label} is not NaN`, !rendered.includes('NaN'), rendered);
}

console.log('\nmoney() leaves a real amount alone');
const priced = S.money(1234.5, 'coins', '$');
ok('keeps the symbol', priced.startsWith('$'), priced);
ok('keeps both decimals', TWO_DECIMALS.test(priced), priced);
ok('is not zero', !ZERO.test(priced), priced);

const fromString = S.money('12.5', 'coins', '$');
ok('a numeric string is still read', fromString.includes('12'), fromString);
ok('a numeric string keeps both decimals', TWO_DECIMALS.test(fromString), fromString);

const zero = S.money(0, 'coins', '$');
ok('zero is zero', ZERO.test(zero), zero);

console.log(fails === 0 ? '\nRESULT: PASS' : `\nRESULT: FAIL (${fails})`);
process.exit(fails === 0 ? 0 : 1);
