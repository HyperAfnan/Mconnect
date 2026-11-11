import QtQuick
import qs.Common
import qs.Widgets
import qs.Modules.Plugins

PluginSettings {
    id: root
    pluginId: "mconnect"

    StyledText {
        width: parent.width
        text: "MConnect Settings"
        font.pixelSize: Theme.fontSizeLarge
        font.weight: Font.Bold
        color: Theme.surfaceText
    }

    StyledText {
        width: parent.width
        text: "Configure the DankBar widget and desktop companion behavior for MConnect."
        font.pixelSize: Theme.fontSizeSmall
        color: Theme.surfaceVariantText
        wrapMode: Text.WordWrap
    }

    ToggleSetting {
        settingKey: "showDeviceNameInBar"
        label: "Show Device Name in Bar"
        description: "Display the connected phone model name (e.g. realme RMX3868) next to the icon in the bar"
        defaultValue: true
    }

    ToggleSetting {
        settingKey: "hideWhenOffline"
        label: "Hide When Disconnected"
        description: "Only show the DankBar pill when an Android device is actively connected"
        defaultValue: false
    }
}
