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
#   5. Backgrounds of your own: Omarchy's background picker also lists
#      ~/.config/omarchy/backgrounds/<theme>/, which nothing created; make it for the current theme
#      and, through a theme-set hook, for each theme chosen later. Style > Install > Background opens
#      that folder with `folio`, which is not installed here: link omnihome-folio.sh (Nautilus) as
#      folio, and bookmark the phone's Camera, Pictures and Download folders in Nautilus's sidebar.
#   6. Omarchy's image picker (Style > Background and Theme) fitted to the phone's screen
#      (omnihome-picker-fit.py).
#   7. A tap on the search field of Omarchy's menus brings up Android's keyboard
#      (omnihome-menu-keyboard.py, issue #12).
#   8. Basecamp, Discord, Docker and HEY taken out of the app list, and Docker uninstalled, once
#      (omnihome-remove-apps.py).
#   9. The lists of Omarchy's menu (its app list among them) stay where a finger scrolled them
#      (omnihome-menu-scroll.py, issue #13).
#  10. The Apps page (the dock's app grid) scrolls by touch, and a tap on its search bar brings
#      up the keyboard (omnihome-appgrid.py, issue #13).
set -u
D=${OMNIHOME_COMPLETE_DIR:-/etc/phoshdroid/complete}
BIN=${OMNIHOME_LOCAL_BIN:-/usr/local/bin}
OMARCHY=${OMARCHY_PATH:-/usr/share/omarchy}
APPS=$HOME/.local/share/applications
STATE=$HOME/.local/state/omnihome
mkdir -p "$APPS" "$STATE" "${XDG_CONFIG_HOME:-$HOME/.config}"
# The guest has no cmp (diffutils is not in the image).
same() { [ -f "$2" ] && [ "$(cat "$1")" = "$(cat "$2")" ]; }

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
    if same "$APPS/.$browser.tmp" "$APPS/$browser"; then rm -f "$APPS/.$browser.tmp"; else mv "$APPS/.$browser.tmp" "$APPS/$browser"; fi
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
# ---- 5. backgrounds of your own
config=${XDG_CONFIG_HOME:-$HOME/.config}
theme=$(cat "$HOME/.local/state/omarchy/current/theme.name" 2>/dev/null)
[ -n "$theme" ] && [[ $theme != */* ]] && mkdir -p "$config/omarchy/backgrounds/$theme"
hooks=$config/omarchy/hooks/theme-set.d
hook=$hooks/omnihome-user-backgrounds
mkdir -p "$hooks"
cat > "$hook.tmp" <<'HOOK'
# Omnihome (omnihome-agents.sh, rewritten each session): the new theme's folder for your own
# backgrounds, which Omarchy's background picker lists.
[[ -n ${1:-} && $1 != */* ]] && mkdir -p "${XDG_CONFIG_HOME:-$HOME/.config}/omarchy/backgrounds/$1"
HOOK
if same "$hook.tmp" "$hook"; then rm -f "$hook.tmp"; else mv "$hook.tmp" "$hook"; fi
if [ -x /usr/bin/folio ] || [ -x /opt/folio/folio ]; then
  [ "$(readlink "$BIN/folio" 2>/dev/null)" = "$D/omnihome-folio.sh" ] && rm -f "$BIN/folio"
elif [ "$(readlink "$BIN/folio" 2>/dev/null)" != "$D/omnihome-folio.sh" ] && [ ! -e "$BIN/folio" ]; then
  chmod 755 "$D/omnihome-folio.sh" 2>/dev/null
  ln -sfn "$D/omnihome-folio.sh" "$BIN/folio"
fi
phone=$HOME/Phone
bookmarks=$config/gtk-3.0/bookmarks
if [ -d "$phone" ]; then
  mkdir -p "${bookmarks%/*}"
  for pair in "DCIM/Camera Camera" "Pictures Pictures" "Download Download"; do
    dir=$phone/${pair%% *}
    [ -d "$dir" ] || continue
    uri="file://$dir"
    grep -qsF "$uri " "$bookmarks" || grep -qsxF "$uri" "$bookmarks" || printf '%s Phone %s\n' "$uri" "${pair#* }" >> "$bookmarks"
  done
fi
# ---- 6. the image picker on a phone screen
python3 "$D/omnihome-picker-fit.py" "$OMARCHY/shell/plugins/image-picker/ImagePicker.qml"
# ---- 7. a tap on a menu's search field brings up Android's keyboard (issue #12)
python3 "$D/omnihome-menu-keyboard.py" "$OMARCHY/shell/Ui/FilterInput.qml"
# ---- 8. Omarchy's default apps that have no use on the phone
python3 "$D/omnihome-remove-apps.py"
# ---- 9. the menu's lists scroll by touch
python3 "$D/omnihome-menu-scroll.py" "$OMARCHY/shell/plugins/menu/Menu.qml"
# ---- 10. the Apps page: touch scrolling and the keyboard
python3 "$D/omnihome-appgrid.py" "$OMARCHY/shell/plugins/dock/AppGrid.qml"
exit 0
