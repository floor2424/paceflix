import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtQuick.Effects
import "../components"

Item {
    id: root
    required property var controller
    signal openChapter(string chapterId)

    readonly property bool isGpu: GraphicsInfo.api !== GraphicsInfo.Software
    readonly property var info: controller.mangaInfo || ({})
    readonly property var sp: controller.mangaProgressSummary || ({})
    readonly property bool scrolled: chList.contentY > 28

    // Subtle atmospheric ambient wash behind floating hero card
    Item {
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: parent.top
        height: 460
        opacity: Math.max(0, 1.0 - chList.contentY / 320.0)

        Rectangle {
            anchors.fill: parent
            gradient: Gradient {
                GradientStop { position: 0.0; color: "#2A1418" }
                GradientStop { position: 0.55; color: "#120D12" }
                GradientStop { position: 1.0; color: Theme.bg }
            }
        }
        Image {
            anchors.fill: parent
            source: root.info.banner_local || root.info.banner_url || ""
            fillMode: Image.PreserveAspectCrop
            opacity: 0.2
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
        id: chList
        anchors.fill: parent
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        model: controller.mangaChapters || []
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        header: ColumnLayout {
            width: chList.width
            spacing: 18

            // ==================== FLOATING ROUNDED ONE PIECE MANGA HERO ====================
            Item {
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.topMargin: 66
                Layout.preferredHeight: 330

                Rectangle {
                    id: mHeroMask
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
                        maskSource: mHeroMask
                        maskThresholdMin: 0.45
                        maskSpreadAtMin: 0.55
                    }

                    Rectangle {
                        anchors.fill: parent
                        color: "#15151C"
                        gradient: Gradient {
                            orientation: Gradient.Horizontal
                            GradientStop { position: 0.0; color: "#1D1014" }
                            GradientStop { position: 1.0; color: "#101826" }
                        }
                    }

                    Image {
                        id: bannerImg
                        anchors.fill: parent
                        source: root.info.banner_local || root.info.banner_url || ""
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
                            GradientStop { position: 0.0; color: "#E6080A10" }
                            GradientStop { position: 0.44; color: "#A8080A10" }
                            GradientStop { position: 1.0; color: "#33080A10" }
                        }
                    }
                    Rectangle {
                        anchors.left: parent.left
                        anchors.right: parent.right
                        anchors.bottom: parent.bottom
                        height: 150
                        gradient: Gradient {
                            GradientStop { position: 0.0; color: "#00080A10" }
                            GradientStop { position: 1.0; color: "#E6080A10" }
                        }
                    }

                    // Poster thumbnail floating on right side
                    Rectangle {
                        visible: !!(root.info.poster_local || root.info.poster_url)
                        anchors.right: parent.right
                        anchors.verticalCenter: parent.verticalCenter
                        anchors.rightMargin: 32
                        width: 154
                        height: 230
                        radius: 10
                        color: "#14141A"
                        border.color: "#44FFFFFF"
                        border.width: 1
                        clip: true
                        Image {
                            anchors.fill: parent
                            source: root.info.poster_local || root.info.poster_url || ""
                            fillMode: Image.PreserveAspectCrop
                            asynchronous: true
                            smooth: true
                        }
                    }

                    // Left hero text + CTAs
                    ColumnLayout {
                        anchors.left: parent.left
                        anchors.bottom: parent.bottom
                        anchors.leftMargin: 34
                        anchors.bottomMargin: 30
                        width: Math.min(580, parent.width - 250)
                        spacing: 10

                        RowLayout {
                            spacing: 8
                            Rectangle {
                                height: 22
                                width: mBadge.implicitWidth + 16
                                radius: Theme.radiusPill
                                color: Theme.accent
                                Text {
                                    id: mBadge
                                    anchors.centerIn: parent
                                    text: "MANGA  •  ONE PIECE ONLY"
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 10
                                    font.weight: Font.Black
                                    color: "#FFFFFF"
                                }
                            }
                            Text {
                                text: "atsu.moe/manga/sVC2A"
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
                                var bits = []
                                var authors = root.info.authors || []
                                if (authors.length > 0) bits.push(authors[0])
                                if (root.info.status) bits.push(root.info.status)
                                if (root.sp.totalChapters) bits.push(root.sp.totalChapters + " chapters")
                                if (root.info.released) bits.push("Since " + root.info.released)
                                return bits.join("  •  ")
                            }
                        }

                        Text {
                            Layout.fillWidth: true
                            text: root.info.synopsis || ""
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
                                Layout.preferredWidth: readRow.implicitWidth + 34
                                implicitWidth: readRow.implicitWidth + 34
                                implicitHeight: 42
                                radius: Theme.radiusPill
                                color: readMa.containsMouse ? "#FFE5E5E5" : "#FFFFFFFF"
                                enabled: !!(root.sp.resumeChapterId)
                                opacity: enabled ? 1.0 : 0.45
                                RowLayout {
                                    id: readRow
                                    anchors.centerIn: parent
                                    spacing: 8
                                    Icon { name: "play"; size: 13; color: "#111113" }
                                    Text {
                                        text: root.sp.hasProgress
                                              ? ("Resume Ch. " + root.sp.resumeChapterLabel)
                                              : "Read Chapter 1"
                                        font.family: Theme.fontFamily
                                        font.pixelSize: 13
                                        font.weight: Font.Bold
                                        color: "#111113"
                                    }
                                }
                                MouseArea {
                                    id: readMa
                                    anchors.fill: parent
                                    hoverEnabled: true
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: if (root.sp.resumeChapterId) root.openChapter(root.sp.resumeChapterId)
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
                                enabled: !!(root.sp.latestChapterId)
                                opacity: enabled ? 1.0 : 0.45
                                Text {
                                    id: latTxt
                                    anchors.centerIn: parent
                                    text: root.sp.latestChapterLabel ? ("Latest: Ch. " + root.sp.latestChapterLabel) : "Latest"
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
                                    onClicked: if (root.sp.latestChapterId) root.openChapter(root.sp.latestChapterId)
                                }
                            }

                            Rectangle {
                                Layout.preferredHeight: 42
                                Layout.preferredWidth: webTxt.implicitWidth + 26
                                implicitWidth: webTxt.implicitWidth + 26
                                implicitHeight: 42
                                radius: Theme.radiusPill
                                color: webMa.containsMouse ? "#33FFFFFF" : "transparent"
                                border.color: "#33FFFFFF"
                                border.width: 1
                                RowLayout {
                                    id: webTxt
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
                                    onClicked: controller.openExternalUrl("https://atsu.moe/manga/sVC2A")
                                }
                            }
                        }
                    }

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

            // ==================== MANGA PROGRESS STRIP ====================
            Rectangle {
                visible: (root.sp.totalChapters || 0) > 0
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

                    Text { text: "Manga Progress"; font.family: Theme.fontDisplay; font.pixelSize: 13; font.weight: Font.Bold; color: "#FFFFFF" }

                    Rectangle {
                        height: 20; width: mpPct.implicitWidth + 14; radius: Theme.radiusPill
                        color: root.sp.isCaughtUp ? "#2610B981" : "#2BE50914"
                        Text {
                            id: mpPct; anchors.centerIn: parent
                            text: (root.sp.percentComplete || 0).toFixed(1) + "%"
                            font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Black
                            color: root.sp.isCaughtUp ? Theme.dubOnePace : "#FF5A63"
                        }
                    }

                    Rectangle {
                        visible: (root.sp.priorAssumedCount || 0) > 0
                        height: 20; width: mPr.implicitWidth + 14; radius: Theme.radiusPill
                        color: "#243B82F6"
                        Text {
                            id: mPr; anchors.centerIn: parent
                            text: "Includes " + root.sp.priorAssumedCount + " prior ch"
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
                        text: (root.sp.completedChapters || 0) + "/" + (root.sp.totalChapters || 0) + " read  •  " + (root.sp.chaptersLeft || 0) + " left"
                        font.family: Theme.fontFamily; font.pixelSize: 11; color: "#B4B8C4"
                    }
                }
            }

            // ==================== ARC QUICK-JUMP PILLS ====================
            Flickable {
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.preferredHeight: 32
                contentWidth: arcJumpRow.implicitWidth
                clip: true

                Row {
                    id: arcJumpRow
                    spacing: 6
                    Repeater {
                        model: [
                            { l: "Romance Dawn", n: 1 },
                            { l: "Arlong Park", n: 69 },
                            { l: "Alabasta", n: 155 },
                            { l: "Skypiea", n: 237 },
                            { l: "Water 7", n: 322 },
                            { l: "Enies Lobby", n: 375 },
                            { l: "Thriller Bark", n: 442 },
                            { l: "Marineford", n: 550 },
                            { l: "Timeskip", n: 598 },
                            { l: "Dressrosa", n: 700 },
                            { l: "Whole Cake", n: 825 },
                            { l: "Wano", n: 909 },
                            { l: "Egghead", n: 1058 },
                            { l: "Elbaph", n: 1126 }
                        ]
                        delegate: Rectangle {
                            required property var modelData
                            height: 30; width: ajTxt.implicitWidth + 20; radius: Theme.radiusPill
                            color: ajMa.containsMouse ? "#2BFFFFFF" : "#16161B"
                            border.color: "#26262F"; border.width: 1
                            Text {
                                id: ajTxt; anchors.centerIn: parent
                                text: modelData.l + " (" + modelData.n + ")"
                                font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Medium
                                color: ajMa.containsMouse ? "#FFFFFF" : "#C4C7D0"
                            }
                            MouseArea {
                                id: ajMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                                onClicked: {
                                    var cid = controller.findMangaChapterIdByNumber(modelData.n)
                                    if (cid) root.openChapter(cid)
                                }
                            }
                        }
                    }
                }
            }

            // ==================== CHAPTER CONTROLS ROW ====================
            RowLayout {
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.bottomMargin: 8
                spacing: 10

                Text {
                    text: "Chapters (" + (controller.mangaChapters || []).length + ")"
                    font.family: Theme.fontDisplay
                    font.pixelSize: 18
                    font.weight: Font.Bold
                    color: "#FFFFFF"
                }

                Item { Layout.fillWidth: true }

                Rectangle {
                    Layout.preferredWidth: 230
                    height: 32
                    radius: Theme.radiusPill
                    color: "#16161B"
                    border.color: chSearch.activeFocus ? Theme.accent : "#2B2B35"
                    border.width: 1
                    RowLayout {
                        anchors.fill: parent; anchors.leftMargin: 12; anchors.rightMargin: 10; spacing: 6
                        Icon { name: "search"; size: 13; color: Theme.textMuted }
                        TextInput {
                            id: chSearch
                            Layout.fillWidth: true
                            font.family: Theme.fontFamily; font.pixelSize: 12; color: "#FFFFFF"
                            clip: true; selectByMouse: true
                            text: controller.mangaSearchQuery || ""
                            onTextChanged: controller.setMangaSearchQuery(text)
                            Text {
                                visible: !chSearch.text
                                text: "Filter chapter # or title..."
                                font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted
                                anchors.verticalCenter: parent.verticalCenter
                            }
                        }
                    }
                }

                Rectangle {
                    height: 32; width: sortTxt.implicitWidth + 22; radius: Theme.radiusPill
                    color: sortMa.containsMouse ? "#2BFFFFFF" : "#16161B"
                    border.color: "#2B2B35"; border.width: 1
                    Text {
                        id: sortTxt; anchors.centerIn: parent
                        text: controller.mangaSortAsc ? "Ch. 1 → Latest" : "Newest First"
                        font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Bold; color: "#FFFFFF"
                    }
                    MouseArea {
                        id: sortMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: controller.toggleMangaSort()
                    }
                }

                Rectangle {
                    height: 32; width: refChTxt.implicitWidth + 20; radius: Theme.radiusPill
                    color: refChMa.containsMouse ? "#2BFFFFFF" : "#16161B"
                    border.color: "#2B2B35"; border.width: 1
                    Text { id: refChTxt; anchors.centerIn: parent; text: "Sync"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: "#C8CDD6" }
                    MouseArea {
                        id: refChMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: controller.loadMangaCatalog(true)
                    }
                }
            }

            // Loading / Error state banner
            RowLayout {
                visible: controller.mangaLoading || !!controller.mangaError
                Layout.fillWidth: true
                Layout.leftMargin: 28
                Layout.rightMargin: 28
                Layout.bottomMargin: 12
                spacing: 10
                BusyIndicator { visible: controller.mangaLoading; running: controller.mangaLoading; Layout.preferredWidth: 24; Layout.preferredHeight: 24 }
                Text {
                    text: controller.mangaLoading ? "Loading One Piece chapters from atsu.moe..." : controller.mangaError
                    font.family: Theme.fontFamily; font.pixelSize: 13
                    color: controller.mangaError ? Theme.subAmber : Theme.textSecondary
                }
            }
        }

        delegate: Item {
            required property var modelData
            width: chList.width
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

                // Thin read progress edge on bottom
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
                        Layout.preferredWidth: 74
                        text: "Ch. " + modelData.number_label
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
                        visible: !!modelData.official
                        height: 18; width: offLbl.implicitWidth + 12; radius: 3
                        color: "#2210B981"; border.color: "#5510B981"; border.width: 1
                        Text { id: offLbl; anchors.centerIn: parent; text: "Official"; font.family: Theme.fontFamily; font.pixelSize: 9; font.weight: Font.Bold; color: Theme.dubOnePace }
                    }

                    Text {
                        visible: (modelData.page_count || 0) > 0
                        text: (modelData.page_count || 0) + "p"
                        font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted
                    }

                    Rectangle {
                        width: 30; height: 30; radius: 15
                        color: chkMa.containsMouse ? "#2BFFFFFF" : "transparent"
                        Icon {
                            anchors.centerIn: parent
                            name: modelData.completed ? "check-circle" : "check"
                            size: 16
                            color: modelData.completed ? Theme.dubOnePace : "#55FFFFFF"
                        }
                        MouseArea {
                            id: chkMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                            onClicked: controller.toggleMangaChapterRead(modelData.id)
                        }
                    }
                }

                MouseArea {
                    id: rowMa; anchors.fill: parent; anchors.rightMargin: 44; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: root.openChapter(modelData.id)
                }
            }
        }
    }
}
