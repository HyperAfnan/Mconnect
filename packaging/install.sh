#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(dirname "$SCRIPT_DIR")"
BIN_DIR="${HOME}/.local/bin"
CONFIG_BASE="${XDG_CONFIG_HOME:-${HOME}/.config}"
SERVICE_DIR="${CONFIG_BASE}/systemd/user"
PIPEWIRE_CONF_DIR="${CONFIG_BASE}/pipewire/pipewire.conf.d"
DMS_PLUGINS_DIR="${CONFIG_BASE}/dms/plugins"

FORCE_PREBUILT=false
WITH_DUX_PLUGIN=false

usage() {
    cat <<EOF
Usage: $(basename "$0") [OPTIONS]

Install the MConnect Linux daemon (mconnect), systemd user service, and PipeWire mic config.

Options:
  --prebuilt         Install a sibling prebuilt ./mconnect binary without building from source
  --with-dux-plugin  Symlink the repository's dux-plugin/ into ${DMS_PLUGINS_DIR}/mconnect
  -h, --help         Show this help message and exit
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --prebuilt)
            FORCE_PREBUILT=true
            shift
            ;;
        --with-dux-plugin)
            WITH_DUX_PLUGIN=true
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Error: Unknown option '$1'." >&2
            usage >&2
            exit 1
            ;;
    esac
done

PREBUILT_BIN=""
if [[ "${FORCE_PREBUILT}" == "true" ]]; then
    if [[ -f "${SCRIPT_DIR}/mconnect" ]]; then
        PREBUILT_BIN="${SCRIPT_DIR}/mconnect"
    else
        echo "Error: --prebuilt requested, but ${SCRIPT_DIR}/mconnect was not found." >&2
        exit 1
    fi
elif [[ -f "${SCRIPT_DIR}/mconnect" && ! -f "${REPO_ROOT}/linux/mconnect/Cargo.toml" ]]; then
    PREBUILT_BIN="${SCRIPT_DIR}/mconnect"
fi

check_dep() {
    local bin="$1"
    local feature="$2"
    if command -v "$bin" >/dev/null 2>&1; then
        echo "  [OK]   $bin ($feature)"
    else
        echo "  [WARN] $bin not found -> $feature may be unavailable"
    fi
}

check_dependencies() {
    echo "[0/5] Checking runtime dependencies..."
    if [[ -z "${PREBUILT_BIN}" ]] && ! command -v cargo >/dev/null 2>&1; then
        echo "  [ERR]  cargo not found -> required to build from source (or use --prebuilt)." >&2
        exit 1
    fi
    check_dep "pactl" "PipeWire audio routing & phone mic"
    check_dep "wl-paste" "Wayland clipboard sync"
    check_dep "wl-copy" "Wayland clipboard sync"
    check_dep "ffmpeg" "VC recording & virtual camera"
    check_dep "scrcpy" "Wireless screen sharing"
    check_dep "adb" "Wireless ADB & screen sharing"
    if command -v modinfo >/dev/null 2>&1 && modinfo v4l2loopback >/dev/null 2>&1; then
        echo "  [OK]   v4l2loopback kernel module (virtual camera)"
    else
        echo "  [WARN] v4l2loopback module not detected -> virtual camera unavailable"
    fi
    echo ""
}

echo "========================================="
echo " MConnect Linux Daemon (mconnect) Installer"
echo "========================================="

check_dependencies

if [[ -n "${PREBUILT_BIN}" ]]; then
    echo "[1/5] Using prebuilt binary: ${PREBUILT_BIN}"
    SRC_BIN="${PREBUILT_BIN}"
else
    echo "[1/5] Building release binary from source..."
    cd "${REPO_ROOT}/linux/mconnect"
    cargo build --release
    SRC_BIN="${REPO_ROOT}/linux/mconnect/target/release/mconnect"
fi

echo "[2/5] Installing binary to ${BIN_DIR}/mconnect..."
mkdir -p "${BIN_DIR}"
install -m 755 "${SRC_BIN}" "${BIN_DIR}/mconnect"

echo "[3/5] Installing systemd user service..."
mkdir -p "${SERVICE_DIR}"
install -m 644 "${SCRIPT_DIR}/mconnect.service" "${SERVICE_DIR}/mconnect.service"

echo "[4/5] Installing PipeWire permanent virtual mic configuration..."
mkdir -p "${PIPEWIRE_CONF_DIR}"
install -m 644 "${SCRIPT_DIR}/50-mconnect-mic.conf" "${PIPEWIRE_CONF_DIR}/50-mconnect-mic.conf"

if [[ "${WITH_DUX_PLUGIN}" == "true" ]]; then
    DUX_SRC="${REPO_ROOT}/dux-plugin"
    DUX_DEST="${DMS_PLUGINS_DIR}/mconnect"
    if [[ ! -d "${DUX_SRC}" ]]; then
        echo "  [WARN] ${DUX_SRC} not found; skipping Dux plugin setup."
    elif [[ -e "${DUX_DEST}" && ! -L "${DUX_DEST}" ]]; then
        echo "  [WARN] ${DUX_DEST} exists and is not a symlink; refusing to overwrite."
    else
        mkdir -p "${DMS_PLUGINS_DIR}"
        ln -sfn "${DUX_SRC}" "${DUX_DEST}"
        echo "  [OK]   Linked Dux plugin: ${DUX_DEST} -> ${DUX_SRC}"
    fi
fi

echo "[5/5] Enabling and starting systemd user service..."
if command -v systemctl >/dev/null 2>&1; then
    systemctl --user daemon-reload || echo "  [WARN] systemctl --user daemon-reload failed (no active user bus?)"
    systemctl --user enable --now mconnect.service || echo "  [WARN] systemctl --user enable --now mconnect.service failed (no active user bus?)"
fi

echo ""
echo "Installation completed successfully!"
echo ""
echo "Next steps:"
echo "  1. Check the service status:"
echo "     systemctl --user status mconnect"
echo ""
echo "  2. Generate QR code to pair your Android device:"
echo "     mconnect pair"
echo ""
echo "  3. Follow logs:"
echo "     journalctl --user -u mconnect -f"
if [[ "${WITH_DUX_PLUGIN}" == "true" ]]; then
    echo ""
    echo "  4. Enable the Dux/DMS plugin:"
    echo "     dms ipc call plugins enable mconnect"
fi
echo "========================================="
