#!/usr/bin/env python3
"""Lists Korean text of the phone app that has no English and Japanese in translations.json.

Text that nobody sees (search words, patterns, stored values) is kept in strings_internal.json.
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent / 'app/src/main'
HANGUL = re.compile('[가-힣]')
# Only words to recognise or to compare, never shown.
SKIP = {'LyricsCatalog', 'AppLanguage'}
SKIP_LINES = {'SheetDialog': 'label.', 'MusicQuery': 'q.'}
ESCAPES = {'n': '\n', 't': '\t', 'r': '\r', '0': '\0'}


def literals(source):
    """Text constants with Hangul as (text, line), with "a" + "b" joined and comments left out."""
    found, current, end, i = [], None, 0, 0
    while i < len(source):
        if source.startswith('//', i):
            i = source.find('\n', i)
            if i < 0:
                break
        elif source.startswith('/*', i):
            i = source.index('*/', i) + 2
        elif source[i] == "'":
            i += 1
            while source[i] != "'":
                i += 2 if source[i] == '\\' else 1
            i += 1
        elif source[i] == '"':
            start, i, text = i, i + 1, ''
            while source[i] != '"':
                if source[i] != '\\':
                    text += source[i]
                    i += 1
                elif source[i + 1] == 'u':
                    text += chr(int(source[i + 2:i + 6], 16))
                    i += 6
                else:
                    text += ESCAPES.get(source[i + 1], source[i + 1])
                    i += 2
            i += 1
            if current and re.fullmatch(r'\s*\+\s*', source[end:start]):
                current[0] += text
            else:
                current = [text, source.count('\n', 0, start) + 1, source[max(0, start - 60):start]]
                found.append(current)
            end = i
        else:
            i += 1
    return [(t, n) for t, n, before in found if HANGUL.search(t) and not re.search(r'Log\.\w\([^;]*$', before)]


def main():
    known = json.loads((ROOT / 'assets/translations.json').read_text(encoding='utf-8'))
    internal = set(json.loads((Path(__file__).parent / 'strings_internal.json').read_text(encoding='utf-8')))

    def ready(text):
        return text in known or text in internal or all(
            not HANGUL.search(line) or line in known for line in text.split('\n'))

    missing = {}
    for path in sorted((ROOT / 'java/com/coolplayer/android').glob('*.java')):
        if path.stem in SKIP:
            continue
        source = path.read_text(encoding='utf-8')
        lines = source.split('\n')
        for text, line in literals(source):
            if path.stem in SKIP_LINES and SKIP_LINES[path.stem] in lines[line - 1]:
                continue
            pattern = re.search(r'[\\\[\]()^$]', text)
            for part in [text] if pattern else text.split('|'):
                if HANGUL.search(part) and not ready(part):
                    missing.setdefault(part, f'{path.stem}:{line}')
    for path in sorted((ROOT / 'assets').glob('*guide*.txt')):
        for line in path.read_text(encoding='utf-8').split('\n'):
            if not ready(line) and HANGUL.search(line):
                missing.setdefault(line, path.name)
    for text in re.findall(r'\{\{(.+?)\}\}', (ROOT / 'assets/party.html').read_text(encoding='utf-8')):
        if not ready(text):
            missing.setdefault(text, 'party.html')
    for text, place in missing.items():
        print(f'{place}\t{text!r}')
    print(f'{len(missing)} without a translation, {len(known)} translated', file=sys.stderr)
    return 1 if missing else 0


if __name__ == '__main__':
    sys.exit(main())
