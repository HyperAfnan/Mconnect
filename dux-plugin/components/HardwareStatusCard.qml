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
            height: 38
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
                    size: 18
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
                    radius: 4
                    color: MConnectService.cameraActive ? Theme.success : Theme.withAlpha(Theme.surfaceVariantText, 0.2)
                    implicitWidth: camText.implicitWidth + 12
                    implicitHeight: 20

                    StyledText {
                        id: camText
                        anchors.centerIn: parent
                        text: MConnectService.cameraActive ? "LIVE 1080p" : "STANDBY"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        font.weight: Font.Bold
                        color: MConnectService.cameraActive ? Theme.surface : Theme.surfaceVariantText
                    }
                }
            }
        }

        // Phone Microphone Row
        Rectangle {
            Layout.fillWidth: true
            height: 38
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
                    size: 18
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
                    radius: 4
                    color: MConnectService.micActive ? Theme.success : Theme.withAlpha(Theme.surfaceVariantText, 0.2)
                    implicitWidth: micText.implicitWidth + 12
                    implicitHeight: 20

                    StyledText {
                        id: micText
                        anchors.centerIn: parent
                        text: MConnectService.micActive ? "ACTIVE" : "OFF"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        font.weight: Font.Bold
                        color: MConnectService.micActive ? Theme.surface : Theme.surfaceVariantText
                    }
                }
            }
        }

        // Wireless ADB Row
        Rectangle {
            id: adbRow
            readonly property bool isBusy: MConnectService.adbState === "enabling"
                || MConnectService.adbState === "discovering"
                || MConnectService.adbState === "connecting"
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
                spacing: 4

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "developer_mode"
                        size: 18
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
                        radius: 4
                        color: {
                            if (MConnectService.adbConnected) return Theme.success;
                            if (adbRow.isBusy || adbRow.isWarn) return Theme.warning;
                            if (adbRow.isErr) return Theme.error;
                            return Theme.withAlpha(Theme.surfaceVariantText, 0.2);
                        }
                        implicitWidth: adbBadgeText.implicitWidth + 12
                        implicitHeight: 20

                        StyledText {
                            id: adbBadgeText
                            anchors.centerIn: parent
                            text: {
                                if (MConnectService.adbConnected) return "CONNECTED";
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
                        radius: 4
                        color: MConnectService.adbConnected
                            ? Theme.withAlpha(Theme.error, 0.16)
                            : Theme.withAlpha(Theme.primary, 0.18)
                        implicitWidth: adbActionText.implicitWidth + 14
                        implicitHeight: 22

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
                            cursorShape: Qt.PointingHandCursor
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

            ColumnLayout {
                id: screenCol
                anchors.fill: parent
                anchors.margins: Theme.spacingS
                spacing: 4

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "screen_share"
                        size: 18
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
                        radius: 4
                        color: {
                            if (MConnectService.screenShareActive) return Theme.success;
                            if (screenRow.isBusy) return Theme.warning;
                            if (screenRow.isErr) return Theme.error;
                            return Theme.withAlpha(Theme.surfaceVariantText, 0.2);
                        }
                        implicitWidth: screenBadgeText.implicitWidth + 12
                        implicitHeight: 20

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
                        visible: MConnectService.connected || MConnectService.screenShareActive
                        enabled: !screenRow.isBusy
                        radius: 4
                        color: MConnectService.screenShareActive
                            ? Theme.withAlpha(Theme.error, 0.16)
                            : Theme.withAlpha(Theme.primary, 0.18)
                        implicitWidth: screenActionText.implicitWidth + 14
                        implicitHeight: 22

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
                            cursorShape: Qt.PointingHandCursor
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
                spacing: 4

                RowLayout {
                    Layout.fillWidth: true
                    spacing: Theme.spacingS

                    DIcon {
                        name: "content_copy"
                        size: 16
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
                        text: "Synced"
                        font.pixelSize: Theme.fontSizeSmall - 2
                        color: Theme.primary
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
