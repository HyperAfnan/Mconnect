pragma Singleton

import QtQuick
import Quickshell
import Quickshell.Io

Singleton {
    id: root

    readonly property string runtimeDir: Quickshell.env("XDG_RUNTIME_DIR") || ""
    readonly property string stateFilePath: runtimeDir.length > 0 ? (runtimeDir + "/mconnect-state.json") : ""

    property var stateData: ({})
    property string lastStateRaw: ""

    FileView {
        id: stateWatcher
        path: root.stateFilePath
        blockAllReads: true
        watchChanges: root.runtimeDir.length > 0
        printErrors: false
        onFileChanged: root.reloadState()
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
    readonly property var audioBridge: (stateData && stateData.audio_bridge) ? stateData.audio_bridge : null
    readonly property string audioBridgeDirection: (audioBridge && audioBridge.active_direction) ? audioBridge.active_direction : "off"
    readonly property bool audioBridgeActive: audioBridgeDirection !== "off"
    readonly property bool audioBridgeAutoEnabled: (audioBridge && audioBridge.auto_enabled !== undefined) ? audioBridge.auto_enabled : true
    readonly property string audioBridgeStatus: (audioBridge && audioBridge.status) ? audioBridge.status : "idle"
    readonly property string audioBridgePcHeadset: (audioBridge && audioBridge.pc_headset_name) ? audioBridge.pc_headset_name : ""
    readonly property string audioBridgePhoneHeadset: (audioBridge && audioBridge.phone_headset_name) ? audioBridge.phone_headset_name : ""
    readonly property bool audioBridgeProjectionReady: (audioBridge && audioBridge.projection_ready) ? true : false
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
    property int pairingTimeoutSecs: 60
    property double pairingClockMs: Date.now()
    readonly property int pairingRemainingSecs: {
        if (!isPairing || pairingExpiresAt <= 0) return 0;
        return Math.max(0, pairingExpiresAt - Math.floor(pairingClockMs / 1000));
    }
    property bool qrImageReady: false
    property bool pairingRequestSeen: false
    property int pairingBaselinePairedCount: 0

    Timer {
        id: pairingCountdownTimer
        interval: 1000
        repeat: true
        running: root.isPairing
        onTriggered: {
            root.pairingClockMs = Date.now();
            if (root.pairingExpiresAt > 0 && root.pairingRemainingSecs <= 0) {
                root.cancelPairing();
            }
        }
    }

    Timer {
        id: pairingSuccessTimer
        interval: 1500
        repeat: false
        onTriggered: {
            if (root.isPairing) {
                root.cancelPairing();
                root.refreshDevices();
            }
        }
    }

    onIsPairingChanged: {
        if (root.isPairing) {
            root.pairingClockMs = Date.now();
        } else {
            pairingSuccessTimer.stop();
        }
    }

    onConnectedChanged: {
        if (root.connected && root.isPairing) {
            pairingSuccessTimer.restart();
        }
    }

    onHasPendingPairingChanged: {
        if (!root.isPairing) {
            root.pairingRequestSeen = false;
        } else if (root.hasPendingPairing) {
            root.pairingRequestSeen = true;
        } else if (root.pairingRequestSeen) {
            root.pairingRequestSeen = false;
            pairingSuccessTimer.restart();
        }
    }

    onPairedDevicesCountChanged: {
        if (root.isPairing && root.pairedDevicesCount > root.pairingBaselinePairedCount) {
            pairingSuccessTimer.restart();
        }
    }

    readonly property string qrImagePath: runtimeDir.length > 0 ? (runtimeDir + "/mconnect-qr.png") : ""
    property var pendingRevokeQueue: []

    // Reactive CLI error state (auto-dismisses after 10s)
    property string lastError: ""
    property string lastErrorAction: ""
    property int lastErrorCode: 0
    readonly property bool hasError: lastError.length > 0

    Timer {
        id: errorDismissTimer
        interval: 10000
        repeat: false
        running: false
        onTriggered: root.clearError()
    }

    function formatErrorMessage(actionLabel, rawStderr, exitCode) {
        const label = actionLabel || "Command";
        const lines = (rawStderr || "").split(/\r?\n/);
        let firstLine = "";
        for (let i = 0; i < lines.length; i++) {
            const trimmed = lines[i].trim();
            if (trimmed.length > 0) {
                firstLine = trimmed;
                break;
            }
        }
        let message = firstLine.length > 0 ? firstLine : (label + " failed (exit " + exitCode + ")");
        if (message.length > 240) {
            message = message.slice(0, 239) + "…";
        }
        return message;
    }

    function reportError(actionLabel, rawStderr, exitCode) {
        const label = actionLabel || "Command";
        const message = root.formatErrorMessage(label, rawStderr, exitCode);
        root.lastErrorAction = label;
        root.lastErrorCode = exitCode;
        root.lastError = message;
        errorDismissTimer.restart();
        console.warn("[MConnect]", label, "failed (exit " + exitCode + "):", message);
    }

    function clearError() {
        errorDismissTimer.stop();
        root.lastError = "";
        root.lastErrorAction = "";
        root.lastErrorCode = 0;
    }

    function clearErrorIfAction(actionLabel) {
        if (root.hasError && root.lastErrorAction === actionLabel) {
            root.clearError();
        }
    }

    // CLI Processes (all capture stderr and exit code)
    CliProcess {
        id: listDevicesProc
        actionLabel: "Load paired devices"
        onSucceeded: output => {
            root.isLoadingDevices = false;
            try {
                const text = output.trim();
                if (text.length > 0) {
                    root.pairedDevices = JSON.parse(text);
                }
                root.clearErrorIfAction(actionLabel);
            } catch (e) {
                root.reportError(actionLabel, "Invalid JSON response: " + e, -1);
            }
        }
        onFailed: (label, err, code) => {
            root.isLoadingDevices = false;
            root.reportError(label, err, code);
        }
    }

    CliProcess {
        id: pairProc
        actionLabel: "Start pairing"
        onSucceeded: output => {
            try {
                const text = output.trim();
                if (text.length > 0) {
                    const parsed = JSON.parse(text);
                    root.pairingSession = parsed;
                    root.pairingQrPayload = parsed.qr_payload || "";
                    root.pairingToken = parsed.pairing_token || "";
                    root.pairingExpiresAt = parsed.expires_at || (Math.floor(Date.now() / 1000) + root.pairingTimeoutSecs);
                    root.pairingClockMs = Date.now();
                    root.isPairing = true;
                    root.qrImageReady = true;
                }
                root.clearErrorIfAction(actionLabel);
            } catch (e) {
                root.isPairing = false;
                root.qrImageReady = false;
                root.reportError(actionLabel, "Invalid JSON response: " + e, -1);
            }
        }
        onFailed: (label, err, code) => {
            root.isPairing = false;
            root.qrImageReady = false;
            root.reportError(label, err, code);
        }
    }

    CliProcess {
        id: cancelPairingProc
        actionLabel: "Cancel pairing"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
        }
    }

    CliProcess {
        id: revokeProc
        actionLabel: "Revoke device"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            if (!root.processNextRevoke()) {
                root.refreshDevices();
            }
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            if (!root.processNextRevoke()) {
                root.refreshDevices();
            }
        }
    }

    CliProcess {
        id: approvePairingProc
        actionLabel: "Approve pairing"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
            Qt.callLater(root.refreshDevices);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: denyPairingProc
        actionLabel: "Deny pairing"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: restartProc
        actionLabel: "Restart daemon"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
            Qt.callLater(root.refreshDevices);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: adbConnectProc
        actionLabel: "Wireless ADB connect"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: adbDisconnectProc
        actionLabel: "Wireless ADB disconnect"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: adbPairProc
        actionLabel: "Wireless ADB pair"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: screenStartProc
        actionLabel: "Start screen share"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: screenStopProc
        actionLabel: "Stop screen share"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: micToggleProc
        actionLabel: "Toggle phone mic"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: recordToggleProc
        actionLabel: "Toggle recording"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: cameraToggleProc
        actionLabel: "Toggle virtual camera"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    CliProcess {
        id: audioBridgeProc
        actionLabel: "Audio bridge"
        onSucceeded: {
            root.clearErrorIfAction(actionLabel);
            Qt.callLater(root.reloadState);
        }
        onFailed: (label, err, code) => {
            root.reportError(label, err, code);
            Qt.callLater(root.reloadState);
        }
    }

    function reloadState() {
        if (root.runtimeDir.length === 0) return;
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
        if (listDevicesProc.run(["mconnect", "devices", "--json"])) {
            root.isLoadingDevices = true;
        }
    }

    function startPairing(timeoutSeconds) {
        if (root.runtimeDir.length === 0) {
            root.reportError("Start pairing", "XDG_RUNTIME_DIR is not set; cannot store QR pairing image.", -1);
            return;
        }
        const timeout = timeoutSeconds || 60;
        root.pairingTimeoutSecs = timeout;
        root.pairingRequestSeen = false;
        root.pairingBaselinePairedCount = root.pairedDevicesCount;
        root.qrImageReady = false;
        pairProc.run(["mconnect", "pair", "--timeout", timeout.toString(), "--qr-file", root.qrImagePath, "--json"]);
    }

    function cancelPairing() {
        root.isPairing = false;
        root.pairingRequestSeen = false;
        root.pairingSession = null;
        root.pairingQrPayload = "";
        root.pairingToken = "";
        root.pairingExpiresAt = 0;
        root.qrImageReady = false;
        cancelPairingProc.run(["mconnect", "pair", "--cancel"]);
    }

    function processNextRevoke() {
        if (revokeProc.running || root.pendingRevokeQueue.length === 0) return false;
        const queue = root.pendingRevokeQueue.slice();
        const nextId = queue.shift();
        root.pendingRevokeQueue = queue;
        return revokeProc.run(["mconnect", "devices", "--revoke", nextId, "--json"]);
    }

    function revokeDevice(deviceId) {
        const id = (deviceId || "").trim();
        if (id.length === 0) return;
        if (root.pendingRevokeQueue.indexOf(id) === -1) {
            const queue = root.pendingRevokeQueue.slice();
            queue.push(id);
            root.pendingRevokeQueue = queue;
        }
        root.processNextRevoke();
    }

    function approvePairing(requestId) {
        const id = requestId || (root.pendingPairing ? root.pendingPairing.request_id : "");
        if (id) {
            approvePairingProc.run(["mconnect", "pair", "--approve", id]);
        } else {
            approvePairingProc.run(["mconnect", "pair", "--approve"]);
        }
    }

    function denyPairing(requestId) {
        const id = requestId || (root.pendingPairing ? root.pendingPairing.request_id : "");
        if (id) {
            denyPairingProc.run(["mconnect", "pair", "--deny", id]);
        } else {
            denyPairingProc.run(["mconnect", "pair", "--deny"]);
        }
    }

    function restartDaemon() {
        restartProc.run(["systemctl", "--user", "restart", "mconnect.service"]);
    }

    function connectWirelessAdb() {
        if (!adbConnectProc.running && !adbDisconnectProc.running) {
            adbConnectProc.run(["mconnect", "adb", "connect"]);
        }
    }

    function disconnectWirelessAdb() {
        if (!adbConnectProc.running && !adbDisconnectProc.running) {
            adbDisconnectProc.run(["mconnect", "adb", "disconnect"]);
        }
    }

    function pairWirelessAdb(code) {
        const sanitized = (code || "").trim();
        if (!/^\d{6}$/.test(sanitized)) return;
        adbPairProc.run(["mconnect", "adb", "pair", "--stdin"], sanitized + "\n");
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
            screenStartProc.run(args);
        }
    }

    function stopScreenShare() {
        if (!screenStartProc.running && !screenStopProc.running) {
            screenStopProc.run(["mconnect", "screen", "stop"]);
        }
    }

    function toggleMic() {
        micToggleProc.run(["mconnect", "toggle", "mic"]);
    }

    function toggleRecord() {
        recordToggleProc.run(["mconnect", "toggle", "record"]);
    }

    function toggleAudioBridge() {
        audioBridgeProc.run(["mconnect", "audio", "toggle"]);
    }

    function startAudioBridgePcToPhone() {
        audioBridgeProc.run(["mconnect", "audio", "pc-to-phone"]);
    }

    function startAudioBridgePhoneToPc() {
        audioBridgeProc.run(["mconnect", "audio", "phone-to-pc"]);
    }

    function stopAudioBridge() {
        audioBridgeProc.run(["mconnect", "audio", "stop"]);
    }

    function toggleAudioBridgeAuto() {
        audioBridgeProc.run(["mconnect", "audio", "auto"]);
    }

    function toggleCamera() {
        cameraToggleProc.run(["mconnect", "toggle", "camera"]);
    }

    Component.onCompleted: {
        if (root.runtimeDir.length === 0) {
            root.reportError("Runtime directory", "XDG_RUNTIME_DIR is not set; daemon state and QR pairing are unavailable.", -1);
        } else {
            reloadState();
        }
        refreshDevices();
    }
}
