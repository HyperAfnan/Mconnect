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
    color: Theme.withAlpha(Theme.surfaceContainerHigh, 0.9)
    border.color: Theme.primary
    border.width: 1

    readonly property var pending: MConnectService.pendingPairing
    readonly property string deviceName: (pending && pending.device_name) ? pending.device_name : "Unknown Device"
    readonly property string clientIp: (pending && pending.ip) ? pending.ip : ""
    readonly property string requestId: (pending && pending.request_id) ? pending.request_id : ""
    readonly property real actionHeight: Theme.iconSizeLarge + Theme.spacingXS / 2

    ColumnLayout {
        id: col
        anchors.fill: parent
        anchors.margins: Theme.spacingM
        spacing: Theme.spacingS

        RowLayout {
            Layout.fillWidth: true
            spacing: Theme.spacingS

            Rectangle {
                width: Theme.iconSizeLarge
                height: Theme.iconSizeLarge
                radius: Theme.cornerRadius
                color: Theme.withAlpha(Theme.primary, 0.16)

                DIcon {
                    anchors.centerIn: parent
                    name: "smartphone"
                    size: Theme.iconSizeSmall
                    color: Theme.primary
                }
            }

            ColumnLayout {
                Layout.fillWidth: true
                spacing: Theme.spacingXS / 4

                StyledText {
                    text: "Pairing Request"
                    font.pixelSize: Theme.fontSizeMedium
                    font.weight: Font.Bold
                    color: Theme.surfaceText
                    Layout.fillWidth: true
                }

                StyledText {
                    text: root.clientIp.length > 0 ? (root.deviceName + " • " + root.clientIp) : root.deviceName
                    font.pixelSize: Theme.fontSizeSmall - 1
                    color: Theme.surfaceVariantText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }
            }
        }

        RowLayout {
            Layout.fillWidth: true
            spacing: Theme.spacingS

            Rectangle {
                Layout.fillWidth: true
                height: root.actionHeight
                radius: Theme.cornerRadius
                color: Theme.withAlpha(Theme.error, 0.14)
                border.color: Theme.withAlpha(Theme.error, 0.35)
                border.width: 1

                StyledText {
                    anchors.centerIn: parent
                    text: "Reject"
                    font.pixelSize: Theme.fontSizeSmall
                    font.weight: Font.DemiBold
                    color: Theme.error
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: MConnectService.denyPairing(root.requestId)
                }
            }

            Rectangle {
                Layout.fillWidth: true
                height: root.actionHeight
                radius: Theme.cornerRadius
                color: Theme.success

                StyledText {
                    anchors.centerIn: parent
                    text: "Accept"
                    font.pixelSize: Theme.fontSizeSmall
                    font.weight: Font.DemiBold
                    color: Theme.surface
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: MConnectService.approvePairing(root.requestId)
                }
            }
        }
    }
}
