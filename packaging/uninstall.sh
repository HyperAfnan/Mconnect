#!/usr/bin/env bash
set -euo pipefail

BIN_PATH="${HOME}/.local/bin/mconnect"
CONFIG_BASE="${XDG_CONFIG_HOME:-${HOME}/.config}"
SERVICE_PATH="${CONFIG_BASE}/systemd/user/mconnect.service"
PIPEWIRE_CONF_PATH="${CONFIG_BASE}/pipewire/pipewire.conf.d/50-mconnect-mic.conf"
DMS_PLUGIN_LINK="${CONFIG_BASE}/dms/plugins/mconnect"
DECK_CONFIG_DIR="${CONFIG_BASE}/deck"

PURGE_CONFIG=false

usage() {
    cat <<EOF
Usage: $(basename "$0") [OPTIONS]

Uninstall the MConnect Linux daemon, systemd user service, PipeWire config, and symlinked Dux plugin.

Options:
  --purge-config  Also remove ${DECK_CONFIG_DIR} (config, TLS identity, and trusted devices)
  -h, --help      Show this help message and exit
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --purge-config)
            PURGE_CONFIG=true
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

echo "========================================="
echo " MConnect Linux Daemon Uninstaller"
echo "========================================="

if command -v systemctl >/dev/null 2>&1; then
    echo "[1/5] Stopping and disabling mconnect.service..."
    systemctl --user disable --now mconnect.service >/dev/null 2>&1 || true
else
    echo "[1/5] systemctl not found; skipping service stop."
fi

echo "[2/5] Removing binary..."
rm -f "${BIN_PATH}"

echo "[3/5] Removing systemd unit and PipeWire config..."
rm -f "${SERVICE_PATH}" "${PIPEWIRE_CONF_PATH}"

echo "[4/5] Checking Dux plugin symlink..."
if [[ -L "${DMS_PLUGIN_LINK}" ]]; then
    rm -f "${DMS_PLUGIN_LINK}"
    echo "  Removed symlink ${DMS_PLUGIN_LINK}"
elif [[ -e "${DMS_PLUGIN_LINK}" ]]; then
    echo "  [WARN] Keeping non-symlink directory ${DMS_PLUGIN_LINK}; remove manually if desired."
else
    echo "  No Dux plugin symlink found."
fi

echo "[5/5] Reloading systemd user daemon..."
if command -v systemctl >/dev/null 2>&1; then
    systemctl --user daemon-reload >/dev/null 2>&1 || true
fi

if [[ "${PURGE_CONFIG}" == "true" ]]; then
    if [[ -d "${DECK_CONFIG_DIR}" ]]; then
        rm -rf "${DECK_CONFIG_DIR}"
        echo "Removed configuration and trusted devices: ${DECK_CONFIG_DIR}"
    fi
else
    echo "Preserved configuration and paired devices at: ${DECK_CONFIG_DIR}"
    echo "  (Re-run with --purge-config to remove them.)"
fi

echo ""
echo "Uninstallation completed."
echo "========================================="
