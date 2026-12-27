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
    border.color: Theme.primary
    border.width: Theme.outlineWidth

    readonly property var pending: MConnectService.pendingPairing
    readonly property string deviceName: (pending && pending.device_name) ? pending.device_name : "Unknown Device"
    readonly property string clientIp: (pending && pending.ip) ? pending.ip : ""
    readonly property string requestId: (pending && pending.request_id) ? pending.request_id : ""

    ColumnLayout {
        id: col
        anchors.fill: parent
        anchors.margins: Theme.spacingL
        spacing: Theme.spacingS

        RowLayout {
            Layout.fillWidth: true
            spacing: Theme.spacingS

            Rectangle {
                width: Theme.iconSizeLarge
                height: Theme.iconSizeLarge
                radius: Theme.cornerRadius
                color: Theme.primaryContainer

                DIcon {
                    anchors.centerIn: parent
                    name: "smartphone"
                    size: Theme.iconSizeSmall
                    color: Theme.accentOnPrimaryContainer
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
                    font.pixelSize: Theme.fontSizeSmall
                    color: Theme.surfaceVariantText
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }
            }
        }

        RowLayout {
            Layout.fillWidth: true
            spacing: Theme.spacingS

            DButton {
                Layout.fillWidth: true
                buttonHeight: Theme.buttonHeightS
                variant: "outlined"
                text: "Reject"
                onClicked: MConnectService.denyPairing(root.requestId)
            }

            DButton {
                Layout.fillWidth: true
                buttonHeight: Theme.buttonHeightS
                variant: "filled"
                text: "Accept"
                onClicked: MConnectService.approvePairing(root.requestId)
            }
        }
    }
}
