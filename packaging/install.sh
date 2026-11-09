#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(dirname "$SCRIPT_DIR")"
BIN_DIR="${HOME}/.local/bin"
SERVICE_DIR="${HOME}/.config/systemd/user"

echo "========================================="
echo " MConnect Linux Daemon (deckd) Installer"
echo "========================================="

echo "[1/4] Building release binary..."
cd "${REPO_ROOT}/linux/deckd"
cargo build --release

echo "[2/4] Installing binary to ${BIN_DIR}/deckd..."
mkdir -p "${BIN_DIR}"
install -m 755 "${REPO_ROOT}/linux/deckd/target/release/deckd" "${BIN_DIR}/deckd"

echo "[3/4] Installing systemd user service..."
mkdir -p "${SERVICE_DIR}"
install -m 644 "${SCRIPT_DIR}/deckd.service" "${SERVICE_DIR}/deckd.service"

echo "[4/4] Reloading systemd user daemon..."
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
