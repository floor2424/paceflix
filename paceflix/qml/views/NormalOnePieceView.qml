import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtQuick.Effects
import "../components"

Item {
    id: root
    property var controller: null
    signal openEpisode(real epNum)

    readonly property bool isGpu: GraphicsInfo.api !== GraphicsInfo.Software
    readonly property var info: (controller && controller.normalOpInfo) ? controller.normalOpInfo : ({})
    readonly property var sp: (controller && controller.normalOpProgressSummary) ? controller.normalOpProgressSummary : ({})
    readonly property var ranges: (controller && controller.normalOpRanges) ? controller.normalOpRanges : []
    readonly property string selectedRange: (controller && controller.normalOpSelectedRange) ? controller.normalOpSelectedRange : ""
    readonly property string audioMode: (controller && controller.normalOpAudioMode) ? controller.normalOpAudioMode : "dub"
    readonly property string searchText: (controller && controller.normalOpSearchQuery) ? controller.normalOpSearchQuery : ""
    readonly property var episodes: (controller && controller.normalOpEpisodes) ? controller.normalOpEpisodes : []
    readonly property bool isLoading: !!(controller && controller.normalOpLoading)
    readonly property string errText: (controller && controller.normalOpError) ? controller.normalOpError : ""
    readonly property bool scrolled: epList.contentY > 28

    // Subtle atmospheric ambient wash behind floating hero card
    Item {
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: parent.top
        height: 460
        opacity: Math.max(0, 1.0 - epList.contentY / 320.0)

        Rectangle {
            anchors.fill: parent
            gradient: Gradient {
                GradientStop { position: 0.0; color: "#281418" }
                GradientStop { position: 0.55; color: "#110D14" }
                GradientStop { position: 1.0; color: Theme.bg }
            }
        }
        Image {
            anchors.fill: parent
            source: root.info.backdrop_local || root.info.backdrop_url || ""
            fillMode: Image.PreserveAspectCrop
            opacity: 0.22
            asynchronous: true
            smooth: true
        }
        Rectangle {
            anchors.fill: parent
            gradient: Gradient {
                GradientStop { position: 0.0; color: "#5508080A" }
                GradientStop { position: 0.72; color: "#CC08080A" }
                GradientStop { position: 1.0; color: Theme.bg }
            }
        }
    }

    ListView {
        id: epList
        anchors.fill: parent
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        model: root.episodes
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        header: ColumnLayout {
            width: epList.width
            spacing: 18

            // ==================== FLOATING ROUNDED ONE PIECE HERO ====================
            Item {
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.topMargin: 66
                Layout.preferredHeight: 330

                Rectangle {
                    id: opHeroMask
                    anchors.fill: parent
                    radius: Theme.radiusHero
                    visible: false
                    layer.enabled: root.isGpu
                }

                Item {
                    anchors.fill: parent
                    layer.enabled: root.isGpu
                    layer.effect: MultiEffect {
                        maskEnabled: true
                        maskSource: opHeroMask
                        maskThresholdMin: 0.45
                        maskSpreadAtMin: 0.55
                    }

                    Rectangle {
                        anchors.fill: parent
                        gradient: Gradient {
                            orientation: Gradient.Horizontal
                            GradientStop { position: 0.0; color: "#1D1014" }
                            GradientStop { position: 1.0; color: "#0E1726" }
                        }
                    }

                    Image {
                        id: heroImg
                        anchors.fill: parent
                        source: root.info.backdrop_local || root.info.backdrop_url || ""
                        fillMode: Image.PreserveAspectCrop
                        asynchronous: true
                        smooth: true
                        opacity: status === Image.Ready ? 1.0 : 0.0
                        Behavior on opacity { NumberAnimation { duration: 400; easing.type: Easing.OutCubic } }
                    }

                    Rectangle {
                        anchors.fill: parent
                        gradient: Gradient {
                            orientation: Gradient.Horizontal
                            GradientStop { position: 0.0; color: "#E8080A10" }
                            GradientStop { position: 0.46; color: "#A0080A10" }
                            GradientStop { position: 1.0; color: "#28080A10" }
                        }
                    }
                    Rectangle {
                        anchors.left: parent.left
                        anchors.right: parent.right
                        anchors.bottom: parent.bottom
                        height: 160
                        gradient: Gradient {
                            GradientStop { position: 0.0; color: "#00080A10" }
                            GradientStop { position: 1.0; color: "#E6080A10" }
                        }
                    }

                    // Left hero text + CTAs
                    ColumnLayout {
                        anchors.left: parent.left
                        anchors.bottom: parent.bottom
                        anchors.leftMargin: 34
                        anchors.bottomMargin: 30
                        width: Math.min(620, parent.width - 68)
                        spacing: 10

                        RowLayout {
                            spacing: 8
                            Rectangle {
                                Layout.preferredHeight: 22
                                Layout.preferredWidth: opBadge.implicitWidth + 16
                                radius: Theme.radiusPill
                                color: Theme.accent
                                Text {
                                    id: opBadge
                                    anchors.centerIn: parent
                                    text: "ANIME  •  FULL SERIES"
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 10
                                    font.weight: Font.Black
                                    color: "#FFFFFF"
                                }
                            }
                            Text {
                                text: "miruro.cx  •  Native Player (Sub & Dub)"
                                font.family: Theme.fontFamily
                                font.pixelSize: 11
                                color: "#D0D4DE"
                            }
                        }

                        Text {
                            text: root.info.title || "ONE PIECE"
                            font.family: Theme.fontDisplay
                            font.pixelSize: 48
                            font.weight: Font.Black
                            color: "#FFFFFF"
                            lineHeight: 1.0
                        }

                        Text {
                            Layout.fillWidth: true
                            elide: Text.ElideRight
                            font.family: Theme.fontFamily
                            font.pixelSize: 13
                            font.weight: Font.DemiBold
                            color: "#E8EAF0"
                            text: {
                                var bits = ["Sub & Dub"]
                                if (root.sp.totalEpisodes) bits.push(root.sp.totalEpisodes + " Episodes")
                                if (root.sp.dubEpisodes) bits.push(root.sp.dubEpisodes + " Dubbed")
                                if (root.sp.latestEpisodeLabel) bits.push("Latest: Ep " + root.sp.latestEpisodeLabel)
                                return bits.join("  •  ")
                            }
                        }

                        Text {
                            Layout.fillWidth: true
                            text: root.info.description || "Follow Monkey D. Luffy and the Straw Hat Pirates across the Grand Line in the full original anime series — playing natively in PaceFlix with intro skipping, subtitles, and separate progress saving."
                            font.family: Theme.fontFamily
                            font.pixelSize: 13
                            color: "#D8DCE5"
                            wrapMode: Text.WordWrap
                            maximumLineCount: 2
                            lineHeight: 1.32
                            elide: Text.ElideRight
                        }

                        RowLayout {
                            spacing: 10
                            Layout.topMargin: 4

                            Rectangle {
                                Layout.preferredHeight: 42
                                Layout.preferredWidth: playRow.implicitWidth + 34
                                implicitWidth: playRow.implicitWidth + 34
                                implicitHeight: 42
                                radius: Theme.radiusPill
                                color: playMa.containsMouse ? "#FFE5E5E5" : "#FFFFFFFF"
                                enabled: (root.sp.totalEpisodes || 0) > 0
                                opacity: enabled ? 1.0 : 0.45
                                scale: playMa.pressed ? 0.96 : 1.0
                                Behavior on scale { NumberAnimation { duration: 100 } }
                                RowLayout {
                                    id: playRow
                                    anchors.centerIn: parent
                                    spacing: 8
                                    Icon { name: "play"; size: 13; color: "#111113" }
                                    Text {
                                        text: root.sp.hasProgress
                                              ? ("Resume Ep " + root.sp.resumeEpisodeLabel + (root.sp.resumeTimeLabel ? (" at " + root.sp.resumeTimeLabel) : ""))
                                              : "Play Episode 1"
                                        font.family: Theme.fontFamily
                                        font.pixelSize: 13
                                        font.weight: Font.Bold
                                        color: "#111113"
                                    }
                                }
                                MouseArea {
                                    id: playMa
                                    anchors.fill: parent
                                    hoverEnabled: true
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: root.openEpisode(root.sp.resumeEpisodeNum || 1)
                                }
                            }

                            Rectangle {
                                Layout.preferredHeight: 42
                                Layout.preferredWidth: latTxt.implicitWidth + 28
                                implicitWidth: latTxt.implicitWidth + 28
                                implicitHeight: 42
                                radius: Theme.radiusPill
                                color: latMa.containsMouse ? "#522A2E38" : "#B8222630"
                                border.color: "#33FFFFFF"
                                border.width: 1
                                enabled: (root.sp.latestEpisodeNum || 0) > 0
                                opacity: enabled ? 1.0 : 0.45
                                Text {
                                    id: latTxt
                                    anchors.centerIn: parent
                                    text: root.sp.latestEpisodeLabel ? ("Latest: Ep " + root.sp.latestEpisodeLabel) : "Latest"
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 13
                                    font.weight: Font.DemiBold
                                    color: "#FFFFFF"
                                }
                                MouseArea {
                                    id: latMa
                                    anchors.fill: parent
                                    hoverEnabled: true
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: root.openEpisode(root.sp.latestEpisodeNum)
                                }
                            }

                            Rectangle {
                                Layout.preferredHeight: 42
                                Layout.preferredWidth: webRow.implicitWidth + 26
                                implicitWidth: webRow.implicitWidth + 26
                                implicitHeight: 42
                                radius: Theme.radiusPill
                                color: webMa.containsMouse ? "#33FFFFFF" : "transparent"
                                border.color: "#33FFFFFF"
                                border.width: 1
                                RowLayout {
                                    id: webRow
                                    anchors.centerIn: parent
                                    spacing: 6
                                    Icon { name: "external"; size: 13; color: "#FFFFFF" }
                                    Text { text: "Browser"; font.family: Theme.fontFamily; font.pixelSize: 12; color: "#FFFFFF" }
                                }
                                MouseArea {
                                    id: webMa
                                    anchors.fill: parent
                                    hoverEnabled: true
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: if (root.controller) root.controller.openExternalUrl(root.info.series_url || "https://miruro.cx/watch/o8FU9Se7l1zWPEIo28kel7S1tthb6ldF/one-piece")
                                }
                            }
                        }
                    }

                    // Software-renderer rounded corner fallback
                    Canvas {
                        anchors.fill: parent
                        visible: !root.isGpu
                        onPaint: {
                            var ctx = getContext("2d")
                            ctx.reset()
                            var r = Theme.radiusHero, w = width, h = height
                            ctx.fillStyle = "#190E12"
                            ctx.beginPath()
                            ctx.moveTo(0, 0); ctx.lineTo(r, 0); ctx.arc(r, r, r, -Math.PI / 2, Math.PI, true); ctx.closePath()
                            ctx.moveTo(w, 0); ctx.lineTo(w - r, 0); ctx.arc(w - r, r, r, -Math.PI / 2, 0, false); ctx.closePath()
                            ctx.moveTo(0, h); ctx.lineTo(r, h); ctx.arc(r, h - r, r, Math.PI / 2, Math.PI, false); ctx.closePath()
                            ctx.moveTo(w, h); ctx.lineTo(w - r, h); ctx.arc(w - r, h - r, r, Math.PI / 2, 0, true); ctx.closePath()
                            ctx.fill()
                        }
                    }
                }

                Rectangle {
                    anchors.fill: parent
                    radius: Theme.radiusHero
                    color: "transparent"
                    border.color: "#22FFFFFF"
                    border.width: 1
                }
            }

            // ==================== ONE PIECE PROGRESS STRIP ====================
            Rectangle {
                visible: (root.sp.totalEpisodes || 0) > 0
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                height: 48
                radius: 12
                color: "#121217"
                border.color: "#24242E"
                border.width: 1

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: 18
                    anchors.rightMargin: 18
                    spacing: 12

                    Text { text: "One Piece Progress"; font.family: Theme.fontDisplay; font.pixelSize: 13; font.weight: Font.Bold; color: "#FFFFFF" }

                    Rectangle {
                        Layout.preferredHeight: 20
                        Layout.preferredWidth: opPct.implicitWidth + 14
                        radius: Theme.radiusPill
                        color: root.sp.isCaughtUp ? "#2610B981" : "#2BE50914"
                        Text {
                            id: opPct; anchors.centerIn: parent
                            text: (root.sp.percentComplete || 0).toFixed(1) + "%"
                            font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Black
                            color: root.sp.isCaughtUp ? Theme.dubOnePace : "#FF5A63"
                        }
                    }

                    Rectangle {
                        visible: (root.sp.priorAssumedCount || 0) > 0
                        Layout.preferredHeight: 20
                        Layout.preferredWidth: opPr.implicitWidth + 14
                        radius: Theme.radiusPill
                        color: "#243B82F6"
                        Text {
                            id: opPr; anchors.centerIn: parent
                            text: "Includes " + root.sp.priorAssumedCount + " prior eps"
                            font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.DemiBold; color: "#84B6FF"
                        }
                    }

                    Rectangle {
                        Layout.fillWidth: true; Layout.minimumWidth: 80
                        height: 5; radius: 2.5; color: "#2B2B36"; clip: true
                        Rectangle {
                            height: parent.height
                            width: parent.width * Math.max(0, Math.min(1, root.sp.progressFraction || 0))
                            radius: 2.5
                            color: root.sp.isCaughtUp ? Theme.dubOnePace : Theme.accent
                        }
                    }

                    Text {
                        text: (root.sp.completedEpisodes || 0) + "/" + (root.sp.totalEpisodes || 0) + " watched  •  " + (root.sp.episodesLeft || 0) + " left"
                        font.family: Theme.fontFamily; font.pixelSize: 11; color: "#B4B8C4"
                    }
                }
            }

            // ==================== EPISODE RANGE PILLS ====================
            Flickable {
                visible: root.ranges.length > 0
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.preferredHeight: 32
                contentWidth: rangeRow.implicitWidth
                clip: true

                Row {
                    id: rangeRow
                    spacing: 6
                    Repeater {
                        model: root.ranges
                        delegate: Rectangle {
                            required property var modelData
                            readonly property bool active: root.searchText.length === 0 && root.selectedRange === modelData.key
                            height: 30
                            width: rngTxt.implicitWidth + 22
                            radius: Theme.radiusPill
                            color: active ? "#FFFFFF" : (rngMa.containsMouse ? "#2BFFFFFF" : "#16161B")
                            border.color: active ? "#FFFFFF" : "#26262F"
                            border.width: 1
                            Behavior on color { ColorAnimation { duration: 130 } }
                            Text {
                                id: rngTxt; anchors.centerIn: parent
                                text: modelData.label
                                font.family: Theme.fontFamily
                                font.pixelSize: 11
                                font.weight: active ? Font.Bold : Font.Medium
                                color: active ? "#111113" : (rngMa.containsMouse ? "#FFFFFF" : "#C4C7D0")
                            }
                            MouseArea {
                                id: rngMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                                onClicked: {
                                    epSearch.text = ""
                                    if (root.controller) root.controller.setNormalOpRange(modelData.key)
                                }
                            }
                        }
                    }
                }
            }

            // ==================== EPISODE CONTROLS ROW ====================
            RowLayout {
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.bottomMargin: 8
                spacing: 10

                Text {
                    text: root.searchText.length > 0
                          ? ("Search Results (" + root.episodes.length + ")")
                          : ("Episodes (" + root.episodes.length + ")")
                    font.family: Theme.fontDisplay
                    font.pixelSize: 18
                    font.weight: Font.Bold
                    color: "#FFFFFF"
                }

                Item { Layout.fillWidth: true }

                Rectangle {
                    Layout.preferredWidth: 230
                    Layout.preferredHeight: 32
                    radius: Theme.radiusPill
                    color: "#16161B"
                    border.color: epSearch.activeFocus ? Theme.accent : "#2B2B35"
                    border.width: 1
                    RowLayout {
                        anchors.fill: parent; anchors.leftMargin: 12; anchors.rightMargin: 10; spacing: 6
                        Icon { name: "search"; size: 13; color: Theme.textMuted }
                        TextInput {
                            id: epSearch
                            Layout.fillWidth: true
                            font.family: Theme.fontFamily; font.pixelSize: 12; color: "#FFFFFF"
                            clip: true; selectByMouse: true
                            onTextChanged: if (root.controller) root.controller.setNormalOpSearchQuery(text)
                            Text {
                                visible: !epSearch.text
                                text: "Search all 1,180 episodes..."
                                font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted
                                anchors.verticalCenter: parent.verticalCenter
                            }
                        }
                        Icon {
                            visible: epSearch.text.length > 0
                            name: "close"; size: 11; color: Theme.textSecondary
                            MouseArea {
                                anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                                onClicked: epSearch.text = ""
                            }
                        }
                    }
                }

                // Preferred Audio Mode (Dub / Sub) segmented pill
                Rectangle {
                    Layout.preferredHeight: 32
                    Layout.preferredWidth: audRow.implicitWidth + 6
                    radius: Theme.radiusPill
                    color: "#16161B"
                    border.color: "#2B2B35"
                    border.width: 1
                    Row {
                        id: audRow
                        anchors.centerIn: parent
                        spacing: 2
                        Repeater {
                            model: [{ k: "dub", l: "Dub" }, { k: "sub", l: "Sub" }]
                            delegate: Rectangle {
                                required property var modelData
                                readonly property bool sel: root.audioMode === modelData.k
                                height: 26; width: alLbl.implicitWidth + 18; radius: Theme.radiusPill
                                color: sel ? (modelData.k === "dub" ? "#2610B981" : "#26F59E0B") : "transparent"
                                Text {
                                    id: alLbl; anchors.centerIn: parent
                                    text: modelData.l
                                    font.family: Theme.fontFamily; font.pixelSize: 11
                                    font.weight: sel ? Font.Bold : Font.Medium
                                    color: sel ? (modelData.k === "dub" ? Theme.dubOnePace : Theme.subAmber) : "#A8ADB8"
                                }
                                MouseArea {
                                    anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                                    onClicked: if (root.controller) root.controller.setNormalOpAudioMode(modelData.k)
                                }
                            }
                        }
                    }
                }

                Rectangle {
                    Layout.preferredHeight: 32
                    Layout.preferredWidth: syncTxt.implicitWidth + 20
                    radius: Theme.radiusPill
                    color: syncMa.containsMouse ? "#2BFFFFFF" : "#16161B"
                    border.color: "#2B2B35"; border.width: 1
                    Text { id: syncTxt; anchors.centerIn: parent; text: "Sync"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: "#C8CDD6" }
                    MouseArea {
                        id: syncMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: if (root.controller) root.controller.loadNormalOpCatalog(true)
                    }
                }
            }

            // Loading / Error state banner
            RowLayout {
                visible: root.isLoading || !!root.errText
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.bottomMargin: 12
                spacing: 10
                BusyIndicator { visible: root.isLoading; running: root.isLoading; Layout.preferredWidth: 24; Layout.preferredHeight: 24 }
                Text {
                    text: root.isLoading ? "Loading One Piece episodes from miruro.cx..." : root.errText
                    font.family: Theme.fontFamily; font.pixelSize: 13
                    color: root.errText ? Theme.subAmber : Theme.textSecondary
                }
            }
        }

        delegate: Item {
            required property var modelData
            width: epList.width
            height: 54

            Rectangle {
                anchors.fill: parent
                anchors.leftMargin: 28
                anchors.rightMargin: 28
                anchors.bottomMargin: 6
                radius: 8
                color: rowMa.containsMouse ? "#202029" : "#121217"
                border.color: rowMa.containsMouse ? "#3A3A47" : "#1D1D26"
                border.width: 1
                Behavior on color { ColorAnimation { duration: 130 } }
                Behavior on border.color { ColorAnimation { duration: 130 } }

                // Thin isolated resume progress edge on bottom
                Rectangle {
                    visible: (modelData.progress_fraction || 0) > 0 && !modelData.completed
                    anchors.left: parent.left; anchors.right: parent.right; anchors.bottom: parent.bottom
                    height: 2.5; color: "#2BFFFFFF"
                    Rectangle { height: parent.height; width: parent.width * Math.min(1, modelData.progress_fraction || 0); color: Theme.accent }
                }

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: 16
                    anchors.rightMargin: 12
                    spacing: 12

                    Text {
                        Layout.preferredWidth: 72
                        text: "Ep " + modelData.number_label
                        font.family: Theme.fontDisplay
                        font.pixelSize: 13
                        font.weight: Font.Bold
                        color: modelData.completed ? Theme.textMuted : "#FFFFFF"
                    }

                    Text {
                        Layout.fillWidth: true
                        text: modelData.title
                        font.family: Theme.fontFamily
                        font.pixelSize: 13
                        color: modelData.completed ? Theme.textSecondary : "#ECEEF4"
                        elide: Text.ElideRight
                    }

                    Rectangle {
                        visible: !!modelData.filler
                        Layout.preferredHeight: 18
                        Layout.preferredWidth: filLbl.implicitWidth + 12
                        radius: 3
                        color: "#22FFFFFF"; border.color: "#44FFFFFF"; border.width: 1
                        Text { id: filLbl; anchors.centerIn: parent; text: "FILLER"; font.family: Theme.fontFamily; font.pixelSize: 9; font.weight: Font.Bold; color: "#B4B8C4" }
                    }

                    Text {
                        visible: !!modelData.remaining_label
                        text: modelData.remaining_label || ""
                        font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Medium; color: "#84B6FF"
                    }

                    Rectangle {
                        visible: !!modelData.has_dub
                        Layout.preferredHeight: 18
                        Layout.preferredWidth: dubLbl.implicitWidth + 12
                        radius: 3
                        color: "#2210B981"; border.color: "#5510B981"; border.width: 1
                        Text { id: dubLbl; anchors.centerIn: parent; text: "DUB"; font.family: Theme.fontFamily; font.pixelSize: 9; font.weight: Font.Bold; color: Theme.dubOnePace }
                    }

                    Rectangle {
                        visible: !!modelData.has_sub
                        Layout.preferredHeight: 18
                        Layout.preferredWidth: subLbl.implicitWidth + 12
                        radius: 3
                        color: "#1FF59E0B"; border.color: "#4DF59E0B"; border.width: 1
                        Text { id: subLbl; anchors.centerIn: parent; text: "SUB"; font.family: Theme.fontFamily; font.pixelSize: 9; font.weight: Font.Bold; color: Theme.subAmber }
                    }

                    Rectangle {
                        Layout.preferredWidth: 30; Layout.preferredHeight: 30; radius: 15
                        color: chkMa.containsMouse ? "#2BFFFFFF" : "transparent"
                        Icon {
                            anchors.centerIn: parent
                            name: modelData.completed ? "check-circle" : "check"
                            size: 16
                            color: modelData.completed ? Theme.dubOnePace : "#55FFFFFF"
                        }
                        MouseArea {
                            id: chkMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                            onClicked: if (root.controller) root.controller.toggleNormalOpWatched(modelData.number)
                        }
                    }
                }

                MouseArea {
                    id: rowMa; anchors.fill: parent; anchors.rightMargin: 44; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: root.openEpisode(modelData.number)
                }
            }
        }
    }
}
