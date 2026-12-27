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
    readonly property real actionHeight: Theme.iconSizeLarge + Theme.spacingXS / 2

    ColumnLayout {
        id: col
        anchors.fill: parent
        anchors.margins: Theme.spacingM
        spacing: Theme.spacingS

        RowLayout {
            Layout.fillWidth: true

            StyledText {
                text: "TRUSTED DEVICES (" + MConnectService.pairedDevices.length + ")"
                font.pixelSize: Theme.fontSizeSmall - 1
                font.weight: Font.Bold
                color: Theme.surfaceVariantText
                Layout.fillWidth: true
            }

            Rectangle {
                width: Theme.iconSize
                height: Theme.iconSize
                radius: width / 2
                color: Theme.withAlpha(Theme.primary, 0.15)

                DIcon {
                    anchors.centerIn: parent
                    name: "refresh"
                    size: Theme.iconSizeSmall
                    color: Theme.primary
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: MConnectService.refreshDevices()
                }
            }
        }

        // List of paired devices
        Repeater {
            model: MConnectService.pairedDevices

            Rectangle {
                Layout.fillWidth: true
                height: Theme.fieldHeight
                radius: Theme.cornerRadius
                color: Theme.withAlpha(Theme.surface, 0.4)

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: Theme.spacingM
                    anchors.rightMargin: Theme.spacingM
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
                            font.pixelSize: Theme.fontSizeSmall - 3
                            color: Theme.surfaceVariantText
                        }
                    }

                    Rectangle {
                        width: Theme.iconSize
                        height: Theme.iconSize
                        radius: width / 2
                        color: Theme.withAlpha(Theme.error, 0.12)

                        DIcon {
                            anchors.centerIn: parent
                            name: "delete"
                            size: Theme.iconSizeSmall
                            color: Theme.error
                        }

                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: MConnectService.revokeDevice(modelData.device_id)
                        }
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

            Rectangle {
                Layout.fillWidth: true
                height: root.actionHeight
                radius: Theme.cornerRadius
                color: Theme.withAlpha(Theme.primary, 0.15)
                border.color: Theme.withAlpha(Theme.primary, 0.3)
                border.width: 1

                RowLayout {
                    anchors.centerIn: parent
                    spacing: Theme.spacingXS

                    DIcon {
                        name: "qr_code_2"
                        size: Theme.iconSizeSmall
                        color: Theme.primary
                    }

                    StyledText {
                        text: "Pair New Phone"
                        font.pixelSize: Theme.fontSizeSmall
                        font.weight: Font.DemiBold
                        color: Theme.primary
                    }
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: MConnectService.startPairing(60)
                }
            }

            Rectangle {
                width: root.actionHeight
                height: root.actionHeight
                radius: Theme.cornerRadius
                color: Theme.withAlpha(Theme.surfaceVariantText, 0.12)

                DIcon {
                    anchors.centerIn: parent
                    name: "restart_alt"
                    size: Theme.iconSizeSmall
                    color: Theme.surfaceVariantText
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: MConnectService.restartDaemon()
                }
            }
        }
    }
}
