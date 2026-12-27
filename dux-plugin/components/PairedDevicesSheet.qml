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

    readonly property color rowColor: Theme.foregroundColor(Theme.chipSurface, Theme.isFloatingWindow(root))

    ColumnLayout {
        id: col
        anchors.fill: parent
        anchors.margins: Theme.spacingL
        spacing: Theme.spacingS

        RowLayout {
            Layout.fillWidth: true

            StyledText {
                text: "TRUSTED DEVICES (" + MConnectService.pairedDevices.length + ")"
                font.pixelSize: Theme.fontSizeSmall
                font.weight: Font.Bold
                color: Theme.surfaceVariantText
                Layout.fillWidth: true
            }

            DActionButton {
                iconName: "refresh"
                iconSize: Theme.iconSize
                iconColor: Theme.surfaceText
                buttonSize: Theme.minimumTouchTargetSize
                stateLayerInset: Theme.spacingS
                tooltipText: "Refresh trusted devices"
                Layout.alignment: Qt.AlignVCenter
                onClicked: MConnectService.refreshDevices()
            }
        }

        // List of paired devices
        Repeater {
            model: MConnectService.pairedDevices

            Rectangle {
                Layout.fillWidth: true
                height: Math.max(Theme.listItemTwoLineHeight + Theme.densityStepM, Theme.buttonHeightS + Theme.spacingM * 2)
                radius: Theme.cornerRadius
                color: root.rowColor

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: Theme.spacingL
                    anchors.rightMargin: Theme.spacingL
                    spacing: Theme.spacingS

                    DIcon {
                        name: "smartphone"
                        size: Theme.iconSizeSmall
                        color: Theme.primary
                    }

                    ColumnLayout {
                        Layout.fillWidth: true
                        spacing: Theme.spacingXS / 4

                        StyledText {
                            text: modelData.device_name || "Unknown Device"
                            font.pixelSize: Theme.fontSizeSmall
                            font.weight: Font.Medium
                            color: Theme.surfaceText
                            elide: Text.ElideRight
                            Layout.fillWidth: true
                        }

                        StyledText {
                            text: modelData.client_cert_fingerprint_sha256
                                ? "mTLS " + modelData.client_cert_fingerprint_sha256.substring(0, 17) + "…"
                                : (modelData.device_id || "").substring(0, 18) + "..."
                            font.pixelSize: Theme.fontSizeSmall
                            color: Theme.surfaceVariantText
                            elide: Text.ElideRight
                            Layout.fillWidth: true
                        }
                    }

                    DActionButton {
                        iconName: "delete"
                        iconSize: Theme.iconSize
                        iconColor: Theme.error
                        buttonSize: Theme.minimumTouchTargetSize
                        stateLayerInset: Theme.spacingS
                        tooltipText: "Revoke device"
                        Layout.alignment: Qt.AlignVCenter
                        onClicked: MConnectService.revokeDevice(modelData.device_id)
                    }
                }
            }
        }

        // Empty state
        StyledText {
            visible: MConnectService.pairedDevices.length === 0
            text: "No paired phones yet."
            font.pixelSize: Theme.fontSizeSmall
            color: Theme.surfaceVariantText
            Layout.alignment: Qt.AlignHCenter
        }

        // Action Buttons Row
        RowLayout {
            Layout.fillWidth: true
            spacing: Theme.spacingS

            DButton {
                Layout.fillWidth: true
                buttonHeight: Theme.buttonHeightS
                iconName: "qr_code_2"
                iconSize: Theme.iconSizeSmall
                text: "Pair New Phone"
                onClicked: MConnectService.startPairing(60)
            }

            DActionButton {
                iconName: "restart_alt"
                iconSize: Theme.iconSize
                iconColor: Theme.surfaceText
                buttonSize: Theme.minimumTouchTargetSize
                stateLayerInset: Theme.spacingS
                tooltipText: "Restart mconnect service"
                Layout.alignment: Qt.AlignVCenter
                onClicked: MConnectService.restartDaemon()
            }
        }
    }
}
