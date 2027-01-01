import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import "../components"

Rectangle {
    id: root
    required property var controller
    signal backRequested()
    signal toggleFullscreenRequested()
    property bool isFullscreen: false

    color: "#050507"
    focus: true

    readonly property var ch: controller.mangaReaderChapter || ({})
    readonly property var pages: controller.mangaReaderPages || []
    readonly property int pageCount: pages.length
    property string readerMode: (controller.settings && controller.settings.manga_reader_mode) || "vertical" // vertical | single
    property bool rtl: controller.settings && controller.settings.manga_rtl !== undefined ? !!controller.settings.manga_rtl : true
    property real zoomFactor: 1.0
    property int currentPage: 0
    property bool hudVisible: true
    property var pageLocalMap: ({})

    function revealHud() {
        hudVisible = true
        hideTimer.restart()
    }

    function goToPage(idx) {
        if (pageCount <= 0) return
        var target = Math.max(0, Math.min(pageCount - 1, idx))
        currentPage = target
        if (readerMode === "vertical") {
            stripList.positionViewAtIndex(target, ListView.Beginning)
        }
        controller.reportMangaPage(ch.id || "", target, pageCount)
        revealHud()
    }

    function leave() {
        if (ch.id && pageCount > 0) {
            controller.reportMangaPage(ch.id, currentPage, pageCount)
        }
        controller.leaveMangaReader()
        root.backRequested()
    }

    Timer {
        id: hideTimer
        interval: 3000
        onTriggered: if (!controller.mangaReaderLoading && !controller.mangaReaderError) root.hudVisible = false
    }

    Connections {
        target: controller
        function onMangaReaderChanged() {
            var nextMap = {}
            var ps = controller.mangaReaderPages || []
            for (var i = 0; i < ps.length; i++) {
                if (ps[i].local_url) nextMap[i] = ps[i].local_url
            }
            root.pageLocalMap = nextMap
            root.currentPage = controller.mangaReaderStartPage || 0
            if (ps.length > 0 && root.readerMode === "vertical") {
                stripList.positionViewAtIndex(root.currentPage, ListView.Beginning)
            }
            root.revealHud()
            root.forceActiveFocus()
        }
        function onMangaPageDownloaded(chapterId, pageIdx, localUrl) {
            if (!root.ch || root.ch.id !== chapterId) return
            var updated = Object.assign({}, root.pageLocalMap)
            updated[pageIdx] = localUrl
            root.pageLocalMap = updated
        }
    }

    // ==================== VERTICAL STRIP READER ====================
    ListView {
        id: stripList
        anchors.fill: parent
        visible: root.readerMode === "vertical" && !controller.mangaReaderLoading && !controller.mangaReaderError
        model: root.pages
        spacing: 4
        cacheBuffer: 2400
        clip: true
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        onContentYChanged: {
            if (root.pageCount <= 0) return
            var idx = indexAt(width / 2, contentY + height * 0.35)
            if (idx >= 0 && idx !== root.currentPage) {
                root.currentPage = idx
                controller.reportMangaPage(root.ch.id || "", idx, root.pageCount)
            }
        }

        header: Item { width: 1; height: 64 }
        footer: Item {
            width: stripList.width
            height: 150
            RowLayout {
                anchors.centerIn: parent
                spacing: 12
                Rectangle {
                    visible: controller.hasMangaPrevChapter()
                    height: 42; width: 150; radius: Theme.radiusPill
                    color: "#22FFFFFF"; border.color: "#33FFFFFF"; border.width: 1
                    Text { anchors.centerIn: parent; text: "← Prev Chapter"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.Bold; color: "#FFFFFF" }
                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.openMangaPrevChapter() }
                }
                Rectangle {
                    visible: controller.hasMangaNextChapter()
                    height: 42; width: 170; radius: Theme.radiusPill
                    color: Theme.accent
                    Text { anchors.centerIn: parent; text: "Next Chapter →"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.Bold; color: "#FFFFFF" }
                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.openMangaNextChapter() }
                }
            }
        }

        delegate: Item {
            required property var modelData
            required property int index
            readonly property real ar: (modelData.aspect_ratio && modelData.aspect_ratio > 0) ? modelData.aspect_ratio : 0.667
            readonly property real baseW: Math.min(stripList.width * 0.94, 920 * root.zoomFactor)
            width: stripList.width
            height: Math.max(200, baseW / ar)

            Rectangle {
                id: pWrap
                anchors.horizontalCenter: parent.horizontalCenter
                width: baseW
                height: parent.height
                color: "#0C0C10"

                Image {
                    id: pImg
                    anchors.fill: parent
                    source: root.pageLocalMap[index] || ""
                    fillMode: Image.PreserveAspectFit
                    asynchronous: true
                    smooth: true
                    cache: true
                    opacity: status === Image.Ready ? 1.0 : 0.0
                    Behavior on opacity { NumberAnimation { duration: 240; easing.type: Easing.OutCubic } }
                }

                BusyIndicator {
                    anchors.centerIn: parent
                    visible: !root.pageLocalMap[index] || pImg.status === Image.Loading
                    running: visible
                }

                Text {
                    visible: !root.pageLocalMap[index]
                    anchors.horizontalCenter: parent.horizontalCenter
                    anchors.top: parent.top; anchors.topMargin: 24
                    text: "Page " + (index + 1)
                    font.family: Theme.fontFamily; font.pixelSize: 12; color: Theme.textMuted
                }
            }
        }

        MouseArea {
            anchors.fill: parent
            acceptedButtons: Qt.LeftButton
            propagateComposedEvents: true
            hoverEnabled: true
            onPositionChanged: (mouse) => { root.revealHud(); mouse.accepted = false }
            onClicked: {
                root.hudVisible = !root.hudVisible
                if (root.hudVisible) hideTimer.restart()
            }
        }
    }

    // ==================== SINGLE PAGE READER ====================
    Item {
        anchors.fill: parent
        visible: root.readerMode === "single" && !controller.mangaReaderLoading && !controller.mangaReaderError

        Image {
            id: singleImg
            anchors.centerIn: parent
            width: Math.min(parent.width * root.zoomFactor, parent.width)
            height: Math.min(parent.height * root.zoomFactor, parent.height)
            source: root.pageLocalMap[root.currentPage] || ""
            fillMode: Image.PreserveAspectFit
            asynchronous: true
            smooth: true
        }

        BusyIndicator {
            anchors.centerIn: parent
            visible: !root.pageLocalMap[root.currentPage] || singleImg.status === Image.Loading
            running: visible
        }

        // Left / Center / Right tap zones
        MouseArea {
            anchors.left: parent.left; anchors.top: parent.top; anchors.bottom: parent.bottom
            width: parent.width * 0.3
            cursorShape: Qt.PointingHandCursor
            onClicked: {
                if (root.rtl) {
                    if (root.currentPage + 1 < root.pageCount) root.goToPage(root.currentPage + 1)
                    else controller.openMangaNextChapter()
                } else {
                    if (root.currentPage > 0) root.goToPage(root.currentPage - 1)
                    else controller.openMangaPrevChapter()
                }
            }
        }
        MouseArea {
            anchors.centerIn: parent; height: parent.height; width: parent.width * 0.4
            hoverEnabled: true
            onPositionChanged: root.revealHud()
            onClicked: { root.hudVisible = !root.hudVisible; if (root.hudVisible) hideTimer.restart() }
        }
        MouseArea {
            anchors.right: parent.right; anchors.top: parent.top; anchors.bottom: parent.bottom
            width: parent.width * 0.3
            cursorShape: Qt.PointingHandCursor
            onClicked: {
                if (root.rtl) {
                    if (root.currentPage > 0) root.goToPage(root.currentPage - 1)
                    else controller.openMangaPrevChapter()
                } else {
                    if (root.currentPage + 1 < root.pageCount) root.goToPage(root.currentPage + 1)
                    else controller.openMangaNextChapter()
                }
            }
        }
    }

    // ==================== LOADING / ERROR ====================
    ColumnLayout {
        anchors.centerIn: parent
        spacing: 12
        visible: controller.mangaReaderLoading || !!controller.mangaReaderError
        BusyIndicator { Layout.alignment: Qt.AlignHCenter; visible: controller.mangaReaderLoading; running: controller.mangaReaderLoading }
        Text {
            Layout.alignment: Qt.AlignHCenter
            text: controller.mangaReaderLoading ? ("Loading Chapter " + (root.ch.number_label || "") + "...") : controller.mangaReaderError
            font.family: Theme.fontFamily; font.pixelSize: 15; color: controller.mangaReaderError ? Theme.subAmber : "#FFFFFF"
        }
        RowLayout {
            Layout.alignment: Qt.AlignHCenter
            visible: !!controller.mangaReaderError
            spacing: 10
            Rectangle {
                height: 36; width: 92; radius: Theme.radiusPill; color: Theme.accent
                Text { anchors.centerIn: parent; text: "Retry"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: "#FFFFFF" }
                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.openMangaChapter(root.ch.id, root.currentPage) }
            }
            Rectangle {
                height: 36; width: 92; radius: Theme.radiusPill; color: "#22FFFFFF"
                Text { anchors.centerIn: parent; text: "Back"; font.family: Theme.fontFamily; font.pixelSize: 12; color: "#FFFFFF" }
                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: root.leave() }
            }
        }
    }

    // ==================== TOP HUD ====================
    Rectangle {
        id: topBar
        anchors.left: parent.left; anchors.right: parent.right; anchors.top: parent.top
        height: 62
        visible: opacity > 0.01
        opacity: root.hudVisible ? 1.0 : 0.0
        Behavior on opacity { NumberAnimation { duration: 160 } }
        gradient: Gradient {
            GradientStop { position: 0.0; color: "#F2050507" }
            GradientStop { position: 1.0; color: "#00050507" }
        }

        RowLayout {
            anchors.fill: parent; anchors.leftMargin: 20; anchors.rightMargin: 20; spacing: 10

            Rectangle {
                width: 36; height: 36; radius: 18; color: "#22FFFFFF"
                Icon { anchors.centerIn: parent; name: "back"; size: 18 }
                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: root.leave() }
            }

            ColumnLayout {
                spacing: 0
                Text { text: "ONE PIECE  •  Ch. " + (root.ch.number_label || ""); font.family: Theme.fontDisplay; font.pixelSize: 14; font.weight: Font.Bold; color: "#FFFFFF" }
                Text { text: root.ch.title || ""; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textSecondary; elide: Text.ElideRight; Layout.maximumWidth: 340 }
            }

            Item { Layout.fillWidth: true }

            Rectangle {
                height: 30; width: pgPill.implicitWidth + 20; radius: Theme.radiusPill; color: "#22FFFFFF"
                Text { id: pgPill; anchors.centerIn: parent; text: (root.pageCount > 0 ? (root.currentPage + 1) : 0) + " / " + root.pageCount; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: "#FFFFFF" }
            }

            Rectangle {
                height: 30; width: modeTxt.implicitWidth + 20; radius: Theme.radiusPill
                color: "#22FFFFFF"; border.color: "#33FFFFFF"; border.width: 1
                Text { id: modeTxt; anchors.centerIn: parent; text: root.readerMode === "vertical" ? "Vertical" : "Single Page"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Bold; color: "#FFFFFF" }
                MouseArea {
                    anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                    onClicked: {
                        var next = root.readerMode === "vertical" ? "single" : "vertical"
                        root.readerMode = next
                        controller.updateSetting("manga_reader_mode", next)
                        if (next === "vertical") stripList.positionViewAtIndex(root.currentPage, ListView.Beginning)
                        root.revealHud()
                    }
                }
            }

            Rectangle {
                visible: root.readerMode === "single"
                height: 30; width: 48; radius: Theme.radiusPill
                color: root.rtl ? Theme.accent : "#22FFFFFF"
                Text { anchors.centerIn: parent; text: root.rtl ? "RTL" : "LTR"; font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Black; color: "#FFFFFF" }
                MouseArea {
                    anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                    onClicked: { root.rtl = !root.rtl; controller.updateSetting("manga_rtl", root.rtl); root.revealHud() }
                }
            }

            Rectangle {
                width: 30; height: 30; radius: 15; color: "#22FFFFFF"
                Text { anchors.centerIn: parent; text: "−"; font.pixelSize: 16; font.weight: Font.Bold; color: "#FFFFFF" }
                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: { root.zoomFactor = Math.max(0.6, root.zoomFactor - 0.15); root.revealHud() } }
            }
            Rectangle {
                width: 30; height: 30; radius: 15; color: "#22FFFFFF"
                Text { anchors.centerIn: parent; text: "+"; font.pixelSize: 16; font.weight: Font.Bold; color: "#FFFFFF" }
                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: { root.zoomFactor = Math.min(1.8, root.zoomFactor + 0.15); root.revealHud() } }
            }

            Rectangle {
                width: 34; height: 34; radius: 17; color: "#22FFFFFF"
                Icon { anchors.centerIn: parent; name: "external"; size: 15 }
                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: if (root.ch.chapter_url) controller.openExternalUrl(root.ch.chapter_url) }
            }

            Rectangle {
                width: 34; height: 34; radius: 17; color: "#22FFFFFF"
                Icon { anchors.centerIn: parent; name: root.isFullscreen ? "fullscreen-exit" : "fullscreen"; size: 16 }
                MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: root.toggleFullscreenRequested() }
            }
        }
    }

    // ==================== BOTTOM HUD ====================
    Rectangle {
        anchors.left: parent.left; anchors.right: parent.right; anchors.bottom: parent.bottom
        height: 68
        visible: opacity > 0.01 && root.pageCount > 0
        opacity: root.hudVisible ? 1.0 : 0.0
        Behavior on opacity { NumberAnimation { duration: 160 } }
        gradient: Gradient {
            GradientStop { position: 0.0; color: "#00050507" }
            GradientStop { position: 1.0; color: "#F2050507" }
        }

        RowLayout {
            anchors.fill: parent; anchors.leftMargin: 24; anchors.rightMargin: 24; spacing: 14

            Rectangle {
                enabled: controller.hasMangaPrevChapter()
                opacity: enabled ? 1.0 : 0.35
                height: 32; width: 92; radius: Theme.radiusPill; color: "#22FFFFFF"
                Text { anchors.centerIn: parent; text: "← Prev Ch"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Bold; color: "#FFFFFF" }
                MouseArea { anchors.fill: parent; enabled: parent.enabled; cursorShape: Qt.PointingHandCursor; onClicked: controller.openMangaPrevChapter() }
            }

            Slider {
                id: pgSlider
                Layout.fillWidth: true
                from: 0
                to: Math.max(0, root.pageCount - 1)
                stepSize: 1
                value: root.currentPage
                onMoved: root.goToPage(Math.round(value))
                background: Rectangle {
                    x: pgSlider.leftPadding; y: pgSlider.topPadding + pgSlider.availableHeight / 2 - 2
                    width: pgSlider.availableWidth; height: 4; radius: 2; color: "#44FFFFFF"
                    Rectangle { width: pgSlider.visualPosition * parent.width; height: parent.height; radius: 2; color: Theme.accent }
                }
                handle: Rectangle {
                    x: pgSlider.leftPadding + pgSlider.visualPosition * (pgSlider.availableWidth - 14)
                    y: pgSlider.topPadding + pgSlider.availableHeight / 2 - 7
                    width: 14; height: 14; radius: 7; color: "#FFFFFF"; border.color: Theme.accent; border.width: 2
                }
            }

            Rectangle {
                enabled: controller.hasMangaNextChapter()
                opacity: enabled ? 1.0 : 0.35
                height: 32; width: 92; radius: Theme.radiusPill; color: Theme.accent
                Text { anchors.centerIn: parent; text: "Next Ch →"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Bold; color: "#FFFFFF" }
                MouseArea { anchors.fill: parent; enabled: parent.enabled; cursorShape: Qt.PointingHandCursor; onClicked: controller.openMangaNextChapter() }
            }
        }
    }

    // ==================== KEYBOARD SHORTCUTS ====================
    Keys.onPressed: (ev) => {
        if (ev.key === Qt.Key_Escape) {
            if (root.isFullscreen) root.toggleFullscreenRequested()
            else root.leave()
            ev.accepted = true
        } else if (ev.key === Qt.Key_Right) {
            if (root.readerMode === "single" && root.rtl) root.goToPage(root.currentPage - 1)
            else root.goToPage(root.currentPage + 1)
            ev.accepted = true
        } else if (ev.key === Qt.Key_Left) {
            if (root.readerMode === "single" && root.rtl) root.goToPage(root.currentPage + 1)
            else root.goToPage(root.currentPage - 1)
            ev.accepted = true
        } else if (ev.key === Qt.Key_Space || ev.key === Qt.Key_Down) {
            if (root.readerMode === "vertical") stripList.contentY = Math.min(stripList.contentHeight - stripList.height, stripList.contentY + 520)
            else root.goToPage(root.currentPage + 1)
            ev.accepted = true
        } else if (ev.key === Qt.Key_Up) {
            if (root.readerMode === "vertical") stripList.contentY = Math.max(0, stripList.contentY - 520)
            else root.goToPage(root.currentPage - 1)
            ev.accepted = true
        } else if (ev.key === Qt.Key_N) {
            controller.openMangaNextChapter(); ev.accepted = true
        } else if (ev.key === Qt.Key_P) {
            controller.openMangaPrevChapter(); ev.accepted = true
        } else if (ev.key === Qt.Key_F) {
            root.toggleFullscreenRequested(); ev.accepted = true
        }
    }
}
