#!/bin/bash
# Omnihome: coding agents and links on the phone. Run by start.sh once per session, after
# session.env; idempotent, and quick when there is nothing to do.
#
#   1. Links open in Android's browser (omnihome-open-url.sh): the desktop's default browser for
#      http and https is omnihome-android-browser.desktop, so sign-in pages and localhost web apps
#      open where the Android keyboard works. OMNIHOME_LINKS_IN_ANDROID=0 in
#      ~/.config/omdroid/session.env gives the previous default back.
#   2. Omarchy's agent launchers name icons (omarchy-agent-claude, ...) that the image ships in
#      $OMARCHY_PATH/applications/icons but never installs into an icon theme: copy them into
#      ~/.local/share/icons, so the launchers have their icons.
#   3. Claude Code: the image has no package repository for it, so Anthropic's own installer puts
#      it in ~/.local/bin (omnihome-install-claude-code.sh, from a "Claude Code" entry in the
#      drawer while it is missing). ~/.local/bin is not on the desktop's PATH: link it into
#      /usr/local/bin, which is, and which a fresh guest starts without.
#      OMNIHOME_OFFER_CLAUDE_CODE=0 hides the install entry.
#   4. ~/.agents/AGENTS.md, the instructions every agent reads (Omarchy creates it when an agent
#      is chosen), gets the phone's facts (agents-phone.md) between two marker lines, kept up to
#      date with the app; the rest of the file is the user's.
set -u
D=${OMNIHOME_COMPLETE_DIR:-/etc/phoshdroid/complete}
BIN=${OMNIHOME_LOCAL_BIN:-/usr/local/bin}
OMARCHY=${OMARCHY_PATH:-/usr/share/omarchy}
APPS=$HOME/.local/share/applications
STATE=$HOME/.local/state/omnihome
mkdir -p "$APPS" "$STATE" "${XDG_CONFIG_HOME:-$HOME/.config}"

# ---- 1. links in Android's browser
browser=omnihome-android-browser.desktop
schemes=(x-scheme-handler/http x-scheme-handler/https)
if command -v xdg-mime >/dev/null; then
  current=$(xdg-mime query default x-scheme-handler/https 2>/dev/null)
  if [ "${OMNIHOME_LINKS_IN_ANDROID:-1}" != 0 ]; then
    cat > "$APPS/.$browser.tmp" <<ENTRY
[Desktop Entry]
Type=Application
Name=Android browser
Comment=Opens links in Android's browser
Exec=$D/omnihome-open-url.sh %u
MimeType=x-scheme-handler/http;x-scheme-handler/https;
NoDisplay=true
Terminal=false
ENTRY
    if cmp -s "$APPS/.$browser.tmp" "$APPS/$browser"; then rm -f "$APPS/.$browser.tmp"; else mv "$APPS/.$browser.tmp" "$APPS/$browser"; fi
    if [ "$current" != "$browser" ]; then
      [ -n "$current" ] && printf '%s\n' "$current" > "$STATE/browser-before-android"
      xdg-mime default "$browser" "${schemes[@]}"
      echo "agents: links open in Android's browser"
    fi
  elif [ "$current" = "$browser" ]; then
    before=$(cat "$STATE/browser-before-android" 2>/dev/null)
    [ -n "$before" ] || before=chromium.desktop
    xdg-mime default "$before" "${schemes[@]}"
    rm -f "$APPS/$browser"
    echo "agents: links open in $before again"
  fi
fi

# ---- 2. agent launcher icons
icons=$HOME/.local/share/icons/hicolor/512x512/apps
added=0
for icon in "$OMARCHY"/applications/icons/omarchy-agent-*.png; do
  [ -f "$icon" ] || continue
  [ -f "$icons/${icon##*/}" ] && continue
  mkdir -p "$icons" && cp "$icon" "$icons/" && added=1
done
if [ "$added" = 1 ] && command -v gtk-update-icon-cache >/dev/null; then
  gtk-update-icon-cache -q -f -t "$HOME/.local/share/icons/hicolor" 2>/dev/null || true
fi

# ---- 3. Claude Code
offer=$APPS/omnihome-install-claude-code.desktop
if [ -x "$HOME/.local/bin/claude" ]; then
  [ "$(readlink "$BIN/claude" 2>/dev/null)" = "$HOME/.local/bin/claude" ] || ln -sfn "$HOME/.local/bin/claude" "$BIN/claude"
  rm -f "$offer"
elif PATH=$BIN:/usr/bin type -P claude >/dev/null || [ "${OMNIHOME_OFFER_CLAUDE_CODE:-1}" = 0 ]; then
  rm -f "$offer"
elif [ ! -f "$offer" ]; then
  cat > "$offer" <<ENTRY
[Desktop Entry]
Type=Application
Name=Claude Code
Comment=Install Claude Code, Anthropic's coding agent
Exec=omarchy-launch-floating-terminal-with-presentation $D/omnihome-install-claude-code.sh
Icon=omarchy-agent-claude
Terminal=false
Categories=Development;
ENTRY
fi

# ---- 4. the phone's facts for every agent
if [ -f "$HOME/.agents/AGENTS.md" ] && [ -f "$D/agents-phone.md" ]; then
  python3 - "$HOME/.agents/AGENTS.md" "$D/agents-phone.md" <<'PY' || echo "agents: AGENTS.md left as it was"
import os, sys, tempfile
path, notes_path = sys.argv[1], sys.argv[2]
BEGIN = "<!-- omnihome-phone: begin (kept up to date by Omnihome; edits inside are replaced) -->"
END = "<!-- omnihome-phone: end -->"
text = open(path).read()
block = BEGIN + "\n" + open(notes_path).read().strip() + "\n" + END
if BEGIN in text and END in text:
    start = text.index(BEGIN)
    stop = text.index(END, start) + len(END)
    new = text[:start] + block + text[stop:]
else:
    # A copy set up by hand before this hook (same heading and last line) is replaced in place.
    head = "## This machine: Omnihome on an Android phone"
    tail = "confirm before anything that could leave the desktop unusable, and tell them what to undo."
    if head in text and tail in text and text.index(tail) > text.index(head):
        start = text.index(head)
        stop = text.index(tail, start) + len(tail)
        new = text[:start] + block + text[stop:]
    else:
        new = text.rstrip("\n") + "\n\n" + block + "\n"
if new != text:
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(path), prefix=".AGENTS.md.")
    with os.fdopen(fd, "w") as out:
        out.write(new)
    os.chmod(tmp, os.stat(path).st_mode & 0o777)
    os.replace(tmp, path)
    print("agents: phone notes in ~/.agents/AGENTS.md updated")
PY
fi
exit 0
