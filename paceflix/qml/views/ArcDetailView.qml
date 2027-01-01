import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import "../components"

Item {
    id: root
    required property var controller
    signal backRequested()
    signal playEpisode(string episodeKey)

    readonly property var arc: controller.selectedArc || ({})
    readonly property var episodes: arc.episodes || []
    readonly property var skipRule: arc.skip_rule || ({})
    property bool showSkipEditor: false

    Flickable {
        id: flick
        anchors.fill: parent
        contentWidth: width
        contentHeight: col.implicitHeight + 56
        clip: true
        boundsBehavior: Flickable.StopAtBounds

        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        ColumnLayout {
            id: col
            width: flick.width
            spacing: 22

            // ==================== ARC BACKDROP HEADER ====================
            Item {
                Layout.fillWidth: true
                Layout.preferredHeight: 330

                Image {
                    id: bg
                    anchors.fill: parent
                    source: root.arc.backdrop_local || ""
                    fillMode: Image.PreserveAspectCrop
                    asynchronous: true
                    smooth: true
                    visible: status === Image.Ready
                }
                Rectangle {
                    anchors.fill: parent
                    visible: bg.status !== Image.Ready
                    gradient: Gradient {
                        orientation: Gradient.Horizontal
                        GradientStop { position: 0.0; color: "#1A1A22" }
                        GradientStop { position: 1.0; color: "#2A141C" }
                    }
                }
                Rectangle {
                    anchors.fill: parent
                    gradient: Gradient {
                        orientation: Gradient.Horizontal
                        GradientStop { position: 0.0; color: "#F20E0E11" }
                        GradientStop { position: 0.55; color: "#A80E0E11" }
                        GradientStop { position: 1.0; color: "#330E0E11" }
                    }
                }
                Rectangle {
                    anchors.left: parent.left
                    anchors.right: parent.right
                    anchors.bottom: parent.bottom
                    height: 150
                    gradient: Gradient {
                        GradientStop { position: 0.0; color: "#000E0E11" }
                        GradientStop { position: 1.0; color: Theme.bg }
                    }
                }

                // Back button
                Rectangle {
                    anchors.left: parent.left
                    anchors.top: parent.top
                    anchors.leftMargin: 36
                    anchors.topMargin: 72
                    height: 36
                    width: backRow.implicitWidth + 24
                    radius: Theme.radiusPill
                    color: backMa.containsMouse ? "#55FFFFFF" : "#33000000"
                    border.color: "#44FFFFFF"
                    border.width: 1
                    RowLayout {
                        id: backRow
                        anchors.centerIn: parent
                        spacing: 6
                        Icon { name: "back"; size: 15 }
                        Text {
                            text: "Back"
                            font.family: Theme.fontFamily
                            font.pixelSize: 13
                            font.weight: Font.DemiBold
                            color: Theme.textPrimary
                        }
                    }
                    MouseArea {
                        id: backMa
                        anchors.fill: parent
                        hoverEnabled: true
                        cursorShape: Qt.PointingHandCursor
                        onClicked: root.backRequested()
                    }
                }

                // Header info
                ColumnLayout {
                    anchors.left: parent.left
                    anchors.bottom: parent.bottom
                    anchors.leftMargin: 44
                    anchors.bottomMargin: 18
                    width: Math.min(760, parent.width - 88)
                    spacing: 10

                    Text {
                        text: (root.arc.saga || "").toUpperCase()
                        font.family: Theme.fontFamily
                        font.pixelSize: 11
                        font.weight: Font.Bold
                        color: Theme.accent
                    }

                    Text {
                        Layout.fillWidth: true
                        text: root.arc.title || ""
                        font.family: Theme.fontDisplay
                        font.pixelSize: 38
                        font.weight: Font.Black
                        color: Theme.textPrimary
                    }

                    Text {
                        Layout.fillWidth: true
                        text: root.arc.description || ""
                        font.family: Theme.fontFamily
                        font.pixelSize: 13
                        color: Theme.textSecondary
                        wrapMode: Text.WordWrap
                        maximumLineCount: 3
                        lineHeight: 1.35
                    }

                    RowLayout {
                        spacing: 12
                        Text {
                            visible: !!root.arc.chapters
                            text: "Ch. " + (root.arc.chapters || "")
                            font.family: Theme.fontFamily
                            font.pixelSize: 12
                            font.weight: Font.DemiBold
                            color: Theme.textSecondary
                        }
                        Text {
                            visible: !!root.arc.episodes_covered
                            text: "•  Original Ep " + (root.arc.episodes_covered || "")
                            font.family: Theme.fontFamily
                            font.pixelSize: 12
                            color: Theme.textSecondary
                        }
                        Text {
                            visible: !!root.arc.duration_label
                            text: "•  " + (root.arc.duration_label || "")
                            font.family: Theme.fontFamily
                            font.pixelSize: 12
                            color: Theme.textSecondary
                        }
                        Text {
                            text: "•  One Pace Dub: " + (root.arc.onepace_dub_count || 0) + "/" + (root.arc.onepace_count || 0)
                            font.family: Theme.fontFamily
                            font.pixelSize: 12
                            color: Theme.dubOnePace
                        }
                        Text {
                            visible: !!root.arc.has_muhn
                            text: "•  Muhn Pace: " + (root.arc.muhn_loading ? "loading..." : ((root.arc.muhn_count || 0) + " eps"))
                            font.family: Theme.fontFamily
                            font.pixelSize: 12
                            color: Theme.dubMuhnPace
                        }
                    }

                    RowLayout {
                        spacing: 10
                        Layout.topMargin: 4

                        Rectangle {
                            height: 40
                            width: playBtnRow.implicitWidth + 34
                            radius: Theme.radiusSm
                            color: pMa.containsMouse ? Theme.accentHover : Theme.accent
                            enabled: !!root.arc.resume_episode_key
                            opacity: enabled ? 1.0 : 0.4
                            RowLayout {
                                id: playBtnRow
                                anchors.centerIn: parent
                                spacing: 8
                                Icon { name: "play"; size: 15 }
                                Text {
                                    text: "Play / Resume"
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 13
                                    font.weight: Font.Bold
                                    color: "#FFFFFF"
                                }
                            }
                            MouseArea {
                                id: pMa
                                anchors.fill: parent
                                hoverEnabled: true
                                cursorShape: Qt.PointingHandCursor
                                onClicked: if (root.arc.resume_episode_key) root.playEpisode(root.arc.resume_episode_key)
                            }
                        }

                        Rectangle {
                            height: 40
                            width: skBtnRow.implicitWidth + 28
                            radius: Theme.radiusSm
                            color: skMa.containsMouse ? Theme.surfaceActive : Theme.surface
                            border.color: Theme.borderStrong
                            border.width: 1
                            RowLayout {
                                id: skBtnRow
                                anchors.centerIn: parent
                                spacing: 7
                                Icon { name: "skip"; size: 15 }
                                Text {
                                    text: "Intro / Outro Rules"
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 13
                                    font.weight: Font.DemiBold
                                    color: Theme.textPrimary
                                }
                            }
                            MouseArea {
                                id: skMa
                                anchors.fill: parent
                                hoverEnabled: true
                                cursorShape: Qt.PointingHandCursor
                                onClicked: root.showSkipEditor = !root.showSkipEditor
                            }
                        }
                    }
                }
            }

            // ==================== ARC SKIP EDITOR (COLLAPSIBLE) ====================
            Rectangle {
                Layout.fillWidth: true
                Layout.leftMargin: 44
                Layout.rightMargin: 44
                visible: root.showSkipEditor
                implicitHeight: skipCol.implicitHeight + 28
                radius: Theme.radiusMd
                color: Theme.surface
                border.color: Theme.borderStrong
                border.width: 1

                ColumnLayout {
                    id: skipCol
                    anchors.fill: parent
                    anchors.margins: 16
                    spacing: 12

                    Text {
                        text: "Arc Skip Intro & Outro Settings (applies to every episode in " + (root.arc.title || "this arc") + ")"
                        font.family: Theme.fontFamily
                        font.pixelSize: 14
                        font.weight: Font.Bold
                        color: Theme.textPrimary
                    }

                    Text {
                        text: "Tip: While watching, press I to mark Intro Start / End and O to mark Outro Start — or edit exact seconds below."
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        color: Theme.textSecondary
                    }

                    RowLayout {
                        spacing: 16
                        ColumnLayout {
                            spacing: 4
                            Text { text: "Intro Start (sec)"; font.pixelSize: 11; color: Theme.textMuted; font.family: Theme.fontFamily }
                            TextField {
                                id: tfIntroStart
                                implicitWidth: 110
                                text: root.skipRule.intro_start !== null && root.skipRule.intro_start !== undefined ? String(root.skipRule.intro_start) : ""
                                placeholderText: "e.g. 0"
                                color: Theme.textPrimary
                                background: Rectangle { color: Theme.bgElevated; radius: 6; border.color: Theme.border }
                            }
                        }
                        ColumnLayout {
                            spacing: 4
                            Text { text: "Intro End (sec)"; font.pixelSize: 11; color: Theme.textMuted; font.family: Theme.fontFamily }
                            TextField {
                                id: tfIntroEnd
                                implicitWidth: 110
                                text: root.skipRule.intro_end !== null && root.skipRule.intro_end !== undefined ? String(root.skipRule.intro_end) : ""
                                placeholderText: "e.g. 110"
                                color: Theme.textPrimary
                                background: Rectangle { color: Theme.bgElevated; radius: 6; border.color: Theme.border }
                            }
                        }
                        ColumnLayout {
                            spacing: 4
                            Text { text: "Outro Trigger (sec before end)"; font.pixelSize: 11; color: Theme.textMuted; font.family: Theme.fontFamily }
                            TextField {
                                id: tfOutroFromEnd
                                implicitWidth: 130
                                text: root.skipRule.outro_from_end !== null && root.skipRule.outro_from_end !== undefined ? String(root.skipRule.outro_from_end) : ""
                                placeholderText: "default " + (controller.settings.outro_trigger_seconds || 90)
                                color: Theme.textPrimary
                                background: Rectangle { color: Theme.bgElevated; radius: 6; border.color: Theme.border }
                            }
                        }
                        ColumnLayout {
                            spacing: 4
                            Text { text: "Quick Skip (sec)"; font.pixelSize: 11; color: Theme.textMuted; font.family: Theme.fontFamily }
                            TextField {
                                id: tfQuickSkip
                                implicitWidth: 110
                                text: root.skipRule.quick_skip_seconds !== null && root.skipRule.quick_skip_seconds !== undefined ? String(root.skipRule.quick_skip_seconds) : ""
                                placeholderText: "default " + (controller.settings.quick_skip_seconds || 85)
                                color: Theme.textPrimary
                                background: Rectangle { color: Theme.bgElevated; radius: 6; border.color: Theme.border }
                            }
                        }

                        Item { Layout.fillWidth: true }

                        Rectangle {
                            height: 36; width: 84; radius: 6
                            color: saveSkMa.containsMouse ? Theme.accentHover : Theme.accent
                            Text { anchors.centerIn: parent; text: "Save"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.Bold; color: "#FFFFFF" }
                            MouseArea {
                                id: saveSkMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                                onClicked: {
                                    var iStart = tfIntroStart.text.trim() === "" ? -1 : parseFloat(tfIntroStart.text)
                                    var iEnd = tfIntroEnd.text.trim() === "" ? -1 : parseFloat(tfIntroEnd.text)
                                    var oEnd = tfOutroFromEnd.text.trim() === "" ? -1 : parseFloat(tfOutroFromEnd.text)
                                    var qSkip = tfQuickSkip.text.trim() === "" ? -1 : parseFloat(tfQuickSkip.text)
                                    controller.saveArcSkipRule(root.arc.slug, isNaN(iStart) ? -1 : iStart, isNaN(iEnd) ? -1 : iEnd, isNaN(oEnd) ? -1 : oEnd, isNaN(qSkip) ? -1 : qSkip)
                                }
                            }
                        }
                        Rectangle {
                            height: 36; width: 76; radius: 6
                            color: clrSkMa.containsMouse ? Theme.surfaceActive : Theme.bgElevated
                            border.color: Theme.border
                            Text { anchors.centerIn: parent; text: "Reset"; font.family: Theme.fontFamily; font.pixelSize: 13; color: Theme.textSecondary }
                            MouseArea {
                                id: clrSkMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                                onClicked: controller.clearArcSkipRule(root.arc.slug)
                            }
                        }
                    }
                }
            }

            // ==================== SOURCE SWITCHER + EPISODE COUNT ====================
            RowLayout {
                Layout.fillWidth: true
                Layout.leftMargin: 44
                Layout.rightMargin: 44
                spacing: 12

                Text {
                    text: "Episodes (" + root.episodes.length + ")"
                    font.family: Theme.fontDisplay
                    font.pixelSize: 20
                    font.weight: Font.Bold
                    color: Theme.textPrimary
                }

                Item { Layout.fillWidth: true }

                // Segmented source selector
                Rectangle {
                    height: 36
                    width: segRow.implicitWidth + 8
                    radius: Theme.radiusPill
                    color: Theme.surface
                    border.color: Theme.border
                    border.width: 1

                    RowLayout {
                        id: segRow
                        anchors.centerIn: parent
                        spacing: 4

                        Repeater {
                            model: [
                                { id: "auto", label: "Auto (Best Dub)", enabled: true },
                                { id: "onepace", label: "One Pace", enabled: (root.arc.onepace_count || 0) > 0 },
                                { id: "muhn", label: "Muhn Pace", enabled: !!root.arc.has_muhn }
                            ]
                            delegate: Rectangle {
                                required property var modelData
                                readonly property bool selected: root.arc.source_mode === modelData.id
                                height: 28
                                width: segTxt.implicitWidth + 24
                                radius: Theme.radiusPill
                                opacity: modelData.enabled ? 1.0 : 0.35
                                color: selected
                                       ? (modelData.id === "muhn" ? Theme.dubMuhnPace : Theme.accent)
                                       : (segMa.containsMouse && modelData.enabled ? Theme.surfaceActive : "transparent")
                                Text {
                                    id: segTxt
                                    anchors.centerIn: parent
                                    text: modelData.label
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 12
                                    font.weight: selected ? Font.Bold : Font.Medium
                                    color: selected ? "#FFFFFF" : Theme.textSecondary
                                }
                                MouseArea {
                                    id: segMa
                                    anchors.fill: parent
                                    hoverEnabled: true
                                    enabled: modelData.enabled
                                    cursorShape: modelData.enabled ? Qt.PointingHandCursor : Qt.ArrowCursor
                                    onClicked: controller.setArcSourceMode(modelData.id)
                                }
                            }
                        }
                    }
                }
            }

            // ==================== EPISODES LIST ====================
            ColumnLayout {
                Layout.fillWidth: true
                Layout.leftMargin: 44
                Layout.rightMargin: 44
                spacing: 10

                Repeater {
                    model: root.episodes
                    delegate: EpisodeRow {
                        required property var modelData
                        Layout.fillWidth: true
                        ep: modelData
                        onPlayClicked: (key) => root.playEpisode(key)
                        onWatchedToggled: (key) => controller.toggleEpisodeWatched(key)
                        onPinToggled: (key) => controller.toggleEpisodePinned(key)
                        onPreloadClicked: (key) => controller.preloadEpisode(key)
                        onDeleteClicked: (key) => controller.deleteDownload(key)
                    }
                }

                Text {
                    visible: root.episodes.length === 0 && !root.arc.muhn_loading
                    text: "No episodes available for the selected source in this arc."
                    font.family: Theme.fontFamily
                    font.pixelSize: 14
                    color: Theme.textMuted
                    Layout.topMargin: 20
                }
                RowLayout {
                    visible: !!root.arc.muhn_loading
                    spacing: 10
                    Layout.topMargin: 12
                    BusyIndicator { running: true; Layout.preferredWidth: 24; Layout.preferredHeight: 24 }
                    Text {
                        text: "Fetching Muhn Pace episode list from Google Drive..."
                        font.family: Theme.fontFamily
                        font.pixelSize: 13
                        color: Theme.textSecondary
                    }
                }
            }
        }
    }
}
