import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import "../components"

Item {
    id: root
    required property var controller
    signal playEpisode(string episodeKey)

    Flickable {
        anchors.fill: parent
        contentWidth: width
        contentHeight: col.implicitHeight + 60
        clip: true
        boundsBehavior: Flickable.StopAtBounds

        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        ColumnLayout {
            id: col
            width: parent.width - 88
            x: 44
            y: 88
            spacing: 20

            RowLayout {
                Layout.fillWidth: true
                ColumnLayout {
                    spacing: 4
                    Text {
                        text: "Downloads & Stream Cache"
                        font.family: Theme.fontDisplay
                        font.pixelSize: 28
                        font.weight: Font.Black
                        color: Theme.textPrimary
                    }
                    Text {
                        text: "Episodes stream into sparse files as you watch and automatically delete once finished."
                        font.family: Theme.fontFamily
                        font.pixelSize: 13
                        color: Theme.textSecondary
                    }
                }
                Item { Layout.fillWidth: true }
                Rectangle {
                    height: 34
                    width: usageTxt.implicitWidth + 24
                    radius: Theme.radiusPill
                    color: Theme.surface
                    border.color: Theme.border
                    Text {
                        id: usageTxt
                        anchors.centerIn: parent
                        text: "Disk used: " + (controller.cacheUsageLabel || "0 B")
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        font.weight: Font.DemiBold
                        color: Theme.textPrimary
                    }
                }
                Rectangle {
                    height: 34
                    width: clrTxt.implicitWidth + 28
                    radius: Theme.radiusSm
                    color: clrMa.containsMouse ? Theme.danger : Theme.surface
                    border.color: Theme.danger
                    border.width: 1
                    Text {
                        id: clrTxt
                        anchors.centerIn: parent
                        text: "Clear Cache"
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        font.weight: Font.Bold
                        color: clrMa.containsMouse ? "#FFFFFF" : Theme.danger
                    }
                    MouseArea {
                        id: clrMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: controller.clearCache()
                    }
                }
            }

            // Cache list
            Repeater {
                model: controller.downloads || []
                delegate: Rectangle {
                    required property var modelData
                    Layout.fillWidth: true
                    height: 112
                    radius: Theme.radiusMd
                    color: Theme.surface
                    border.color: modelData.is_active_playback ? Theme.accent : Theme.border
                    border.width: modelData.is_active_playback ? 1.5 : 1

                    ColumnLayout {
                        anchors.fill: parent
                        anchors.margins: 16
                        spacing: 10

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 10

                            Text {
                                Layout.fillWidth: true
                                text: modelData.title
                                font.family: Theme.fontFamily
                                font.pixelSize: 14
                                font.weight: Font.Bold
                                color: Theme.textPrimary
                                elide: Text.ElideRight
                            }

                            Rectangle {
                                height: 22
                                width: stLbl.implicitWidth + 14
                                radius: Theme.radiusPill
                                color: "#22FFFFFF"
                                Text {
                                    id: stLbl
                                    anchors.centerIn: parent
                                    text: {
                                        var pct = Math.round((modelData.progress || 0) * 100)
                                        if (modelData.complete) return "Cached 100%"
                                        if (modelData.status === "downloading") return "Downloading " + pct + "% · " + Theme.formatBytes(modelData.speed_bps) + "/s"
                                        if (modelData.status === "error") return "Error"
                                        return "Paused " + pct + "%"
                                    }
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 11
                                    font.weight: Font.DemiBold
                                    color: modelData.status === "error" ? Theme.danger : (modelData.complete ? Theme.dubOnePace : Theme.dubMuhnPace)
                                }
                            }
                        }

                        // Sparse chunk map visualizer
                        ChunkBar {
                            Layout.fillWidth: true
                            Layout.preferredHeight: 8
                            ranges: modelData.ranges || []
                            fillColor: modelData.complete ? Theme.dubOnePace : Theme.dubMuhnPace
                        }

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 10
                            Text {
                                text: Theme.formatBytes(modelData.downloaded_bytes) + " / " + Theme.formatBytes(modelData.total_size)
                                      + (modelData.source === "muhn" ? "  •  Muhn Pace" : "  •  One Pace")
                                      + (modelData.error ? ("  •  " + modelData.error) : "")
                                font.family: Theme.fontFamily
                                font.pixelSize: 11
                                color: modelData.error ? Theme.danger : Theme.textSecondary
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }

                            Rectangle {
                                height: 28; width: 64; radius: 5
                                color: Theme.accent
                                Text { anchors.centerIn: parent; text: "Watch"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Bold; color: "#FFFFFF" }
                                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: root.playEpisode(modelData.episode_key) }
                            }

                            Rectangle {
                                visible: !modelData.complete
                                height: 28; width: 72; radius: 5
                                color: Theme.surfaceActive
                                Text {
                                    anchors.centerIn: parent
                                    text: modelData.status === "downloading" ? "Pause" : "Resume"
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 11
                                    font.weight: Font.DemiBold
                                    color: Theme.textPrimary
                                }
                                MouseArea {
                                    anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                                    onClicked: {
                                        if (modelData.status === "downloading") controller.pauseDownload(modelData.episode_key)
                                        else controller.resumeDownload(modelData.episode_key)
                                    }
                                }
                            }

                            Rectangle {
                                height: 28; width: 64; radius: 5
                                color: "#22EF4444"
                                border.color: Theme.danger
                                border.width: 1
                                Text { anchors.centerIn: parent; text: "Delete"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: Theme.danger }
                                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.deleteDownload(modelData.episode_key) }
                            }
                        }
                    }
                }
            }

            Rectangle {
                visible: (controller.downloads || []).length === 0
                Layout.fillWidth: true
                height: 180
                radius: Theme.radiusMd
                color: Theme.surface
                border.color: Theme.border
                ColumnLayout {
                    anchors.centerIn: parent
                    spacing: 8
                    Icon { Layout.alignment: Qt.AlignHCenter; name: "download"; size: 32; color: Theme.textMuted }
                    Text {
                        Layout.alignment: Qt.AlignHCenter
                        text: "No cached episodes right now"
                        font.family: Theme.fontFamily
                        font.pixelSize: 15
                        font.weight: Font.Bold
                        color: Theme.textSecondary
                    }
                    Text {
                        Layout.alignment: Qt.AlignHCenter
                        text: "Start watching any episode and its chunks will appear here live."
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        color: Theme.textMuted
                    }
                }
            }
        }
    }
}
