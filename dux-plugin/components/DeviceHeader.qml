import QtQuick
import QtQuick.Layouts
import qs.Common
import qs.Widgets
import qs.DCommon.Widgets
import "../services"

Rectangle {
    id: root
    width: parent ? parent.width : Theme.listItemHeight * 6
    implicitHeight: layout.implicitHeight + (Theme.spacingL * 2)
    radius: Theme.cornerRadius
    color: Theme.foregroundColor(Theme.cardSurface, Theme.isFloatingWindow(root))
    border.color: Theme.outlineMedium
    border.width: Theme.outlineWidth

    readonly property bool isConnected: MConnectService.connected
    readonly property bool isRunning: MConnectService.daemonRunning
    readonly property color chipColor: Theme.foregroundColor(Theme.chipSurfaceNested, Theme.isFloatingWindow(root))

    ColumnLayout {
        id: layout
        anchors.fill: parent
        anchors.margins: Theme.spacingL
        spacing: Theme.spacingS

        RowLayout {
            Layout.fillWidth: true
            spacing: Theme.spacingM

            // Icon with status badge
            Rectangle {
                width: Theme.iconSizeLarge + Theme.spacingM
                height: Theme.iconSizeLarge + Theme.spacingM
                radius: Theme.cornerRadius
                color: isConnected ? Theme.primaryContainer : root.chipColor
                border.color: isConnected ? Theme.primary : Theme.outlineMedium
                border.width: Theme.outlineWidth

                DIcon {
                    anchors.centerIn: parent
                    name: isConnected ? "phonelink" : "phonelink_off"
                    size: Theme.iconSize
                    color: isConnected ? Theme.accentOnPrimaryContainer : Theme.surfaceVariantText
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
                        color: isConnected ? Theme.primary : Theme.surfaceVariantText
                    }

                    StyledText {
                        text: isConnected ? ("Connected • " + MConnectService.clientIp) : (isRunning ? ("Listening on port " + MConnectService.port) : "mconnect.service stopped")
                        font.pixelSize: Theme.fontSizeSmall
                        color: Theme.surfaceVariantText
                        elide: Text.ElideRight
                        Layout.fillWidth: true
                    }
                }
            }
        }
    }
}
