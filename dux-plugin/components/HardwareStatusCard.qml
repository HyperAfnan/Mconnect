import QtQuick
import QtQuick.Layouts
import qs.Common
import qs.Widgets
import qs.DCommon.Widgets
import "../services"

Rectangle {
    id: root
    width: parent ? parent.width : 340
    implicitHeight: col.implicitHeight + (Theme.spacingM * 2)
    radius: Theme.cornerRadius
    color: Theme.withAlpha(Theme.surfaceContainerHigh, 0.4)
    border.color: Theme.withAlpha(Theme.outline, 0.15)
    border.width: 1

    readonly property real rowHeight: Theme.fieldHeight
    readonly property real badgeHeight: Theme.spacingL + Theme.spacingXS
    readonly property real actionHeight: Theme.iconSize
    readonly property real badgePadding: Theme.spacingM
    readonly property real actionPadding: Theme.spacingM + Theme.spacingXS / 2
    readonly property real compactPadding: Theme.spacingS + Theme.spacingXS / 2

    function formatCameraBadge(res) {
        const raw = (res || "").trim();
        if (raw === "1920x1080") return "LIVE 1080p";
        if (raw === "1280x720") return "LIVE 720p";
        if (raw === "3840x2160") return "LIVE 4K";
        const m = raw.match(/^\d+x(\d+)$/);
        if (m) return "LIVE " + m[1] + "p";
        return raw.length > 0 ? ("LIVE " + raw) : "LIVE";
    }

    ColumnLayout {
        id: col
        anchors.fill: parent
        anchors.margins: Theme.spacingM
        spacing: Theme.spacingS

        // Title
        StyledText {
            text: "PERIPHERAL INTEGRATIONS"
            font.pixelSize: Theme.fontSizeSmall - 1
            font.weight: Font.Bold
            color: Theme.surfaceVariantText
            Layout.fillWidth: true
        }

        // Virtual Camera Row
        Rectangle {
            Layout.fillWidth: true
            height: root.rowHeight
            radius: Theme.cornerRadius
            color: MConnectService.cameraActive ? Theme.withAlpha(Theme.success, 0.12) : Theme.withAlpha(Theme.surface, 0.4)
            border.color: MConnectService.cameraActive ? Theme.withAlpha(Theme.success, 0.3) : "transparent"
            border.width: 1

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingM
                anchors.rightMargin: Theme.spacingM
                spacing: Theme.spacingS

                DIcon {
                    name: MConnectService.cameraActive ? "videocam" : "videocam_off"
                    size: Theme.iconSizeSmall
                    color: MConnectService.cameraActive ? Theme.success : Theme.surfaceVariantText
                }

                StyledText {
                    text: "Virtual Webcam"
                    font.pixelSize: Theme.fontSizeSmall
                    font.weight: Font.Medium
                    color: Theme.surfaceText
                    Layout.fillWidth: true
                }

                Rectangle {
                    radius: Theme.cornerRadius
                    color: MConnectService.cameraActive ? Theme.success : Theme.withAlpha(Theme.surfaceVariantText, 0.2)
                    implicitWidth: camText.implicitWidth + root.badgePadding
                    implicitHeight: root.badgeHeight

                    StyledText {
                        id: camText
                        anchors.centerIn: parent
                        text: MConnectService.cameraActive ? root.formatCameraBadge(MConnectService.cameraResolution) : "STANDBY"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        font.weight: Font.Bold
                        color: MConnectService.cameraActive ? Theme.surface : Theme.surfaceVariantText
                    }
                }

                Rectangle {
                    visible: MConnectService.connected || MConnectService.cameraActive
                    radius: Theme.cornerRadius
                    color: MConnectService.cameraActive
                        ? Theme.withAlpha(Theme.error, 0.16)
                        : Theme.withAlpha(Theme.primary, 0.18)
                    implicitWidth: camActionText.implicitWidth + root.actionPadding
                    implicitHeight: root.actionHeight

                    StyledText {
                        id: camActionText
                        anchors.centerIn: parent
                        text: MConnectService.cameraActive ? "Stop" : "Start"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        font.weight: Font.Bold
                        color: MConnectService.cameraActive ? Theme.error : Theme.primary
                    }

                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: MConnectService.toggleCamera()
                    }
                }
            }
        }

        // Phone Microphone Row
        Rectangle {
            Layout.fillWidth: true
            height: root.rowHeight
            radius: Theme.cornerRadius
            color: MConnectService.micActive ? Theme.withAlpha(Theme.success, 0.12) : Theme.withAlpha(Theme.surface, 0.4)
            border.color: MConnectService.micActive ? Theme.withAlpha(Theme.success, 0.3) : "transparent"
            border.width: 1

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingM
                anchors.rightMargin: Theme.spacingM
                spacing: Theme.spacingS

                DIcon {
                    name: MConnectService.micActive ? "mic" : "mic_off"
                    size: Theme.iconSizeSmall
                    color: MConnectService.micActive ? Theme.success : Theme.surfaceVariantText
                }

                StyledText {
                    text: "Phone Microphone"
                    font.pixelSize: Theme.fontSizeSmall
                    font.weight: Font.Medium
                    color: Theme.surfaceText
                    Layout.fillWidth: true
                }

                Rectangle {
                    radius: Theme.cornerRadius
                    color: MConnectService.micActive ? Theme.success : Theme.withAlpha(Theme.surfaceVariantText, 0.2)
                    implicitWidth: micText.implicitWidth + root.badgePadding
                    implicitHeight: root.badgeHeight

                    StyledText {
                        id: micText
                        anchors.centerIn: parent
                        text: MConnectService.micActive ? "ACTIVE" : "OFF"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        font.weight: Font.Bold
                        color: MConnectService.micActive ? Theme.surface : Theme.surfaceVariantText
                    }
                }

                Rectangle {
                    visible: MConnectService.connected || MConnectService.micActive
                    radius: Theme.cornerRadius
                    color: MConnectService.micActive
                        ? Theme.withAlpha(Theme.error, 0.16)
                        : Theme.withAlpha(Theme.primary, 0.18)
                    implicitWidth: micActionText.implicitWidth + root.actionPadding
                    implicitHeight: root.actionHeight

                    StyledText {
                        id: micActionText
                        anchors.centerIn: parent
                        text: MConnectService.micActive ? "Stop" : "Start"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        font.weight: Font.Bold
                        color: MConnectService.micActive ? Theme.error : Theme.primary
                    }

                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: MConnectService.toggleMic()
                    }
                }
            }
        }

        // Wireless Audio Bridge Row
        Rectangle {
            Layout.fillWidth: true
            implicitHeight: abCol.implicitHeight + (Theme.spacingS * 2)
            radius: Theme.cornerRadius
            color: MConnectService.audioBridgeActive
                ? Theme.withAlpha(Theme.success, 0.12)
                : (MConnectService.audioBridgeStatus === "awaiting_projection"
                    ? Theme.withAlpha(Theme.warning, 0.10)
                    : Theme.withAlpha(Theme.surface, 0.4))
            border.color: MConnectService.audioBridgeActive
                ? Theme.withAlpha(Theme.success, 0.3)
                : (MConnectService.audioBridgeStatus === "awaiting_projection"
                    ? Theme.withAlpha(Theme.warning, 0.3)
                    : "transparent")
            border.width: 1

            ColumnLayout {
                id: abCol
                anchors.fill: parent
                anchors.margins: Theme.spacingS
                spacing: Theme.spacingS

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: MConnectService.audioBridgeActive ? "headset" : "headphones"
                        size: Theme.iconSizeSmall
                        color: MConnectService.audioBridgeActive
                            ? Theme.success
                            : (MConnectService.audioBridgeStatus === "awaiting_projection"
                                ? Theme.warning
                                : Theme.surfaceVariantText)
                    }

                    StyledText {
                        text: "Audio Bridge"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.Medium
                        color: Theme.surfaceText
                        Layout.fillWidth: true
                    }

                    Rectangle {
                        radius: Theme.cornerRadius
                        color: MConnectService.audioBridgeActive
                            ? Theme.success
                            : (MConnectService.audioBridgeStatus === "awaiting_projection"
                                ? Theme.warning
                                : Theme.withAlpha(Theme.surfaceVariantText, 0.2))
                        implicitWidth: abBadgeText.implicitWidth + root.badgePadding
                        implicitHeight: root.badgeHeight

                        StyledText {
                            id: abBadgeText
                            anchors.centerIn: parent
                            text: {
                                if (MConnectService.audioBridgeDirection === "pc_to_phone") return "PC → PHONE";
                                if (MConnectService.audioBridgeDirection === "phone_to_pc") return "PHONE → PC";
                                if (MConnectService.audioBridgeStatus === "awaiting_projection") return "NEEDS PERM";
                                return "IDLE";
                            }
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Bold
                            color: (MConnectService.audioBridgeActive || MConnectService.audioBridgeStatus === "awaiting_projection")
                                ? Theme.surface
                                : Theme.surfaceVariantText
                        }
                    }

                    Rectangle {
                        visible: MConnectService.connected || MConnectService.audioBridgeActive
                        radius: Theme.cornerRadius
                        color: MConnectService.audioBridgeActive
                            ? Theme.withAlpha(Theme.error, 0.16)
                            : Theme.withAlpha(Theme.primary, 0.18)
                        implicitWidth: abActionText.implicitWidth + root.actionPadding
                        implicitHeight: root.actionHeight

                        StyledText {
                            id: abActionText
                            anchors.centerIn: parent
                            text: MConnectService.audioBridgeActive ? "Stop" : "Start"
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Bold
                            color: MConnectService.audioBridgeActive ? Theme.error : Theme.primary
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: MConnectService.toggleAudioBridge()
                        }
                    }
                }

                RowLayout {
                    visible: MConnectService.connected || MConnectService.audioBridgeActive
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    Rectangle {
                        radius: Theme.cornerRadius
                        color: MConnectService.audioBridgeDirection === "pc_to_phone"
                            ? Theme.withAlpha(Theme.success, 0.22)
                            : Theme.withAlpha(Theme.surfaceVariantText, 0.12)
                        implicitWidth: p2phText.implicitWidth + root.badgePadding
                        implicitHeight: root.actionHeight

                        StyledText {
                            id: p2phText
                            anchors.centerIn: parent
                            text: "PC → Phone"
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Medium
                            color: MConnectService.audioBridgeDirection === "pc_to_phone" ? Theme.success : Theme.surfaceText
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: {
                                if (MConnectService.audioBridgeDirection === "pc_to_phone") MConnectService.stopAudioBridge();
                                else MConnectService.startAudioBridgePcToPhone();
                            }
                        }
                    }

                    Rectangle {
                        radius: Theme.cornerRadius
                        color: MConnectService.audioBridgeDirection === "phone_to_pc"
                            ? Theme.withAlpha(Theme.success, 0.22)
                            : Theme.withAlpha(Theme.surfaceVariantText, 0.12)
                        implicitWidth: ph2pText.implicitWidth + root.badgePadding
                        implicitHeight: root.actionHeight

                        StyledText {
                            id: ph2pText
                            anchors.centerIn: parent
                            text: "Phone → PC"
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Medium
                            color: MConnectService.audioBridgeDirection === "phone_to_pc" ? Theme.success : Theme.surfaceText
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: {
                                if (MConnectService.audioBridgeDirection === "phone_to_pc") MConnectService.stopAudioBridge();
                                else MConnectService.startAudioBridgePhoneToPc();
                            }
                        }
                    }

                    Item { Layout.fillWidth: true }

                    Rectangle {
                        radius: Theme.cornerRadius
                        color: MConnectService.audioBridgeAutoEnabled
                            ? Theme.withAlpha(Theme.primary, 0.18)
                            : Theme.withAlpha(Theme.surfaceVariantText, 0.12)
                        implicitWidth: abAutoText.implicitWidth + root.badgePadding
                        implicitHeight: root.actionHeight

                        StyledText {
                            id: abAutoText
                            anchors.centerIn: parent
                            text: MConnectService.audioBridgeAutoEnabled ? "Auto: ON" : "Auto: OFF"
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Medium
                            color: MConnectService.audioBridgeAutoEnabled ? Theme.primary : Theme.surfaceVariantText
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: MConnectService.toggleAudioBridgeAuto()
                        }
                    }
                }
            }
        }

        // Desktop Audio Recording Row
        Rectangle {
            id: recordingRow
            Layout.fillWidth: true
            height: root.rowHeight
            radius: Theme.cornerRadius
            color: MConnectService.recordingActive ? Theme.withAlpha(Theme.error, 0.12) : Theme.withAlpha(Theme.surface, 0.4)
            border.color: MConnectService.recordingActive ? Theme.withAlpha(Theme.error, 0.35) : "transparent"
            border.width: 1

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingM
                anchors.rightMargin: Theme.spacingM
                spacing: Theme.spacingS

                DIcon {
                    name: "fiber_manual_record"
                    size: Theme.iconSizeSmall
                    color: MConnectService.recordingActive ? Theme.error : Theme.surfaceVariantText
                }

                StyledText {
                    text: "Desktop Audio → Phone"
                    font.pixelSize: Theme.fontSizeSmall
                    font.weight: Font.Medium
                    color: Theme.surfaceText
                    Layout.fillWidth: true
                }

                Rectangle {
                    radius: Theme.cornerRadius
                    color: MConnectService.recordingActive ? Theme.error : Theme.withAlpha(Theme.surfaceVariantText, 0.2)
                    implicitWidth: recText.implicitWidth + root.badgePadding
                    implicitHeight: root.badgeHeight

                    StyledText {
                        id: recText
                        anchors.centerIn: parent
                        text: MConnectService.recordingActive ? "REC" : "OFF"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        font.weight: Font.Bold
                        color: MConnectService.recordingActive ? Theme.surface : Theme.surfaceVariantText
                    }
                }

                Rectangle {
                    radius: Theme.cornerRadius
                    color: MConnectService.recordingActive
                        ? Theme.withAlpha(Theme.error, 0.16)
                        : Theme.withAlpha(Theme.primary, 0.18)
                    implicitWidth: recActionText.implicitWidth + root.actionPadding
                    implicitHeight: root.actionHeight

                    StyledText {
                        id: recActionText
                        anchors.centerIn: parent
                        text: MConnectService.recordingActive ? "Stop" : "Start"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        font.weight: Font.Bold
                        color: MConnectService.recordingActive ? Theme.error : Theme.primary
                    }

                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: MConnectService.toggleRecord()
                    }
                }
            }

            MouseArea {
                id: recordingHover
                anchors.fill: parent
                hoverEnabled: true
                acceptedButtons: Qt.NoButton
            }

            DTooltipHost {
                target: recordingRow
                hoverArea: recordingHover
                text: "Records desktop audio and sends audio chunks to the phone."
                multiline: true
            }
        }

        // Wireless ADB Row
        Rectangle {
            id: adbRow
            readonly property bool isBusy: MConnectService.adbState === "enabling"
                || MConnectService.adbState === "discovering"
                || MConnectService.adbState === "connecting"
                || MConnectService.adbState === "pairing"
            readonly property bool isWarn: MConnectService.adbState === "permission_required"
                || MConnectService.adbState === "pair_required"
            readonly property bool isErr: MConnectService.adbState === "error"

            Layout.fillWidth: true
            implicitHeight: adbCol.implicitHeight + (Theme.spacingS * 2)
            radius: Theme.cornerRadius
            color: MConnectService.adbConnected ? Theme.withAlpha(Theme.success, 0.12) : Theme.withAlpha(Theme.surface, 0.4)
            border.color: MConnectService.adbConnected ? Theme.withAlpha(Theme.success, 0.3) : "transparent"
            border.width: 1

            ColumnLayout {
                id: adbCol
                anchors.fill: parent
                anchors.margins: Theme.spacingS
                spacing: Theme.spacingXS

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "developer_mode"
                        size: Theme.iconSizeSmall
                        color: {
                            if (MConnectService.adbConnected) return Theme.success;
                            if (adbRow.isBusy || adbRow.isWarn) return Theme.warning;
                            if (adbRow.isErr) return Theme.error;
                            return Theme.surfaceVariantText;
                        }
                    }

                    StyledText {
                        text: "Wireless ADB"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.Medium
                        color: Theme.surfaceText
                        Layout.fillWidth: true
                    }

                    Rectangle {
                        radius: Theme.cornerRadius
                        color: {
                            if (MConnectService.adbConnected) return Theme.success;
                            if (adbRow.isBusy || adbRow.isWarn) return Theme.warning;
                            if (adbRow.isErr) return Theme.error;
                            return Theme.withAlpha(Theme.surfaceVariantText, 0.2);
                        }
                        implicitWidth: adbBadgeText.implicitWidth + root.badgePadding
                        implicitHeight: root.badgeHeight

                        StyledText {
                            id: adbBadgeText
                            anchors.centerIn: parent
                            text: {
                                if (MConnectService.adbConnected) return "CONNECTED";
                                if (MConnectService.adbState === "pairing") return "PAIRING";
                                if (adbRow.isBusy) return "CONNECTING";
                                if (MConnectService.adbState === "permission_required") return "SETUP";
                                if (MConnectService.adbState === "pair_required") return "PAIR";
                                if (adbRow.isErr) return "ERROR";
                                return "OFF";
                            }
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Bold
                            color: (MConnectService.adbConnected || adbRow.isBusy || adbRow.isWarn || adbRow.isErr)
                                ? Theme.surface
                                : Theme.surfaceVariantText
                        }
                    }

                    Rectangle {
                        visible: MConnectService.connected
                        enabled: !adbRow.isBusy
                        opacity: enabled ? 1.0 : 0.45
                        radius: Theme.cornerRadius
                        color: MConnectService.adbConnected
                            ? Theme.withAlpha(Theme.error, 0.16)
                            : Theme.withAlpha(Theme.primary, 0.18)
                        implicitWidth: adbActionText.implicitWidth + root.actionPadding
                        implicitHeight: root.actionHeight

                        StyledText {
                            id: adbActionText
                            anchors.centerIn: parent
                            text: MConnectService.adbConnected ? "Disconnect" : "Connect"
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Bold
                            color: MConnectService.adbConnected ? Theme.error : Theme.primary
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: parent.enabled ? Qt.PointingHandCursor : Qt.ArrowCursor
                            onClicked: {
                                if (MConnectService.adbConnected) {
                                    MConnectService.disconnectWirelessAdb();
                                } else {
                                    MConnectService.connectWirelessAdb();
                                }
                            }
                        }
                    }
                }

                StyledText {
                    visible: MConnectService.adbConnected
                        ? MConnectService.adbEndpoint.length > 0
                        : (MConnectService.adbMessage.length > 0 && MConnectService.adbState !== "disconnected")
                    text: MConnectService.adbConnected ? MConnectService.adbEndpoint : MConnectService.adbMessage
                    font.pixelSize: Theme.fontSizeSmall - 2
                    color: Theme.surfaceVariantText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }

                RowLayout {
                    visible: MConnectService.connected && MConnectService.adbState === "pair_required"
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DTextField {
                        id: adbPairInput
                        placeholderText: "6-digit code"
                        maximumLength: 6
                        outlined: true
                        font.pixelSize: Theme.fontSizeSmall - 1
                        Layout.fillWidth: true
                        implicitHeight: Theme.fieldHeight
                    }

                    Rectangle {
                        radius: Theme.cornerRadius
                        enabled: /^\d{6}$/.test(adbPairInput.text) && !adbRow.isBusy
                        opacity: enabled ? 1.0 : 0.45
                        color: Theme.withAlpha(Theme.warning, 0.22)
                        implicitWidth: adbPairBtnText.implicitWidth + root.actionPadding
                        implicitHeight: root.actionHeight

                        StyledText {
                            id: adbPairBtnText
                            anchors.centerIn: parent
                            text: "Pair"
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Bold
                            color: Theme.warning
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            enabled: parent.enabled
                            onClicked: {
                                MConnectService.pairWirelessAdb(adbPairInput.text);
                                adbPairInput.text = "";
                            }
                        }
                    }
                }
            }
        }

        // Screen Share Row
        Rectangle {
            id: screenRow
            Layout.fillWidth: true
            radius: Theme.cornerRadius
            implicitHeight: screenCol.implicitHeight + (Theme.spacingS * 2)
            color: MConnectService.screenShareActive ? Theme.withAlpha(Theme.success, 0.12) : Theme.withAlpha(Theme.surface, 0.4)
            border.color: MConnectService.screenShareActive ? Theme.withAlpha(Theme.success, 0.3) : "transparent"
            border.width: 1

            readonly property bool isBusy: MConnectService.screenShareState === "connecting"
                || MConnectService.screenShareState === "stopping"
            readonly property bool isErr: MConnectService.screenShareState === "error"
            property bool showOptions: false

            ColumnLayout {
                id: screenCol
                anchors.fill: parent
                anchors.margins: Theme.spacingS
                spacing: Theme.spacingXS

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "screen_share"
                        size: Theme.iconSizeSmall
                        color: {
                            if (MConnectService.screenShareActive) return Theme.success;
                            if (screenRow.isBusy) return Theme.warning;
                            if (screenRow.isErr) return Theme.error;
                            return Theme.surfaceVariantText;
                        }
                    }

                    StyledText {
                        text: "Screen Share"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.Medium
                        color: Theme.surfaceText
                        Layout.fillWidth: true
                    }

                    Rectangle {
                        radius: Theme.cornerRadius
                        color: {
                            if (MConnectService.screenShareActive) return Theme.success;
                            if (screenRow.isBusy) return Theme.warning;
                            if (screenRow.isErr) return Theme.error;
                            return Theme.withAlpha(Theme.surfaceVariantText, 0.2);
                        }
                        implicitWidth: screenBadgeText.implicitWidth + root.badgePadding
                        implicitHeight: root.badgeHeight

                        StyledText {
                            id: screenBadgeText
                            anchors.centerIn: parent
                            text: {
                                if (MConnectService.screenShareActive) return "LIVE";
                                if (MConnectService.screenShareState === "connecting") return "STARTING";
                                if (MConnectService.screenShareState === "stopping") return "STOPPING";
                                if (screenRow.isErr) return "ERROR";
                                return "OFF";
                            }
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Bold
                            color: (MConnectService.screenShareActive || screenRow.isBusy || screenRow.isErr)
                                ? Theme.surface
                                : Theme.surfaceVariantText
                        }
                    }

                    Rectangle {
                        visible: !MConnectService.screenShareActive && MConnectService.connected
                        radius: Theme.cornerRadius
                        color: screenRow.showOptions
                            ? Theme.withAlpha(Theme.primary, 0.2)
                            : Theme.withAlpha(Theme.surfaceVariantText, 0.14)
                        implicitWidth: root.actionHeight
                        implicitHeight: root.actionHeight

                        DIcon {
                            anchors.centerIn: parent
                            name: "tune"
                            size: Theme.iconSizeSmall
                            color: screenRow.showOptions ? Theme.primary : Theme.surfaceVariantText
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: screenRow.showOptions = !screenRow.showOptions
                        }
                    }

                    Rectangle {
                        visible: MConnectService.connected || MConnectService.screenShareActive
                        enabled: !screenRow.isBusy
                        opacity: enabled ? 1.0 : 0.45
                        radius: Theme.cornerRadius
                        color: MConnectService.screenShareActive
                            ? Theme.withAlpha(Theme.error, 0.16)
                            : Theme.withAlpha(Theme.primary, 0.18)
                        implicitWidth: screenActionText.implicitWidth + root.actionPadding
                        implicitHeight: root.actionHeight

                        StyledText {
                            id: screenActionText
                            anchors.centerIn: parent
                            text: MConnectService.screenShareActive ? "Stop" : "Start"
                            font.pixelSize: Theme.fontSizeSmall - 2
                            font.weight: Font.Bold
                            color: MConnectService.screenShareActive ? Theme.error : Theme.primary
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: parent.enabled ? Qt.PointingHandCursor : Qt.ArrowCursor
                            onClicked: {
                                if (MConnectService.screenShareActive) {
                                    MConnectService.stopScreenShare();
                                } else {
                                    MConnectService.startScreenShare();
                                }
                            }
                        }
                    }
                }

                StyledText {
                    visible: MConnectService.screenShareActive
                        ? MConnectService.screenShareEndpoint.length > 0
                        : (MConnectService.screenShareMessage.length > 0 && MConnectService.screenShareState !== "idle")
                    text: MConnectService.screenShareActive ? MConnectService.screenShareEndpoint : MConnectService.screenShareMessage
                    font.pixelSize: Theme.fontSizeSmall - 2
                    color: Theme.surfaceVariantText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }

                RowLayout {
                    visible: screenRow.showOptions && !MConnectService.screenShareActive
                    Layout.fillWidth: true
                    spacing: Theme.spacingXS

                    Repeater {
                        model: [
                            { key: "smooth", label: "720p" },
                            { key: "balanced", label: "1280" },
                            { key: "native", label: "Native" }
                        ]
                        delegate: Rectangle {
                            radius: Theme.cornerRadius
                            color: MConnectService.screenPreset === modelData.key
                                ? Theme.withAlpha(Theme.primary, 0.24)
                                : Theme.withAlpha(Theme.surfaceVariantText, 0.14)
                            implicitWidth: presetLbl.implicitWidth + root.compactPadding
                            implicitHeight: root.badgeHeight

                            StyledText {
                                id: presetLbl
                                anchors.centerIn: parent
                                text: modelData.label
                                font.pixelSize: Theme.fontSizeSmall - 2
                                color: MConnectService.screenPreset === modelData.key ? Theme.primary : Theme.surfaceVariantText
                            }

                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: MConnectService.screenPreset = modelData.key
                            }
                        }
                    }

                    Item { Layout.fillWidth: true }
                }

                RowLayout {
                    visible: screenRow.showOptions && !MConnectService.screenShareActive
                    Layout.fillWidth: true
                    spacing: Theme.spacingXS

                    Repeater {
                        model: [
                            { key: "audio", label: "Audio", active: MConnectService.screenAudio },
                            { key: "off", label: "Screen Off", active: MConnectService.screenTurnOff },
                            { key: "virtual", label: "Virtual", active: MConnectService.screenNewDisplay }
                        ]
                        delegate: Rectangle {
                            radius: Theme.cornerRadius
                            color: modelData.active
                                ? Theme.withAlpha(Theme.success, 0.2)
                                : Theme.withAlpha(Theme.surfaceVariantText, 0.14)
                            implicitWidth: optLbl.implicitWidth + root.compactPadding
                            implicitHeight: root.badgeHeight

                            StyledText {
                                id: optLbl
                                anchors.centerIn: parent
                                text: modelData.label
                                font.pixelSize: Theme.fontSizeSmall - 2
                                color: modelData.active ? Theme.success : Theme.surfaceVariantText
                            }

                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: {
                                    if (modelData.key === "audio") MConnectService.screenAudio = !MConnectService.screenAudio;
                                    else if (modelData.key === "off") MConnectService.screenTurnOff = !MConnectService.screenTurnOff;
                                    else if (modelData.key === "virtual") MConnectService.screenNewDisplay = !MConnectService.screenNewDisplay;
                                }
                            }
                        }
                    }

                    Item { Layout.fillWidth: true }
                }
            }
        }

        // Clipboard Sync Card
        Rectangle {
            Layout.fillWidth: true
            radius: Theme.cornerRadius
            implicitHeight: clipCol.implicitHeight + (Theme.spacingS * 2)
            color: Theme.withAlpha(Theme.surface, 0.4)

            ColumnLayout {
                id: clipCol
                anchors.fill: parent
                anchors.margins: Theme.spacingS
                spacing: Theme.spacingXS

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "content_copy"
                        size: Theme.iconSizeSmall
                        color: Theme.primary
                    }

                    StyledText {
                        text: "Clipboard Sync"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.Medium
                        color: Theme.surfaceText
                        Layout.fillWidth: true
                    }

                    StyledText {
                        text: {
                            if (!MConnectService.connected) return "Offline";
                            if (MConnectService.lastClipboardSnippet.length > 0) return "Active";
                            return "Ready";
                        }
                        font.pixelSize: Theme.fontSizeSmall - 2
                        color: MConnectService.connected ? Theme.primary : Theme.surfaceVariantText
                    }
                }

                StyledText {
                    visible: MConnectService.lastClipboardSnippet.length > 0
                    text: "\"" + MConnectService.lastClipboardSnippet + "\""
                    font.pixelSize: Theme.fontSizeSmall - 1
                    font.italic: true
                    color: Theme.surfaceVariantText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }
            }
        }
    }
}
