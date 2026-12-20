#!/bin/bash
# Omnihome: install Claude Code with Anthropic's own installer, make it the default agent, and
# start it for its sign-in. Run from the drawer's "Claude Code" entry while it is missing
# (omnihome-agents.sh). Claude Code is Anthropic's proprietary software, so Omnihome ships none of
# it: the installer downloads it from claude.ai into ~/.local/bin, and it updates itself.
set -u
D=${OMNIHOME_COMPLETE_DIR:-/etc/phoshdroid/complete}
fail() {
  echo
  echo "$1"
  read -r -p "Press Enter to close. " _
  exit 1
}
cat <<'TEXT'
Claude Code is Anthropic's coding agent for the terminal.

This downloads it with Anthropic's installer (https://claude.ai/install.sh)
into ~/.local/bin, where it keeps itself up to date, and makes it the agent
the app drawer asks. Signing in needs a Claude subscription or an Anthropic
Console account; the sign-in page opens in your Android browser.

TEXT
read -r -p "Install Claude Code now? [Y/n] " answer
case $answer in n*|N*) exit 0 ;; esac
installer=$(mktemp) || fail "Could not create a temporary file."
trap 'rm -f "$installer"' EXIT
curl -fsSL https://claude.ai/install.sh -o "$installer" || fail "Could not download the installer from claude.ai. Check the connection and try again."
bash "$installer" || fail "The installer failed (see above)."
[ -x "$HOME/.local/bin/claude" ] || fail "The installer finished, but ~/.local/bin/claude is missing."
bash "$D/omnihome-agents.sh" >/dev/null
omarchy-default-agent --select claude || echo "Could not make Claude Code the default agent; pick it in Omarchy's agent settings."
# --select writes ~/.agents/AGENTS.md: give it the phone's facts now.
bash "$D/omnihome-agents.sh" >/dev/null
# GitHub's CLI, so the agent can work with repositories and file issues. Through the
# guest's pacman guard: it installs only when nothing installed has to move.
if ! command -v gh >/dev/null 2>&1; then
  echo
  read -r -p "Also install GitHub's command-line tool (gh)? [Y/n] " answer
  case $answer in
    n*|N*) ;;
    *) sudo pacman -S --needed --noconfirm github-cli || echo "gh was not installed (see above); Claude Code works without it." ;;
  esac
fi
echo
echo "Starting Claude Code. Sign in on the page that opens in your Android browser,"
echo "then come back here."
echo
exec env BROWSER="$D/omnihome-open-url.sh" "$HOME/.local/bin/claude"
