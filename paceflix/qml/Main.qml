import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtQuick.Window
import "components"
import "views"

ApplicationWindow {
    id: win
    visible: true
    width: 1320
    height: 820
    minimumWidth: 960
    minimumHeight: 620
    title: "PaceFlix — One Pace & Muhn Pace Dub"
    color: Theme.bg

    // Navigation state: "home" | "normal_op" | "normal_op_player" | "arc" | "player" | "manga" | "manga_reader" | "downloads" | "settings"
    property string currentView: "home"
    property string previousView: "home"
    property bool wasFullscreen: false
    property bool searchExpanded: false
    property bool normalOpPlayerActivated: false
    property string toastText: ""
    property string toastKind: "info"
    property bool toastVisible: false
    readonly property bool isImmersiveView: currentView === "player" || currentView === "manga_reader" || currentView === "normal_op_player"

    function openArcView(slug) {
        previousView = (currentView === "player") ? previousView : currentView
        appController.openArc(slug)
        currentView = "arc"
    }

    function openPlayerView(episodeKey) {
        if (currentView !== "player") previousView = currentView
        appController.playEpisode(episodeKey)
        currentView = "player"
        playerView.forceActiveFocus()
    }

    function openNormalOnePieceTab() {
        appController.loadNormalOpCatalog(false)
        currentView = "normal_op"
    }

    function openNormalOpEpisodeView(epNum) {
        normalOpPlayerActivated = true
        appController.openNormalOpEpisode(epNum)
        currentView = "normal_op_player"
    }

    function openMangaTab() {
        appController.loadMangaCatalog(false)
        currentView = "manga"
    }

    function openMangaChapterView(chapterId) {
        appController.openMangaChapter(chapterId)
        currentView = "manga_reader"
        mangaReaderView.forceActiveFocus()
    }

    function leavePlayerView() {
        if (win.visibility === Window.FullScreen) {
            win.showNormal()
        }
        currentView = previousView || "home"
    }

    function toggleFullscreen() {
        if (win.visibility === Window.FullScreen) win.showNormal()
        else win.showFullScreen()
    }

    function showToast(msg, kind) {
        toastText = msg
        toastKind = kind || "info"
        toastVisible = true
        toastTimer.restart()
    }

    Timer {
        id: toastTimer
        interval: 3800
        onTriggered: win.toastVisible = false
    }

    Connections {
        target: appController
        function onToastRequested(msg, kind) {
            win.showToast(msg, kind)
        }
    }

    onClosing: {
        appController.shutdown()
    }

    // ==================== VIEWS WITH SMOOTH CROSSFADE TRANSITIONS ====================
    HomeView {
        id: homeView
        anchors.fill: parent
        controller: appController
        opacity: win.currentView === "home" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 220; easing.type: Easing.OutCubic } }
        onOpenArc: (slug) => win.openArcView(slug)
        onPlayEpisode: (key) => win.openPlayerView(key)
    }

    NormalOnePieceView {
        id: normalOpView
        anchors.fill: parent
        controller: appController
        opacity: win.currentView === "normal_op" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 220; easing.type: Easing.OutCubic } }
        onOpenEpisode: (epNum) => win.openNormalOpEpisodeView(epNum)
    }

    Loader {
        id: normalOpPlayerLoader
        anchors.fill: parent
        active: win.normalOpPlayerActivated
        opacity: win.currentView === "normal_op_player" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 200; easing.type: Easing.OutCubic } }
        source: "views/NormalOpPlayerView.qml"
        onLoaded: {
            item.controller = appController
            item.isFullscreen = Qt.binding(function() { return win.visibility === Window.FullScreen })
            item.backRequested.connect(function() {
                if (win.visibility === Window.FullScreen) win.showNormal()
                appController.leaveNormalOpPlayer()
                win.currentView = "normal_op"
            })
            item.toggleFullscreenRequested.connect(win.toggleFullscreen)
        }
    }

    ArcDetailView {
        id: arcView
        anchors.fill: parent
        controller: appController
        opacity: win.currentView === "arc" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 220; easing.type: Easing.OutCubic } }
        onBackRequested: win.currentView = "home"
        onPlayEpisode: (key) => win.openPlayerView(key)
    }

    DownloadsView {
        id: downloadsView
        anchors.fill: parent
        controller: appController
        opacity: win.currentView === "downloads" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 220; easing.type: Easing.OutCubic } }
        onPlayEpisode: (key) => win.openPlayerView(key)
    }

    SettingsView {
        id: settingsView
        anchors.fill: parent
        controller: appController
        opacity: win.currentView === "settings" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 220; easing.type: Easing.OutCubic } }
    }

    PlayerView {
        id: playerView
        anchors.fill: parent
        controller: appController
        opacity: win.currentView === "player" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 200; easing.type: Easing.OutCubic } }
        isFullscreen: win.visibility === Window.FullScreen
        onBackRequested: win.leavePlayerView()
        onToggleFullscreenRequested: win.toggleFullscreen()
    }

    MangaView {
        id: mangaView
        anchors.fill: parent
        controller: appController
        opacity: win.currentView === "manga" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 220; easing.type: Easing.OutCubic } }
        onOpenChapter: (cid) => win.openMangaChapterView(cid)
    }

    MangaReaderView {
        id: mangaReaderView
        anchors.fill: parent
        controller: appController
        opacity: win.currentView === "manga_reader" ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 200; easing.type: Easing.OutCubic } }
        isFullscreen: win.visibility === Window.FullScreen
        onBackRequested: {
            if (win.visibility === Window.FullScreen) win.showNormal()
            win.currentView = "manga"
        }
        onToggleFullscreenRequested: win.toggleFullscreen()
    }

    // ==================== NETFLIX-STYLE TOP NAVBAR (HIDDEN IN PLAYER/READER) ====================
    Rectangle {
        id: navBar
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: parent.top
        height: 60
        visible: !win.isImmersiveView
        gradient: Gradient {
            GradientStop { position: 0.0; color: ((win.currentView === "home" && !homeView.scrolled) || (win.currentView === "manga" && !mangaView.scrolled) || (win.currentView === "normal_op" && !normalOpView.scrolled)) ? "#E0080A0F" : "#FA08080A" }
            GradientStop { position: 1.0; color: ((win.currentView === "home" && !homeView.scrolled) || (win.currentView === "manga" && !mangaView.scrolled) || (win.currentView === "normal_op" && !normalOpView.scrolled)) ? "#00080A0F" : "#EB08080A" }
        }

        RowLayout {
            anchors.fill: parent
            anchors.leftMargin: 28
            anchors.rightMargin: 28
            spacing: 14

            // Bold Netflix-red brand wordmark with subtle press animation
            Text {
                text: "PACEFLIX"
                font.family: Theme.fontDisplay
                font.pixelSize: 21
                font.weight: Font.Black
                color: Theme.accent
                rightPadding: 6
                scale: brandMa.pressed ? 0.94 : (brandMa.containsMouse ? 1.04 : 1.0)
                Behavior on scale { NumberAnimation { duration: 140; easing.type: Easing.OutCubic } }
                MouseArea {
                    id: brandMa
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: {
                        searchField.text = ""
                        win.searchExpanded = false
                        appController.setSearchQuery("")
                        appController.setActiveFilter("all")
                        win.currentView = "home"
                    }
                }
            }

            // Frosted pill navigation tabs with animated sliding indicator
            Item {
                id: navTabsContainer
                Layout.preferredHeight: 32
                Layout.preferredWidth: navTabsRow.implicitWidth
                implicitWidth: navTabsRow.implicitWidth

                Rectangle {
                    id: activePill
                    height: 30
                    y: 1
                    radius: Theme.radiusPill
                    color: "#2BFFFFFF"
                    border.color: "#1CFFFFFF"
                    border.width: 1
                    visible: width > 4
                    Behavior on x { NumberAnimation { duration: 230; easing.type: Easing.OutCubic } }
                    Behavior on width { NumberAnimation { duration: 230; easing.type: Easing.OutCubic } }
                }

                Row {
                    id: navTabsRow
                    spacing: 2
                    anchors.verticalCenter: parent.verticalCenter

                    Repeater {
                        id: navRepeater
                        model: [
                            { id: "home", label: "Home", flt: "all" },
                            { id: "normal_op", label: "One Piece", flt: "" },
                            { id: "onepace", label: "One Pace", flt: "onepace" },
                            { id: "muhn", label: "Muhn Pace", flt: "muhn" },
                            { id: "in_progress", label: "Progress", flt: "in_progress" },
                            { id: "manga", label: "Manga", flt: "" },
                            { id: "downloads", label: "Downloads", flt: "" },
                            { id: "settings", label: "Settings", flt: "" }
                        ]
                        delegate: Rectangle {
                            id: tabItem
                            required property var modelData
                            readonly property bool active: {
                                if (modelData.id === "normal_op" || modelData.id === "manga" || modelData.id === "downloads" || modelData.id === "settings") {
                                    return win.currentView === modelData.id
                                }
                                if (win.currentView !== "home" && win.currentView !== "arc") return false
                                return (appController.activeFilter || "all") === modelData.flt
                            }
                            onActiveChanged: if (active) { activePill.x = x; activePill.width = width }
                            onXChanged: if (active) activePill.x = x
                            onWidthChanged: if (active) activePill.width = width
                            Component.onCompleted: if (active) { activePill.x = x; activePill.width = width }

                            height: 30
                            width: navInner.implicitWidth + 18
                            radius: Theme.radiusPill
                            color: (!active && navMa.containsMouse) ? "#14FFFFFF" : "transparent"
                            scale: navMa.pressed ? 0.95 : 1.0
                            Behavior on color { ColorAnimation { duration: 140 } }
                            Behavior on scale { NumberAnimation { duration: 90 } }

                            Row {
                                id: navInner
                                anchors.centerIn: parent
                                spacing: 5
                                Text {
                                    text: tabItem.modelData.label
                                    font.family: Theme.fontFamily
                                    font.pixelSize: 12
                                    font.weight: tabItem.active ? Font.Bold : Font.Medium
                                    color: tabItem.active ? "#FFFFFF" : (navMa.containsMouse ? "#FFFFFF" : "#C8CDD6")
                                    Behavior on color { ColorAnimation { duration: 130 } }
                                }
                                Rectangle {
                                    visible: tabItem.modelData.id === "downloads" && (appController.downloads || []).length > 0
                                    anchors.verticalCenter: parent.verticalCenter
                                    width: 15; height: 15; radius: 7.5
                                    color: Theme.accent
                                    Text {
                                        anchors.centerIn: parent
                                        text: "" + (appController.downloads || []).length
                                        font.family: Theme.fontFamily
                                        font.pixelSize: 9
                                        font.weight: Font.Black
                                        color: "#FFFFFF"
                                    }
                                }
                            }

                            MouseArea {
                                id: navMa
                                anchors.fill: parent
                                hoverEnabled: true
                                cursorShape: Qt.PointingHandCursor
                                onClicked: {
                                    if (tabItem.modelData.id === "normal_op") {
                                        win.openNormalOnePieceTab()
                                    } else if (tabItem.modelData.id === "manga") {
                                        win.openMangaTab()
                                    } else if (tabItem.modelData.id === "downloads" || tabItem.modelData.id === "settings") {
                                        win.currentView = tabItem.modelData.id
                                    } else {
                                        appController.setActiveFilter(tabItem.modelData.flt)
                                        win.currentView = "home"
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Item { Layout.fillWidth: true }

            // Expandable Search icon -> sleek pill bar (matches Netflix top-right)
            Rectangle {
                id: searchWrap
                readonly property bool open: win.searchExpanded || searchField.text.length > 0 || searchField.activeFocus
                Layout.preferredWidth: open ? 236 : 36
                height: 34
                radius: Theme.radiusPill
                color: open ? "#CC14161D" : (searchIconMa.containsMouse ? "#26FFFFFF" : "transparent")
                border.color: open ? "#44FFFFFF" : "transparent"
                border.width: open ? 1 : 0
                clip: true
                Behavior on Layout.preferredWidth { NumberAnimation { duration: 190; easing.type: Easing.OutCubic } }

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: searchWrap.open ? 11 : 9
                    anchors.rightMargin: searchWrap.open ? 10 : 9
                    spacing: 8

                    Icon {
                        name: "search"
                        size: 17
                        color: "#FFFFFF"
                        MouseArea {
                            id: searchIconMa
                            anchors.fill: parent
                            anchors.margins: -6
                            hoverEnabled: true
                            cursorShape: Qt.PointingHandCursor
                            onClicked: {
                                win.searchExpanded = true
                                searchField.forceActiveFocus()
                            }
                        }
                    }

                    TextInput {
                        id: searchField
                        Layout.fillWidth: true
                        visible: searchWrap.open
                        font.family: Theme.fontFamily
                        font.pixelSize: 13
                        color: "#FFFFFF"
                        clip: true
                        selectByMouse: true
                        onActiveFocusChanged: {
                            if (!activeFocus && text.length === 0) win.searchExpanded = false
                        }
                        onTextChanged: {
                            appController.setSearchQuery(text)
                            if (text.length > 0 && win.currentView !== "home") win.currentView = "home"
                        }
                        Keys.onEscapePressed: {
                            text = ""
                            win.searchExpanded = false
                            focus = false
                        }
                        Text {
                            visible: !searchField.text
                            text: "Arcs, sagas..."
                            font.family: Theme.fontFamily
                            font.pixelSize: 12
                            color: Theme.textMuted
                            anchors.verticalCenter: parent.verticalCenter
                        }
                    }

                    Icon {
                        visible: searchWrap.open && searchField.text.length > 0
                        name: "close"
                        size: 12
                        color: Theme.textSecondary
                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: {
                                searchField.text = ""
                                win.searchExpanded = false
                            }
                        }
                    }
                }
            }

            // Refresh / Sync icon button with red notification dot when syncing
            Item {
                width: 34; height: 34
                Rectangle {
                    anchors.fill: parent
                    radius: 17
                    color: refMa.containsMouse ? "#26FFFFFF" : "transparent"
                }
                Icon {
                    id: refIcon
                    anchors.centerIn: parent
                    name: "refresh"
                    size: 17
                    color: "#FFFFFF"
                    RotationAnimation on rotation {
                        running: appController.loadingCatalog
                        from: 0; to: 360; duration: 900; loops: Animation.Infinite
                    }
                }
                Rectangle {
                    visible: appController.loadingCatalog
                    width: 8; height: 8; radius: 4
                    color: Theme.accent
                    anchors.right: parent.right
                    anchors.top: parent.top
                    anchors.margins: 4
                }
                MouseArea {
                    id: refMa
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: appController.refreshCatalog()
                }
            }

            // Compact Netflix-style profile avatar badge (opens Settings)
            Rectangle {
                width: 30; height: 30
                radius: 6
                gradient: Gradient {
                    GradientStop { position: 0.0; color: "#E50914" }
                    GradientStop { position: 1.0; color: "#991B1B" }
                }
                border.color: profMa.containsMouse ? "#AAFFFFFF" : "#33FFFFFF"
                border.width: 1
                Text {
                    anchors.centerIn: parent
                    text: "OP"
                    font.family: Theme.fontDisplay
                    font.pixelSize: 11
                    font.weight: Font.Black
                    color: "#FFFFFF"
                }
                MouseArea {
                    id: profMa
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: win.currentView = "settings"
                }
            }
        }
    }

    // ==================== ANIMATED GLOBAL TOAST ====================
    Rectangle {
        opacity: win.toastVisible && win.toastText.length > 0 ? 1.0 : 0.0
        visible: opacity > 0.01
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.bottom: parent.bottom
        anchors.bottomMargin: (win.toastVisible ? 1 : 0) * (win.isImmersiveView ? 124 : 28) + (win.toastVisible ? 0 : 8)
        height: 40
        width: toastLbl.implicitWidth + 36
        radius: Theme.radiusPill
        color: "#F218181E"
        border.color: {
            if (win.toastKind === "success") return Theme.dubOnePace
            if (win.toastKind === "warning") return Theme.subAmber
            if (win.toastKind === "error") return Theme.danger
            return Theme.borderStrong
        }
        border.width: 1.5
        z: 999
        Behavior on opacity { NumberAnimation { duration: 220; easing.type: Easing.OutCubic } }
        Behavior on anchors.bottomMargin { NumberAnimation { duration: 240; easing.type: Easing.OutCubic } }

        Text {
            id: toastLbl
            anchors.centerIn: parent
            text: win.toastText
            font.family: Theme.fontFamily
            font.pixelSize: 13
            font.weight: Font.Medium
            color: Theme.textPrimary
        }
    }
}
