import QtQuick
import QtQuick.Layouts
import qs.Common
import qs.Widgets
import qs.DCommon.Widgets
import "../services"

Rectangle {
    id: root
    width: parent ? parent.width : 340
    implicitHeight: layout.implicitHeight + (Theme.spacingM * 2)
    radius: Theme.cornerRadius
    color: Theme.withAlpha(Theme.surfaceContainerHigh, 0.5)
    border.color: Theme.withAlpha(Theme.outline, 0.2)
    border.width: 1

    readonly property bool isConnected: MConnectService.connected
    readonly property bool isRunning: MConnectService.daemonRunning

    ColumnLayout {
        id: layout
        anchors.fill: parent
        anchors.margins: Theme.spacingM
        spacing: Theme.spacingS

        RowLayout {
            Layout.fillWidth: true
            spacing: Theme.spacingM

            // Icon with status badge
            Rectangle {
                width: Theme.iconSizeLarge + Theme.spacingM
                height: Theme.iconSizeLarge + Theme.spacingM
                radius: Theme.cornerRadius
                color: isConnected ? Theme.withAlpha(Theme.success, 0.15) : (isRunning ? Theme.withAlpha(Theme.primary, 0.15) : Theme.withAlpha(Theme.error, 0.15))
                border.color: isConnected ? Theme.withAlpha(Theme.success, 0.3) : Theme.withAlpha(Theme.outline, 0.2)
                border.width: 1

                DIcon {
                    anchors.centerIn: parent
                    name: isConnected ? "phonelink" : (isRunning ? "phonelink_off" : "error")
                    size: Theme.iconSize
                    color: isConnected ? Theme.success : (isRunning ? Theme.primary : Theme.error)
                }
            }

            // Text Info
            ColumnLayout {
                Layout.fillWidth: true
                spacing: Theme.spacingXS / 2

                StyledText {
                    text: isConnected ? MConnectService.clientName : (isRunning ? "MConnect Ready" : "Daemon Offline")
                    font.pixelSize: Theme.fontSizeMedium
                    font.weight: Font.DemiBold
                    color: Theme.surfaceText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }

                RowLayout {
                    spacing: Theme.spacingXS

                    Rectangle {
                        width: Theme.spacingS
                        height: Theme.spacingS
                        radius: Theme.cornerRadius
                        color: isConnected ? Theme.success : (isRunning ? Theme.surfaceVariantText : Theme.error)
                    }

                    StyledText {
                        text: isConnected ? ("Connected • " + MConnectService.clientIp) : (isRunning ? ("Listening on port " + MConnectService.port) : "mconnect.service stopped")
                        font.pixelSize: Theme.fontSizeSmall
                        color: Theme.surfaceVariantText
                    }
                }
            }
        }
    }
}
