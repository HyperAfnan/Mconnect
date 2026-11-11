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
