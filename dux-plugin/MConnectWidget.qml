import QtQuick
import QtQuick.Layouts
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
    readonly property real statusDotSize: Theme.spacingXS + Theme.spacingXS / 2

    // Configuration from settings
    readonly property bool showDeviceNameInBar: (pluginData && pluginData.showDeviceNameInBar !== undefined) ? pluginData.showDeviceNameInBar : true
    readonly property bool hideWhenOffline: (pluginData && pluginData.hideWhenOffline !== undefined) ? pluginData.hideWhenOffline : false

    onHideWhenOfflineChanged: root.updateVisibility()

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
    ccDetailHeight: Theme.listItemHeight * 9 + Theme.spacingL

    ccDetailContent: Component {
        DFlickable {
            id: detailFlickable
            anchors.fill: parent
            clip: true
            contentWidth: width
            contentHeight: detailColumn.implicitHeight

            Column {
                id: detailColumn
                width: detailFlickable.width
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

    component BarToggleButton: Rectangle {
        id: btn
        property string iconName: ""
        property bool active: false
        property bool danger: false
        property string tooltipText: ""
        signal clicked()

        activeFocusOnTab: true
        border.width: btn.activeFocus ? Theme.outlineWidthFocused : 0
        border.color: Theme.primary
        Accessible.role: Accessible.Button
        Accessible.name: btn.tooltipText
        Accessible.description: btn.active ? "Active" : "Inactive"
        Accessible.onPressAction: btn.clicked()
        Keys.onPressed: event => {
            if (event.isAutoRepeat)
                return;
            if (event.key === Qt.Key_Return || event.key === Qt.Key_Enter || event.key === Qt.Key_Space) {
                event.accepted = true;
                btn.clicked();
            }
        }

        radius: Theme.cornerRadius
        color: {
            if (btn.active) {
                return Theme.withAlpha(btn.danger ? Theme.error : Theme.widgetActiveIconColor, btnMouse.containsMouse ? 0.30 : 0.20);
            }
            return btnMouse.containsMouse ? Theme.withAlpha(Theme.widgetIconColor, 0.14) : "transparent";
        }
        implicitWidth: Math.max(Theme.iconSize, Theme.barIconSize(root.barThickness, 6, root.barConfig ? root.barConfig.maximizeWidgetIcons : undefined, root.barConfig ? root.barConfig.iconScale : undefined))
        implicitHeight: Math.max(Theme.iconSize, Theme.barIconSize(root.barThickness, 6, root.barConfig ? root.barConfig.maximizeWidgetIcons : undefined, root.barConfig ? root.barConfig.iconScale : undefined))

        DIcon {
            anchors.centerIn: parent
            name: btn.iconName
            size: root.iconSize
            color: {
                if (btn.active) return btn.danger ? Theme.error : Theme.widgetActiveIconColor;
                return btnMouse.containsMouse ? Theme.widgetIconColor : Theme.withAlpha(Theme.widgetIconColor, 0.65);
            }
        }

        MouseArea {
            id: btnMouse
            anchors.fill: parent
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            onClicked: mouse => {
                mouse.accepted = true;
                btn.clicked();
            }
        }

        DTooltipHost {
            target: btn
            hoverArea: btnMouse
            text: btn.tooltipText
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
                size: Theme.barIconSize(root.barThickness, -2, root.barConfig ? root.barConfig.maximizeWidgetIcons : undefined, root.barConfig ? root.barConfig.iconScale : undefined)
                color: {
                    if (MConnectService.connected) return Theme.widgetActiveIconColor;
                    if (MConnectService.isPairing) return Theme.warning;
                    return Theme.widgetIconColor;
                }
                Layout.alignment: Qt.AlignVCenter
            }

            // Connection Indicator Dot
            Rectangle {
                width: root.statusDotSize
                height: root.statusDotSize
                radius: width / 2
                color: {
                    if (MConnectService.connected) return Theme.widgetActiveIconColor;
                    if (MConnectService.isPairing) return Theme.warning;
                    return Theme.withAlpha(Theme.widgetIconColor, 0.4);
                }
                Layout.alignment: Qt.AlignVCenter
            }

            // CLI Error Indicator Dot (visible while a recent action error is active)
            Rectangle {
                visible: MConnectService.hasError
                width: root.statusDotSize
                height: root.statusDotSize
                radius: width / 2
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
                font.pixelSize: (typeof Theme.barTextSize === "function") ? Theme.barTextSize(root.barThickness, root.barConfig ? root.barConfig.fontScale : undefined, root.barConfig ? root.barConfig.maximizeWidgetText : undefined) : Theme.fontSizeSmall
                color: MConnectService.connected ? Theme.widgetActiveTextColor : Theme.widgetTextColor
                Layout.alignment: Qt.AlignVCenter
            }

            // Screen Share Toggle Button on Bar
            BarToggleButton {
                visible: MConnectService.connected || MConnectService.screenShareActive
                active: MConnectService.screenShareActive
                iconName: MConnectService.screenShareActive ? "stop_screen_share" : "screen_share"
                tooltipText: MConnectService.screenShareActive ? "Stop Screen Share" : "Start Screen Share"
                Layout.alignment: Qt.AlignVCenter
                onClicked: {
                    if (MConnectService.screenShareActive) MConnectService.stopScreenShare();
                    else MConnectService.startScreenShare();
                }
            }

            // Wireless ADB Toggle Button on Bar
            BarToggleButton {
                visible: MConnectService.connected || MConnectService.adbConnected
                active: MConnectService.adbConnected
                iconName: "developer_mode"
                tooltipText: MConnectService.adbConnected ? "Disconnect Wireless ADB" : "Connect Wireless ADB"
                Layout.alignment: Qt.AlignVCenter
                onClicked: {
                    if (MConnectService.adbConnected) MConnectService.disconnectWirelessAdb();
                    else MConnectService.connectWirelessAdb();
                }
            }

            // Camera Toggle Button on Bar
            BarToggleButton {
                visible: MConnectService.connected || MConnectService.cameraActive
                active: MConnectService.cameraActive
                iconName: MConnectService.cameraActive ? "videocam" : "videocam_off"
                tooltipText: MConnectService.cameraActive ? "Stop Virtual Camera" : "Start Virtual Camera"
                Layout.alignment: Qt.AlignVCenter
                onClicked: MConnectService.toggleCamera()
            }

            // Mic Toggle Button on Bar
            BarToggleButton {
                visible: MConnectService.connected || MConnectService.micActive
                active: MConnectService.micActive
                iconName: MConnectService.micActive ? "mic" : "mic_off"
                tooltipText: MConnectService.micActive ? "Stop Phone Mic" : "Start Phone Mic"
                Layout.alignment: Qt.AlignVCenter
                onClicked: MConnectService.toggleMic()
            }

            // Wireless Audio Bridge Toggle Button on Bar
            BarToggleButton {
                visible: MConnectService.connected || MConnectService.audioBridgeActive
                active: MConnectService.audioBridgeActive
                iconName: MConnectService.audioBridgeActive ? "headset" : "headphones"
                tooltipText: {
                    if (MConnectService.audioBridgeDirection === "pc_to_phone") return "Stop Audio Bridge (PC → Phone)";
                    if (MConnectService.audioBridgeDirection === "phone_to_pc") return "Stop Audio Bridge (Phone → PC)";
                    return "Start Wireless Audio Bridge";
                }
                Layout.alignment: Qt.AlignVCenter
                onClicked: MConnectService.toggleAudioBridge()
            }

            // Recording Toggle Button on Bar
            BarToggleButton {
                visible: MConnectService.connected || MConnectService.recordingActive
                active: MConnectService.recordingActive
                danger: true
                iconName: "fiber_manual_record"
                tooltipText: MConnectService.recordingActive
                    ? "Stop desktop audio recording sent to the phone"
                    : "Record desktop audio and send it to the phone"
                Layout.alignment: Qt.AlignVCenter
                onClicked: MConnectService.toggleRecord()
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
                size: Theme.barIconSize(root.barThickness, -2, root.barConfig ? root.barConfig.maximizeWidgetIcons : undefined, root.barConfig ? root.barConfig.iconScale : undefined)
                color: {
                    if (MConnectService.connected) return Theme.widgetActiveIconColor;
                    if (MConnectService.isPairing) return Theme.warning;
                    return Theme.widgetIconColor;
                }
                Layout.alignment: Qt.AlignHCenter
            }

            Rectangle {
                width: root.statusDotSize
                height: root.statusDotSize
                radius: width / 2
                color: {
                    if (MConnectService.recordingActive) return Theme.error;
                    if (MConnectService.connected) return Theme.widgetActiveIconColor;
                    if (MConnectService.isPairing) return Theme.warning;
                    return Theme.withAlpha(Theme.widgetIconColor, 0.4);
                }
                Layout.alignment: Qt.AlignHCenter
            }

            Rectangle {
                visible: MConnectService.hasError
                width: root.statusDotSize
                height: root.statusDotSize
                radius: width / 2
                color: Theme.error
                Layout.alignment: Qt.AlignHCenter
            }

            BarToggleButton {
                visible: MConnectService.connected || MConnectService.screenShareActive
                active: MConnectService.screenShareActive
                iconName: MConnectService.screenShareActive ? "stop_screen_share" : "screen_share"
                tooltipText: MConnectService.screenShareActive ? "Stop Screen Share" : "Start Screen Share"
                Layout.alignment: Qt.AlignHCenter
                onClicked: {
                    if (MConnectService.screenShareActive) MConnectService.stopScreenShare();
                    else MConnectService.startScreenShare();
                }
            }

            BarToggleButton {
                visible: MConnectService.connected || MConnectService.adbConnected
                active: MConnectService.adbConnected
                iconName: "developer_mode"
                tooltipText: MConnectService.adbConnected ? "Disconnect Wireless ADB" : "Connect Wireless ADB"
                Layout.alignment: Qt.AlignHCenter
                onClicked: {
                    if (MConnectService.adbConnected) MConnectService.disconnectWirelessAdb();
                    else MConnectService.connectWirelessAdb();
                }
            }

            BarToggleButton {
                visible: MConnectService.connected || MConnectService.cameraActive
                active: MConnectService.cameraActive
                iconName: MConnectService.cameraActive ? "videocam" : "videocam_off"
                tooltipText: MConnectService.cameraActive ? "Stop Virtual Camera" : "Start Virtual Camera"
                Layout.alignment: Qt.AlignHCenter
                onClicked: MConnectService.toggleCamera()
            }

            BarToggleButton {
                visible: MConnectService.connected || MConnectService.micActive
                active: MConnectService.micActive
                iconName: MConnectService.micActive ? "mic" : "mic_off"
                tooltipText: MConnectService.micActive ? "Stop Phone Mic" : "Start Phone Mic"
                Layout.alignment: Qt.AlignHCenter
                onClicked: MConnectService.toggleMic()
            }

            BarToggleButton {
                visible: MConnectService.connected || MConnectService.recordingActive
                active: MConnectService.recordingActive
                danger: true
                iconName: "fiber_manual_record"
                tooltipText: MConnectService.recordingActive
                    ? "Stop desktop audio recording sent to the phone"
                    : "Record desktop audio and send it to the phone"
                Layout.alignment: Qt.AlignHCenter
                onClicked: MConnectService.toggleRecord()
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Popout Drawer
    // ─────────────────────────────────────────────────────────────
    popoutWidth: Theme.listItemHeight * 7 + Theme.spacingXL
    popoutHeight: MConnectService.isPairing ? (Theme.listItemHeight * 8 + Theme.spacingM) : (Theme.listItemHeight * 9 + Theme.spacingXL + Theme.spacingM)

    popoutContent: Component {
        PopoutComponent {
            id: popout
            headerText: "MConnect Control Deck"

            DFlickable {
                id: popoutFlickable
                width: parent.width
                implicitHeight: Math.max(0, root.popoutHeight - popout.headerHeight - popout.detailsHeight - Theme.spacingXL)
                height: implicitHeight
                clip: true
                contentWidth: width
                contentHeight: popoutBodyColumn.implicitHeight

                Column {
                    id: popoutBodyColumn
                    width: popoutFlickable.width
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
}
