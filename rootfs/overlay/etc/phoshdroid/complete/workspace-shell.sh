#!/bin/bash
# The service owns the outer PTY. Foot can take input through the private socket.
export PATH=/usr/local/bin:/usr/bin:/usr/share/omarchy/bin:$PATH
source /etc/phoshdroid/complete/web-links.sh
export TERM=xterm-256color
export PS1='\[\e[38;5;209m\]omarchy\[\e[0m\] \w $ '
exec python3 /etc/phoshdroid/complete/workspace-pty.py
