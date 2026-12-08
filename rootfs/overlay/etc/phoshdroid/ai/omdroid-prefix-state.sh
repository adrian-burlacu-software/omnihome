#!/bin/bash
# Prefix-state helpers for the headless session (docs/omarchy/llamacpp-backend.md, "Prefix state").
# Sourced by omdroid-ai.sh and by the harness (docs/omarchy/tools/prefix-state-test.py). The key
# itself comes from prefix_state_key.py, so a phone, a workstation and the bake tool agree.
#
# Every function here returns 0. A state that cannot be migrated, placed or seeded costs a prefill,
# never a session.

# One line per decision, on the session log, as the rest of omdroid-ai.sh reports.
prefix_state_log() {
    printf 'omdroid-ai: %s\n' "$1" >&2
}

# Migration after the key became content based (r20). Files named under the previous key still hold
# this device's prefix and idle conversation, so they are renamed to the new key instead of being
# prefilled again - the update must not cost the user a conversation.
#
#   prefix_state_migrate <kv_dir> <new_key>
#
# Only one old key can be migrated safely: two of them mean the directory holds states from
# different launches (another model, or a launch whose arguments changed), and nothing here can tell
# which one this launch wrote. In that case nothing is renamed; the proxy drops the strangers on its
# next save (EngineProxy._drop_other_states).
prefix_state_migrate() {
    local kv_dir="$1"
    local new_key="$2"
    [ -d "$kv_dir" ] || return 0

    local kind base rest key digest old_keys="" distinct=0
    local -a candidates=()
    for kind in prefix conversation; do
        for base in "$kv_dir/$kind"-*.bin; do
            [ -e "$base" ] || continue
            rest="${base##*/}"
            rest="${rest#"$kind"-}"
            key="${rest%%-*}"
            digest="${rest#*-}"
            digest="${digest%.bin}"
            [ "${#key}" -eq 16 ] || continue
            [ "${#digest}" -eq 16 ] || continue
            case "$key$digest" in
                *[!0-9a-f]*) continue ;;
            esac
            [ "$key" = "$new_key" ] && continue
            candidates+=("$kind|$key|$digest|$base")
            case " $old_keys " in
                *" $key "*) ;;
                *)
                    old_keys="$old_keys $key"
                    distinct=$((distinct + 1))
                    ;;
            esac
        done
    done
    [ "${#candidates[@]}" -gt 0 ] || return 0
    if [ "$distinct" -gt 1 ]; then
        prefix_state_log "leaving saved states from $distinct different launches alone; the next save keeps the current one"
        return 0
    fi

    local entry new target hash moved=0
    for entry in "${candidates[@]}"; do
        kind="${entry%%|*}"
        rest="${entry#*|}"
        digest="${rest#*|}"
        digest="${digest%%|*}"
        base="${rest##*|}"
        new="$kv_dir/$kind-$new_key-$digest.bin"
        [ -e "$new" ] && continue
        mv -f -- "$base" "$new" 2>/dev/null || continue
        moved=$((moved + 1))
        if [ -f "$base.sha256" ]; then
            # The proxy compares only the first field of the sidecar (EngineProxy._restore_state);
            # the name in it is documentation, rewritten so the file explains itself.
            hash=""
            read -r hash _ < "$base.sha256" 2>/dev/null || true
            if [ -n "$hash" ]; then
                printf '%s  %s\n' "$hash" "${new##*/}" > "$new.sha256" 2>/dev/null || true
            fi
            rm -f -- "$base.sha256" 2>/dev/null || true
        fi
    done
    prefix_state_log "moved $moved saved state file(s) from the previous launch key to $new_key"
}

# The shipped seed: a prefix state baked on a workstation (docs/omarchy/tools/bake-prefix-state.py)
# and carried inside the Agent APK. On a phone that holds the pinned weights, the first engine start
# of an install must restore it instead of prefilling the 982-token system prompt.
#
#   prefix_state_seed_link <kv_dir> <new_key> <seed_dir>
#
# A symlink, not a copy: the seed is read once per restore and never written, and a restore that
# fails removes only the link (EngineProxy._restore_state unlinks the name it was given), so the
# 290 MB seed survives a rejected restore and the next start can offer it again.
prefix_state_seed_link() {
    local kv_dir="$1"
    local new_key="$2"
    local seed_dir="$3"
    local properties="$seed_dir/seed.properties"
    local seed="$seed_dir/prefix.bin"
    # No seed shipped (every other APK): the prefill path stays the fallback, silently.
    [ -f "$properties" ] || return 0

    local key="" digest="" sha="" bytes="" line
    while IFS= read -r line || [ -n "$line" ]; do
        case "$line" in
            key=*) key="${line#key=}" ;;
            digest=*) digest="${line#digest=}" ;;
            sha256=*) sha="${line#sha256=}" ;;
            bytes=*) bytes="${line#bytes=}" ;;
        esac
    done < "$properties"
    case "$key$digest$sha" in
        *[!0-9a-f]*|"")
            prefix_state_log "ignoring the malformed seed manifest $properties"
            return 0
            ;;
    esac
    [ "${#key}" -eq 16 ] || return 0
    [ "${#digest}" -eq 16 ] || return 0
    [ "${#sha}" -eq 64 ] || return 0

    if [ "$key" != "$new_key" ]; then
        prefix_state_log "the shipped prefix seed is for key $key and this launch computes $new_key; prefilling instead"
        return 0
    fi
    if [ ! -f "$seed" ]; then
        prefix_state_log "the shipped prefix seed is missing from $seed_dir; prefilling instead"
        return 0
    fi
    if [ -n "$bytes" ] && [ "$(stat -c %s "$seed" 2>/dev/null || echo "$bytes")" != "$bytes" ]; then
        prefix_state_log "the shipped prefix seed is $bytes bytes short in $seed_dir; prefilling instead"
        return 0
    fi

    local target="$kv_dir/prefix-$key-$digest.bin"
    # A real state (or a link an earlier start made) is never replaced: it is newer than the seed.
    if [ -e "$target" ] || [ -L "$target" ]; then
        return 0
    fi
    ln -s -- "$seed" "$target" 2>/dev/null || {
        prefix_state_log "could not link the shipped prefix seed into $kv_dir"
        return 0
    }
    printf '%s  %s\n' "$sha" "${target##*/}" > "$target.sha256" 2>/dev/null || true
    prefix_state_log "seeded the prefix state from the shipped seed ($bytes bytes, key $key)"
}
