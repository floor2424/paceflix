import QtQuick
import QtQuick.Controls
import QtQuick.Dialogs
import QtQuick.Layouts
import QtMultimedia
import "../components"

Rectangle {
    id: root
    required property var controller
    signal backRequested()
    signal toggleFullscreenRequested()
    property bool isFullscreen: false

    color: "#000000"
    focus: true

    readonly property var ep: controller.activeEpisode || ({})
    readonly property var skip: controller.currentSkipInfo || ({})
    readonly property real posSec: player.position / 1000.0
    readonly property real durSec: (player.duration > 0 ? player.duration / 1000.0 : (ep.duration_sec || 0))

    property real pendingStartSec: 0
    property bool hudVisible: true
    property bool showSkipMenu: false
    property bool showSpeedMenu: false
    property bool showQualityMenu: false
    property bool showSubMenu: false
    property bool showAudioMenu: false
    property bool autoSelectedAudioForEp: false
    property bool autoSkippedThisEp: false
    property real undoSkipTargetSec: -1
    property bool nextCardDismissed: false
    property bool nextCardShownForEp: false
    property int nextCountdown: 8
    property var nextEpInfo: ({})
    property bool nextCardActive: false

    // Intro visibility calculation
    readonly property bool inExactIntro: !!(skip && skip.isExactIntro && posSec >= (skip.introStart || 0) && posSec < ((skip.introEnd || 0) - 2))
    readonly property bool inFallbackIntroWindow: !(skip && skip.isExactIntro) && durSec > 180 && posSec >= 0 && posSec <= 210
    readonly property bool showSkipIntroButton: (controller.streamState === "ready") && (inExactIntro || inFallbackIntroWindow) && !nextCardActive && !autoSkippedThisEp

    function revealHud() {
        hudVisible = true
        hideHudTimer.restart()
    }

    function triggerSkipIntro() {
        autoSkippedThisEp = true
        if (skip && skip.isExactIntro && skip.introEnd > posSec) {
            undoSkipTargetSec = posSec
            player.position = Math.floor(skip.introEnd * 1000)
            undoTimer.restart()
        } else {
            var jump = (skip && skip.quickSkipSeconds) ? skip.quickSkipSeconds : 85
            undoSkipTargetSec = posSec
            var target = Math.min(durSec > 0 ? durSec - 5 : posSec + jump, posSec + jump)
            player.position = Math.floor(Math.max(0, target) * 1000)
            undoTimer.restart()
        }
        revealHud()
    }

    function showNextEpisodeCard(isEndOfMedia) {
        if (nextCardShownForEp || nextCardDismissed || !controller.hasNextEpisode()) {
            return
        }
        nextCardShownForEp = true
        nextEpInfo = controller.getNextEpisodeInfo() || ({})
        nextCountdown = Math.max(3, controller.settings.auto_next_countdown || 8)
        nextCardActive = true
        if (controller.settings.auto_next_enabled && (isEndOfMedia || player.playbackState === MediaPlayer.PlayingState)) {
            countdownTimer.restart()
        }
    }

    function resetEpisodeFlags() {
        countdownTimer.stop()
        autoSkippedThisEp = false
        autoSelectedAudioForEp = false
        undoSkipTargetSec = -1
        nextCardDismissed = false
        nextCardShownForEp = false
        nextCardActive = false
        nextCountdown = controller.settings.auto_next_countdown || 8
        nextEpInfo = controller.getNextEpisodeInfo() || ({})
    }

    function trackLabel(track, idx) {
        try {
            var title = track && track.stringValue ? (track.stringValue(MediaMetaData.Title) || "") : ""
            var lang = track && track.stringValue ? (track.stringValue(MediaMetaData.Language) || "") : ""
            if (title && lang) return title + " (" + lang + ")"
            if (title) return title
            if (lang) return lang
        } catch (e) {}
        return "Track " + (idx + 1)
    }

    function autoSelectAudioTrack() {
        if (autoSelectedAudioForEp || !player.audioTracks || player.audioTracks.length <= 1) return
        // Prefer English track automatically for dubbed episodes (dual-audio All-in-One MKVs)
        if (root.ep && root.ep.is_dub) {
            for (var i = 0; i < player.audioTracks.length; i++) {
                var lbl = trackLabel(player.audioTracks[i], i).toLowerCase()
                if (lbl.indexOf("english") !== -1 || lbl.indexOf("eng") !== -1 || lbl.indexOf("dub") !== -1 || lbl === "en") {
                    player.activeAudioTrack = i
                    autoSelectedAudioForEp = true
                    break
                }
            }
        }
        // Keep embedded MKV subtitle renderer off by default so PaceFlix styled subtitles don't double up
        if (controller.activeSubtitleTrackId !== "off") {
            player.activeSubtitleTrack = -1
        }
    }

    function leave() {
        countdownTimer.stop()
        var p = posSec
        var d = durSec
        player.stop()
        player.source = ""
        controller.leavePlayer(p, d)
        root.backRequested()
    }

    // ==================== MEDIA PLAYER ====================
    MediaPlayer {
        id: player
        audioOutput: AudioOutput {
            id: audioOut
            volume: controller.settings.playback_volume !== undefined ? controller.settings.playback_volume : 0.9
            muted: false
        }
        videoOutput: videoOut
        playbackRate: controller.settings.playback_rate !== undefined ? controller.settings.playback_rate : 1.0

        onAudioTracksChanged: root.autoSelectAudioTrack()

        onMediaStatusChanged: {
            if ((mediaStatus === MediaPlayer.LoadedMedia || mediaStatus === MediaPlayer.BufferedMedia)) {
                root.autoSelectAudioTrack()
                if (root.pendingStartSec > 0 && seekable) {
                    position = Math.floor(root.pendingStartSec * 1000)
                    root.pendingStartSec = 0
                }
            } else if (mediaStatus === MediaPlayer.EndOfMedia) {
                controller.reportPlaybackEnded(root.durSec)
                root.showNextEpisodeCard(true)
            }
        }

        onPositionChanged: {
            // Never run skip/next logic before the real stream is ready and its actual duration is known
            if (controller.streamState !== "ready" || duration <= 1000) return

            // Apply delayed resume seek once player reports seekable
            if (root.pendingStartSec > 0) {
                if (seekable) {
                    position = Math.floor(root.pendingStartSec * 1000)
                    root.pendingStartSec = 0
                }
                return
            }

            controller.reportPlaybackPosition(root.posSec, root.durSec, playbackState === MediaPlayer.PlayingState)

            // Auto-skip intro without pressing (exact chapter/arc range first, else quick jump from start)
            if (
                controller.settings.auto_skip_intro
                && !root.autoSkippedThisEp
                && playbackState === MediaPlayer.PlayingState
            ) {
                if (root.inExactIntro) {
                    root.autoSkippedThisEp = true
                    root.undoSkipTargetSec = root.posSec
                    position = Math.floor(root.skip.introEnd * 1000)
                    undoTimer.restart()
                    return
                } else if (!(root.skip && root.skip.isExactIntro) && root.durSec > 300 && root.posSec >= 1.5 && root.posSec <= 12.0) {
                    var qJump = (root.skip && root.skip.quickSkipSeconds) ? root.skip.quickSkipSeconds : 85
                    root.autoSkippedThisEp = true
                    root.undoSkipTargetSec = root.posSec
                    position = Math.floor(Math.min(root.durSec - 5, root.posSec + qJump) * 1000)
                    undoTimer.restart()
                    return
                }
            }

            // Show Next Episode card early ONLY if an exact outro was marked (or user explicitly opted in)
            var realDur = duration / 1000.0
            var outroTrigger = -1
            if (root.skip && root.skip.hasOutro && root.skip.outroStart > 60 && root.skip.outroStart < realDur) {
                outroTrigger = root.skip.outroStart
            } else if (controller.settings.outro_early_trigger_enabled && realDur > 240) {
                outroTrigger = realDur - (root.skip.outroFromEnd || 90)
            }

            if (outroTrigger > 0 && root.posSec >= outroTrigger && !root.nextCardShownForEp && !root.nextCardDismissed) {
                root.showNextEpisodeCard(false)
            } else if (root.nextCardActive && outroTrigger > 0 && root.posSec < outroTrigger - 2) {
                root.nextCardActive = false
                root.nextCardShownForEp = false
                countdownTimer.stop()
            }
        }

        onErrorOccurred: (err, msg) => {
            if (err !== MediaPlayer.NoError && controller.streamState === "ready") {
                console.warn("Player error:", err, msg)
            }
        }
    }

    Connections {
        target: controller
        function onPlaybackStartRequested(url, startPos) {
            root.resetEpisodeFlags()
            root.pendingStartSec = startPos > 2 ? startPos : 0
            player.source = url
            player.play()
            root.revealHud()
            root.forceActiveFocus()
        }
        function onPlaybackStopRequested() {
            countdownTimer.stop()
            player.stop()
            player.source = ""
        }
        function onPlaybackSeekRequested(sec) {
            player.position = Math.floor(Math.max(0, sec) * 1000)
        }
    }

    // ==================== TIMERS ====================
    Timer {
        id: subSyncTimer
        interval: 60
        repeat: true
        running: player.playbackState === MediaPlayer.PlayingState && controller.activeSubtitleTrackId !== "off"
        onTriggered: controller.updateSubtitlePosition(root.posSec)
    }

    Timer {
        id: hideHudTimer
        interval: 3200
        onTriggered: {
            if (player.playbackState === MediaPlayer.PlayingState && !root.showSkipMenu && !root.showSpeedMenu && !root.showQualityMenu && !root.showSubMenu && !root.showAudioMenu) {
                root.hudVisible = false
            }
        }
    }

    Timer {
        id: undoTimer
        interval: 7500
        onTriggered: root.undoSkipTargetSec = -1
    }

    Timer {
        id: countdownTimer
        interval: 1000
        repeat: true
        onTriggered: {
            if (!root.nextCardActive || root.nextCardDismissed || !controller.settings.auto_next_enabled) {
                stop()
                return
            }
            if (player.playbackState !== MediaPlayer.PlayingState && player.mediaStatus !== MediaPlayer.EndOfMedia) {
                return
            }
            if (root.nextCountdown <= 1) {
                stop()
                root.nextCardActive = false
                controller.playNextEpisode()
            } else {
                root.nextCountdown -= 1
            }
        }
    }

    // ==================== VIDEO OUTPUT ====================
    VideoOutput {
        id: videoOut
        anchors.fill: parent
        fillMode: VideoOutput.PreserveAspectFit
    }

    // ==================== SUBTITLE OVERLAY (TOP & BOTTOM) ====================
    Item {
        id: subTopWrap
        z: 20
        visible: controller.activeSubtitleTrackId !== "off" && controller.subtitleTopText.length > 0
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.top: parent.top
        anchors.topMargin: root.hudVisible ? 92 : 34
        width: Math.min(root.width * 0.86, subTopText.contentWidth + (controller.settings.subtitle_bg_box ? 28 : 12))
        height: subTopText.contentHeight + (controller.settings.subtitle_bg_box ? 14 : 6)
        Behavior on anchors.topMargin { NumberAnimation { duration: 180; easing.type: Easing.OutCubic } }

        Rectangle {
            anchors.fill: parent
            radius: 6
            color: "#BF000000"
            visible: !!controller.settings.subtitle_bg_box
        }

        Text {
            id: subTopText
            anchors.centerIn: parent
            width: root.width * 0.82
            text: controller.subtitleTopText
            textFormat: Text.StyledText
            wrapMode: Text.WordWrap
            horizontalAlignment: Text.AlignHCenter
            font.family: Theme.fontFamily
            font.pixelSize: Math.max(18, (controller.settings.subtitle_size || 28) - 2)
            font.weight: Font.Bold
            color: "#FFFFFF"
            style: controller.settings.subtitle_bg_box ? Text.Normal : Text.Outline
            styleColor: "#E6000000"
        }
    }

    Item {
        id: subBotWrap
        z: 20
        visible: controller.activeSubtitleTrackId !== "off" && controller.subtitleBottomText.length > 0
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.bottom: parent.bottom
        anchors.bottomMargin: root.hudVisible ? 124 : 42
        width: Math.min(root.width * 0.88, subBotText.contentWidth + (controller.settings.subtitle_bg_box ? 30 : 12))
        height: subBotText.contentHeight + (controller.settings.subtitle_bg_box ? 16 : 6)
        Behavior on anchors.bottomMargin { NumberAnimation { duration: 180; easing.type: Easing.OutCubic } }

        Rectangle {
            anchors.fill: parent
            radius: 6
            color: "#BF000000"
            visible: !!controller.settings.subtitle_bg_box
        }

        Text {
            id: subBotText
            anchors.centerIn: parent
            width: root.width * 0.84
            text: controller.subtitleBottomText
            textFormat: Text.StyledText
            wrapMode: Text.WordWrap
            horizontalAlignment: Text.AlignHCenter
            font.family: Theme.fontFamily
            font.pixelSize: controller.settings.subtitle_size || 28
            font.weight: Font.Bold
            lineHeight: 1.18
            color: "#FFFFFF"
            style: controller.settings.subtitle_bg_box ? Text.Normal : Text.Outline
            styleColor: "#F2000000"
        }
    }

    // Double-click fullscreen / single-click play-pause / mouse-move HUD reveal
    MouseArea {
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: root.hudVisible ? Qt.ArrowCursor : Qt.BlankCursor
        onPositionChanged: root.revealHud()
        onClicked: {
            root.forceActiveFocus()
            root.showSkipMenu = false
            root.showSpeedMenu = false
            root.showQualityMenu = false
            root.showSubMenu = false
            root.showAudioMenu = false
            if (controller.streamState === "ready") {
                if (player.playbackState === MediaPlayer.PlayingState) player.pause()
                else player.play()
            }
            root.revealHud()
        }
        onDoubleClicked: root.toggleFullscreenRequested()
    }

    // ==================== LOADING / BUFFERING OVERLAY ====================
    Rectangle {
        anchors.centerIn: parent
        width: 420
        height: bootCol.implicitHeight + 48
        radius: Theme.radiusLg
        color: "#E6141418"
        border.color: Theme.borderStrong
        border.width: 1
        visible: controller.streamState === "resolving" || controller.streamState === "buffering" || (controller.streamState === "ready" && player.mediaStatus === MediaPlayer.BufferingMedia)

        ColumnLayout {
            id: bootCol
            anchors.centerIn: parent
            width: parent.width - 48
            spacing: 12

            BusyIndicator {
                Layout.alignment: Qt.AlignHCenter
                running: parent.parent.visible
            }
            Text {
                Layout.alignment: Qt.AlignHCenter
                text: controller.streamState === "resolving"
                      ? (root.ep.transport === "torrent"
                         ? "Connecting to BitTorrent peers & buffering..."
                         : "Preparing stream & reading MP4 index...")
                      : "Buffering episode..."
                font.family: Theme.fontFamily
                font.pixelSize: 15
                font.weight: Font.Bold
                color: Theme.textPrimary
            }
            Text {
                Layout.alignment: Qt.AlignHCenter
                text: (root.ep.transport === "torrent" ? "BitTorrent Magnet (All-in-One MKV)" : (root.ep.source_label || ""))
                      + (root.ep.resolution ? (" · " + root.ep.resolution + "p") : "")
                font.family: Theme.fontFamily
                font.pixelSize: 12
                color: (root.ep.source === "muhn" || root.ep.transport === "torrent") ? Theme.dubMuhnPace : Theme.dubOnePace
            }
            ChunkBar {
                Layout.fillWidth: true
                Layout.preferredHeight: 6
                ranges: controller.streamRanges || []
                visible: (controller.streamRanges || []).length > 0
            }
            Text {
                Layout.alignment: Qt.AlignHCenter
                visible: !!controller.streamBytesLabel
                text: controller.streamBytesLabel + "  •  " + controller.streamSpeedLabel
                font.family: Theme.fontFamily
                font.pixelSize: 11
                color: Theme.textSecondary
            }
        }
    }

    // ==================== STREAM ERROR OVERLAY ====================
    Rectangle {
        anchors.centerIn: parent
        width: 560
        height: errCol.implicitHeight + 52
        radius: Theme.radiusLg
        color: "#F2141418"
        border.color: controller.streamVerifyUrl ? Theme.subAmber : Theme.danger
        border.width: 1
        visible: controller.streamState === "error"

        ColumnLayout {
            id: errCol
            anchors.centerIn: parent
            width: parent.width - 52
            spacing: 14

            Text {
                Layout.alignment: Qt.AlignHCenter
                text: controller.streamVerifyUrl ? "Browser verification needed" : "Could not start episode"
                font.family: Theme.fontDisplay
                font.pixelSize: 20
                font.weight: Font.Bold
                color: Theme.textPrimary
            }
            Text {
                Layout.fillWidth: true
                text: controller.streamError || "An unexpected streaming error occurred."
                font.family: Theme.fontFamily
                font.pixelSize: 13
                color: Theme.textSecondary
                wrapMode: Text.WordWrap
                horizontalAlignment: Text.AlignHCenter
            }
            RowLayout {
                Layout.fillWidth: true
                spacing: 8
                visible: !!controller.streamVerifyUrl
                TextField {
                    id: manualPdField
                    Layout.fillWidth: true
                    placeholderText: "Paste Pixeldrain link (https://pixeldrain.net/u/...)"
                    color: Theme.textPrimary
                    placeholderTextColor: Theme.textMuted
                    background: Rectangle { color: Theme.bgElevated; radius: 6; border.color: Theme.borderStrong }
                    onAccepted: {
                        if (text.trim().length > 0) {
                            controller.submitManualEpisodeUrl(text.trim())
                            text = ""
                        }
                    }
                }
                Rectangle {
                    height: 36; width: 92; radius: Theme.radiusSm
                    color: Theme.accent
                    Text { anchors.centerIn: parent; text: "Play Link"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: "#FFFFFF" }
                    MouseArea {
                        anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            if (manualPdField.text.trim().length > 0) {
                                controller.submitManualEpisodeUrl(manualPdField.text.trim())
                                manualPdField.text = ""
                            }
                        }
                    }
                }
            }
            RowLayout {
                Layout.alignment: Qt.AlignHCenter
                spacing: 10

                Rectangle {
                    visible: controller.streamHasMagnet && root.ep.transport !== "torrent"
                    height: 38; width: btErrLbl.implicitWidth + 28; radius: Theme.radiusSm
                    color: Theme.dubMuhnPace
                    Text { id: btErrLbl; anchors.centerIn: parent; text: "Use BitTorrent"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.Bold; color: "#FFFFFF" }
                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.switchActiveToBitTorrent() }
                }
                Rectangle {
                    visible: !!controller.streamVerifyUrl
                    height: 38; width: 148; radius: Theme.radiusSm
                    color: Theme.subAmber
                    Text { anchors.centerIn: parent; text: "Open in Browser"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.Bold; color: "#111113" }
                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.openExternalUrl(controller.streamVerifyUrl) }
                }
                Rectangle {
                    height: 38; width: 96; radius: Theme.radiusSm
                    color: controller.streamVerifyUrl ? Theme.surface : Theme.accent
                    border.color: controller.streamVerifyUrl ? Theme.borderStrong : "transparent"
                    border.width: controller.streamVerifyUrl ? 1 : 0
                    Text { anchors.centerIn: parent; text: "Retry"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.Bold; color: "#FFFFFF" }
                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.playEpisode(root.ep.episode_key, root.ep.resolution || 0) }
                }
                Rectangle {
                    visible: !controller.streamVerifyUrl && root.ep.source === "onepace" && (root.ep.resolution || 0) > 720
                    height: 38; width: 112; radius: Theme.radiusSm
                    color: Theme.surface
                    border.color: Theme.borderStrong
                    Text { anchors.centerIn: parent; text: "Try 720p"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.playEpisode(root.ep.episode_key, 720) }
                }
                Rectangle {
                    height: 38; width: 96; radius: Theme.radiusSm
                    color: Theme.surface
                    border.color: Theme.borderStrong
                    Text { anchors.centerIn: parent; text: "Back"; font.family: Theme.fontFamily; font.pixelSize: 13; color: Theme.textSecondary }
                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: root.leave() }
                }
            }
        }
    }

    // ==================== UNDO AUTO-SKIP TOAST ====================
    Rectangle {
        visible: root.undoSkipTargetSec >= 0
        anchors.left: parent.left
        anchors.bottom: bottomHud.top
        anchors.leftMargin: 32
        anchors.bottomMargin: 16
        height: 38
        width: undoRow.implicitWidth + 28
        radius: Theme.radiusPill
        color: "#E6141418"
        border.color: Theme.subAmber
        border.width: 1

        RowLayout {
            id: undoRow
            anchors.centerIn: parent
            spacing: 12
            Text {
                text: "Skipped intro"
                font.family: Theme.fontFamily
                font.pixelSize: 13
                color: Theme.textPrimary
            }
            Text {
                text: "Undo"
                font.family: Theme.fontFamily
                font.pixelSize: 13
                font.weight: Font.Bold
                color: Theme.subAmber
            }
        }
        MouseArea {
            anchors.fill: parent
            cursorShape: Qt.PointingHandCursor
            onClicked: {
                player.position = Math.floor(Math.max(0, root.undoSkipTargetSec) * 1000)
                root.undoSkipTargetSec = -1
            }
        }
    }

    // ==================== FLOATING SKIP INTRO BUTTON ====================
    Rectangle {
        id: skipIntroBtn
        visible: root.showSkipIntroButton
        anchors.right: parent.right
        anchors.bottom: bottomHud.top
        anchors.rightMargin: 34
        anchors.bottomMargin: 18
        height: 46
        width: skipBtnRow.implicitWidth + 36
        radius: Theme.radiusSm
        color: skipBtnMa.containsMouse ? "#FFFFFFFF" : "#EB141418"
        border.color: "#E6FFFFFF"
        border.width: 1.5
        opacity: (root.inExactIntro || root.hudVisible) ? 1.0 : 0.72
        Behavior on opacity { NumberAnimation { duration: 180 } }

        RowLayout {
            id: skipBtnRow
            anchors.centerIn: parent
            spacing: 8
            Icon {
                name: "skip"
                size: 16
                color: skipBtnMa.containsMouse ? "#111113" : "#FFFFFF"
            }
            Text {
                text: (root.skip && root.skip.isExactIntro)
                      ? (root.skip.introLabel || "Skip Intro")
                      : ("Skip Intro (+" + Math.round((root.skip && root.skip.quickSkipSeconds) || 85) + "s)")
                font.family: Theme.fontFamily
                font.pixelSize: 14
                font.weight: Font.Bold
                color: skipBtnMa.containsMouse ? "#111113" : "#FFFFFF"
            }
        }

        MouseArea {
            id: skipBtnMa
            anchors.fill: parent
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            onClicked: root.triggerSkipIntro()
        }
    }

    // ==================== NEXT EPISODE COUNTDOWN CARD ====================
    Rectangle {
        id: nextCard
        visible: root.nextCardActive && !!root.nextEpInfo.episode_key
        anchors.right: parent.right
        anchors.bottom: bottomHud.top
        anchors.rightMargin: 34
        anchors.bottomMargin: 18
        width: 340
        height: 118
        radius: Theme.radiusMd
        color: "#F2141418"
        border.color: Theme.borderStrong
        border.width: 1

        RowLayout {
            anchors.fill: parent
            anchors.margins: 12
            spacing: 12

            Rectangle {
                Layout.preferredWidth: 112
                Layout.fillHeight: true
                radius: Theme.radiusSm
                color: "#22222B"
                clip: true
                Image {
                    anchors.fill: parent
                    source: root.nextEpInfo.still_local || ""
                    fillMode: Image.PreserveAspectCrop
                    asynchronous: true
                }
            }

            ColumnLayout {
                Layout.fillWidth: true
                Layout.fillHeight: true
                spacing: 4

                Text {
                    text: controller.settings.auto_next_enabled
                          ? ("Next Episode in " + root.nextCountdown + "s")
                          : "Up Next"
                    font.family: Theme.fontFamily
                    font.pixelSize: 11
                    font.weight: Font.Bold
                    color: Theme.accent
                }
                Text {
                    Layout.fillWidth: true
                    text: (root.nextEpInfo.arc_title || "") + " · Ep " + (root.nextEpInfo.episode_num || "")
                    font.family: Theme.fontFamily
                    font.pixelSize: 13
                    font.weight: Font.Bold
                    color: Theme.textPrimary
                    elide: Text.ElideRight
                }
                Text {
                    Layout.fillWidth: true
                    text: root.nextEpInfo.title || ""
                    font.family: Theme.fontFamily
                    font.pixelSize: 11
                    color: Theme.textSecondary
                    elide: Text.ElideRight
                }

                Item { Layout.fillHeight: true }

                RowLayout {
                    spacing: 8
                    Rectangle {
                        height: 28; width: 90; radius: 5
                        color: npMa.containsMouse ? Theme.accentHover : Theme.accent
                        Text { anchors.centerIn: parent; text: "Play Now"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: "#FFFFFF" }
                        MouseArea {
                            id: npMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                            onClicked: { countdownTimer.stop(); root.nextCardActive = false; controller.playNextEpisode() }
                        }
                    }
                    Rectangle {
                        height: 28; width: 72; radius: 5
                        color: ncMa.containsMouse ? Theme.surfaceActive : Theme.surface
                        Text { anchors.centerIn: parent; text: "Cancel"; font.family: Theme.fontFamily; font.pixelSize: 12; color: Theme.textSecondary }
                        MouseArea {
                            id: ncMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                            onClicked: { countdownTimer.stop(); root.nextCardActive = false; root.nextCardDismissed = true }
                        }
                    }
                }
            }
        }
    }

    // ==================== TOP HUD ====================
    Rectangle {
        id: topHud
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: parent.top
        height: 86
        opacity: root.hudVisible ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 180 } }

        gradient: Gradient {
            GradientStop { position: 0.0; color: "#E6000000" }
            GradientStop { position: 1.0; color: "#00000000" }
        }

        RowLayout {
            anchors.fill: parent
            anchors.leftMargin: 24
            anchors.rightMargin: 24
            spacing: 14

            Rectangle {
                width: 40; height: 40; radius: 20
                color: bMa.containsMouse ? "#44FFFFFF" : "#22000000"
                Icon { anchors.centerIn: parent; name: "back"; size: 20 }
                MouseArea { id: bMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor; onClicked: root.leave() }
            }

            ColumnLayout {
                spacing: 1
                Layout.fillWidth: true
                Text {
                    text: (root.ep.arc_title || "") + "  ·  Episode " + (root.ep.episode_num || "")
                    font.family: Theme.fontFamily
                    font.pixelSize: 12
                    font.weight: Font.Bold
                    color: Theme.textSecondary
                }
                Text {
                    Layout.fillWidth: true
                    text: root.ep.title || ""
                    font.family: Theme.fontDisplay
                    font.pixelSize: 17
                    font.weight: Font.Bold
                    color: Theme.textPrimary
                    elide: Text.ElideRight
                }
            }

            // Native One Piece (Miruro HLS) audio/server badge switcher
            Rectangle {
                visible: root.ep.source === "normal_op" && (controller.normalOpServers || []).length > 0
                Layout.preferredHeight: 30
                Layout.preferredWidth: nopAudRow.implicitWidth + 10
                radius: Theme.radiusPill
                color: "#CC141418"
                border.color: Theme.borderStrong
                border.width: 1
                Row {
                    id: nopAudRow
                    anchors.centerIn: parent
                    spacing: 2
                    Repeater {
                        model: [{ k: "dub", l: "DUB" }, { k: "sub", l: "SUB" }]
                        delegate: Rectangle {
                            required property var modelData
                            readonly property bool hasKind: (controller.normalOpServers || []).some(function(s) { return s.audio_type === modelData.k })
                            readonly property bool sel: (root.ep.audio_kind || "") === modelData.k
                            height: 24; width: naTxt.implicitWidth + 14; radius: Theme.radiusPill
                            opacity: hasKind ? 1.0 : 0.3
                            color: sel ? (modelData.k === "dub" ? "#3310B981" : "#33F59E0B") : "transparent"
                            Text {
                                id: naTxt; anchors.centerIn: parent
                                text: modelData.l
                                font.family: Theme.fontFamily; font.pixelSize: 10; font.weight: Font.Bold
                                color: sel ? (modelData.k === "dub" ? Theme.dubOnePace : Theme.subAmber) : "#CCCCCC"
                            }
                            MouseArea {
                                anchors.fill: parent; enabled: hasKind; cursorShape: Qt.PointingHandCursor
                                onClicked: controller.setNormalOpAudioMode(modelData.k)
                            }
                        }
                    }
                }
            }

            // Live stream download / source pill
            Rectangle {
                visible: !!controller.streamBytesLabel || root.ep.source === "normal_op"
                Layout.preferredHeight: 30
                Layout.preferredWidth: dlStatusRow.implicitWidth + 22
                radius: Theme.radiusPill
                color: "#CC141418"
                border.color: (controller.streamComplete || root.ep.source === "normal_op") ? Theme.dubOnePace : Theme.borderStrong
                border.width: 1
                RowLayout {
                    id: dlStatusRow
                    anchors.centerIn: parent
                    spacing: 7
                    Rectangle {
                        width: 7; height: 7; radius: 3.5
                        color: (controller.streamComplete || root.ep.source === "normal_op") ? Theme.dubOnePace : Theme.dubMuhnPace
                    }
                    Text {
                        text: {
                            if (root.ep.source === "normal_op") return (root.ep.source_label || "HLS Stream")
                            var pct = Math.round((controller.streamProgress || 0) * 100)
                            var prefix = root.ep.transport === "torrent" ? "Magnet " : "Streaming "
                            if (controller.streamComplete) return "Cached 100%"
                            return prefix + pct + "% · " + controller.streamSpeedLabel
                        }
                        font.family: Theme.fontFamily
                        font.pixelSize: 11
                        font.weight: Font.DemiBold
                        color: Theme.textPrimary
                    }
                }
            }

            // Quality switcher (for One Pace HTTP episodes with multiple resolutions)
            Rectangle {
                visible: root.ep.source === "onepace" && root.ep.transport !== "torrent" && (root.ep.available_resolutions || []).length > 1
                Layout.preferredHeight: 30
                Layout.preferredWidth: qTxt.implicitWidth + 22
                radius: Theme.radiusPill
                color: qMa.containsMouse ? "#44FFFFFF" : "#CC141418"
                border.color: Theme.borderStrong
                border.width: 1
                Text {
                    id: qTxt
                    anchors.centerIn: parent
                    text: (root.ep.resolution || 1080) + "p"
                    font.family: Theme.fontFamily
                    font.pixelSize: 11
                    font.weight: Font.Bold
                    color: Theme.textPrimary
                }
                MouseArea {
                    id: qMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: {
                        root.showQualityMenu = !root.showQualityMenu
                        root.showSkipMenu = false
                        root.showSpeedMenu = false
                        root.revealHud()
                    }
                }
            }

            // Keep / Pin toggle (skip auto-delete on finish; hidden for HLS auto-clean streams)
            Rectangle {
                visible: root.ep.source !== "normal_op"
                height: 34; width: 34; radius: 17
                color: root.ep.is_pinned ? "#44F59E0B" : (pinTopMa.containsMouse ? "#44FFFFFF" : "#CC141418")
                border.color: root.ep.is_pinned ? Theme.subAmber : Theme.borderStrong
                border.width: 1
                Icon {
                    anchors.centerIn: parent
                    name: "pin"
                    size: 16
                    color: root.ep.is_pinned ? Theme.subAmber : "#FFFFFF"
                }
                MouseArea {
                    id: pinTopMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: if (root.ep.episode_key) controller.toggleEpisodePinned(root.ep.episode_key)
                }
            }
        }
    }

    // Quality popover
    Rectangle {
        visible: root.showQualityMenu && root.hudVisible
        anchors.right: parent.right
        anchors.top: topHud.bottom
        anchors.rightMargin: 66
        width: 110
        height: qCol.implicitHeight + 16
        radius: Theme.radiusSm
        color: "#F218181D"
        border.color: Theme.borderStrong
        border.width: 1
        ColumnLayout {
            id: qCol
            anchors.fill: parent
            anchors.margins: 8
            spacing: 4
            Repeater {
                model: root.ep.available_resolutions || []
                delegate: Rectangle {
                    required property var modelData
                    Layout.fillWidth: true
                    height: 30; radius: 5
                    color: qItemMa.containsMouse ? Theme.surfaceActive : "transparent"
                    Text {
                        anchors.centerIn: parent
                        text: modelData + "p" + (modelData === root.ep.resolution ? "  ✓" : "")
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        font.weight: modelData === root.ep.resolution ? Font.Bold : Font.Normal
                        color: modelData === root.ep.resolution ? Theme.accent : Theme.textPrimary
                    }
                    MouseArea {
                        id: qItemMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            root.showQualityMenu = false
                            controller.playEpisode(root.ep.episode_key, modelData)
                        }
                    }
                }
            }
        }
    }

    // ==================== BOTTOM CONTROLS HUD ====================
    Rectangle {
        id: bottomHud
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.bottom: parent.bottom
        height: 112
        opacity: root.hudVisible ? 1.0 : 0.0
        visible: opacity > 0.01
        Behavior on opacity { NumberAnimation { duration: 180 } }

        gradient: Gradient {
            GradientStop { position: 0.0; color: "#00000000" }
            GradientStop { position: 0.45; color: "#BF000000" }
            GradientStop { position: 1.0; color: "#F2000000" }
        }

        ColumnLayout {
            anchors.fill: parent
            anchors.leftMargin: 28
            anchors.rightMargin: 28
            anchors.bottomMargin: 16
            anchors.topMargin: 24
            spacing: 8

            // Custom Netflix seekbar with buffered chunk ranges & intro/outro ticks
            SeekBar {
                Layout.fillWidth: true
                position: root.posSec
                duration: root.durSec
                bufferedRanges: controller.streamRanges || []
                skipInfo: root.skip
                onSeekRequested: (sec) => {
                    player.position = Math.floor(sec * 1000)
                    root.revealHud()
                }
            }

            // Control buttons row
            RowLayout {
                Layout.fillWidth: true
                spacing: 12

                // Play / Pause
                Rectangle {
                    width: 40; height: 40; radius: 20
                    color: playCtlMa.containsMouse ? "#33FFFFFF" : "transparent"
                    Icon {
                        anchors.centerIn: parent
                        name: player.playbackState === MediaPlayer.PlayingState ? "pause" : "play"
                        size: 22
                    }
                    MouseArea {
                        id: playCtlMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            if (player.playbackState === MediaPlayer.PlayingState) player.pause()
                            else player.play()
                            root.revealHud()
                        }
                    }
                }

                // Prev Episode
                Rectangle {
                    width: 34; height: 34; radius: 17
                    opacity: controller.hasPrevEpisode() ? 1.0 : 0.35
                    color: prevMa.containsMouse ? "#33FFFFFF" : "transparent"
                    Icon { anchors.centerIn: parent; name: "prev"; size: 17 }
                    MouseArea {
                        id: prevMa; anchors.fill: parent; hoverEnabled: true; enabled: controller.hasPrevEpisode(); cursorShape: Qt.PointingHandCursor
                        onClicked: controller.playPrevEpisode()
                    }
                }

                // -10s
                Rectangle {
                    width: 38; height: 32; radius: 6
                    color: rwMa.containsMouse ? "#33FFFFFF" : "transparent"
                    Text { anchors.centerIn: parent; text: "-10s"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: Theme.textPrimary }
                    MouseArea {
                        id: rwMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: { player.position = Math.max(0, player.position - 10000); root.revealHud() }
                    }
                }

                // +10s
                Rectangle {
                    width: 38; height: 32; radius: 6
                    color: ffMa.containsMouse ? "#33FFFFFF" : "transparent"
                    Text { anchors.centerIn: parent; text: "+10s"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: Theme.textPrimary }
                    MouseArea {
                        id: ffMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: { player.position = Math.min(player.duration, player.position + 10000); root.revealHud() }
                    }
                }

                // Next Episode
                Rectangle {
                    width: 34; height: 34; radius: 17
                    opacity: controller.hasNextEpisode() ? 1.0 : 0.35
                    color: nxtMa.containsMouse ? "#33FFFFFF" : "transparent"
                    Icon { anchors.centerIn: parent; name: "next"; size: 17 }
                    MouseArea {
                        id: nxtMa; anchors.fill: parent; hoverEnabled: true; enabled: controller.hasNextEpisode(); cursorShape: Qt.PointingHandCursor
                        onClicked: controller.playNextEpisode()
                    }
                }

                // Volume mute + slider
                Rectangle {
                    width: 34; height: 34; radius: 17
                    color: volMa.containsMouse ? "#33FFFFFF" : "transparent"
                    Icon {
                        anchors.centerIn: parent
                        name: (audioOut.muted || audioOut.volume <= 0.01) ? "mute" : "volume"
                        size: 18
                    }
                    MouseArea {
                        id: volMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: audioOut.muted = !audioOut.muted
                    }
                }
                Slider {
                    id: volSlider
                    Layout.preferredWidth: 88
                    from: 0.0
                    to: 1.0
                    value: audioOut.volume
                    onMoved: {
                        audioOut.muted = false
                        controller.updateSetting("playback_volume", value)
                    }
                    background: Rectangle {
                        x: volSlider.leftPadding
                        y: volSlider.topPadding + volSlider.availableHeight / 2 - height / 2
                        width: volSlider.availableWidth
                        height: 4
                        radius: 2
                        color: "#55FFFFFF"
                        Rectangle {
                            width: volSlider.visualPosition * parent.width
                            height: parent.height
                            color: "#FFFFFF"
                            radius: 2
                        }
                    }
                    handle: Rectangle {
                        x: volSlider.leftPadding + volSlider.visualPosition * (volSlider.availableWidth - width)
                        y: volSlider.topPadding + volSlider.availableHeight / 2 - height / 2
                        implicitWidth: 12
                        implicitHeight: 12
                        radius: 6
                        color: "#FFFFFF"
                    }
                }

                // Time label
                Text {
                    Layout.leftMargin: 6
                    text: Theme.formatTime(root.posSec) + "  /  " + Theme.formatTime(root.durSec)
                    font.family: Theme.fontFamily
                    font.pixelSize: 13
                    font.weight: Font.Medium
                    color: Theme.textPrimary
                }

                Item { Layout.fillWidth: true }

                // Audio track switcher (dual-audio MKVs via BitTorrent magnet)
                Rectangle {
                    visible: !!player.audioTracks && player.audioTracks.length > 1
                    height: 32
                    width: audTxt.implicitWidth + 20
                    radius: 6
                    color: root.showAudioMenu || audMa.containsMouse ? "#44FFFFFF" : "#22FFFFFF"
                    Text {
                        id: audTxt
                        anchors.centerIn: parent
                        text: "Audio"
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        font.weight: Font.Bold
                        color: Theme.textPrimary
                    }
                    MouseArea {
                        id: audMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            root.showAudioMenu = !root.showAudioMenu
                            root.showSubMenu = false
                            root.showSkipMenu = false
                            root.showSpeedMenu = false
                            root.showQualityMenu = false
                            root.revealHud()
                        }
                    }
                }

                // CC / Subtitles menu button
                Rectangle {
                    height: 32
                    width: ccTxt.implicitWidth + 20
                    radius: 6
                    color: root.showSubMenu || ccMa.containsMouse ? "#44FFFFFF" : (controller.activeSubtitleTrackId !== "off" ? "#33E50914" : "#22FFFFFF")
                    border.color: controller.activeSubtitleTrackId !== "off" ? Theme.accent : "transparent"
                    border.width: controller.activeSubtitleTrackId !== "off" ? 1 : 0
                    Text {
                        id: ccTxt
                        anchors.centerIn: parent
                        text: controller.subtitleLoading ? "CC…" : "CC"
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        font.weight: Font.Bold
                        color: controller.activeSubtitleTrackId !== "off" ? "#FFFFFF" : Theme.textSecondary
                    }
                    MouseArea {
                        id: ccMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            root.showSubMenu = !root.showSubMenu
                            root.showAudioMenu = false
                            root.showSkipMenu = false
                            root.showSpeedMenu = false
                            root.showQualityMenu = false
                            root.revealHud()
                        }
                    }
                }

                // One-click Auto-Skip Intro toggle pill
                Rectangle {
                    height: 32
                    width: asRow.implicitWidth + 20
                    radius: 6
                    color: controller.settings.auto_skip_intro ? "#33E50914" : (asMa.containsMouse ? "#44FFFFFF" : "#22FFFFFF")
                    border.color: controller.settings.auto_skip_intro ? Theme.accent : "transparent"
                    border.width: controller.settings.auto_skip_intro ? 1 : 0
                    RowLayout {
                        id: asRow
                        anchors.centerIn: parent
                        spacing: 5
                        Icon {
                            name: "skip"
                            size: 13
                            color: controller.settings.auto_skip_intro ? "#FFFFFF" : Theme.textSecondary
                        }
                        Text {
                            text: controller.settings.auto_skip_intro ? "Auto-Skip ON" : "Auto-Skip"
                            font.family: Theme.fontFamily
                            font.pixelSize: 11
                            font.weight: Font.Bold
                            color: controller.settings.auto_skip_intro ? "#FFFFFF" : Theme.textSecondary
                        }
                    }
                    MouseArea {
                        id: asMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            var nextVal = !controller.settings.auto_skip_intro
                            controller.updateSetting("auto_skip_intro", nextVal)
                            root.revealHud()
                        }
                    }
                }

                // Skip Marker menu button
                Rectangle {
                    height: 32
                    width: skPopRow.implicitWidth + 20
                    radius: 6
                    color: root.showSkipMenu || skPopMa.containsMouse ? "#44FFFFFF" : "#22FFFFFF"
                    RowLayout {
                        id: skPopRow
                        anchors.centerIn: parent
                        spacing: 6
                        Icon { name: "flag"; size: 14 }
                        Text { text: "Skip"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.DemiBold; color: Theme.textPrimary }
                    }
                    MouseArea {
                        id: skPopMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            root.showSkipMenu = !root.showSkipMenu
                            root.showSubMenu = false
                            root.showAudioMenu = false
                            root.showSpeedMenu = false
                            root.showQualityMenu = false
                            root.revealHud()
                        }
                    }
                }

                // Playback speed button
                Rectangle {
                    height: 32
                    width: 52
                    radius: 6
                    color: root.showSpeedMenu || spMa.containsMouse ? "#44FFFFFF" : "#22FFFFFF"
                    Text {
                        anchors.centerIn: parent
                        text: (controller.settings.playback_rate || 1.0) + "x"
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        font.weight: Font.Bold
                        color: Theme.textPrimary
                    }
                    MouseArea {
                        id: spMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            root.showSpeedMenu = !root.showSpeedMenu
                            root.showSubMenu = false
                            root.showAudioMenu = false
                            root.showSkipMenu = false
                            root.showQualityMenu = false
                            root.revealHud()
                        }
                    }
                }

                // Fullscreen toggle
                Rectangle {
                    width: 36; height: 36; radius: 18
                    color: fsMa.containsMouse ? "#33FFFFFF" : "transparent"
                    Icon {
                        anchors.centerIn: parent
                        name: root.isFullscreen ? "fullscreen-exit" : "fullscreen"
                        size: 19
                    }
                    MouseArea {
                        id: fsMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: root.toggleFullscreenRequested()
                    }
                }
            }
        }
    }

    // ==================== AUDIO TRACK POPOVER ====================
    Rectangle {
        visible: root.showAudioMenu && root.hudVisible
        anchors.right: parent.right
        anchors.bottom: bottomHud.top
        anchors.rightMargin: 290
        anchors.bottomMargin: 8
        width: 240
        height: audCol.implicitHeight + 20
        radius: Theme.radiusMd
        color: "#F518181D"
        border.color: Theme.borderStrong
        border.width: 1

        ColumnLayout {
            id: audCol
            anchors.fill: parent
            anchors.margins: 10
            spacing: 4
            Text {
                text: "Audio Track"
                font.family: Theme.fontFamily
                font.pixelSize: 11
                font.weight: Font.Bold
                color: Theme.textMuted
                Layout.leftMargin: 6
                Layout.bottomMargin: 2
            }
            Repeater {
                model: player.audioTracks || []
                delegate: Rectangle {
                    required property var modelData
                    required property int index
                    readonly property bool sel: player.activeAudioTrack === index
                    Layout.fillWidth: true
                    height: 30; radius: 6
                    color: aItemMa.containsMouse ? Theme.surfaceActive : "transparent"
                    Text {
                        anchors.verticalCenter: parent.verticalCenter
                        anchors.left: parent.left; anchors.leftMargin: 10
                        anchors.right: parent.right; anchors.rightMargin: 8
                        text: (sel ? "✓  " : "") + root.trackLabel(modelData, index)
                        elide: Text.ElideRight
                        font.family: Theme.fontFamily; font.pixelSize: 12
                        font.weight: sel ? Font.Bold : Font.Normal
                        color: sel ? Theme.accent : Theme.textPrimary
                    }
                    MouseArea {
                        id: aItemMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            player.activeAudioTrack = index
                            root.autoSelectedAudioForEp = true
                            root.showAudioMenu = false
                        }
                    }
                }
            }
        }
    }

    // ==================== SUBTITLES POPOVER ====================
    FileDialog {
        id: subFileDialog
        title: "Load Subtitle File"
        nameFilters: ["Subtitle files (*.ass *.ssa *.srt *.vtt)", "All files (*)"]
        onAccepted: controller.loadExternalSubtitle(selectedFile.toString())
    }

    Rectangle {
        visible: root.showSubMenu && root.hudVisible
        anchors.right: parent.right
        anchors.bottom: bottomHud.top
        anchors.rightMargin: 248
        anchors.bottomMargin: 8
        width: 288
        height: subPopCol.implicitHeight + 22
        radius: Theme.radiusMd
        color: "#F518181D"
        border.color: Theme.borderStrong
        border.width: 1

        ColumnLayout {
            id: subPopCol
            anchors.fill: parent
            anchors.margins: 11
            spacing: 5

            RowLayout {
                Layout.fillWidth: true
                Layout.leftMargin: 6
                Layout.bottomMargin: 2
                Text {
                    text: "Subtitles"
                    font.family: Theme.fontFamily
                    font.pixelSize: 12
                    font.weight: Font.Bold
                    color: Theme.textMuted
                }
                Item { Layout.fillWidth: true }
                Text {
                    visible: !!controller.subtitleStatus
                    text: controller.subtitleStatus
                    font.family: Theme.fontFamily
                    font.pixelSize: 10
                    color: Theme.textMuted
                }
            }

            // Off option
            Rectangle {
                Layout.fillWidth: true
                height: 30; radius: 6
                color: subOffMa.containsMouse ? Theme.surfaceActive : "transparent"
                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    anchors.left: parent.left; anchors.leftMargin: 10
                    text: (controller.activeSubtitleTrackId === "off" ? "✓  " : "") + "Off"
                    font.family: Theme.fontFamily; font.pixelSize: 12
                    font.weight: controller.activeSubtitleTrackId === "off" ? Font.Bold : Font.Normal
                    color: controller.activeSubtitleTrackId === "off" ? Theme.accent : Theme.textPrimary
                }
                MouseArea {
                    id: subOffMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: { controller.selectSubtitleTrack("off"); root.showSubMenu = false }
                }
            }

            // Dynamic available tracks
            Repeater {
                model: controller.subtitleTracks || []
                delegate: Rectangle {
                    required property var modelData
                    readonly property bool sel: controller.activeSubtitleTrackId === modelData.id
                    Layout.fillWidth: true
                    height: 30; radius: 6
                    color: trkMa.containsMouse ? Theme.surfaceActive : "transparent"
                    Text {
                        anchors.verticalCenter: parent.verticalCenter
                        anchors.left: parent.left; anchors.leftMargin: 10
                        anchors.right: parent.right; anchors.rightMargin: 8
                        text: (sel ? "✓  " : "") + modelData.label
                        elide: Text.ElideRight
                        font.family: Theme.fontFamily; font.pixelSize: 12
                        font.weight: sel ? Font.Bold : Font.Normal
                        color: sel ? Theme.accent : Theme.textPrimary
                    }
                    MouseArea {
                        id: trkMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: { controller.selectSubtitleTrack(modelData.id); root.showSubMenu = false }
                    }
                }
            }

            // Load local subtitle file
            Rectangle {
                Layout.fillWidth: true
                height: 30; radius: 6
                color: locMa.containsMouse ? Theme.surfaceActive : "transparent"
                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    anchors.left: parent.left; anchors.leftMargin: 10
                    text: "Load local .ass / .srt / .vtt..."
                    font.family: Theme.fontFamily; font.pixelSize: 12
                    color: Theme.dubMuhnPace
                }
                MouseArea {
                    id: locMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                    onClicked: { root.showSubMenu = false; subFileDialog.open() }
                }
            }

            Rectangle { Layout.fillWidth: true; height: 1; color: Theme.border; Layout.topMargin: 2; Layout.bottomMargin: 2 }

            // Timing offset nudge (handy for Muhn Pace cuts)
            RowLayout {
                Layout.fillWidth: true
                Layout.leftMargin: 6
                Layout.rightMargin: 4
                spacing: 6
                Text {
                    text: "Sync: " + (controller.subtitleOffsetSec > 0 ? "+" : "") + controller.subtitleOffsetSec.toFixed(1) + "s"
                    font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textSecondary
                }
                Item { Layout.fillWidth: true }
                Repeater {
                    model: [{ l: "−0.5", d: -0.5 }, { l: "0", d: 0 }, { l: "+0.5", d: 0.5 }]
                    delegate: Rectangle {
                        required property var modelData
                        height: 24; width: 42; radius: 5
                        color: offBtnMa.containsMouse ? Theme.surfaceActive : Theme.surface
                        border.color: Theme.border
                        Text { anchors.centerIn: parent; text: modelData.l; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textPrimary }
                        MouseArea {
                            id: offBtnMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                            onClicked: {
                                if (modelData.d === 0) controller.resetSubtitleOffset()
                                else controller.adjustSubtitleOffset(modelData.d)
                            }
                        }
                    }
                }
            }

            // Font size + Background box
            RowLayout {
                Layout.fillWidth: true
                Layout.leftMargin: 6
                Layout.rightMargin: 4
                spacing: 5
                Repeater {
                    model: [{ l: "S", sz: 22 }, { l: "M", sz: 28 }, { l: "L", sz: 36 }, { l: "XL", sz: 44 }]
                    delegate: Rectangle {
                        required property var modelData
                        readonly property bool sel: (controller.settings.subtitle_size || 28) === modelData.sz
                        height: 24; width: 32; radius: 5
                        color: sel ? Theme.accent : Theme.surface
                        Text { anchors.centerIn: parent; text: modelData.l; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Bold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                        MouseArea {
                            anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                            onClicked: controller.updateSetting("subtitle_size", modelData.sz)
                        }
                    }
                }
                Item { Layout.fillWidth: true }
                Rectangle {
                    height: 24; width: 52; radius: 5
                    color: controller.settings.subtitle_bg_box ? Theme.accent : Theme.surface
                    border.color: Theme.border
                    Text { anchors.centerIn: parent; text: "Box"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Bold; color: controller.settings.subtitle_bg_box ? "#FFFFFF" : Theme.textSecondary }
                    MouseArea {
                        anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                        onClicked: controller.updateSetting("subtitle_bg_box", !controller.settings.subtitle_bg_box)
                    }
                }
            }
        }
    }

    // ==================== SKIP INTRO/OUTRO POPOVER ====================
    Rectangle {
        visible: root.showSkipMenu && root.hudVisible
        anchors.right: parent.right
        anchors.bottom: bottomHud.top
        anchors.rightMargin: 112
        anchors.bottomMargin: 8
        width: 248
        height: skipPopCol.implicitHeight + 20
        radius: Theme.radiusMd
        color: "#F218181D"
        border.color: Theme.borderStrong
        border.width: 1

        ColumnLayout {
            id: skipPopCol
            anchors.fill: parent
            anchors.margins: 10
            spacing: 4

            Text {
                text: "Arc Intro / Outro Markers"
                font.family: Theme.fontFamily
                font.pixelSize: 11
                font.weight: Font.Bold
                color: Theme.textMuted
                Layout.leftMargin: 6
                Layout.bottomMargin: 4
            }

            Repeater {
                model: [
                    { label: "Mark Intro Start (" + Theme.formatTime(root.posSec) + ")", act: "istart" },
                    { label: "Mark Intro End (" + Theme.formatTime(root.posSec) + ")", act: "iend" },
                    { label: "Mark Outro Start (" + Theme.formatTime(root.posSec) + ")", act: "ostart" },
                    { label: (controller.settings.auto_skip_intro ? "✓ " : "") + "Auto-Skip Intro", act: "autoskip" },
                    { label: "Clear Arc Rules", act: "clear" }
                ]
                delegate: Rectangle {
                    required property var modelData
                    Layout.fillWidth: true
                    height: 32; radius: 6
                    color: spItemMa.containsMouse ? Theme.surfaceActive : "transparent"
                    Text {
                        anchors.verticalCenter: parent.verticalCenter
                        anchors.left: parent.left
                        anchors.leftMargin: 10
                        text: modelData.label
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        color: modelData.act === "clear" ? Theme.danger : Theme.textPrimary
                    }
                    MouseArea {
                        id: spItemMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            if (modelData.act === "istart") controller.setIntroStart(root.posSec, true)
                            else if (modelData.act === "iend") controller.setIntroEnd(root.posSec, true)
                            else if (modelData.act === "ostart") controller.setOutroStart(root.posSec, true)
                            else if (modelData.act === "autoskip") controller.updateSetting("auto_skip_intro", !controller.settings.auto_skip_intro)
                            else if (modelData.act === "clear") controller.clearArcSkipRule(root.ep.arc_slug)
                            root.showSkipMenu = false
                        }
                    }
                }
            }
        }
    }

    // ==================== SPEED POPOVER ====================
    Rectangle {
        visible: root.showSpeedMenu && root.hudVisible
        anchors.right: parent.right
        anchors.bottom: bottomHud.top
        anchors.rightMargin: 64
        anchors.bottomMargin: 8
        width: 104
        height: spdCol.implicitHeight + 16
        radius: Theme.radiusMd
        color: "#F218181D"
        border.color: Theme.borderStrong
        border.width: 1

        ColumnLayout {
            id: spdCol
            anchors.fill: parent
            anchors.margins: 8
            spacing: 2
            Repeater {
                model: [0.75, 1.0, 1.25, 1.5, 1.75, 2.0]
                delegate: Rectangle {
                    required property var modelData
                    Layout.fillWidth: true
                    height: 30; radius: 5
                    color: spdMa.containsMouse ? Theme.surfaceActive : "transparent"
                    Text {
                        anchors.centerIn: parent
                        text: modelData + "x" + (modelData === (controller.settings.playback_rate || 1.0) ? "  ✓" : "")
                        font.family: Theme.fontFamily
                        font.pixelSize: 12
                        color: modelData === (controller.settings.playback_rate || 1.0) ? Theme.accent : Theme.textPrimary
                    }
                    MouseArea {
                        id: spdMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                        onClicked: {
                            controller.updateSetting("playback_rate", modelData)
                            root.showSpeedMenu = false
                        }
                    }
                }
            }
        }
    }

    // ==================== KEYBOARD SHORTCUTS ====================
    Keys.onPressed: (ev) => {
        if (ev.key === Qt.Key_Space || ev.key === Qt.Key_K) {
            if (player.playbackState === MediaPlayer.PlayingState) player.pause()
            else player.play()
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_Right) {
            player.position = Math.min(player.duration, player.position + 10000)
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_Left) {
            player.position = Math.max(0, player.position - 10000)
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_L) {
            player.position = Math.min(player.duration, player.position + 30000)
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_J) {
            player.position = Math.max(0, player.position - 30000)
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_Up) {
            var vUp = Math.min(1.0, audioOut.volume + 0.05)
            audioOut.muted = false
            controller.updateSetting("playback_volume", vUp)
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_Down) {
            var vDn = Math.max(0.0, audioOut.volume - 0.05)
            controller.updateSetting("playback_volume", vDn)
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_M) {
            audioOut.muted = !audioOut.muted
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_F) {
            root.toggleFullscreenRequested()
            ev.accepted = true
        } else if (ev.key === Qt.Key_S) {
            root.triggerSkipIntro()
            ev.accepted = true
        } else if (ev.key === Qt.Key_C) {
            controller.toggleSubtitles()
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_BracketLeft) {
            controller.adjustSubtitleOffset(-0.5)
            ev.accepted = true
        } else if (ev.key === Qt.Key_BracketRight) {
            controller.adjustSubtitleOffset(0.5)
            ev.accepted = true
        } else if (ev.key === Qt.Key_N) {
            if (controller.hasNextEpisode()) controller.playNextEpisode()
            ev.accepted = true
        } else if (ev.key === Qt.Key_P) {
            if (controller.hasPrevEpisode()) controller.playPrevEpisode()
            ev.accepted = true
        } else if (ev.key === Qt.Key_I) {
            if (root.posSec < 25) controller.setIntroStart(root.posSec, true)
            else controller.setIntroEnd(root.posSec, true)
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_O) {
            controller.setOutroStart(root.posSec, true)
            root.revealHud()
            ev.accepted = true
        } else if (ev.key === Qt.Key_Escape) {
            if (root.isFullscreen) root.toggleFullscreenRequested()
            else root.leave()
            ev.accepted = true
        }
    }
}
