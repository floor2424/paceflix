import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtQuick.Effects
import "../components"

Item {
    id: root
    required property var controller
    signal openArc(string slug)
    signal playEpisode(string episodeKey)

    readonly property bool isFiltering: (controller.searchQuery.length > 0) || (controller.activeFilter !== "all")
    readonly property bool isGpu: GraphicsInfo.api !== GraphicsInfo.Software
    readonly property bool scrolled: flick.contentY > 28
    readonly property var hero: controller.heroItem || ({})
    readonly property bool hasHero: !!(hero && hero.episode_key)
    readonly property var sp: controller.seriesProgress || ({})

    // Subtle atmospheric background tint behind the floating rounded Netflix hero card
    Item {
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: parent.top
        height: 580
        visible: !root.isFiltering
        opacity: Math.max(0, 1.0 - flick.contentY / 360.0)

        Rectangle {
            anchors.fill: parent
            gradient: Gradient {
                GradientStop { position: 0.0; color: "#192638" }
                GradientStop { position: 0.55; color: "#0D131D" }
                GradientStop { position: 1.0; color: Theme.bg }
            }
        }
        Image {
            anchors.fill: parent
            source: (root.hero && root.hero.backdrop_local) ? root.hero.backdrop_local : ""
            fillMode: Image.PreserveAspectCrop
            opacity: 0.22
            asynchronous: true
            smooth: true
            visible: status === Image.Ready
        }
        Rectangle {
            anchors.fill: parent
            gradient: Gradient {
                GradientStop { position: 0.0; color: "#4408080A" }
                GradientStop { position: 0.72; color: "#CC08080A" }
                GradientStop { position: 1.0; color: Theme.bg }
            }
        }
    }

    Flickable {
        id: flick
        anchors.fill: parent
        contentWidth: width
        contentHeight: mainCol.implicitHeight + 52
        clip: true
        boundsBehavior: Flickable.StopAtBounds

        ScrollBar.vertical: ScrollBar {
            policy: ScrollBar.AsNeeded
        }

        ColumnLayout {
            id: mainCol
            width: flick.width
            spacing: 22

            // ==================== FLOATING ROUNDED HERO BILLBOARD CARD ====================
            Item {
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.topMargin: 64
                Layout.preferredHeight: Math.min(515, Math.max(390, root.height * 0.59))
                visible: !root.isFiltering

                Rectangle {
                    id: heroMask
                    anchors.fill: parent
                    radius: Theme.radiusHero
                    visible: false
                    layer.enabled: root.isGpu
                }

                Item {
                    id: heroCard
                    anchors.fill: parent
                    layer.enabled: root.isGpu
                    layer.effect: MultiEffect {
                        maskEnabled: true
                        maskSource: heroMask
                        maskThresholdMin: 0.45
                        maskSpreadAtMin: 0.55
                    }

                    // Fallback gradient while art loads
                    Rectangle {
                        anchors.fill: parent
                        radius: root.isGpu ? 0 : Theme.radiusHero
                        visible: heroBg.status !== Image.Ready && heroStillFallback.status !== Image.Ready
                        gradient: Gradient {
                            orientation: Gradient.Horizontal
                            GradientStop { position: 0.0; color: "#151926" }
                            GradientStop { position: 0.55; color: "#28131B" }
                            GradientStop { position: 1.0; color: "#0E1624" }
                        }
                    }

                    // Crisp hero artwork (falls back to episode still if arc backdrop isn't loaded yet)
                    Image {
                        id: heroStillFallback
                        anchors.fill: parent
                        source: (root.hero && root.hero.still_local) ? root.hero.still_local : ""
                        fillMode: Image.PreserveAspectCrop
                        asynchronous: true
                        smooth: true
                        opacity: (heroBg.status !== Image.Ready && status === Image.Ready) ? 1.0 : 0.0
                        Behavior on opacity { NumberAnimation { duration: 420; easing.type: Easing.OutCubic } }
                    }
                    Image {
                        id: heroBg
                        anchors.fill: parent
                        source: (root.hero && root.hero.backdrop_local) ? root.hero.backdrop_local : ""
                        fillMode: Image.PreserveAspectCrop
                        asynchronous: true
                        smooth: true
                        opacity: status === Image.Ready ? 1.0 : 0.0
                        Behavior on opacity { NumberAnimation { duration: 420; easing.type: Easing.OutCubic } }
                    }

                    // Cinematic left/bottom gradient — keeps artwork bright like the modern Netflix billboard
                    Rectangle {
                        anchors.fill: parent
                        gradient: Gradient {
                            orientation: Gradient.Horizontal
                            GradientStop { position: 0.0; color: "#D9080A10" }
                            GradientStop { position: 0.36; color: "#80080A10" }
                            GradientStop { position: 0.72; color: "#14080A10" }
                            GradientStop { position: 1.0; color: "#20080A10" }
                        }
                    }
                    Rectangle {
                        anchors.left: parent.left
                        anchors.right: parent.right
                        anchors.bottom: parent.bottom
                        height: parent.height * 0.58
                        gradient: Gradient {
                            GradientStop { position: 0.0; color: "#00080A10" }
                            GradientStop { position: 0.65; color: "#8C080A10" }
                            GradientStop { position: 1.0; color: "#E6080A10" }
                        }
                    }

                    // Bottom-left Title / Meta / Synopsis / Pill CTAs (matches Soul billboard)
                    ColumnLayout {
                        anchors.left: parent.left
                        anchors.bottom: parent.bottom
                        anchors.leftMargin: 36
                        anchors.bottomMargin: 36
                        width: Math.min(540, parent.width - 360)
                        spacing: 11
                        visible: root.hasHero

                        // Big bold display title
                        Text {
                            Layout.fillWidth: true
                            text: root.hero.arc_title || "One Pace"
                            font.family: Theme.fontDisplay
                            font.pixelSize: 54
                            font.weight: Font.Black
                            color: "#FFFFFF"
                            lineHeight: 0.98
                            wrapMode: Text.WordWrap
                            maximumLineCount: 2
                            style: Text.Outline
                            styleColor: "#40000000"
                        }

                        // Single compact Netflix metadata line
                        Text {
                            Layout.fillWidth: true
                            elide: Text.ElideRight
                            font.family: Theme.fontFamily
                            font.pixelSize: 13
                            font.weight: Font.DemiBold
                            color: "#ECEEF4"
                            text: {
                                var bits = []
                                bits.push(root.hero.source === "muhn" ? "Muhn Pace Dub" : (root.hero.source_label || "One Pace Dub"))
                                if (root.hero.episode_num) bits.push("Ep " + root.hero.episode_num)
                                if (root.hero.duration_label) bits.push(root.hero.duration_label)
                                if (root.hero.resolution) bits.push(root.hero.resolution + "p")
                                if (root.hero.arc_episodes_covered) bits.push("OP " + root.hero.arc_episodes_covered)
                                return bits.join("  •  ")
                            }
                        }

                        // Concise 2-line synopsis
                        Text {
                            Layout.fillWidth: true
                            text: root.hero.description || ""
                            font.family: Theme.fontFamily
                            font.pixelSize: 14
                            color: "#E0E3EB"
                            wrapMode: Text.WordWrap
                            maximumLineCount: 2
                            lineHeight: 1.32
                            elide: Text.ElideRight
                        }

                        // Subtle resume bar when mid-episode
                        RowLayout {
                            visible: (root.hero.progress_fraction || 0) > 0 && !root.hero.completed
                            Layout.maximumWidth: 260
                            Layout.fillWidth: true
                            spacing: 10
                            Rectangle {
                                Layout.fillWidth: true
                                height: 3
                                radius: 1.5
                                color: "#4DFFFFFF"
                                Rectangle {
                                    height: parent.height
                                    width: parent.width * Math.min(1, root.hero.progress_fraction || 0)
                                    radius: 1.5
                                    color: Theme.accent
                                }
                            }
                            Text {
                                text: root.hero.remaining_label || ""
                                font.family: Theme.fontFamily
                                font.pixelSize: 11
                                font.weight: Font.Medium
                                color: "#E0E3EB"
                            }
                        }

                        // Pill-shaped Play & More Info buttons
                        RowLayout {
                            spacing: 10
                            Layout.topMargin: 6

                            Rectangle {
                                height: 42
                                width: playRow.implicitWidth + 36
                                radius: Theme.radiusPill
                                color: heroPlayMa.containsMouse ? "#FFE5E5E5" : "#FFFFFFFF"
                                scale: heroPlayMa.pressed ? 0.96 : (heroPlayMa.containsMouse ? 1.03 : 1.0)
                                Behavior on color { ColorAnimation { duration: 140 } }
                                Behavior on scale { NumberAnimation { duration: 120; easing.type: Easing.OutCubic } }
                                RowLayout {
                                    id: playRow
                                    anchors.centerIn: parent
                                    spacing: 8
                                    Icon {
                                        name: "play"
                                        size: 14
                                        color: "#111113"
                                    }
                                    Text {
                                        text: root.hero.action_label || "Play"
                                        font.family: Theme.fontFamily
                                        font.pixelSize: 14
                                        font.weight: Font.Bold
                                        color: "#111113"
                                    }
                                }
                                MouseArea {
                                    id: heroPlayMa
                                    anchors.fill: parent
                                    hoverEnabled: true
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: root.playEpisode(root.hero.episode_key)
                                }
                            }

                            Rectangle {
                                height: 42
                                width: epRow.implicitWidth + 32
                                radius: Theme.radiusPill
                                color: heroEpMa.containsMouse ? "#522A2E38" : "#B8222630"
                                border.color: "#33FFFFFF"
                                border.width: 1
                                scale: heroEpMa.pressed ? 0.96 : (heroEpMa.containsMouse ? 1.03 : 1.0)
                                Behavior on color { ColorAnimation { duration: 140 } }
                                Behavior on scale { NumberAnimation { duration: 120; easing.type: Easing.OutCubic } }
                                RowLayout {
                                    id: epRow
                                    anchors.centerIn: parent
                                    spacing: 8
                                    Text {
                                        text: "More Info"
                                        font.family: Theme.fontFamily
                                        font.pixelSize: 14
                                        font.weight: Font.DemiBold
                                        color: "#FFFFFF"
                                    }
                                }
                                MouseArea {
                                    id: heroEpMa
                                    anchors.fill: parent
                                    hoverEnabled: true
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: root.openArc(root.hero.arc_slug)
                                }
                            }
                        }
                    }

                    // Bottom-right translucent glass badge pills (matches "Recently added / Oscar winner")
                    RowLayout {
                        anchors.right: parent.right
                        anchors.bottom: parent.bottom
                        anchors.rightMargin: 28
                        anchors.bottomMargin: 36
                        spacing: 8
                        visible: root.hasHero

                        Rectangle {
                            height: 28
                            width: rBadge1.implicitWidth + 22
                            radius: Theme.radiusPill
                            color: "#A6111318"
                            border.color: "#2EFFFFFF"
                            border.width: 1
                            RowLayout {
                                id: rBadge1
                                anchors.centerIn: parent
                                spacing: 6
                                Rectangle {
                                    width: 7; height: 7; radius: 3.5
                                    color: (root.hero.source === "muhn") ? Theme.dubMuhnPace : Theme.dubOnePace
                                }
                                Text {
                                    text: (root.hero.source === "muhn") ? "Muhn Pace Dub" : "One Pace Dub"
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 11
                                    font.weight: Font.DemiBold
                                    color: "#F3F4F6"
                                }
                            }
                        }

                        Rectangle {
                            visible: (root.sp.totalEpisodes || 0) > 0
                            height: 28
                            width: rBadge2.implicitWidth + 22
                            radius: Theme.radiusPill
                            color: "#A6111318"
                            border.color: "#2EFFFFFF"
                            border.width: 1
                            Text {
                                id: rBadge2
                                anchors.centerIn: parent
                                text: root.sp.isCaughtUp
                                      ? "All Caught Up"
                                      : ((root.sp.percentComplete || 0).toFixed(1) + "%  •  " + (root.sp.episodesLeft || 0) + " left")
                                font.family: Theme.fontFamily
                                font.pixelSize: 11
                                font.weight: Font.DemiBold
                                color: root.sp.isCaughtUp ? Theme.dubOnePace : "#F3F4F6"
                            }
                        }
                    }

                    // Initial loading placeholder
                    ColumnLayout {
                        anchors.centerIn: parent
                        spacing: 14
                        visible: !root.hasHero
                        BusyIndicator {
                            Layout.alignment: Qt.AlignHCenter
                            running: root.controller.loadingCatalog
                        }
                        Text {
                            Layout.alignment: Qt.AlignHCenter
                            text: root.controller.loadingCatalog
                                  ? "Loading One Pace & Muhn Pace catalogs..."
                                  : (root.controller.catalogError || "Click Refresh to load episodes.")
                            font.family: Theme.fontFamily
                            font.pixelSize: 16
                            color: Theme.textSecondary
                        }
                    }

                    // Software fallback corner mask for offscreen preview
                    Canvas {
                        anchors.fill: parent
                        visible: !root.isGpu
                        onPaint: {
                            var ctx = getContext("2d")
                            ctx.reset()
                            var r = Theme.radiusHero
                            var w = width, h = height
                            ctx.fillStyle = "#101723"
                            ctx.beginPath()
                            ctx.moveTo(0, 0); ctx.lineTo(r, 0); ctx.arc(r, r, r, -Math.PI / 2, Math.PI, true); ctx.closePath()
                            ctx.moveTo(w, 0); ctx.lineTo(w - r, 0); ctx.arc(w - r, r, r, -Math.PI / 2, 0, false); ctx.closePath()
                            ctx.moveTo(0, h); ctx.lineTo(r, h); ctx.arc(r, h - r, r, Math.PI / 2, Math.PI, false); ctx.closePath()
                            ctx.moveTo(w, h); ctx.lineTo(w - r, h); ctx.arc(w - r, h - r, r, Math.PI / 2, 0, true); ctx.closePath()
                            ctx.fill()
                        }
                    }
                }

                // Delicate floating card glass rim
                Rectangle {
                    anchors.fill: parent
                    radius: Theme.radiusHero
                    color: "transparent"
                    border.color: "#22FFFFFF"
                    border.width: 1
                }
            }

            // Spacer when navbar is over filter view
            Item {
                Layout.preferredHeight: 68
                visible: root.isFiltering
            }

            // ==================== CONTINUE WATCHING (NETFLIX THUMBNAILS + RED BAR BELOW) ====================
            ColumnLayout {
                Layout.fillWidth: true
                spacing: 10
                visible: !root.isFiltering && (controller.continueWatching || []).length > 0

                Text {
                    Layout.leftMargin: 28
                    text: "Continue Watching"
                    font.family: Theme.fontDisplay
                    font.pixelSize: 18
                    font.weight: Font.Bold
                    color: "#F3F4F6"
                }

                Item {
                    id: cwContainer
                    Layout.fillWidth: true
                    Layout.preferredHeight: 164

                    ListView {
                        id: cwList
                        anchors.fill: parent
                        orientation: ListView.Horizontal
                        leftMargin: 28
                        rightMargin: 28
                        spacing: 8
                        clip: false
                        model: controller.continueWatching || []
                        boundsBehavior: Flickable.StopAtBounds
                        Behavior on contentX { NumberAnimation { duration: 280; easing.type: Easing.OutCubic } }

                        delegate: Item {
                            required property var modelData
                            readonly property bool hovered: cwMa.containsMouse
                            width: 248
                            height: 160
                            z: hovered ? 25 : 1

                            Column {
                                anchors.fill: parent
                                spacing: 7

                                Item {
                                    width: 248
                                    height: 140
                                    scale: hovered ? 1.06 : 1.0
                                    Behavior on scale { NumberAnimation { duration: 170; easing.type: Easing.OutCubic } }

                                    Rectangle {
                                        id: cwMask
                                        anchors.fill: parent
                                        radius: 10
                                        visible: false
                                        layer.enabled: root.isGpu
                                    }

                                    Item {
                                        anchors.fill: parent
                                        layer.enabled: root.isGpu
                                        layer.effect: MultiEffect {
                                            maskEnabled: true
                                            maskSource: cwMask
                                            maskThresholdMin: 0.45
                                            maskSpreadAtMin: 0.55
                                        }

                                        Rectangle {
                                            anchors.fill: parent
                                            color: "#15151C"
                                        }
                                        Image {
                                            id: cwImg
                                            anchors.fill: parent
                                            source: modelData.still_local || ""
                                            fillMode: Image.PreserveAspectCrop
                                            asynchronous: true
                                            smooth: true
                                            visible: status === Image.Ready
                                        }
                                        Rectangle {
                                            anchors.fill: parent
                                            gradient: Gradient {
                                                GradientStop { position: 0.0; color: "#00000000" }
                                                GradientStop { position: 0.52; color: "#00000000" }
                                                GradientStop { position: 1.0; color: "#D9060608" }
                                            }
                                        }

                                        // Play icon revealed smoothly on hover
                                        Rectangle {
                                            opacity: hovered ? 1.0 : 0.0
                                            scale: hovered ? 1.0 : 0.8
                                            anchors.centerIn: parent
                                            width: 42; height: 42; radius: 21
                                            color: "#CC0E0E12"
                                            border.color: "#E6FFFFFF"
                                            border.width: 1.5
                                            Behavior on opacity { NumberAnimation { duration: 160; easing.type: Easing.OutCubic } }
                                            Behavior on scale { NumberAnimation { duration: 160; easing.type: Easing.OutCubic } }
                                            Icon { anchors.centerIn: parent; anchors.horizontalCenterOffset: 1; name: "play"; size: 15 }
                                        }

                                        // Bottom title + Netflix-style Resume / Next Episode pill
                                        Column {
                                            anchors.bottom: parent.bottom
                                            anchors.horizontalCenter: parent.horizontalCenter
                                            anchors.bottomMargin: 6
                                            spacing: 4
                                            width: parent.width - 16

                                            Text {
                                                width: parent.width
                                                horizontalAlignment: Text.AlignHCenter
                                                text: modelData.arc_title + " · Ep " + modelData.episode_num
                                                font.family: Theme.fontDisplay
                                                font.pixelSize: 12
                                                font.weight: Font.Bold
                                                color: "#FFFFFF"
                                                elide: Text.ElideRight
                                            }
                                            Rectangle {
                                                anchors.horizontalCenter: parent.horizontalCenter
                                                height: 17
                                                width: cwPillTxt.implicitWidth + 12
                                                radius: 3
                                                color: (modelData.action_label === "Next Episode") ? "#F5FFFFFF" : Theme.accent
                                                Text {
                                                    id: cwPillTxt
                                                    anchors.centerIn: parent
                                                    text: modelData.action_label || "Resume"
                                                    font.family: Theme.fontFamily
                                                    font.pixelSize: 9
                                                    font.weight: Font.Black
                                                    color: (modelData.action_label === "Next Episode") ? "#111113" : "#FFFFFF"
                                                }
                                            }
                                        }

                                        Canvas {
                                            anchors.fill: parent
                                            visible: !root.isGpu
                                            onPaint: {
                                                var ctx = getContext("2d")
                                                ctx.reset()
                                                var r = 10, w = width, h = height
                                                ctx.fillStyle = "#08080A"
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
                                        radius: 10
                                        color: "transparent"
                                        border.color: hovered ? "#AAFFFFFF" : "#18FFFFFF"
                                        border.width: hovered ? 1.5 : 1
                                    }
                                }

                                // Signature centered Netflix red progress track beneath thumbnail
                                Rectangle {
                                    anchors.horizontalCenter: parent.horizontalCenter
                                    width: parent.width * 0.72
                                    height: 3
                                    radius: 1.5
                                    color: "#3A3A44"
                                    Rectangle {
                                        height: parent.height
                                        width: parent.width * Math.min(1, modelData.progress_fraction || 0)
                                        radius: 1.5
                                        color: Theme.accent
                                    }
                                }
                            }

                            MouseArea {
                                id: cwMa
                                anchors.fill: parent
                                hoverEnabled: true
                                cursorShape: Qt.PointingHandCursor
                                onClicked: root.playEpisode(modelData.episode_key)
                            }
                        }
                    }
                }
            }

            // ==================== SLEEK ONE PACE PROGRESS STRIP ====================
            Rectangle {
                id: progressStrip
                visible: !root.isFiltering && (root.sp.totalEpisodes || 0) > 0
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                height: 54
                radius: 12
                color: "#121217"
                border.color: "#24242E"
                border.width: 1

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: 18
                    anchors.rightMargin: 18
                    spacing: 12

                    Text {
                        text: "One Pace Progress"
                        font.family: Theme.fontDisplay
                        font.pixelSize: 13
                        font.weight: Font.Bold
                        color: "#FFFFFF"
                    }

                    Rectangle {
                        height: 20
                        width: pctTxt.implicitWidth + 14
                        radius: Theme.radiusPill
                        color: root.sp.isCaughtUp ? "#2610B981" : "#2BE50914"
                        Text {
                            id: pctTxt
                            anchors.centerIn: parent
                            text: (root.sp.percentComplete || 0).toFixed(1) + "%"
                            font.family: Theme.fontFamily
                            font.pixelSize: 10
                            font.weight: Font.Black
                            color: root.sp.isCaughtUp ? Theme.dubOnePace : "#FF5A63"
                        }
                    }

                    Rectangle {
                        visible: !!root.sp.hasProgress
                        height: 20
                        width: curEpTxt.implicitWidth + 14
                        radius: Theme.radiusPill
                        color: "#1CFFFFFF"
                        Text {
                            id: curEpTxt
                            anchors.centerIn: parent
                            text: (root.sp.currentArcTitle || "") + " · Ep " + (root.sp.currentEpisodeNum || 1)
                            font.family: Theme.fontFamily
                            font.pixelSize: 10
                            font.weight: Font.DemiBold
                            color: "#D8DAE2"
                        }
                    }

                    Rectangle {
                        visible: (root.sp.priorAssumedCount || 0) > 0
                        height: 20
                        width: priorTxt.implicitWidth + 14
                        radius: Theme.radiusPill
                        color: "#243B82F6"
                        Text {
                            id: priorTxt
                            anchors.centerIn: parent
                            text: "Includes " + root.sp.priorAssumedCount + " prior eps"
                            font.family: Theme.fontFamily
                            font.pixelSize: 10
                            font.weight: Font.DemiBold
                            color: "#84B6FF"
                        }
                    }

                    // Inline slim progress bar
                    Rectangle {
                        Layout.fillWidth: true
                        Layout.minimumWidth: 80
                        height: 5
                        radius: 2.5
                        color: "#2B2B36"
                        clip: true
                        Rectangle {
                            height: parent.height
                            width: parent.width * Math.max(0, Math.min(1, root.sp.progressFraction || 0))
                            radius: 2.5
                            color: root.sp.isCaughtUp ? Theme.dubOnePace : Theme.accent
                            Behavior on width { NumberAnimation { duration: 280; easing.type: Easing.OutCubic } }
                        }
                    }

                    Text {
                        text: root.sp.isCaughtUp
                              ? "All caught up!"
                              : ((root.sp.completedEpisodes || 0) + "/" + (root.sp.totalEpisodes || 0)
                                 + "  •  " + (root.sp.episodesLeft || 0) + " left  •  "
                                 + (root.sp.arcsCompleted || 0) + "/" + (root.sp.totalArcs || 0) + " arcs  •  "
                                 + (root.sp.timeLeftLabel || ""))
                        font.family: Theme.fontFamily
                        font.pixelSize: 11
                        font.weight: Font.Medium
                        color: "#B4B8C4"
                    }
                }
            }

            // ==================== COMPACT FILTER CHIPS (SHOWN ONLY WHEN FILTERING/SEARCHING) ====================
            Flow {
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                spacing: 8
                visible: root.isFiltering

                Repeater {
                    model: [
                        { id: "all", label: "All Arcs" },
                        { id: "in_progress", label: "In Progress" },
                        { id: "unwatched", label: "Unwatched" },
                        { id: "onepace", label: "One Pace Dub" },
                        { id: "muhn", label: "Muhn Pace Dub" },
                        { id: "downloaded", label: "Cached" }
                    ]
                    delegate: Rectangle {
                        required property var modelData
                        readonly property bool selected: controller.activeFilter === modelData.id
                        height: 30
                        width: chipTxt.implicitWidth + 24
                        radius: Theme.radiusPill
                        color: selected ? "#2BFFFFFF" : (chipMa.containsMouse ? "#1EFFFFFF" : "#141418")
                        border.color: selected ? "#55FFFFFF" : "#26262F"
                        border.width: 1

                        Text {
                            id: chipTxt
                            anchors.centerIn: parent
                            text: modelData.label
                            font.family: Theme.fontFamily
                            font.pixelSize: 12
                            font.weight: selected ? Font.Bold : Font.Medium
                            color: selected ? "#FFFFFF" : Theme.textSecondary
                        }
                        MouseArea {
                            id: chipMa
                            anchors.fill: parent
                            hoverEnabled: true
                            cursorShape: Qt.PointingHandCursor
                            onClicked: controller.setActiveFilter(modelData.id)
                        }
                    }
                }
            }

            // ==================== SEARCH / FILTER GRID ====================
            ColumnLayout {
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                spacing: 12
                visible: root.isFiltering

                Text {
                    text: (controller.filteredArcs || []).length + " matching arcs"
                    font.family: Theme.fontFamily
                    font.pixelSize: 14
                    font.weight: Font.DemiBold
                    color: Theme.textSecondary
                }

                Flow {
                    Layout.fillWidth: true
                    spacing: 10
                    Repeater {
                        model: controller.filteredArcs || []
                        delegate: ArcCard {
                            required property var modelData
                            arc: modelData
                            onClicked: (slug) => root.openArc(slug)
                        }
                    }
                }

                Text {
                    visible: (controller.filteredArcs || []).length === 0
                    text: "No arcs match your current filter or search."
                    font.family: Theme.fontFamily
                    font.pixelSize: 14
                    color: Theme.textMuted
                    Layout.topMargin: 24
                }
            }

            // ==================== SAGA CAROUSELS (PURE NETFLIX ROWS) ====================
            Repeater {
                model: root.isFiltering ? [] : (controller.sagas || [])
                delegate: ColumnLayout {
                    id: sagaRow
                    required property var modelData
                    Layout.fillWidth: true
                    spacing: 10

                    Text {
                        Layout.leftMargin: 28
                        text: sagaRow.modelData.name
                        font.family: Theme.fontDisplay
                        font.pixelSize: 18
                        font.weight: Font.Bold
                        color: "#F3F4F6"
                    }

                    Item {
                        id: shelfWrap
                        Layout.fillWidth: true
                        Layout.preferredHeight: 152

                        ListView {
                            id: shelf
                            anchors.fill: parent
                            orientation: ListView.Horizontal
                            leftMargin: 28
                            rightMargin: 28
                            spacing: 8
                            clip: false
                            model: sagaRow.modelData.arcs || []
                            boundsBehavior: Flickable.StopAtBounds
                            Behavior on contentX { NumberAnimation { duration: 280; easing.type: Easing.OutCubic } }

                            delegate: ArcCard {
                                required property var modelData
                                anchors.verticalCenter: parent ? parent.verticalCenter : undefined
                                arc: modelData
                                onClicked: (slug) => root.openArc(slug)
                            }
                        }

                        // Subtle floating Netflix chevron arrows over edges on hover
                        HoverHandler { id: shelfHover }

                        Rectangle {
                            property bool showBtn: shelf.contentX > 2 && (shelfHover.hovered || lMa.containsMouse)
                            opacity: showBtn ? 1.0 : 0.0
                            visible: opacity > 0.01
                            anchors.left: parent.left
                            anchors.top: parent.top
                            anchors.bottom: parent.bottom
                            width: 44
                            z: 30
                            color: lMa.containsMouse ? "#B308080A" : "#7308080A"
                            Behavior on opacity { NumberAnimation { duration: 160; easing.type: Easing.OutCubic } }
                            Behavior on color { ColorAnimation { duration: 120 } }
                            Icon { anchors.centerIn: parent; name: "chevron-left"; size: 22; color: "#FFFFFF" }
                            MouseArea {
                                id: lMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                                onClicked: shelf.contentX = Math.max(0, shelf.contentX - 520)
                            }
                        }

                        Rectangle {
                            property bool showBtn: (shelf.contentWidth > shelf.width) && (shelf.contentX < shelf.contentWidth - shelf.width - 2) && (shelfHover.hovered || rMa.containsMouse)
                            opacity: showBtn ? 1.0 : 0.0
                            visible: opacity > 0.01
                            anchors.right: parent.right
                            anchors.top: parent.top
                            anchors.bottom: parent.bottom
                            width: 44
                            z: 30
                            color: rMa.containsMouse ? "#B308080A" : "#7308080A"
                            Behavior on opacity { NumberAnimation { duration: 160; easing.type: Easing.OutCubic } }
                            Behavior on color { ColorAnimation { duration: 120 } }
                            Icon { anchors.centerIn: parent; name: "chevron-right"; size: 22; color: "#FFFFFF" }
                            MouseArea {
                                id: rMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                                onClicked: shelf.contentX = Math.min(Math.max(0, shelf.contentWidth - shelf.width), shelf.contentX + 520)
                            }
                        }
                    }
                }
            }
        }
    }
}
