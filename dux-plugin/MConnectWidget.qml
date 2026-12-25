import QtQuick
import QtQuick.Layouts
import QtQuick.Controls
import Quickshell
import Quickshell.Io
import qs.Common
import qs.Services
import qs.Widgets
import qs.DCommon.Widgets
import qs.Modules.Plugins
import "./components"
import "./services"

PluginComponent {
    id: root

    layerNamespacePlugin: "mconnect"

    // Configuration from settings
    readonly property bool showDeviceNameInBar: (pluginData && pluginData.showDeviceNameInBar !== undefined) ? pluginData.showDeviceNameInBar : true
    readonly property bool hideWhenOffline: (pluginData && pluginData.hideWhenOffline !== undefined) ? pluginData.hideWhenOffline : false

    function updateVisibility() {
        if (typeof root.setVisibilityOverride === "function") {
            if (hideWhenOffline && !MConnectService.connected) {
                root.setVisibilityOverride(false);
            } else if (typeof root.clearVisibilityOverride === "function") {
                root.clearVisibilityOverride();
            }
        }
    }

    Connections {
        target: MConnectService
        function onConnectedChanged() {
            root.updateVisibility();
        }
    }

    Component.onCompleted: root.updateVisibility()

    // ─────────────────────────────────────────────────────────────
    // Control Center Widget Integration
    // ─────────────────────────────────────────────────────────────
    ccWidgetIcon: {
        if (!MConnectService.daemonRunning) return "phonelink_off";
        if (MConnectService.connected) return "smartphone";
        return "phonelink";
    }
    ccWidgetPrimaryText: "MConnect"
    ccWidgetSecondaryText: {
        if (!MConnectService.daemonRunning) return "Offline";
        if (MConnectService.hasPendingPairing) return "Pairing request";
        if (MConnectService.connected) return MConnectService.clientName || "Connected";
        if (MConnectService.isPairing) return "Pairing...";
        return "Ready";
    }
    ccWidgetIsActive: MConnectService.connected
    ccWidgetIsToggle: false
    ccDetailHeight: 520

    ccDetailContent: Component {
        ScrollView {
            anchors.fill: parent
            clip: false
            ScrollBar.horizontal.policy: ScrollBar.AlwaysOff
            ScrollBar.vertical.policy: ScrollBar.AlwaysOff

            Column {
                width: parent.width
                spacing: Theme.spacingM

                // Dismissible banner for failed CLI actions (auto-clears after 10s)
                ErrorBanner {
                    width: parent.width
                }

                // Interactive Accept/Reject prompt when a phone requests pairing
                PendingPairingCard {
                    visible: MConnectService.hasPendingPairing
                    width: parent.width
                }

                // Pairing Modal overlay when pairing is triggered
                PairingModal {
                    visible: MConnectService.isPairing
                    width: parent.width
                }

                // Standard Status Views (when not in pairing flow)
                Column {
                    visible: !MConnectService.isPairing
                    width: parent.width
                    spacing: Theme.spacingM

                    DeviceHeader {
                        width: parent.width
                    }

                    HardwareStatusCard {
                        width: parent.width
                    }

                    PairedDevicesSheet {
                        width: parent.width
                    }
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Horizontal Bar Pill (Top Bar / Panel)
    // ─────────────────────────────────────────────────────────────
    horizontalBarPill: Component {
        RowLayout {
            spacing: Theme.spacingXS

            // Phone Icon
            DIcon {
                name: "phonelink"
                size: Theme.barIconSize(root.barThickness, -2)
                color: {
                    if (MConnectService.connected) return Theme.success;
                    if (MConnectService.isPairing) return Theme.warning;
                    return Theme.widgetIconColor;
                }
                Layout.alignment: Qt.AlignVCenter
            }

            // Connection Indicator Dot
            Rectangle {
                width: 6
                height: 6
                radius: 3
                color: {
                    if (MConnectService.connected) return Theme.success;
                    if (MConnectService.isPairing) return Theme.warning;
                    return Theme.withAlpha(Theme.widgetIconColor, 0.4);
                }
                Layout.alignment: Qt.AlignVCenter
            }

            // CLI Error Indicator Dot (visible while a recent action error is active)
            Rectangle {
                visible: MConnectService.hasError
                width: 6
                height: 6
                radius: 3
                color: Theme.error
                Layout.alignment: Qt.AlignVCenter
            }

            // Device Name / Label
            StyledText {
                visible: root.showDeviceNameInBar
                text: {
                    if (MConnectService.connected) return MConnectService.clientName;
                    if (MConnectService.isPairing) return "Pairing...";
                    return "MConnect";
                }
                font.pixelSize: (typeof Theme.barTextSize === "function") ? Theme.barTextSize(root.barThickness, 1.0) : Theme.fontSizeSmall
                color: Theme.widgetTextColor
                Layout.alignment: Qt.AlignVCenter
            }

            // Screen Share Badge (when scrcpy screen sharing is active)
            DIcon {
                visible: MConnectService.screenShareActive
                name: "screen_share"
                size: Theme.barIconSize(root.barThickness, -4)
                color: Theme.success
                Layout.alignment: Qt.AlignVCenter
            }

            // Wireless ADB Badge (when wireless debugging is connected)
            DIcon {
                visible: MConnectService.adbConnected
                name: "developer_mode"
                size: Theme.barIconSize(root.barThickness, -4)
                color: Theme.success
                Layout.alignment: Qt.AlignVCenter
            }

            // Camera Toggle Button on Bar
            Rectangle {
                visible: MConnectService.connected || MConnectService.cameraActive
                radius: 4
                color: MConnectService.cameraActive
                    ? Theme.withAlpha(Theme.success, 0.2)
                    : "transparent"
                implicitWidth: Theme.barIconSize(root.barThickness, 2)
                implicitHeight: Theme.barIconSize(root.barThickness, 2)
                Layout.alignment: Qt.AlignVCenter

                DIcon {
                    anchors.centerIn: parent
                    name: MConnectService.cameraActive ? "videocam" : "videocam_off"
                    size: Theme.barIconSize(root.barThickness, -4)
                    color: MConnectService.cameraActive ? Theme.success : Theme.withAlpha(Theme.widgetIconColor, 0.65)
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: mouse => {
                        mouse.accepted = true;
                        MConnectService.toggleCamera();
                    }
                }
            }

            // Mic Toggle Button on Bar
            Rectangle {
                visible: MConnectService.connected || MConnectService.micActive
                radius: 4
                color: MConnectService.micActive
                    ? Theme.withAlpha(Theme.success, 0.2)
                    : "transparent"
                implicitWidth: Theme.barIconSize(root.barThickness, 2)
                implicitHeight: Theme.barIconSize(root.barThickness, 2)
                Layout.alignment: Qt.AlignVCenter

                DIcon {
                    anchors.centerIn: parent
                    name: MConnectService.micActive ? "mic" : "mic_off"
                    size: Theme.barIconSize(root.barThickness, -4)
                    color: MConnectService.micActive ? Theme.success : Theme.withAlpha(Theme.widgetIconColor, 0.65)
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: mouse => {
                        mouse.accepted = true;
                        MConnectService.toggleMic();
                    }
                }
            }

            // Recording Toggle Button on Bar
            Rectangle {
                visible: MConnectService.connected || MConnectService.recordingActive
                radius: 4
                color: MConnectService.recordingActive
                    ? Theme.withAlpha(Theme.error, 0.22)
                    : "transparent"
                implicitWidth: Theme.barIconSize(root.barThickness, 2)
                implicitHeight: Theme.barIconSize(root.barThickness, 2)
                Layout.alignment: Qt.AlignVCenter

                DIcon {
                    anchors.centerIn: parent
                    name: "fiber_manual_record"
                    size: Theme.barIconSize(root.barThickness, -4)
                    color: MConnectService.recordingActive ? Theme.error : Theme.withAlpha(Theme.widgetIconColor, 0.65)
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: mouse => {
                        mouse.accepted = true;
                        MConnectService.toggleRecord();
                    }
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Vertical Bar Pill (Dock / Sidebars)
    // ─────────────────────────────────────────────────────────────
    verticalBarPill: Component {
        ColumnLayout {
            spacing: Theme.spacingXS

            DIcon {
                name: "phonelink"
                size: Theme.barIconSize(root.barThickness, -2)
                color: {
                    if (MConnectService.connected) return Theme.success;
                    if (MConnectService.isPairing) return Theme.warning;
                    return Theme.widgetIconColor;
                }
                Layout.alignment: Qt.AlignHCenter
            }

            Rectangle {
                width: 6
                height: 6
                radius: 3
                color: {
                    if (MConnectService.recordingActive) return Theme.error;
                    if (MConnectService.connected) return Theme.success;
                    if (MConnectService.isPairing) return Theme.warning;
                    return Theme.withAlpha(Theme.widgetIconColor, 0.4);
                }
                Layout.alignment: Qt.AlignHCenter
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Popout Drawer
    // ─────────────────────────────────────────────────────────────
    popoutWidth: 360
    popoutHeight: MConnectService.isPairing ? 460 : 540

    popoutContent: Component {
        PopoutComponent {
            id: popout
            headerText: "MConnect Control Deck"
            showCloseButton: true

            Column {
                width: parent.width
                spacing: Theme.spacingM

                // Dismissible banner for failed CLI actions (auto-clears after 10s)
                ErrorBanner {
                    width: parent.width
                }

                // Interactive Accept/Reject prompt when a phone requests pairing
                PendingPairingCard {
                    visible: MConnectService.hasPendingPairing
                    width: parent.width
                }

                // Pairing Modal overlay when pairing is triggered
                PairingModal {
                    visible: MConnectService.isPairing
                    width: parent.width
                }

                // Standard Status Views (when not in pairing flow)
                Column {
                    visible: !MConnectService.isPairing
                    width: parent.width
                    spacing: Theme.spacingM

                    DeviceHeader {
                        width: parent.width
                    }

                    HardwareStatusCard {
                        width: parent.width
                    }

                    PairedDevicesSheet {
                        width: parent.width
                    }
                }
            }
        }
    }
}
