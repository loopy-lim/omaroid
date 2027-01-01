# Shells and desktop apps: base system first, then packages added with sudo pacman.
store=/opt/omaroid-packages
prefix=$store/root/usr
export PATH="$XDG_RUNTIME_DIR/bin:$HOME/.local/bin:$HOME/.cargo/bin:$HOME/go/bin:/opt/omarchy-android/hyprland/bin:/usr/local/bin:/run/ao:$store/launch:$prefix/bin:/usr/bin:/bin:/opt/omaroid-extras/bin"
export LD_LIBRARY_PATH="/run/ao:/opt/omarchy-android/mesa/root/usr/lib:/opt/omarchy-android/aquamarine/lib:$prefix/lib"
export XDG_DATA_DIRS="$prefix/share:/run/ao/share:/opt/omarchy-android/hyprland/share:/usr/local/share:/usr/share"
export PKG_CONFIG_PATH="$prefix/lib/pkgconfig:$prefix/share/pkgconfig"
export CMAKE_PREFIX_PATH="$prefix"
export npm_config_prefix="${npm_config_prefix-$HOME/.local}"
export ELECTRON_OZONE_PLATFORM_HINT=wayland
unset store prefix
