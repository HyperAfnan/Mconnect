#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(dirname "$SCRIPT_DIR")"
BIN_DIR="${HOME}/.local/bin"
SERVICE_DIR="${HOME}/.config/systemd/user"
PIPEWIRE_CONF_DIR="${HOME}/.config/pipewire/pipewire.conf.d"

PREBUILT_BIN=""
if [[ "${1:-}" == "--prebuilt" ]]; then
    if [[ -f "${SCRIPT_DIR}/deckd" ]]; then
        PREBUILT_BIN="${SCRIPT_DIR}/deckd"
    else
        echo "Error: --prebuilt requested, but ${SCRIPT_DIR}/deckd was not found." >&2
        exit 1
    fi
elif [[ -f "${SCRIPT_DIR}/deckd" && ! -f "${REPO_ROOT}/linux/deckd/Cargo.toml" ]]; then
    PREBUILT_BIN="${SCRIPT_DIR}/deckd"
fi

echo "========================================="
echo " MConnect Linux Daemon (deckd) Installer"
echo "========================================="

if [[ -n "${PREBUILT_BIN}" ]]; then
    echo "[1/5] Using prebuilt binary: ${PREBUILT_BIN}"
    SRC_BIN="${PREBUILT_BIN}"
else
    echo "[1/5] Building release binary from source..."
    cd "${REPO_ROOT}/linux/deckd"
    cargo build --release
    SRC_BIN="${REPO_ROOT}/linux/deckd/target/release/deckd"
fi

echo "[2/5] Installing binary to ${BIN_DIR}/deckd..."
mkdir -p "${BIN_DIR}"
install -m 755 "${SRC_BIN}" "${BIN_DIR}/deckd"

echo "[3/5] Installing systemd user service..."
mkdir -p "${SERVICE_DIR}"
install -m 644 "${SCRIPT_DIR}/deckd.service" "${SERVICE_DIR}/deckd.service"

echo "[4/5] Installing PipeWire permanent virtual mic configuration..."
mkdir -p "${PIPEWIRE_CONF_DIR}"
install -m 644 "${SCRIPT_DIR}/50-mconnect-mic.conf" "${PIPEWIRE_CONF_DIR}/50-mconnect-mic.conf"

echo "[5/5] Reloading systemd user daemon..."
systemctl --user daemon-reload

echo ""
echo "Installation completed successfully!"
echo ""
echo "Next steps:"
echo "  1. Start the service now:"
echo "     systemctl --user enable --now deckd"
echo ""
echo "  2. Check status:"
echo "     systemctl --user status deckd"
echo ""
echo "  3. Generate QR code to pair your Android device:"
echo "     deckd pair"
echo ""
echo "  4. Follow logs:"
echo "     journalctl --user -u deckd -f"
echo "========================================="
