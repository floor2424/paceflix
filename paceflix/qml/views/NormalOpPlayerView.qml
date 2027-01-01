import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtWebEngine
import "../components"

Item {
    id: root
    property var controller: null
    property bool isFullscreen: false
    property bool webFullscreen: false
    property bool fullPageMode: false

    signal backRequested()
    signal toggleFullscreenRequested()

    readonly property var ep: (controller && controller.normalOpActiveEp) ? controller.normalOpActiveEp : ({})
    readonly property var servers: (controller && controller.normalOpServers) ? controller.normalOpServers : []
    readonly property string activeLinkId: (controller && controller.normalOpActiveLinkId) ? controller.normalOpActiveLinkId : ""
    readonly property string embedUrl: (controller && controller.normalOpEmbedUrl) ? controller.normalOpEmbedUrl : ""
    readonly property var kiwiLinks: (controller && controller.normalOpKiwiLinks) ? controller.normalOpKiwiLinks : []
    readonly property bool resolving: !!(controller && controller.normalOpPlayerLoading)
    readonly property string playerError: (controller && controller.normalOpPlayerError) ? controller.normalOpPlayerError : ""
    readonly property bool epWatched: !!(controller && controller.normalOpActiveEpWatched)
    readonly property string targetUrl: root.fullPageMode ? (root.ep.page_url || "") : root.embedUrl
    readonly property string epKey: root.ep.number !== undefined ? String(root.ep.number) : ""
    readonly property bool canPrev: root.epKey !== "" && !!(root.controller && root.controller.hasNormalOpPrev())
    readonly property bool canNext: root.epKey !== "" && !!(root.controller && root.controller.hasNormalOpNext())
    readonly property string activeServerType: {
        for (var i = 0; i < root.servers.length; i++) {
            if (root.servers[i].link_id === root.activeLinkId) return root.servers[i].type
        }
        return (root.controller && root.controller.normalOpAudioMode) ? root.controller.normalOpAudioMode : "dub"
    }
    readonly property bool hasDubServers: root.servers.some(function(s) { return s.type === "dub" })
    readonly property bool hasSubServers: root.servers.some(function(s) { return s.type === "sub" })
    readonly property var visibleServers: root.servers.filter(function(s) { return s.type === root.activeServerType })

    onEpKeyChanged: {
        root.fullPageMode = false
        root.webFullscreen = false
    }

    onTargetUrlChanged: {
        web.url = root.targetUrl ? root.targetUrl : "about:blank"
    }

    Rectangle {
        anchors.fill: parent
        color: "#000000"
    }

    // ==================== DARK CONTROL BAR ====================
    Rectangle {
        id: topBar
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: parent.top
        height: root.webFullscreen ? 0 : 54
        visible: !root.webFullscreen
        color: "#0C0C10"
        z: 10
        clip: true

        Rectangle {
            anchors.left: parent.left
            anchors.right: parent.right
            anchors.bottom: parent.bottom
            height: 1
            color: "#1E1E28"
        }

        // Animated red page-load progress line
        Rectangle {
            anchors.left: parent.left
            anchors.bottom: parent.bottom
            height: 2
            width: parent.width * (web.loadProgress / 100.0)
            color: Theme.accent
            opacity: web.loading ? 1.0 : 0.0
            Behavior on width { NumberAnimation { duration: 140 } }
            Behavior on opacity { NumberAnimation { duration: 240 } }
        }

        RowLayout {
            anchors.fill: parent
            anchors.leftMargin: 16
            anchors.rightMargin: 16
            spacing: 8

            // Back pill
            Rectangle {
                Layout.preferredHeight: 32
                Layout.preferredWidth: bkRow.implicitWidth + 20
                radius: Theme.radiusPill
                color: bkMa.containsMouse ? "#2BFFFFFF" : "#18FFFFFF"
                border.color: "#28FFFFFF"; border.width: 1
                RowLayout {
                    id: bkRow; anchors.centerIn: parent; spacing: 5
                    Icon { name: "back"; size: 13 }
                    Text { text: "Episodes"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: "#FFFFFF" }
                }
                MouseArea {
                    id: bkMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: {
                        root.webFullscreen = false
                        root.backRequested()
                    }
                }
            }

            // Title block
            ColumnLayout {
                Layout.preferredWidth: 210
                Layout.maximumWidth: 250
                spacing: 0
                Text {
                    text: root.ep.number_label ? ("ONE PIECE  •  Ep " + root.ep.number_label) : "ONE PIECE"
                    font.family: Theme.fontDisplay
                    font.pixelSize: 11
                    font.weight: Font.Bold
                    color: Theme.accent
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }
                Text {
                    text: root.ep.title || ""
                    font.family: Theme.fontFamily
                    font.pixelSize: 12
                    font.weight: Font.Medium
                    color: "#FFFFFF"
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }
            }

            // Audio selector (Dub / Sub) + Server pills for active audio type
            Row {
                spacing: 6
                visible: root.servers.length > 0 && !root.fullPageMode

                Rectangle {
                    height: 28
                    width: pAudRow.implicitWidth + 6
                    radius: Theme.radiusPill
                    color: "#16161C"
                    border.color: "#2A2A36"
                    border.width: 1
                    Row {
                        id: pAudRow
                        anchors.centerIn: parent
                        spacing: 2
                        Repeater {
                            model: [
                                { k: "dub", l: "DUB", avail: root.hasDubServers },
                                { k: "sub", l: "SUB", avail: root.hasSubServers }
                            ]
                            delegate: Rectangle {
                                required property var modelData
                                readonly property bool sel: root.activeServerType === modelData.k
                                height: 22
                                width: paTxt.implicitWidth + 14
                                radius: Theme.radiusPill
                                opacity: modelData.avail ? 1.0 : 0.32
                                color: sel ? (modelData.k === "dub" ? "#2E10B981" : "#2EF59E0B") : "transparent"
                                Text {
                                    id: paTxt; anchors.centerIn: parent
                                    text: modelData.l
                                    font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Bold
                                    color: sel ? (modelData.k === "dub" ? Theme.dubOnePace : Theme.subAmber) : "#A8ADB8"
                                }
                                MouseArea {
                                    anchors.fill: parent
                                    enabled: modelData.avail
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: {
                                        if (!root.controller) return
                                        root.controller.setNormalOpAudioMode(modelData.k)
                                    }
                                }
                            }
                        }
                    }
                }

                Repeater {
                    model: root.visibleServers
                    delegate: Rectangle {
                        required property var modelData
                        readonly property bool sel: root.activeLinkId === modelData.link_id
                        readonly property bool isDub: modelData.type === "dub"
                        height: 28
                        width: sTxt.implicitWidth + 18
                        radius: Theme.radiusPill
                        color: sel ? (isDub ? "#2410B981" : "#24F59E0B") : (sMa.containsMouse ? "#26FFFFFF" : "#15151C")
                        border.color: sel ? (isDub ? Theme.dubOnePace : Theme.subAmber) : "#2A2A36"
                        border.width: 1
                        Behavior on color { ColorAnimation { duration: 120 } }
                        Text {
                            id: sTxt; anchors.centerIn: parent
                            text: modelData.name
                            font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Bold
                            color: sel ? (isDub ? Theme.dubOnePace : Theme.subAmber) : "#D0D4DE"
                        }
                        MouseArea {
                            id: sMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                            onClicked: if (root.controller) root.controller.selectNormalOpServer(modelData.link_id)
                        }
                    }
                }
            }

            Item { Layout.fillWidth: true }

            // KiwiSub Download pills (opens in external browser)
            Row {
                spacing: 4
                visible: root.kiwiLinks.length > 0
                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    text: "KiwiSub:"
                    font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Bold; color: Theme.textMuted
                    rightPadding: 2
                }
                Repeater {
                    model: root.kiwiLinks
                    delegate: Rectangle {
                        required property var modelData
                        height: 26
                        width: kTxt.implicitWidth + 14
                        radius: Theme.radiusPill
                        color: kMa.containsMouse ? "#303B82F6" : "#183B82F6"
                        border.color: "#553B82F6"; border.width: 1
                        Text {
                            id: kTxt; anchors.centerIn: parent
                            text: "↓ " + modelData.quality
                            font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Bold; color: "#84B6FF"
                        }
                        ToolTip.visible: kMa.containsMouse
                        ToolTip.text: "Open KiwiSub " + modelData.quality + " download page (Sub) in browser"
                        MouseArea {
                            id: kMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                            onClicked: if (root.controller) root.controller.openExternalUrl(modelData.url)
                        }
                    }
                }
            }

            // Full Page toggle (animesuge.cz ep-N vs clean embed)
            Rectangle {
                Layout.preferredHeight: 28
                Layout.preferredWidth: fpTxt.implicitWidth + 18
                radius: Theme.radiusPill
                color: root.fullPageMode ? "#2CE50914" : (fpMa.containsMouse ? "#26FFFFFF" : "transparent")
                border.color: root.fullPageMode ? Theme.accent : "#33FFFFFF"; border.width: 1
                Text { id: fpTxt; anchors.centerIn: parent; text: "Full Page"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: "#FFFFFF" }
                MouseArea {
                    id: fpMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: root.fullPageMode = !root.fullPageMode
                }
            }

            // Mark Watched toggle
            Rectangle {
                Layout.preferredHeight: 28
                Layout.preferredWidth: wtRow.implicitWidth + 18
                radius: Theme.radiusPill
                color: root.epWatched ? "#2610B981" : (wtMa.containsMouse ? "#26FFFFFF" : "transparent")
                border.color: root.epWatched ? Theme.dubOnePace : "#33FFFFFF"; border.width: 1
                RowLayout {
                    id: wtRow; anchors.centerIn: parent; spacing: 4
                    Icon { name: root.epWatched ? "check-circle" : "check"; size: 12; color: root.epWatched ? Theme.dubOnePace : "#FFFFFF" }
                    Text { text: root.epWatched ? "Watched" : "Mark"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: root.epWatched ? Theme.dubOnePace : "#FFFFFF" }
                }
                MouseArea {
                    id: wtMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: if (root.controller && root.ep.number !== undefined) root.controller.toggleNormalOpWatched(root.ep.number)
                }
            }

            // Prev / Next Episode
            Rectangle {
                Layout.preferredWidth: 30; Layout.preferredHeight: 30; radius: 15
                color: prMa.containsMouse ? "#26FFFFFF" : "transparent"
                opacity: root.canPrev ? 1.0 : 0.35
                Icon { anchors.centerIn: parent; name: "chevron-left"; size: 16 }
                MouseArea {
                    id: prMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    enabled: root.canPrev
                    onClicked: root.controller.openNormalOpPrevEpisode()
                }
            }
            Rectangle {
                Layout.preferredWidth: 30; Layout.preferredHeight: 30; radius: 15
                color: nxMa.containsMouse ? "#26FFFFFF" : "transparent"
                opacity: root.canNext ? 1.0 : 0.35
                Icon { anchors.centerIn: parent; name: "chevron-right"; size: 16 }
                MouseArea {
                    id: nxMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    enabled: root.canNext
                    onClicked: root.controller.openNormalOpNextEpisode()
                }
            }

            // Fullscreen toggle
            Rectangle {
                Layout.preferredWidth: 30; Layout.preferredHeight: 30; radius: 15
                color: fsMa.containsMouse ? "#26FFFFFF" : "transparent"
                Icon { anchors.centerIn: parent; name: root.isFullscreen ? "fullscreen-exit" : "fullscreen"; size: 15 }
                MouseArea {
                    id: fsMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: root.toggleFullscreenRequested()
                }
            }
        }
    }

    // ==================== PERSISTENT WEBENGINE EMBED PLAYER ====================
    WebEngineProfile {
        id: asProfile
        storageName: "paceflix_animesuge"
        offTheRecord: false
        httpCacheType: WebEngineProfile.DiskHttpCache
    }

    WebEngineView {
        id: web
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: topBar.bottom
        anchors.bottom: parent.bottom
        profile: asProfile
        backgroundColor: "#000000"
        url: root.targetUrl ? root.targetUrl : "about:blank"
        settings.fullScreenSupportEnabled: true
        settings.playbackRequiresUserGesture: false
        settings.javascriptCanOpenWindows: false

        onFullScreenRequested: (request) => {
            request.accept()
            root.webFullscreen = request.toggleOn
            if (request.toggleOn !== root.isFullscreen) {
                root.toggleFullscreenRequested()
            }
        }

        // Drop popup ads completely
        onNewWindowRequested: (request) => {}

        onNavigationRequested: (request) => {
            if (!request.isMainFrame) {
                request.accept()
                return
            }
            var target = request.url.toString()
            if (
                target === "about:blank"
                || target.indexOf("https://megaplay.buzz") === 0
                || target.indexOf("https://animesuge.cz") === 0
                || target.indexOf("https://challenges.cloudflare.com") === 0
            ) {
                request.accept()
            } else {
                request.reject()
            }
        }
    }

    // ==================== LOADING / ERROR OVERLAY ====================
    Rectangle {
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: topBar.bottom
        anchors.bottom: parent.bottom
        color: "#E808080A"
        visible: !root.fullPageMode && (root.resolving || !!root.playerError)
        z: 8

        ColumnLayout {
            anchors.centerIn: parent
            spacing: 14
            width: Math.min(460, parent.width - 60)

            BusyIndicator {
                visible: root.resolving
                running: root.resolving
                Layout.alignment: Qt.AlignHCenter
                Layout.preferredWidth: 42
                Layout.preferredHeight: 42
            }

            Text {
                Layout.fillWidth: true
                horizontalAlignment: Text.AlignHCenter
                text: root.resolving
                      ? ("Resolving stream servers for Episode " + (root.ep.number_label || "") + "...")
                      : "Could not load embedded player"
                font.family: Theme.fontDisplay
                font.pixelSize: 18
                font.weight: Font.Bold
                color: "#FFFFFF"
            }

            Text {
                visible: !root.resolving && !!root.playerError
                Layout.fillWidth: true
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.WordWrap
                text: root.playerError
                font.family: Theme.fontFamily
                font.pixelSize: 13
                color: Theme.textSecondary
            }

            RowLayout {
                visible: !root.resolving && !!root.playerError
                Layout.alignment: Qt.AlignHCenter
                spacing: 10

                Rectangle {
                    Layout.preferredHeight: 38
                    Layout.preferredWidth: rtTxt.implicitWidth + 28
                    radius: Theme.radiusPill
                    color: Theme.accent
                    Text { id: rtTxt; anchors.centerIn: parent; text: "Retry"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.Bold; color: "#FFFFFF" }
                    MouseArea {
                        anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                        onClicked: if (root.controller && root.ep.number !== undefined) root.controller.openNormalOpEpisode(root.ep.number)
                    }
                }

                Rectangle {
                    Layout.preferredHeight: 38
                    Layout.preferredWidth: fpbTxt.implicitWidth + 28
                    radius: Theme.radiusPill
                    color: "#22FFFFFF"
                    border.color: "#44FFFFFF"; border.width: 1
                    Text { id: fpbTxt; anchors.centerIn: parent; text: "Open Full Page"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: "#FFFFFF" }
                    MouseArea {
                        anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                        onClicked: root.fullPageMode = true
                    }
                }
            }
        }
    }
}
