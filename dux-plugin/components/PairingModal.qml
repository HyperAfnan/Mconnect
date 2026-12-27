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
    color: Theme.withAlpha(Theme.surfaceContainerHigh, 0.95)
    border.color: Theme.primary
    border.width: 1

    property int remainingSecs: 60
    readonly property real qrBoxSize: Theme.spacingXL * 7 + Theme.spacingM
    readonly property real qrImageSize: qrBoxSize - Theme.spacingM

    Timer {
        id: countdownTimer
        interval: 1000
        repeat: true
        running: MConnectService.isPairing
        onTriggered: {
            if (root.remainingSecs > 0) {
                root.remainingSecs -= 1;
            } else {
                MConnectService.cancelPairing();
            }
        }
    }

    Connections {
        target: MConnectService
        function onIsPairingChanged() {
            if (MConnectService.isPairing) {
                root.remainingSecs = 60;
            }
        }
        function onConnectedChanged() {
            if (MConnectService.connected && MConnectService.isPairing) {
                successTimer.start();
            }
        }
    }

    Timer {
        id: successTimer
        interval: 1500
        repeat: false
        onTriggered: MConnectService.cancelPairing()
    }

    ColumnLayout {
        id: col
        anchors.fill: parent
        anchors.margins: Theme.spacingM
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

            Rectangle {
                width: Theme.iconSize
                height: Theme.iconSize
                radius: width / 2
                color: Theme.withAlpha(Theme.surfaceVariantText, 0.2)

                DIcon {
                    anchors.centerIn: parent
                    name: "close"
                    size: Theme.iconSizeSmall
                    color: Theme.surfaceText
                }

                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: MConnectService.cancelPairing()
                }
            }
        }

        StyledText {
            text: "Open MConnect on your phone, tap 'Scan QR Code', and point the camera here."
            font.pixelSize: Theme.fontSizeSmall - 1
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
            color: Theme.surface
            border.color: Theme.withAlpha(Theme.outline, 0.3)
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
                        running: MConnectService.isPairing && !MConnectService.qrImageReady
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
                text: "Token expires in " + root.remainingSecs + "s"
                font.pixelSize: Theme.fontSizeSmall
                color: Theme.surfaceVariantText
            }
        }

        // Cancel Button
        Rectangle {
            Layout.fillWidth: true
            height: Theme.iconSizeLarge
            radius: Theme.cornerRadius
            color: Theme.withAlpha(Theme.surface, 0.6)
            border.color: Theme.withAlpha(Theme.outline, 0.2)

            StyledText {
                anchors.centerIn: parent
                text: "Cancel"
                font.pixelSize: Theme.fontSizeSmall
                font.weight: Font.Medium
                color: Theme.surfaceText
            }

            MouseArea {
                anchors.fill: parent
                cursorShape: Qt.PointingHandCursor
                onClicked: MConnectService.cancelPairing()
            }
        }
    }
}
