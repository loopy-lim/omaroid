[[ -o interactive ]] || return 0
# The native prompt also uses the original Git library's first-prompt hook.
autoload -Uz add-zsh-hook
local_loopy_mode=native
[[ ! -f /run/loopy/shell-mode ]] || local_loopy_mode=$(</run/loopy/shell-mode)
if [[ $local_loopy_mode == mac ]]; then
  source /usr/share/loopy/native-shell/full.zsh
else
  source /usr/share/loopy/native-shell/fast.zsh
fi
unset local_loopy_mode

# Actual first ZLE line, after prompt initialization; never marks a blank Foot window ready.
if [[ $LOOPY_SESSION == ????????-????-????-????-???????????? && $LOOPY_SESSION != *[^0-9a-f-]* ]]; then
  autoload -Uz add-zle-hook-widget
  _loopy_shell_ready() {
    local marker=/run/loopy/shell-ready-$LOOPY_SESSION-$$
    setopt localoptions noclobber
    [[ -e $marker || -L $marker ]] || print -r -- "$PPID" > "$marker"
    add-zle-hook-widget -d line-init _loopy_shell_ready
  }
  add-zle-hook-widget line-init _loopy_shell_ready
fi
