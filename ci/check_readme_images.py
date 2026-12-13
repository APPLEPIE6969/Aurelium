#!/usr/bin/env python3
"""Checks that every image the README shows is really there.

The dashboard screenshots used to live only on Modrinth's CDN, so the
repository had no copy of them and nothing in it could tell that the README
would render. They live in the repository now, and this check is what stops a
renamed or deleted file from leaving a broken image behind.

A relative path is checked against the repository. A raw.githubusercontent path
is checked against the same file in the repository, because that is where the
URL serves it from. Anything else is reported and left alone: a remote image
that is not ours cannot be checked from here without the network.
"""
import io
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAW = 'https://raw.githubusercontent.com/APPLEPIE6969/Aurelium/'

failures = []
checked = 0


def fail(message):
    failures.append(message)
    print('FAIL: ' + message)


def main():
    global checked
    with io.open(os.path.join(ROOT, 'README.md'), encoding='utf-8') as fh:
        readme = fh.read()

    images = re.findall(r'!\[([^\]]*)\]\(([^)\s]+)\)', readme)
    if not images:
        fail('the README has no images at all')
        return

    for alt, url in images:
        if url.startswith(RAW):
            path = url[len(RAW):].split('/', 1)[1] if '/' in url[len(RAW):] else ''
            local = os.path.join(ROOT, *path.split('/'))
        elif url.startswith(('http://', 'https://')):
            print('SKIP: %s is a remote image that is not ours' % alt)
            continue
        else:
            local = os.path.join(ROOT, *url.lstrip('/').split('/'))
        checked += 1
        if not os.path.isfile(local):
            fail('%s points at %s, which is not in the repository' % (alt, url))
        else:
            size = os.path.getsize(local)
            if size < 1024:
                fail('%s points at %s, which is only %d bytes' % (alt, url, size))
            else:
                print('PASS: %s -> %s (%d bytes)' % (alt, url, size))

    print()
    print('%d README images checked, %d failed' % (checked, len(failures)))
    if failures:
        sys.exit(1)


if __name__ == '__main__':
    main()
