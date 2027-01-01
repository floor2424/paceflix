import QtQuick
import QtQuick.Layouts
import "."

Rectangle {
    id: root
    property var ep: ({})
    signal playClicked(string episodeKey)
    signal watchedToggled(string episodeKey)
    signal pinToggled(string episodeKey)
    signal preloadClicked(string episodeKey)
    signal deleteClicked(string episodeKey)

    height: 108
    radius: Theme.radiusMd
    color: rowMouse.containsMouse ? Theme.surfaceHover : Theme.surface
    border.color: rowMouse.containsMouse ? Theme.borderStrong : Theme.border
    border.width: 1

    Behavior on color { ColorAnimation { duration: 120 } }

    RowLayout {
        anchors.fill: parent
        anchors.margins: 10
        spacing: 14

        // Episode thumbnail
        Item {
            Layout.preferredWidth: 162
            Layout.fillHeight: true

            Rectangle {
                anchors.fill: parent
                radius: Theme.radiusSm
                color: "#121217"
                clip: true

                Image {
                    id: thumb
                    anchors.fill: parent
                    source: (root.ep && root.ep.still_local) ? root.ep.still_local : ""
                    fillMode: Image.PreserveAspectCrop
                    asynchronous: true
                    smooth: true
                    visible: status === Image.Ready
                }

                Rectangle {
                    anchors.fill: parent
                    visible: thumb.status !== Image.Ready
                    gradient: Gradient {
                        GradientStop { position: 0.0; color: "#20202A" }
                        GradientStop { position: 1.0; color: "#14141A" }
                    }
                    Text {
                        anchors.left: parent.left
                        anchors.top: parent.top
                        anchors.margins: 8
                        text: root.ep ? ("EP " + root.ep.episode_num) : ""
                        font.family: Theme.fontDisplay
                        font.pixelSize: 11
                        font.weight: Font.Bold
                        color: "#99FFFFFF"
                    }
                }

                // Hover play button
                Rectangle {
                    anchors.fill: parent
                    color: rowMouse.containsMouse ? "#80000000" : "#22000000"
                    Behavior on color { ColorAnimation { duration: 120 } }
                    Rectangle {
                        anchors.centerIn: parent
                        width: 40
                        height: 40
                        radius: 20
                        color: rowMouse.containsMouse ? Theme.accent : "#AA000000"
                        border.color: "#AAFFFFFF"
                        border.width: 1.5
                        Icon {
                            anchors.centerIn: parent
                            anchors.horizontalCenterOffset: 2
                            name: "play"
                            size: 16
                            color: "#FFFFFF"
                        }
                    }
                }

                // Progress bar along thumbnail bottom
                Rectangle {
                    anchors.left: parent.left
                    anchors.right: parent.right
                    anchors.bottom: parent.bottom
                    height: 3.5
                    color: "#44FFFFFF"
                    visible: root.ep && (root.ep.progress_fraction || 0) > 0
                    Rectangle {
                        height: parent.height
                        width: parent.width * Math.min(1, root.ep ? (root.ep.progress_fraction || 0) : 0)
                        color: (root.ep && root.ep.completed) ? Theme.dubOnePace : Theme.accent
                    }
                }
            }

            MouseArea {
                anchors.fill: parent
                cursorShape: Qt.PointingHandCursor
                onClicked: if (root.ep && root.ep.episode_key) root.playClicked(root.ep.episode_key)
            }
        }

        // Metadata
        ColumnLayout {
            Layout.fillWidth: true
            Layout.fillHeight: true
            spacing: 4

            RowLayout {
                Layout.fillWidth: true
                spacing: 8

                Text {
                    text: root.ep ? ("Ep " + root.ep.episode_num) : ""
                    font.family: Theme.fontFamily
                    font.pixelSize: 12
                    font.weight: Font.Bold
                    color: Theme.accent
                }

                Text {
                    Layout.fillWidth: true
                    text: (root.ep && root.ep.title) ? root.ep.title : ""
                    font.family: Theme.fontFamily
                    font.pixelSize: 14
                    font.weight: Font.Bold
                    color: (root.ep && root.ep.completed) ? Theme.textSecondary : Theme.textPrimary
                    elide: Text.ElideRight
                }
            }

            Text {
                Layout.fillWidth: true
                text: (root.ep && root.ep.description) ? root.ep.description : ""
                font.family: Theme.fontFamily
                font.pixelSize: 12
                color: Theme.textMuted
                maximumLineCount: 2
                wrapMode: Text.WordWrap
                elide: Text.ElideRight
            }

            Item { Layout.fillHeight: true }

            RowLayout {
                Layout.fillWidth: true
                spacing: 8

                // Source badge
                Rectangle {
                    height: 20
                    width: srcTxt.implicitWidth + 12
                    radius: Theme.radiusPill
                    color: "#22FFFFFF"
                    border.color: {
                        if (!root.ep) return Theme.border
                        if (root.ep.source === "muhn") return Theme.dubMuhnPace
                        if (root.ep.is_dub) return Theme.dubOnePace
                        return Theme.subAmber
                    }
                    border.width: 1
                    Text {
                        id: srcTxt
                        anchors.centerIn: parent
                        text: (root.ep && root.ep.source_label) ? root.ep.source_label : ""
                        font.family: Theme.fontFamily
                        font.pixelSize: 10
                        font.weight: Font.Bold
                        color: {
                            if (!root.ep) return Theme.textSecondary
                            if (root.ep.source === "muhn") return Theme.dubMuhnPace
                            if (root.ep.is_dub) return Theme.dubOnePace
                            return Theme.subAmber
                        }
                    }
                }

                // Resolution badge
                Rectangle {
                    visible: root.ep && (root.ep.resolution || 0) > 0
                    height: 20
                    width: resTxt.implicitWidth + 10
                    radius: 4
                    color: "#18FFFFFF"
                    Text {
                        id: resTxt
                        anchors.centerIn: parent
                        text: root.ep ? (root.ep.resolution + "p") : ""
                        font.family: Theme.fontFamily
                        font.pixelSize: 10
                        font.weight: Font.DemiBold
                        color: Theme.textSecondary
                    }
                }

                // Remaining / Duration
                Text {
                    text: (root.ep && root.ep.remaining_label) ? root.ep.remaining_label : ""
                    font.family: Theme.fontFamily
                    font.pixelSize: 11
                    color: Theme.textSecondary
                }

                // Cached status chip
                Rectangle {
                    visible: root.ep && root.ep.download_status && root.ep.download_status !== "none"
                    height: 20
                    width: dlTxt.implicitWidth + 12
                    radius: Theme.radiusPill
                    color: "#2210B981"
                    Text {
                        id: dlTxt
                        anchors.centerIn: parent
                        text: {
                            if (!root.ep) return ""
                            var pct = Math.round((root.ep.download_progress || 0) * 100)
                            if (root.ep.download_status === "completed") return "Cached 100%"
                            if (root.ep.download_status === "downloading") return "Downloading " + pct + "%"
                            return "Cached " + pct + "%"
                        }
                        font.family: Theme.fontFamily
                        font.pixelSize: 10
                        font.weight: Font.DemiBold
                        color: Theme.dubOnePace
                    }
                }

                Item { Layout.fillWidth: true }
            }
        }

        // Action buttons
        RowLayout {
            Layout.alignment: Qt.AlignVCenter
            spacing: 6

            // Pin (keep from auto-delete)
            Rectangle {
                width: 34
                height: 34
                radius: 17
                color: (root.ep && root.ep.is_pinned) ? "#33F59E0B" : (pinMa.containsMouse ? Theme.surfaceActive : "transparent")
                border.color: (root.ep && root.ep.is_pinned) ? Theme.subAmber : "transparent"
                border.width: 1
                Icon {
                    anchors.centerIn: parent
                    name: "pin"
                    size: 16
                    color: (root.ep && root.ep.is_pinned) ? Theme.subAmber : Theme.textSecondary
                }
                MouseArea {
                    id: pinMa
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: if (root.ep) root.pinToggled(root.ep.episode_key)
                }
            }

            // Preload or Delete cached file
            Rectangle {
                width: 34
                height: 34
                radius: 17
                color: dlMa.containsMouse ? Theme.surfaceActive : "transparent"
                readonly property bool hasCache: root.ep && root.ep.download_status && root.ep.download_status !== "none"
                Icon {
                    anchors.centerIn: parent
                    name: parent.hasCache ? "trash" : "download"
                    size: 16
                    color: parent.hasCache ? Theme.danger : Theme.textSecondary
                }
                MouseArea {
                    id: dlMa
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: {
                        if (!root.ep) return
                        if (parent.hasCache) root.deleteClicked(root.ep.episode_key)
                        else root.preloadClicked(root.ep.episode_key)
                    }
                }
            }

            // Watched checkmark toggle
            Rectangle {
                width: 34
                height: 34
                radius: 17
                color: (root.ep && root.ep.completed) ? "#3310B981" : (watchMa.containsMouse ? Theme.surfaceActive : "transparent")
                border.color: (root.ep && root.ep.completed) ? Theme.dubOnePace : "transparent"
                border.width: 1
                Icon {
                    anchors.centerIn: parent
                    name: (root.ep && root.ep.completed) ? "check-circle" : "check"
                    size: 17
                    color: (root.ep && root.ep.completed) ? Theme.dubOnePace : Theme.textSecondary
                }
                MouseArea {
                    id: watchMa
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: if (root.ep) root.watchedToggled(root.ep.episode_key)
                }
            }
        }
    }

    MouseArea {
        id: rowMouse
        anchors.fill: parent
        hoverEnabled: true
        propagateComposedEvents: true
        acceptedButtons: Qt.NoButton
    }
}
