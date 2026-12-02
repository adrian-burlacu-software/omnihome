#!/usr/bin/env bash
# Static checks on the committed chat UI bundle (run from rootfs/overlay/etc/phoshdroid/ai/web).
set -u
for p in @assistant-ui/react react react-dom react-markdown remark-gfm lucide-react vite typescript @vitejs/plugin-react; do
  printf '%s %s\n' "$p" "$(node -p "require('./node_modules/$p/package.json').version")"
done
echo '--- sizes: file raw gzip-9'
total=0
for f in index.html assets/*; do
  g=$(gzip -9c "$f" | wc -c)
  total=$((total + g))
  printf '%s %s %s\n' "$f" "$(stat -c %s "$f")" "$g"
done
echo "gzip total $total"
B=$(ls assets/*.js)
C=$(ls assets/*.css)
echo '--- forbidden UI strings (case-insensitive counts: js css html)'
for pat in password login 'sign in' 'api key' 'auth token' telemetry analytics; do
  printf '%-12s %s %s %s\n' "$pat" "$(grep -o -i -F "$pat" "$B" | wc -l)" "$(grep -o -i -F "$pat" "$C" | wc -l)" "$(grep -o -i -F "$pat" index.html | wc -l)"
done
grep -o -i -E '.{40}password.{30}' "$B"
echo '--- safety'
printf 'dangerouslySetInnerHTML: src=%s bundle=%s\n' "$(grep -r -o -F dangerouslySetInnerHTML src | wc -l)" "$(grep -o -F dangerouslySetInnerHTML "$B" | wc -l)"
grep -o -E '.{50}dangerouslySetInnerHTML.{30}' "$B" | head -2
printf 'eval( %s | new Function %s | serviceWorker %s | sendBeacon %s | WebSocket %s | EventSource %s\n' \
  "$(grep -o -F 'eval(' "$B" | wc -l)" "$(grep -o -F 'new Function' "$B" | wc -l)" \
  "$(grep -o -F serviceWorker "$B" | wc -l)" "$(grep -o -F sendBeacon "$B" | wc -l)" \
  "$(grep -o -F WebSocket "$B" | wc -l)" "$(grep -o -F EventSource "$B" | wc -l)"
echo 'localStorage in src:'
grep -rn -F localStorage src | cut -c1-110
echo '--- http(s) URLs in the bundle (strings, none fetched)'
grep -o -h -E 'https?://[a-zA-Z0-9./_-]+' "$B" "$C" | sort | uniq -c
echo '--- index.html references'
grep -o -E '(src|href)="[^"]+"' index.html
