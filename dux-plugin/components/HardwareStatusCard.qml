import QtQuick
import QtQuick.Layouts
import qs.Common
import qs.Widgets
import qs.DCommon.Widgets
import "../services"

Rectangle {
    id: root
    width: parent ? parent.width : Theme.listItemHeight * 6
    implicitHeight: col.implicitHeight + (Theme.spacingL * 2)
    radius: Theme.cornerRadius
    color: Theme.foregroundColor(Theme.cardSurface, Theme.isFloatingWindow(root))
    border.color: Theme.outlineMedium
    border.width: Theme.outlineWidth

    readonly property real rowHeight: Math.max(Theme.buttonHeightS + Theme.spacingM * 2, Theme.listItemHeight + Theme.densityStepM)
    readonly property color rowColor: Theme.foregroundColor(Theme.chipSurface, Theme.isFloatingWindow(root))
    readonly property color chipColor: Theme.foregroundColor(Theme.chipSurfaceNested, Theme.isFloatingWindow(root))
    readonly property color activeBadgeColor: Theme.primaryContainer
    readonly property color activeBadgeTextColor: Theme.onPrimaryContainer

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
        anchors.margins: Theme.spacingL
        spacing: Theme.spacingS

        // Title
        StyledText {
            text: "PERIPHERAL INTEGRATIONS"
            font.pixelSize: Theme.fontSizeSmall
            font.weight: Font.Bold
            color: Theme.surfaceVariantText
            Layout.fillWidth: true
        }

        // Virtual Camera Row
        Rectangle {
            Layout.fillWidth: true
            height: root.rowHeight
            radius: Theme.cornerRadius
            color: root.rowColor
            border.color: MConnectService.cameraActive ? Theme.primary : Theme.outlineMedium
            border.width: Theme.outlineWidth

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingL
                anchors.rightMargin: Theme.spacingL
                spacing: Theme.spacingS

                DIcon {
                    name: MConnectService.cameraActive ? "videocam" : "videocam_off"
                    size: Theme.iconSizeSmall
                    color: MConnectService.cameraActive ? Theme.primary : Theme.surfaceVariantText
                }

                StyledText {
                    text: "Virtual Webcam"
                    font.pixelSize: Theme.fontSizeSmall
                    font.weight: Font.Medium
                    color: Theme.surfaceText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }

                DBadge {
                    text: MConnectService.cameraActive ? root.formatCameraBadge(MConnectService.cameraResolution) : "STANDBY"
                    color: MConnectService.cameraActive ? root.activeBadgeColor : root.chipColor
                    textColor: MConnectService.cameraActive ? root.activeBadgeTextColor : Theme.surfaceVariantText
                    Layout.alignment: Qt.AlignVCenter
                }

                DButton {
                    visible: MConnectService.connected || MConnectService.cameraActive
                    buttonHeight: Theme.buttonHeightS
                    minimumWidth: 0
                    variant: MConnectService.cameraActive ? "outlined" : "tonal"
                    text: MConnectService.cameraActive ? "Stop" : "Start"
                    Layout.alignment: Qt.AlignVCenter
                    onClicked: MConnectService.toggleCamera()
                }
            }
        }

        // Phone Microphone Row
        Rectangle {
            Layout.fillWidth: true
            height: root.rowHeight
            radius: Theme.cornerRadius
            color: root.rowColor
            border.color: MConnectService.micActive ? Theme.primary : Theme.outlineMedium
            border.width: Theme.outlineWidth

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingL
                anchors.rightMargin: Theme.spacingL
                spacing: Theme.spacingS

                DIcon {
                    name: MConnectService.micActive ? "mic" : "mic_off"
                    size: Theme.iconSizeSmall
                    color: MConnectService.micActive ? Theme.primary : Theme.surfaceVariantText
                }

                StyledText {
                    text: "Phone Microphone"
                    font.pixelSize: Theme.fontSizeSmall
                    font.weight: Font.Medium
                    color: Theme.surfaceText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }

                DBadge {
                    text: MConnectService.micActive ? "ACTIVE" : "OFF"
                    color: MConnectService.micActive ? root.activeBadgeColor : root.chipColor
                    textColor: MConnectService.micActive ? root.activeBadgeTextColor : Theme.surfaceVariantText
                    Layout.alignment: Qt.AlignVCenter
                }

                DButton {
                    visible: MConnectService.connected || MConnectService.micActive
                    buttonHeight: Theme.buttonHeightS
                    minimumWidth: 0
                    variant: MConnectService.micActive ? "outlined" : "tonal"
                    text: MConnectService.micActive ? "Stop" : "Start"
                    Layout.alignment: Qt.AlignVCenter
                    onClicked: MConnectService.toggleMic()
                }
            }
        }

        // Wireless Audio Bridge Row
        Rectangle {
            Layout.fillWidth: true
            implicitHeight: abCol.implicitHeight + (Theme.spacingM * 2)
            radius: Theme.cornerRadius
            color: root.rowColor
            border.color: MConnectService.audioBridgeActive
                ? Theme.primary
                : (MConnectService.audioBridgeStatus === "awaiting_projection"
                    ? Theme.warning
                    : Theme.outlineMedium)
            border.width: Theme.outlineWidth

            ColumnLayout {
                id: abCol
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingL
                anchors.rightMargin: Theme.spacingL
                anchors.topMargin: Theme.spacingM
                anchors.bottomMargin: Theme.spacingM
                spacing: Theme.spacingS

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: MConnectService.audioBridgeActive ? "headset" : "headphones"
                        size: Theme.iconSizeSmall
                        color: MConnectService.audioBridgeActive
                            ? Theme.primary
                            : (MConnectService.audioBridgeStatus === "awaiting_projection"
                                ? Theme.warning
                                : Theme.surfaceVariantText)
                    }

                    StyledText {
                        text: "Audio Bridge"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.Medium
                        color: Theme.surfaceText
                        elide: Text.ElideRight
                        Layout.fillWidth: true
                    }

                    DBadge {
                        text: {
                            if (MConnectService.audioBridgeDirection === "pc_to_phone") return "PC → PHONE";
                            if (MConnectService.audioBridgeDirection === "phone_to_pc") return "PHONE → PC";
                            if (MConnectService.audioBridgeStatus === "awaiting_projection") return "NEEDS PERM";
                            return "IDLE";
                        }
                        color: MConnectService.audioBridgeActive
                            ? root.activeBadgeColor
                            : (MConnectService.audioBridgeStatus === "awaiting_projection"
                                ? Theme.warningHover
                                : root.chipColor)
                        textColor: MConnectService.audioBridgeActive
                            ? root.activeBadgeTextColor
                            : (MConnectService.audioBridgeStatus === "awaiting_projection"
                                ? Theme.warning
                                : Theme.surfaceVariantText)
                        Layout.alignment: Qt.AlignVCenter
                    }

                    DButton {
                        visible: MConnectService.connected || MConnectService.audioBridgeActive
                        buttonHeight: Theme.buttonHeightS
                        minimumWidth: 0
                        variant: MConnectService.audioBridgeActive ? "outlined" : "tonal"
                        text: MConnectService.audioBridgeActive ? "Stop" : "Start"
                        Layout.alignment: Qt.AlignVCenter
                        onClicked: MConnectService.toggleAudioBridge()
                    }
                }

                Flow {
                    visible: MConnectService.connected || MConnectService.audioBridgeActive
                    Layout.fillWidth: true
                    Layout.preferredHeight: childrenRect.height
                    spacing: Theme.spacingS

                    DButton {
                        buttonHeight: Theme.buttonHeightS
                        minimumWidth: 0
                        variant: MConnectService.audioBridgeDirection === "pc_to_phone" ? "tonal" : "outlined"
                        text: "PC → Phone"
                        onClicked: {
                            if (MConnectService.audioBridgeDirection === "pc_to_phone") MConnectService.stopAudioBridge();
                            else MConnectService.startAudioBridgePcToPhone();
                        }
                    }

                    DButton {
                        buttonHeight: Theme.buttonHeightS
                        minimumWidth: 0
                        variant: MConnectService.audioBridgeDirection === "phone_to_pc" ? "tonal" : "outlined"
                        text: "Phone → PC"
                        onClicked: {
                            if (MConnectService.audioBridgeDirection === "phone_to_pc") MConnectService.stopAudioBridge();
                            else MConnectService.startAudioBridgePhoneToPc();
                        }
                    }

                    DButton {
                        buttonHeight: Theme.buttonHeightS
                        minimumWidth: 0
                        variant: MConnectService.audioBridgeAutoEnabled ? "tonal" : "outlined"
                        text: MConnectService.audioBridgeAutoEnabled ? "Auto: ON" : "Auto: OFF"
                        onClicked: MConnectService.toggleAudioBridgeAuto()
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
            color: root.rowColor
            border.color: MConnectService.recordingActive ? Theme.error : Theme.outlineMedium
            border.width: Theme.outlineWidth

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingL
                anchors.rightMargin: Theme.spacingL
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
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }

                DBadge {
                    text: MConnectService.recordingActive ? "REC" : "OFF"
                    color: MConnectService.recordingActive ? Theme.errorHover : root.chipColor
                    textColor: MConnectService.recordingActive ? Theme.error : Theme.surfaceVariantText
                    Layout.alignment: Qt.AlignVCenter
                }

                DButton {
                    buttonHeight: Theme.buttonHeightS
                    minimumWidth: 0
                    variant: MConnectService.recordingActive ? "outlined" : "tonal"
                    danger: MConnectService.recordingActive
                    text: MConnectService.recordingActive ? "Stop" : "Start"
                    Layout.alignment: Qt.AlignVCenter
                    onClicked: MConnectService.toggleRecord()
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
            implicitHeight: adbCol.implicitHeight + (Theme.spacingM * 2)
            radius: Theme.cornerRadius
            color: root.rowColor
            border.color: MConnectService.adbConnected
                ? Theme.primary
                : (adbRow.isErr ? Theme.error : (adbRow.isBusy || adbRow.isWarn ? Theme.warning : Theme.outlineMedium))
            border.width: Theme.outlineWidth

            ColumnLayout {
                id: adbCol
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingL
                anchors.rightMargin: Theme.spacingL
                anchors.topMargin: Theme.spacingM
                anchors.bottomMargin: Theme.spacingM
                spacing: Theme.spacingXS

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "developer_mode"
                        size: Theme.iconSizeSmall
                        color: {
                            if (MConnectService.adbConnected) return Theme.primary;
                            if (adbRow.isErr) return Theme.error;
                            if (adbRow.isBusy || adbRow.isWarn) return Theme.warning;
                            return Theme.surfaceVariantText;
                        }
                    }

                    StyledText {
                        text: "Wireless ADB"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.Medium
                        color: Theme.surfaceText
                        elide: Text.ElideRight
                        Layout.fillWidth: true
                    }

                    DBadge {
                        text: {
                            if (MConnectService.adbConnected) return "CONNECTED";
                            if (MConnectService.adbState === "pairing") return "PAIRING";
                            if (adbRow.isBusy) return "CONNECTING";
                            if (MConnectService.adbState === "permission_required") return "SETUP";
                            if (MConnectService.adbState === "pair_required") return "PAIR";
                            if (adbRow.isErr) return "ERROR";
                            return "OFF";
                        }
                        color: {
                            if (MConnectService.adbConnected) return root.activeBadgeColor;
                            if (adbRow.isErr) return Theme.errorHover;
                            if (adbRow.isBusy || adbRow.isWarn) return Theme.warningHover;
                            return root.chipColor;
                        }
                        textColor: {
                            if (MConnectService.adbConnected) return root.activeBadgeTextColor;
                            if (adbRow.isErr) return Theme.error;
                            if (adbRow.isBusy || adbRow.isWarn) return Theme.warning;
                            return Theme.surfaceVariantText;
                        }
                        Layout.alignment: Qt.AlignVCenter
                    }

                    DButton {
                        visible: MConnectService.connected
                        enabled: !adbRow.isBusy
                        buttonHeight: Theme.buttonHeightS
                        minimumWidth: 0
                        variant: MConnectService.adbConnected ? "outlined" : "tonal"
                        text: MConnectService.adbConnected ? "Disconnect" : "Connect"
                        Layout.alignment: Qt.AlignVCenter
                        onClicked: {
                            if (MConnectService.adbConnected) {
                                MConnectService.disconnectWirelessAdb();
                            } else {
                                MConnectService.connectWirelessAdb();
                            }
                        }
                    }
                }

                StyledText {
                    visible: MConnectService.adbConnected
                        ? MConnectService.adbEndpoint.length > 0
                        : (MConnectService.adbMessage.length > 0 && MConnectService.adbState !== "disconnected")
                    text: MConnectService.adbConnected ? MConnectService.adbEndpoint : MConnectService.adbMessage
                    font.pixelSize: Theme.fontSizeSmall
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
                        font.pixelSize: Theme.fontSizeSmall
                        Layout.fillWidth: true
                        implicitHeight: Theme.fieldHeight
                    }

                    DButton {
                        enabled: /^\d{6}$/.test(adbPairInput.text) && !adbRow.isBusy
                        buttonHeight: Theme.buttonHeightS
                        minimumWidth: 0
                        variant: "filled"
                        text: "Pair"
                        Layout.alignment: Qt.AlignVCenter
                        onClicked: {
                            MConnectService.pairWirelessAdb(adbPairInput.text);
                            adbPairInput.text = "";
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
            implicitHeight: screenCol.implicitHeight + (Theme.spacingM * 2)
            color: root.rowColor
            border.color: MConnectService.screenShareActive
                ? Theme.primary
                : (screenRow.isErr ? Theme.error : (screenRow.isBusy ? Theme.warning : Theme.outlineMedium))
            border.width: Theme.outlineWidth

            readonly property bool isBusy: MConnectService.screenShareState === "connecting"
                || MConnectService.screenShareState === "stopping"
            readonly property bool isErr: MConnectService.screenShareState === "error"
            property bool showOptions: false

            ColumnLayout {
                id: screenCol
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingL
                anchors.rightMargin: Theme.spacingL
                anchors.topMargin: Theme.spacingM
                anchors.bottomMargin: Theme.spacingM
                spacing: Theme.spacingXS

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "screen_share"
                        size: Theme.iconSizeSmall
                        color: {
                            if (MConnectService.screenShareActive) return Theme.primary;
                            if (screenRow.isErr) return Theme.error;
                            if (screenRow.isBusy) return Theme.warning;
                            return Theme.surfaceVariantText;
                        }
                    }

                    StyledText {
                        text: "Screen Share"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.Medium
                        color: Theme.surfaceText
                        elide: Text.ElideRight
                        Layout.fillWidth: true
                    }

                    DBadge {
                        text: {
                            if (MConnectService.screenShareActive) return "LIVE";
                            if (MConnectService.screenShareState === "connecting") return "STARTING";
                            if (MConnectService.screenShareState === "stopping") return "STOPPING";
                            if (screenRow.isErr) return "ERROR";
                            return "OFF";
                        }
                        color: {
                            if (MConnectService.screenShareActive) return root.activeBadgeColor;
                            if (screenRow.isErr) return Theme.errorHover;
                            if (screenRow.isBusy) return Theme.warningHover;
                            return root.chipColor;
                        }
                        textColor: {
                            if (MConnectService.screenShareActive) return root.activeBadgeTextColor;
                            if (screenRow.isErr) return Theme.error;
                            if (screenRow.isBusy) return Theme.warning;
                            return Theme.surfaceVariantText;
                        }
                        Layout.alignment: Qt.AlignVCenter
                    }

                    DActionButton {
                        visible: !MConnectService.screenShareActive && MConnectService.connected
                        iconName: "tune"
                        iconSize: Theme.iconSize
                        iconColor: screenRow.showOptions ? Theme.primary : Theme.surfaceText
                        backgroundColor: screenRow.showOptions ? Theme.primaryHover : "transparent"
                        buttonSize: Theme.minimumTouchTargetSize
                        stateLayerInset: Theme.spacingS
                        tooltipText: "Screen share options"
                        Layout.alignment: Qt.AlignVCenter
                        onClicked: screenRow.showOptions = !screenRow.showOptions
                    }

                    DButton {
                        visible: MConnectService.connected || MConnectService.screenShareActive
                        enabled: !screenRow.isBusy
                        buttonHeight: Theme.buttonHeightS
                        minimumWidth: 0
                        variant: MConnectService.screenShareActive ? "outlined" : "tonal"
                        text: MConnectService.screenShareActive ? "Stop" : "Start"
                        Layout.alignment: Qt.AlignVCenter
                        onClicked: {
                            if (MConnectService.screenShareActive) {
                                MConnectService.stopScreenShare();
                            } else {
                                MConnectService.startScreenShare();
                            }
                        }
                    }
                }

                StyledText {
                    visible: MConnectService.screenShareActive
                        ? MConnectService.screenShareEndpoint.length > 0
                        : (MConnectService.screenShareMessage.length > 0 && MConnectService.screenShareState !== "idle")
                    text: MConnectService.screenShareActive ? MConnectService.screenShareEndpoint : MConnectService.screenShareMessage
                    font.pixelSize: Theme.fontSizeSmall
                    color: Theme.surfaceVariantText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }

                Flow {
                    visible: screenRow.showOptions && !MConnectService.screenShareActive
                    Layout.fillWidth: true
                    Layout.preferredHeight: childrenRect.height
                    spacing: Theme.spacingS

                    Repeater {
                        model: [
                            { key: "smooth", label: "720p" },
                            { key: "balanced", label: "1280" },
                            { key: "native", label: "Native" }
                        ]
                        delegate: DButton {
                            buttonHeight: Theme.buttonHeightS
                            minimumWidth: 0
                            variant: MConnectService.screenPreset === modelData.key ? "tonal" : "outlined"
                            text: modelData.label
                            onClicked: MConnectService.screenPreset = modelData.key
                        }
                    }
                }

                Flow {
                    visible: screenRow.showOptions && !MConnectService.screenShareActive
                    Layout.fillWidth: true
                    Layout.preferredHeight: childrenRect.height
                    spacing: Theme.spacingS

                    Repeater {
                        model: [
                            { key: "audio", label: "Audio", active: MConnectService.screenAudio },
                            { key: "off", label: "Screen Off", active: MConnectService.screenTurnOff },
                            { key: "virtual", label: "Virtual", active: MConnectService.screenNewDisplay }
                        ]
                        delegate: DButton {
                            buttonHeight: Theme.buttonHeightS
                            minimumWidth: 0
                            variant: modelData.active ? "tonal" : "outlined"
                            text: modelData.label
                            onClicked: {
                                if (modelData.key === "audio") MConnectService.screenAudio = !MConnectService.screenAudio;
                                else if (modelData.key === "off") MConnectService.screenTurnOff = !MConnectService.screenTurnOff;
                                else if (modelData.key === "virtual") MConnectService.screenNewDisplay = !MConnectService.screenNewDisplay;
                            }
                        }
                    }
                }
            }
        }

        // Clipboard Sync Card
        Rectangle {
            Layout.fillWidth: true
            radius: Theme.cornerRadius
            implicitHeight: clipCol.implicitHeight + (Theme.spacingM * 2)
            color: root.rowColor
            border.color: Theme.outlineMedium
            border.width: Theme.outlineWidth

            ColumnLayout {
                id: clipCol
                anchors.fill: parent
                anchors.leftMargin: Theme.spacingL
                anchors.rightMargin: Theme.spacingL
                anchors.topMargin: Theme.spacingM
                anchors.bottomMargin: Theme.spacingM
                spacing: Theme.spacingXS

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "content_copy"
                        size: Theme.iconSizeSmall
                        color: MConnectService.connected ? Theme.primary : Theme.surfaceVariantText
                    }

                    StyledText {
                        text: "Clipboard Sync"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.Medium
                        color: Theme.surfaceText
                        elide: Text.ElideRight
                        Layout.fillWidth: true
                    }

                    StyledText {
                        text: {
                            if (!MConnectService.connected) return "Offline";
                            if (MConnectService.lastClipboardSnippet.length > 0) return "Active";
                            return "Ready";
                        }
                        font.pixelSize: Theme.fontSizeSmall
                        color: MConnectService.connected && MConnectService.lastClipboardSnippet.length > 0
                            ? Theme.primary
                            : Theme.surfaceVariantText
                    }
                }

                StyledText {
                    visible: MConnectService.lastClipboardSnippet.length > 0
                    text: "\"" + MConnectService.lastClipboardSnippet + "\""
                    font.pixelSize: Theme.fontSizeSmall
                    font.italic: true
                    color: Theme.surfaceVariantText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }
            }
        }
    }
}
