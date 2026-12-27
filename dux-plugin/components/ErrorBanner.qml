import QtQuick
import QtQuick.Layouts
import qs.Common
import qs.Widgets
import qs.DCommon.Widgets
import "../services"

Rectangle {
    id: root
    visible: MConnectService.hasError
    width: parent ? parent.width : 340
    implicitHeight: row.implicitHeight + (Theme.spacingS * 2)
    radius: Theme.cornerRadius
    color: Theme.withAlpha(Theme.error, 0.14)
    border.color: Theme.withAlpha(Theme.error, 0.45)
    border.width: 1

    RowLayout {
        id: row
        anchors.fill: parent
        anchors.margins: Theme.spacingS
        spacing: Theme.spacingS

        DIcon {
            name: "error_outline"
            size: Theme.iconSizeSmall
            color: Theme.error
            Layout.alignment: Qt.AlignTop
            Layout.topMargin: Theme.spacingXS / 4
        }

        ColumnLayout {
            Layout.fillWidth: true
            spacing: Theme.spacingXS / 2

            StyledText {
                text: MConnectService.lastErrorAction || "Command failed"
                font.pixelSize: Theme.fontSizeSmall
                font.weight: Font.Bold
                color: Theme.error
                Layout.fillWidth: true
                elide: Text.ElideRight
            }

            StyledText {
                text: MConnectService.lastError
                font.pixelSize: Theme.fontSizeSmall - 1
                color: Theme.surfaceText
                wrapMode: Text.Wrap
                maximumLineCount: 3
                elide: Text.ElideRight
                Layout.fillWidth: true
            }
        }

        Rectangle {
            width: Theme.iconSize
            height: Theme.iconSize
            radius: Theme.cornerRadius
            color: dismissMouse.containsMouse ? Theme.withAlpha(Theme.error, 0.22) : "transparent"
            Layout.alignment: Qt.AlignTop

            DIcon {
                anchors.centerIn: parent
                name: "close"
                size: Theme.iconSizeSmall
                color: Theme.error
            }

            MouseArea {
                id: dismissMouse
                anchors.fill: parent
                hoverEnabled: true
                cursorShape: Qt.PointingHandCursor
                onClicked: MConnectService.clearError()
            }
        }
    }
}
