pragma Singleton

import QtQuick
import Quickshell
import Quickshell.Io

Singleton {
    id: root

    readonly property string stateFilePath: {
        const runtime = Quickshell.env("XDG_RUNTIME_DIR") || "/run/user/1000";
        return runtime + "/mconnect-state.json";
    }

    property var stateData: ({})
    property string lastStateRaw: ""

    FileView {
        id: stateWatcher
        path: root.stateFilePath
        blockAllReads: true
        watchChanges: true
        printErrors: false
        onFileChanged: root.reloadState()
    }

    // Periodic tmpfs refresh fallback so atomic rename() replacing the inode can never freeze UI
    Timer {
        id: retryTimer
        interval: 1500
        repeat: true
        running: true
        onTriggered: root.reloadState()
    }

    readonly property bool daemonRunning: (stateData && stateData.running) ? true : false
    readonly property bool connected: (stateData && stateData.connected) ? true : false
    readonly property int connectedCount: (stateData && stateData.connected_count) ? stateData.connected_count : 0
    readonly property var client: (stateData && stateData.client) ? stateData.client : null
    readonly property string clientName: (client && client.device_name) ? client.device_name : (connected ? "Android Phone" : "")
    readonly property string clientIp: (client && client.ip) ? client.ip : ""
    readonly property string clientId: (client && client.device_id) ? client.device_id : ""

    readonly property bool cameraActive: (stateData && stateData.camera && stateData.camera.active) ? true : false
    readonly property string cameraDevice: (stateData && stateData.camera && stateData.camera.device) ? stateData.camera.device : "/dev/video10"
    readonly property string cameraResolution: (stateData && stateData.camera && stateData.camera.resolution) ? stateData.camera.resolution : "1920x1080"
    readonly property int cameraFps: (stateData && stateData.camera && stateData.camera.fps) ? stateData.camera.fps : 30

    readonly property bool micActive: (stateData && stateData.audio && stateData.audio.mic_active) ? true : false
    readonly property bool recordingActive: (stateData && stateData.audio && stateData.audio.recording_active) ? true : false
    readonly property bool headphoneActive: (stateData && stateData.audio && stateData.audio.headphone_active) ? true : false
    readonly property var wirelessAdb: (stateData && stateData.wireless_adb) ? stateData.wireless_adb : null
    readonly property bool adbEnabled: (wirelessAdb && wirelessAdb.enabled) ? true : false
    readonly property bool adbConnected: (wirelessAdb && wirelessAdb.connected) ? true : false
    readonly property string adbEndpoint: (wirelessAdb && wirelessAdb.endpoint) ? wirelessAdb.endpoint : ""
    readonly property string adbState: (wirelessAdb && wirelessAdb.state) ? wirelessAdb.state : "disconnected"
    readonly property string adbMessage: (wirelessAdb && wirelessAdb.message) ? wirelessAdb.message : ""
    readonly property var screenShare: (stateData && stateData.screen_share) ? stateData.screen_share : null
    readonly property bool screenShareActive: (screenShare && screenShare.active) ? true : false
    readonly property string screenShareState: (screenShare && screenShare.state) ? screenShare.state : "idle"
    readonly property string screenShareEndpoint: (screenShare && screenShare.endpoint) ? screenShare.endpoint : ""
    readonly property string screenShareMessage: (screenShare && screenShare.message) ? screenShare.message : ""
    property string screenPreset: "balanced"
    property bool screenAudio: true
    property bool screenTurnOff: false
    property bool screenNewDisplay: false
    readonly property string lastClipboardSnippet: (stateData && stateData.last_clipboard_snippet) ? stateData.last_clipboard_snippet : ""
    readonly property int pairedDevicesCount: (stateData && stateData.paired_devices_count) ? stateData.paired_devices_count : 0
    readonly property int port: (stateData && stateData.port) ? stateData.port : 8765
    readonly property string daemonId: (stateData && stateData.daemon_id) ? stateData.daemon_id : ""

    readonly property var pendingPairing: (stateData && stateData.pending_pairing) ? stateData.pending_pairing : null
    readonly property bool hasPendingPairing: pendingPairing !== null

    // Devices & Pairing state
    property var pairedDevices: []
    property bool isLoadingDevices: false

    property var pairingSession: null
    property bool isPairing: false
    property string pairingQrPayload: ""
    property string pairingToken: ""
    property int pairingExpiresAt: 0
    property bool qrImageReady: false

    readonly property string qrImagePath: {
        const runtime = Quickshell.env("XDG_RUNTIME_DIR") || "/tmp";
        return runtime + "/mconnect-qr.png";
    }

    // CLI Processes
    Process {
        id: listDevicesProc
        command: ["mconnect", "devices", "--json"]
        running: false
        stdout: SplitParser {
            property string accumulator: ""
            onRead: line => {
                accumulator += line + "\n";
            }
        }
        onExited: exitCode => {
            root.isLoadingDevices = false;
            if (exitCode === 0) {
                try {
                    const text = listDevicesProc.stdout.accumulator.trim();
                    if (text.length > 0) {
                        root.pairedDevices = JSON.parse(text);
                    }
                } catch (e) {
                    console.warn("[MConnect] Error parsing paired devices JSON:", e);
                }
            }
            listDevicesProc.stdout.accumulator = "";
        }
    }

    Process {
        id: pairProc
        command: ["mconnect", "pair", "--json"]
        running: false
        stdout: SplitParser {
            property string accumulator: ""
            onRead: line => {
                accumulator += line + "\n";
            }
        }
        onExited: exitCode => {
            if (exitCode === 0) {
                try {
                    const text = pairProc.stdout.accumulator.trim();
                    if (text.length > 0) {
                        const parsed = JSON.parse(text);
                        root.pairingSession = parsed;
                        root.pairingQrPayload = parsed.qr_payload || "";
                        root.pairingToken = parsed.pairing_token || "";
                        root.pairingExpiresAt = parsed.expires_at || 0;
                        root.isPairing = true;
                        root.qrImageReady = true;
                    }
                } catch (e) {
                    console.warn("[MConnect] Error parsing pair JSON:", e);
                }
            }
            pairProc.stdout.accumulator = "";
        }
    }

    Process {
        id: revokeProc
        running: false
        onExited: root.refreshDevices()
    }

    Process {
        id: approvePairingProc
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
            Qt.callLater(root.refreshDevices);
        }
    }

    Process {
        id: denyPairingProc
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    Process {
        id: restartProc
        command: ["systemctl", "--user", "restart", "mconnect.service"]
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
            Qt.callLater(root.refreshDevices);
        }
    }

    Process {
        id: adbConnectProc
        command: ["mconnect", "adb", "connect"]
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    Process {
        id: adbDisconnectProc
        command: ["mconnect", "adb", "disconnect"]
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    Process {
        id: adbPairProc
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    Process {
        id: screenStartProc
        command: ["mconnect", "screen", "start"]
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    Process {
        id: screenStopProc
        command: ["mconnect", "screen", "stop"]
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    Process {
        id: micToggleProc
        command: ["mconnect", "toggle", "mic"]
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    Process {
        id: recordToggleProc
        command: ["mconnect", "toggle", "record"]
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    Process {
        id: cameraToggleProc
        command: ["mconnect", "toggle", "camera"]
        running: false
        onExited: {
            Qt.callLater(root.reloadState);
        }
    }

    function reloadState() {
        try {
            stateWatcher.reload();
            const raw = stateWatcher.text();
            if (raw && raw.trim().length > 0 && raw !== root.lastStateRaw) {
                root.stateData = JSON.parse(raw);
                root.lastStateRaw = raw;
            }
        } catch (e) {
            // File might be mid-write or empty briefly
        }
    }

    function refreshDevices() {
        if (!listDevicesProc.running) {
            root.isLoadingDevices = true;
            listDevicesProc.stdout.accumulator = "";
            listDevicesProc.command = ["mconnect", "devices", "--json"];
            listDevicesProc.running = true;
        }
    }

    function startPairing(timeoutSeconds) {
        const timeout = timeoutSeconds || 60;
        root.qrImageReady = false;
        pairProc.stdout.accumulator = "";
        pairProc.command = ["mconnect", "pair", "--timeout", timeout.toString(), "--qr-file", root.qrImagePath, "--json"];
        pairProc.running = true;
    }

    function cancelPairing() {
        root.isPairing = false;
        root.pairingSession = null;
        root.pairingQrPayload = "";
    }

    function revokeDevice(deviceId) {
        revokeProc.command = ["mconnect", "devices", "--revoke", deviceId, "--json"];
        revokeProc.running = true;
    }

    function approvePairing(requestId) {
        const id = requestId || (root.pendingPairing ? root.pendingPairing.request_id : "");
        if (id) {
            approvePairingProc.command = ["mconnect", "pair", "--approve", id];
        } else {
            approvePairingProc.command = ["mconnect", "pair", "--approve"];
        }
        approvePairingProc.running = true;
    }

    function denyPairing(requestId) {
        const id = requestId || (root.pendingPairing ? root.pendingPairing.request_id : "");
        if (id) {
            denyPairingProc.command = ["mconnect", "pair", "--deny", id];
        } else {
            denyPairingProc.command = ["mconnect", "pair", "--deny"];
        }
        denyPairingProc.running = true;
    }

    function restartDaemon() {
        restartProc.running = true;
    }

    function connectWirelessAdb() {
        if (!adbConnectProc.running && !adbDisconnectProc.running) {
            adbConnectProc.command = ["mconnect", "adb", "connect"];
            adbConnectProc.running = true;
        }
    }

    function disconnectWirelessAdb() {
        if (!adbConnectProc.running && !adbDisconnectProc.running) {
            adbDisconnectProc.command = ["mconnect", "adb", "disconnect"];
            adbDisconnectProc.running = true;
        }
    }

    function pairWirelessAdb(code) {
        const sanitized = (code || "").trim();
        if (!/^\d{6}$/.test(sanitized)) return;
        if (!adbPairProc.running) {
            adbPairProc.command = ["mconnect", "adb", "pair", sanitized];
            adbPairProc.running = true;
        }
    }

    function startScreenShare() {
        if (!screenStartProc.running && !screenStopProc.running) {
            let args = ["mconnect", "screen", "start"];
            if (root.screenPreset === "smooth") {
                args.push("--max-size", "720", "--max-fps", "60", "--bitrate", "6");
            } else if (root.screenPreset === "native") {
                args.push("--max-size", "0", "--max-fps", "60", "--bitrate", "14");
            } else {
                args.push("--max-size", "1280", "--max-fps", "60", "--bitrate", "8");
            }
            if (!root.screenAudio) args.push("--no-audio");
            if (root.screenTurnOff) args.push("--turn-screen-off");
            if (root.screenNewDisplay) args.push("--new-display");
            screenStartProc.command = args;
            screenStartProc.running = true;
        }
    }

    function stopScreenShare() {
        if (!screenStartProc.running && !screenStopProc.running) {
            screenStopProc.command = ["mconnect", "screen", "stop"];
            screenStopProc.running = true;
        }
    }

    function toggleMic() {
        if (!micToggleProc.running) {
            micToggleProc.command = ["mconnect", "toggle", "mic"];
            micToggleProc.running = true;
        }
    }

    function toggleRecord() {
        if (!recordToggleProc.running) {
            recordToggleProc.command = ["mconnect", "toggle", "record"];
            recordToggleProc.running = true;
        }
    }

    function toggleCamera() {
        if (!cameraToggleProc.running) {
            cameraToggleProc.command = ["mconnect", "toggle", "camera"];
            cameraToggleProc.running = true;
        }
    }

    Component.onCompleted: {
        reloadState();
        refreshDevices();
    }
}
