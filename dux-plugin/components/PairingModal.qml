import QtQuick
import QtQuick.Layouts
import qs.Common
import qs.Widgets
import qs.DCommon.Widgets
import "../services"

Rectangle {
    id: root
    width: parent ? parent.width : 340
    implicitHeight: col.implicitHeight + (Theme.spacingL * 2)
    radius: Theme.cornerRadius
    color: Theme.foregroundColor(Theme.cardSurface, Theme.isFloatingWindow(root))
    border.color: Theme.primary
    border.width: 1

    readonly property real qrBoxSize: Theme.spacingXL * 7 + Theme.spacingM
    readonly property real qrImageSize: qrBoxSize - Theme.spacingM
    readonly property color chipColor: Theme.foregroundColor(Theme.chipSurfaceNested, Theme.isFloatingWindow(root))

    ColumnLayout {
        id: col
        anchors.fill: parent
        anchors.margins: Theme.spacingL
        spacing: Theme.spacingS

        RowLayout {
            Layout.fillWidth: true

            StyledText {
                text: "Pair MConnect Android App"
                font.pixelSize: Theme.fontSizeMedium
                font.weight: Font.Bold
                color: Theme.surfaceText
                Layout.fillWidth: true
            }

            DActionButton {
                iconName: "close"
                iconSize: Theme.iconSize
                iconColor: Theme.surfaceText
                buttonSize: Theme.minimumTouchTargetSize
                stateLayerInset: Theme.spacingS
                tooltipText: "Cancel pairing"
                Layout.alignment: Qt.AlignVCenter
                onClicked: MConnectService.cancelPairing()
            }
        }

        StyledText {
            text: "Open MConnect on your phone, tap 'Scan QR Code', and point the camera here."
            font.pixelSize: Theme.fontSizeSmall
            color: Theme.surfaceVariantText
            wrapMode: Text.WordWrap
            Layout.fillWidth: true
        }

        // QR Code Box
        Rectangle {
            Layout.alignment: Qt.AlignHCenter
            width: root.qrBoxSize
            height: root.qrBoxSize
            radius: Theme.cornerRadius
            color: root.chipColor
            border.color: Theme.outlineMedium
            border.width: 1

            Image {
                anchors.centerIn: parent
                width: root.qrImageSize
                height: root.qrImageSize
                source: MConnectService.qrImageReady ? ("file://" + MConnectService.qrImagePath) : ""
                cache: false
                fillMode: Image.PreserveAspectFit
                smooth: false

                DIcon {
                    anchors.centerIn: parent
                    name: "sync"
                    size: Theme.iconSizeLarge
                    color: Theme.primary
                    visible: MConnectService.isPairing && !MConnectService.qrImageReady
                    RotationAnimator on rotation {
                        from: 0
                        to: 360
                        duration: 1000
                        loops: Animation.Infinite
                        running: MConnectService.isPairing && !MConnectService.qrImageReady && !Theme.reduceMotion
                    }
                }
            }
        }

        // Countdown & Status
        RowLayout {
            Layout.alignment: Qt.AlignHCenter
            spacing: Theme.spacingXS

            Rectangle {
                width: Theme.spacingS
                height: Theme.spacingS
                radius: Theme.cornerRadius
                color: Theme.primary
            }

            StyledText {
                text: "Token expires in " + MConnectService.pairingRemainingSecs + "s"
                font.pixelSize: Theme.fontSizeSmall
                color: Theme.surfaceVariantText
            }
        }

        // Cancel Button
        DButton {
            Layout.fillWidth: true
            buttonHeight: Theme.buttonHeightS
            variant: "outlined"
            text: "Cancel"
            onClicked: MConnectService.cancelPairing()
        }
    }
}
