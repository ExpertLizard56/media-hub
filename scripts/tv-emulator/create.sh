#!/usr/bin/env bash
# Makes (or refreshes) the emulator for a profile and copies the box onto it:
#   scripts/tv-emulator/create.sh <profile> [--apps-only]
# The emulator (AVD onn_<chip>) gets the box's Android version (Google TV image, 32-bit like the boxes,
# with ARM app support), screen, density, memory and cores. Then, read from the box (BOX_IP, nothing
# pressed there): its own apps (copied over), the apps it has turned off and removed, its home screen
# app, key services and screensaver. Left out: the packages in SKIP_APPS (local.conf), for
# apps that would act on real devices from the emulator.
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: create.sh <profile> [--apps-only]"
load_profile "$1"
IMAGE="system-images;android-$SDK_LEVEL;google-tv;x86"
ps_() { powershell -NoProfile -Command "$1"; }   # sdkmanager/avdmanager are .bat: cmd splits on ';'

if [ "${2:-}" != --apps-only ]; then
    if [ ! -d "$SDK/system-images/android-$SDK_LEVEL/google-tv/x86" ]; then
        echo "Downloading $IMAGE (about 2 GB, 8 GB unpacked)"
        ps_ "'y','y','y' | & '$SDK\\cmdline-tools\\latest\\bin\\sdkmanager.bat' --% \"$IMAGE\" | Select-Object -Last 1"
    fi
    if ! "$EMULATOR" -list-avds | tr -d '\r' | grep -qx "$AVD"; then
        ps_ "'no' | & '$SDK\\cmdline-tools\\latest\\bin\\avdmanager.bat' --% create avd -n $AVD -k \"$IMAGE\" -d tv_1080p | Select-Object -Last 1"
    fi
    CONF="$USERPROFILE/.android/avd/$AVD.avd/config.ini"
    set_conf() { grep -q "^$1=" "$CONF" && sed -i "s|^$1=.*|$1=$2|" "$CONF" || echo "$1=$2" >> "$CONF"; }
    set_conf hw.lcd.width "${SCREEN%x*}"; set_conf hw.lcd.height "${SCREEN#*x}"; set_conf hw.lcd.density "$DENSITY"
    set_conf hw.ramSize "$RAM_MB"; set_conf hw.cpu.ncore "$CPU_CORES"
    set_conf hw.gpu.enabled yes; set_conf hw.keyboard yes
    echo "AVD $AVD: $SCREEN at $DENSITY, ${RAM_MB} MB, $CPU_CORES cores, Android $SDK_LEVEL"
    grep -q "^AVD=" "$PDIR/emu.conf" 2>/dev/null || echo "AVD=$AVD" >> "$PDIR/emu.conf"
fi

bash "$HERE/start.sh" "$PROFILE" --free
EMU="$ADB -s $SERIAL"
need_box

echo "Copying the box's own apps"
APKS=$(mktemp -d)
for p in $("$ADB" -s "$BOX" shell pm list packages -3 | tr -d '\r' | sed 's/package://' | sort); do
    [[ " ${SKIP_APPS:-} " == *" $p "* ]] && continue
    mkdir -p "$APKS/$p"
    for f in $("$ADB" -s "$BOX" shell pm path "$p" | tr -d '\r' | sed 's/package://'); do "$ADB" -s "$BOX" pull "$f" "$(win "$APKS/$p")" >/dev/null; done
    files=(); for f in "$APKS/$p"/*.apk; do files+=("$(win "$f")"); done
    # The TV and Music apps are their own installers, as on the boxes, so they update themselves.
    case $p in app.tv|app.music) inst=(-i "$p") ;; *) inst=() ;; esac
    if [ "$(ls "$APKS/$p" | wc -l)" -gt 1 ]; then r=$($EMU install-multiple -r "${inst[@]}" "${files[@]}" 2>&1 | tail -1)
    else r=$($EMU install -r "${inst[@]}" "${files[0]}" 2>&1 | tail -1); fi
    echo "  $p: $r"
done
rm -rf "$APKS"
for p in app.tv app.music; do $EMU shell appops set "$p" REQUEST_INSTALL_PACKAGES allow 2>/dev/null || true; done

echo "Removing and turning off what the box has removed and turned off"
on=$($EMU shell pm list packages | tr -d '\r' | sed 's/package://')
# The emulator names some of Android's own services com.google.android.* where the box has
# com.android.* (com.android.federatedcompute.services is com.google.android.federatedcompute).
twin() {
    local g="com.google.android.${1#com.android.}"
    for t in "$1" "$g" "${g%.services}"; do grep -qx "$t" <<<"$on" && { echo "$t"; return; }; done
    return 1
}
while read -r p; do t=$(twin "$p") && $EMU shell pm uninstall --user 0 "$t" </dev/null >/dev/null && echo "  removed $t"; done < "$PDIR/apps-removed.txt"
while read -r p; do t=$(twin "$p") && $EMU shell pm disable-user --user 0 "$t" </dev/null >/dev/null && echo "  turned off $t"; done < "$PDIR/apps-off.txt"
# What the emulator has that the box doesn't have at all: its Live TV app and older home screen.
for p in com.android.tv com.google.android.tvlauncher com.google.android.tvrecommendations; do
    grep -qx "$p" <<<"$on" && ! grep -qx "$p" "$PDIR/apps-on.txt" && $EMU shell pm uninstall --user 0 "$p" >/dev/null && echo "  removed $p"
done

home=$(awk '/^home/ {print $2}' "$PDIR/settings.txt")
acc=$(awk '/^accessibility/ {print $2}' "$PDIR/settings.txt" | tr ':' '\n' |
    while IFS= read -r s; do [[ " ${SKIP_APPS:-} " == *" ${s%%/*} "* ]] || echo "$s"; done | paste -sd: -)
saver=$(awk '/^screensaver/ {print $2}' "$PDIR/settings.txt")
[ -n "$home" ] && $EMU shell cmd package set-home-activity "$home" >/dev/null && echo "  home screen $home"
if [ -n "$acc" ] && [ "$acc" != null ]; then
    $EMU shell settings put secure enabled_accessibility_services "$acc"; $EMU shell settings put secure accessibility_enabled 1
    echo "  key services $acc"
fi
[ -n "$saver" ] && [ "$saver" != null ] && $EMU shell settings put secure screensaver_components "$saver" && echo "  screensaver $saver"
echo "Done. Next: calibrate.sh $PROFILE (speed). The TV app's first start asks for a source."
