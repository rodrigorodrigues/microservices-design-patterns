#!/usr/bin/env bash
#
# fix-pi-boot.sh - keep a USB-booted Ubuntu Raspberry Pi 4 bootable.
#
# Automates the manual steps from
# https://eugenegrechko.com/blog/USB-Boot-Ubuntu-Server-20.04-on-Raspberry-Pi-4 :
#   1. replace start*.elf / fixup*.dat with the latest ones from raspberrypi/firmware
#   2. decompress vmlinuz -> vmlinux (the Pi 4 bootloader can't boot a compressed arm64 kernel)
#   3. make sure config.txt boots vmlinux + initrd.img
#
# Usage:
#   fix-pi-boot.sh [options] [BOOT_DIR]
#
#   BOOT_DIR defaults to /boot/firmware (on the Pi), or /Volumes/system-boot
#   (SSD plugged into a Mac). On another Linux box pass the mount point, e.g. /mnt/ssdboot.
#
# Options:
#   --install-hook      (on the Pi, as root) install this script as /usr/local/sbin/fix-pi-boot
#                       and add an apt hook so it runs after every apt/dpkg operation.
#   --refresh-firmware  download firmware even if it hasn't changed since the last run.
#   --skip-firmware     don't touch the .elf/.dat files.
#   --force             rewrite vmlinux even if it already matches vmlinuz.
#   -h, --help          show this help.
#
# Environment:
#   FIRMWARE_BRANCH     raspberrypi/firmware branch to download from (default: stable).

set -euo pipefail

FIRMWARE_BRANCH="${FIRMWARE_BRANCH:-stable}"
FIRMWARE_URL="https://raw.githubusercontent.com/raspberrypi/firmware/${FIRMWARE_BRANCH}/boot"
# Always fetched for a Pi 4, plus any other start*.elf / fixup*.dat already in the boot partition.
REQUIRED_FIRMWARE=(start4.elf fixup4.dat)
STAMP_FILE=".fix-pi-boot.stamp"
HOOK_FILE="/etc/apt/apt.conf.d/999_fix_pi_boot"
INSTALL_PATH="/usr/local/sbin/fix-pi-boot"

REFRESH_FIRMWARE=0
SKIP_FIRMWARE=0
FORCE=0
INSTALL_HOOK=0
BOOT=""

KEEP_BACKUPS=2
MIN_FREE_KB=$((4 * 1024))    # small safety margin; flash-kernel frees its old .bak files before writing new ones

# Messages also go to syslog/journal (journalctl -t fix-pi-boot): apt's output is easy to miss.
_syslog() { command -v logger >/dev/null 2>&1 && logger -t fix-pi-boot -p "$1" -- "$2" || true; }
log()   { echo "[fix-pi-boot] $*"; _syslog user.info "$*"; }
warn()  { echo "[fix-pi-boot] WARNING: $*" >&2; _syslog user.warning "$*"; }
alert() { echo "[fix-pi-boot] *** BOOT AT RISK: $* ***" >&2; _syslog user.crit "BOOT AT RISK: $*"; }
die()   { echo "[fix-pi-boot] ERROR: $*" >&2; _syslog user.err "$*"; exit 1; }

usage() { sed -n '3,26p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

parse_args() {
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --install-hook)     INSTALL_HOOK=1 ;;
      --refresh-firmware) REFRESH_FIRMWARE=1 ;;
      --skip-firmware)    SKIP_FIRMWARE=1 ;;
      --force)            FORCE=1 ;;
      -h|--help)          usage 0 ;;
      -*)                 warn "unknown option: $1"; usage 1 ;;
      *)                  BOOT="$1" ;;
    esac
    shift
  done
}

detect_boot_dir() {
  if [[ -n "$BOOT" ]]; then
    :
  elif [[ -f /boot/firmware/config.txt ]]; then
    BOOT=/boot/firmware
  elif [[ -f /Volumes/system-boot/config.txt ]]; then
    BOOT=/Volumes/system-boot
  else
    die "boot partition not found; pass its mount point, e.g. $0 /mnt/ssdboot"
  fi
  BOOT="${BOOT%/}"
  [[ -f "$BOOT/config.txt" ]] || die "$BOOT/config.txt not found - is this the boot partition?"
  [[ -w "$BOOT" ]] || die "no write access to $BOOT (run with sudo)"
  log "boot partition: $BOOT"
}

# ---------------------------------------------------------------------------
# 1. Firmware (.elf / .dat)
# ---------------------------------------------------------------------------

firmware_files() {
  local f
  {
    printf '%s\n' "${REQUIRED_FIRMWARE[@]}"
    for f in "$BOOT"/start*.elf "$BOOT"/fixup*.dat; do
      [[ -e "$f" ]] && basename "$f"
    done
  } | sort -u
}

firmware_checksum() {
  local files=("$@")
  (cd "$BOOT" && cksum "${files[@]}" 2>/dev/null) || true
}

update_firmware() {
  local files=() f
  while IFS= read -r f; do files+=("$f"); done < <(firmware_files)

  if [[ $REFRESH_FIRMWARE -eq 0 && -f "$BOOT/$STAMP_FILE" ]] \
     && [[ "$(firmware_checksum "${files[@]}")" == "$(cat "$BOOT/$STAMP_FILE")" ]]; then
    log "firmware unchanged since last update, skipping download (--refresh-firmware to force)"
    return 0
  fi

  local tmp
  tmp="$(mktemp -d)"

  # Download everything first so a network failure never leaves a half-updated partition.
  log "downloading ${#files[@]} firmware files from raspberrypi/firmware@${FIRMWARE_BRANCH}"
  for f in "${files[@]}"; do
    if ! curl -fsSL --retry 3 -o "$tmp/$f" "$FIRMWARE_URL/$f" || [[ ! -s "$tmp/$f" ]]; then
      warn "download of $f failed; leaving firmware untouched"
      rm -rf "$tmp"
      return 1
    fi
  done

  # NOTE: this function is called as `update_firmware || warn ...`, which DISABLES set -e
  # inside it. Every write below must therefore be checked explicitly.
  local todo=() need_kb=0
  for f in "${files[@]}"; do
    [[ -f "$BOOT/$f" ]] && cmp -s "$tmp/$f" "$BOOT/$f" && continue
    todo+=("$f")
    # new file (+ .new staging copy is the same file, written before the old one is replaced)
    need_kb=$(( need_kb + ($(wc -c < "$tmp/$f") + 1023) / 1024 ))
    # backup copy of the current file, only if it is worth keeping
    [[ -s "$BOOT/$f" ]] && need_kb=$(( need_kb + ($(wc -c < "$BOOT/$f") + 1023) / 1024 ))
  done
  if [[ ${#todo[@]} -eq 0 ]]; then
    rm -rf "$tmp"; log "firmware already up to date"
    firmware_checksum "${files[@]}" > "$BOOT/$STAMP_FILE" || true
    return 0
  fi
  local avail_kb
  avail_kb="$(df -Pk "$BOOT" | awk 'NR == 2 { print $4 }')"
  if [[ $avail_kb -lt $(( need_kb + MIN_FREE_KB )) ]]; then
    rm -rf "$tmp"
    warn "not enough space on $BOOT to update firmware safely (need ~$((need_kb / 1024)) MB + $((MIN_FREE_KB / 1024)) MB reserve, have $((avail_kb / 1024)) MB); firmware left untouched"
    return 1
  fi

  local backup="$BOOT/firmware-backup-$(date +%Y%m%d-%H%M%S)" changed=0
  mkdir -p "$backup" || { rm -rf "$tmp"; warn "cannot create $backup"; return 1; }
  for f in "${todo[@]}"; do
    # Never back up an empty/truncated file - it would just hide the last good copy.
    if [[ -s "$BOOT/$f" ]]; then
      if ! cp -p "$BOOT/$f" "$backup/$f" || ! cmp -s "$BOOT/$f" "$backup/$f"; then
        rm -f "$backup/$f"; warn "backup of $f failed; stopping firmware update"; break
      fi
    fi
    # Stage, verify byte-for-byte, then rename (atomic on the same filesystem).
    if ! cp "$tmp/$f" "$BOOT/$f.new" || ! cmp -s "$tmp/$f" "$BOOT/$f.new"; then
      rm -f "$BOOT/$f.new"; warn "writing $f failed; $f left untouched, stopping firmware update"; break
    fi
    if ! mv -f "$BOOT/$f.new" "$BOOT/$f"; then
      rm -f "$BOOT/$f.new"; warn "replacing $f failed; stopping firmware update"; break
    fi
    log "updated $f"
    changed=$((changed + 1))
  done

  rm -rf "$tmp"
  rmdir "$backup" 2>/dev/null || log "previous firmware backed up to $backup"
  sync
  [[ $changed -eq ${#todo[@]} ]] || return 1
  firmware_checksum "${files[@]}" > "$BOOT/$STAMP_FILE" || true
}

# Keep only the newest $KEEP_BACKUPS firmware-backup-* dirs; drop any backup holding empty files.
prune_backups() {
  local d dirs=()
  for d in "$BOOT"/firmware-backup-*/; do
    [[ -d "$d" ]] || continue
    if find "$d" -type f -size 0 | grep -q .; then
      log "removing broken backup ${d%/} (contains empty files)"; rm -rf "${d%/}"; continue
    fi
    dirs+=("${d%/}")
  done
  local n=${#dirs[@]} i
  for (( i = 0; i < n - KEEP_BACKUPS; i++ )); do   # glob order == chronological
    log "removing old backup ${dirs[i]}"; rm -rf "${dirs[i]}"
  done
}

# ---------------------------------------------------------------------------
# 4. Sanity check of the files the Pi 4 needs to boot
# ---------------------------------------------------------------------------

verify_boot() {
  local bad=0 f cur_initrd
  for f in start4.elf fixup4.dat config.txt cmdline.txt vmlinux initrd.img bcm2711-rpi-4-b.dtb; do
    if [[ ! -s "$BOOT/$f" ]]; then alert "$BOOT/$f is missing or EMPTY - the Pi will NOT boot"; bad=1; fi
  done
  # flash-kernel copies /boot/initrd.img to the boot partition; a full partition truncates it.
  cur_initrd="$(readlink -f /boot/initrd.img 2>/dev/null || true)"
  if [[ -f "$cur_initrd" && -f "$BOOT/initrd.img" ]] && ! cmp -s "$cur_initrd" "$BOOT/initrd.img"; then
    alert "$BOOT/initrd.img differs from $cur_initrd (truncated copy?) - the Pi may NOT boot"; bad=1
  fi
  # vmlinux must be the decompressed current vmlinuz, or kernel and initrd modules won't match.
  if [[ -s "$BOOT/vmlinuz" && -s "$BOOT/vmlinux" ]] && ! is_arm64_image "$BOOT/vmlinuz"; then
    if ! gzip -dc "$BOOT/vmlinuz" 2>/dev/null | cmp -s - "$BOOT/vmlinux"; then
      alert "$BOOT/vmlinux does not match $BOOT/vmlinuz (stale kernel vs new initrd) - the Pi will likely NOT boot"; bad=1
    fi
  fi
  local avail_kb
  avail_kb="$(df -Pk "$BOOT" | awk 'NR == 2 { print $4 }')"
  if [[ $avail_kb -lt $MIN_FREE_KB ]]; then
    alert "only $((avail_kb / 1024)) MB free on $BOOT - the next kernel/initramfs update will fail"; bad=1
  fi
  [[ $bad -eq 0 ]] && log "boot files look sane"
  return $bad
}

# ---------------------------------------------------------------------------
# 2. Kernel decompression (vmlinuz -> vmlinux)
# ---------------------------------------------------------------------------

# Byte offset of the first gzip header (1f 8b 08) in a file, or nothing.
gzip_offset() {
  LC_ALL=C od -A d -v -t x1 "$1" | awk '
    { for (i = 2; i <= NF; i++) {
        b3 = b2; b2 = b1; b1 = $i
        if (b3 == "1f" && b2 == "8b" && b1 == "08") { print $1 + i - 4; exit }
    } }' || true  # od gets SIGPIPE when awk exits early
}

is_arm64_image() {
  # arm64 Image header has the magic "ARM\x64" at offset 56.
  [[ "$(dd if="$1" bs=1 skip=56 count=4 2>/dev/null)" == "ARMd" ]]
}

decompress_kernel() {
  local src="$BOOT/vmlinuz" dst="$BOOT/vmlinux"
  [[ -f "$src" ]] || { warn "$src not found, skipping kernel decompression"; return 0; }

  # Decompress into local temp storage (not the small boot partition), then compare
  # with the existing vmlinux, so a truncated or stale vmlinux is always caught.
  local tmp rc=0
  tmp="$(mktemp)"
  if is_arm64_image "$src"; then
    cp "$src" "$tmp"
  else
    local off
    off="$(gzip_offset "$src")"
    [[ -n "$off" ]] || { rm -f "$tmp"; alert "no gzip header found in $src; vmlinux NOT updated"; return 1; }
    # gzip exits 2 on "trailing garbage" after the stream, which is harmless here;
    # any other non-zero code (corrupt data, disk full...) is a real failure.
    tail -c +"$((off + 1))" "$src" | gzip -dc > "$tmp" 2>/dev/null || rc=$?
    if [[ $rc -ne 0 && $rc -ne 2 ]] || ! is_arm64_image "$tmp"; then
      rm -f "$tmp"
      alert "could not decompress $src (gzip exit $rc); vmlinux left untouched"; return 1
    fi
  fi

  if [[ $FORCE -eq 0 && -f "$dst" ]] && cmp -s "$tmp" "$dst"; then
    rm -f "$tmp"
    log "vmlinux is up to date"
    return 0
  fi

  local need_kb avail_kb
  need_kb=$(( ($(wc -c < "$tmp") + 1023) / 1024 ))
  avail_kb="$(df -Pk "$BOOT" | awk 'NR == 2 { print $4 }')"
  if [[ $avail_kb -lt $(( need_kb + MIN_FREE_KB )) ]]; then
    rm -f "$tmp"
    alert "not enough space on $BOOT for vmlinux: need $((need_kb / 1024)) MB, have $((avail_kb / 1024)) MB free. Free some space (old *.bak files, firmware-backup-* dirs) and re-run."; return 1
  fi

  log "writing vmlinux ($((need_kb / 1024)) MB)"
  if ! cp "$tmp" "$dst.new" || ! cmp -s "$tmp" "$dst.new"; then
    rm -f "$tmp" "$dst.new"
    alert "failed to write $dst.new; vmlinux left untouched"; return 1
  fi
  rm -f "$tmp"
  mv -f "$dst.new" "$dst"
  log "wrote $dst"
}

# ---------------------------------------------------------------------------
# 3. config.txt
# ---------------------------------------------------------------------------

ensure_config() {
  local cfg="$BOOT/config.txt" last_kernel has_initramfs=0
  last_kernel="$(grep -E '^[[:space:]]*kernel=' "$cfg" | tail -n 1 | tr -d '[:space:]' || true)"
  grep -qE '^[[:space:]]*initramfs[[:space:]]+initrd\.img[[:space:]]+followkernel' "$cfg" && has_initramfs=1

  if [[ "$last_kernel" == "kernel=vmlinux" && $has_initramfs -eq 1 ]]; then
    log "config.txt already boots vmlinux"
    return 0
  fi

  cp -p "$cfg" "$cfg.bak-$(date +%Y%m%d-%H%M%S)"
  # A trailing [all] section overrides the kernel= lines of earlier [pi*] sections.
  cat >> "$cfg" <<'EOF'

# Added by fix-pi-boot.sh: boot the decompressed kernel directly (USB boot)
[all]
kernel=vmlinux
initramfs initrd.img followkernel
EOF
  log "updated config.txt (backup saved next to it)"
}

# ---------------------------------------------------------------------------
# apt hook
# ---------------------------------------------------------------------------

install_hook() {
  [[ $EUID -eq 0 ]] || die "--install-hook must be run as root"
  [[ -d /etc/apt/apt.conf.d ]] || die "/etc/apt/apt.conf.d not found - run --install-hook on the Pi"
  install -m 0755 "$0" "$INSTALL_PATH"
  cat > "$HOOK_FILE" <<EOF
// Installed by fix-pi-boot.sh: re-apply USB boot fixes after kernel/firmware package updates.
// --skip-firmware: flash-kernel owns start*.elf/fixup*.dat (from linux-firmware-raspi) and
// rewrites them on every update; downloading upstream copies on top made the two fight and
// filled the boot partition with firmware-backup-* dirs. Firmware is a manual step now.
DPkg::Post-Invoke { "$INSTALL_PATH --skip-firmware /boot/firmware || true"; };
EOF
  log "installed $INSTALL_PATH and $HOOK_FILE"
}

main() {
  parse_args "$@"
  if [[ $INSTALL_HOOK -eq 1 ]]; then
    install_hook
    BOOT="${BOOT:-/boot/firmware}"
  fi
  detect_boot_dir
  prune_backups
  if [[ $SKIP_FIRMWARE -eq 0 ]]; then
    update_firmware || warn "firmware update failed; continuing with kernel/config fixes"
  fi
  decompress_kernel || warn "kernel decompression failed; vmlinux may not match vmlinuz"
  ensure_config
  sync
  verify_boot || { warn "finished, but boot files need attention (see above)"; exit 1; }
  log "done"
}

main "$@"
