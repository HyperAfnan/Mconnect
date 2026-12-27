import QtQuick
import QtQuick.Layouts
import qs.Common
import qs.Widgets
import qs.DCommon.Widgets
import "../services"

Rectangle {
    id: root
    visible: MConnectService.hasError
    width: parent ? parent.width : Theme.listItemHeight * 6
    implicitHeight: row.implicitHeight + (Theme.spacingL * 2)
    radius: Theme.cornerRadius
    color: Theme.errorContainer
    border.color: Theme.error
    border.width: Theme.outlineWidth

    RowLayout {
        id: row
        anchors.fill: parent
        anchors.margins: Theme.spacingL
        spacing: Theme.spacingS

        DIcon {
            name: "error_outline"
            size: Theme.iconSizeSmall
            color: Theme.onErrorContainer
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
                color: Theme.onErrorContainer
                Layout.fillWidth: true
                elide: Text.ElideRight
            }

            StyledText {
                text: MConnectService.lastError
                font.pixelSize: Theme.fontSizeSmall
                color: Theme.onErrorContainer
                wrapMode: Text.Wrap
                maximumLineCount: 3
                elide: Text.ElideRight
                Layout.fillWidth: true
            }
        }

        DActionButton {
            iconName: "close"
            iconSize: Theme.iconSize
            iconColor: Theme.onErrorContainer
            buttonSize: Theme.minimumTouchTargetSize
            stateLayerInset: Theme.spacingS
            tooltipText: "Dismiss error"
            Layout.alignment: Qt.AlignTop
            onClicked: MConnectService.clearError()
        }
    }
}
