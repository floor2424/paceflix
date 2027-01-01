import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import "../components"

Item {
    id: root
    required property var controller
    readonly property var cfg: controller.settings || ({})

    Flickable {
        anchors.fill: parent
        contentWidth: width
        contentHeight: col.implicitHeight + 60
        clip: true
        boundsBehavior: Flickable.StopAtBounds

        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        ColumnLayout {
            id: col
            width: Math.min(820, parent.width - 88)
            x: (parent.width - width) / 2
            y: 88
            spacing: 20

            Text {
                text: "Settings"
                font.family: Theme.fontDisplay
                font.pixelSize: 28
                font.weight: Font.Black
                color: Theme.textPrimary
            }

            // Playback & Sources
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: sec1.implicitHeight + 36
                radius: Theme.radiusMd
                color: Theme.surface
                border.color: Theme.border
                border.width: 1

                ColumnLayout {
                    id: sec1
                    anchors.fill: parent
                    anchors.margins: 18
                    spacing: 14

                    Text { text: "Sources & Video Quality"; font.family: Theme.fontFamily; font.pixelSize: 15; font.weight: Font.Bold; color: Theme.textPrimary }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Default Dub Source Mode"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Auto uses One Pace official dubs and seamlessly fills gaps with Muhn Pace."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        RowLayout {
                            spacing: 6
                            Repeater {
                                model: [
                                    { id: "auto", label: "Auto Dub" },
                                    { id: "onepace", label: "One Pace" },
                                    { id: "muhn", label: "Muhn Pace" }
                                ]
                                delegate: Rectangle {
                                    required property var modelData
                                    readonly property bool sel: root.cfg.source_mode === modelData.id
                                    height: 30; width: t1.implicitWidth + 22; radius: Theme.radiusPill
                                    color: sel ? Theme.accent : Theme.bgElevated
                                    border.color: sel ? Theme.accent : Theme.border
                                    Text { id: t1; anchors.centerIn: parent; text: modelData.label; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.DemiBold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.updateSetting("source_mode", modelData.id) }
                                }
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Layout.fillWidth: true
                            RowLayout {
                                spacing: 8
                                Text { text: "One Pace Stream Host"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                                Rectangle {
                                    height: 18; width: ltBadge.implicitWidth + 12; radius: 9
                                    color: controller.torrentAvailable ? "#2210B981" : "#22F59E0B"
                                    border.color: controller.torrentAvailable ? Theme.dubOnePace : Theme.subAmber
                                    border.width: 1
                                    Text {
                                        id: ltBadge
                                        anchors.centerIn: parent
                                        text: controller.torrentStatusLabel || "Unavailable"
                                        font.family: Theme.fontFamily
                                        font.pixelSize: 9
                                        font.weight: Font.Bold
                                        color: controller.torrentAvailable ? Theme.dubOnePace : Theme.subAmber
                                    }
                                }
                            }
                            Text {
                                Layout.fillWidth: true
                                wrapMode: Text.WordWrap
                                text: "Pixeldrain uses smaller MP4s (6 GB/day free IP limit). Auto Fallback switches to One Pace BitTorrent magnets when Pixeldrain rate-limits or asks to verify. BitTorrent uses P2P dual-audio MKVs with no daily cap (your IP is visible to peers unless using a VPN)."
                                font.family: Theme.fontFamily
                                font.pixelSize: 11
                                color: Theme.textMuted
                            }
                        }
                        RowLayout {
                            spacing: 6
                            Repeater {
                                model: [
                                    { id: "pixeldrain", label: "Pixeldrain" },
                                    { id: "fallback", label: "Auto Fallback" },
                                    { id: "magnet", label: "BitTorrent" }
                                ]
                                delegate: Rectangle {
                                    required property var modelData
                                    readonly property bool sel: (root.cfg.onepace_host || "pixeldrain") === modelData.id
                                    height: 30; width: hLbl.implicitWidth + 20; radius: Theme.radiusPill
                                    color: sel ? (modelData.id === "magnet" ? Theme.dubMuhnPace : Theme.accent) : Theme.bgElevated
                                    border.color: sel ? (modelData.id === "magnet" ? Theme.dubMuhnPace : Theme.accent) : Theme.border
                                    Text { id: hLbl; anchors.centerIn: parent; text: modelData.label; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.DemiBold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.updateSetting("onepace_host", modelData.id) }
                                }
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        visible: (root.cfg.onepace_host || "pixeldrain") !== "pixeldrain"
                        ColumnLayout {
                            spacing: 2
                            Text { text: "BitTorrent Upload Limit"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Cap seeding speed while streaming (torrents stop & delete automatically once finished)."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        RowLayout {
                            spacing: 6
                            Repeater {
                                model: [
                                    { v: 250, l: "250 KB/s" },
                                    { v: 500, l: "500 KB/s" },
                                    { v: 1024, l: "1 MB/s" },
                                    { v: 0, l: "Unlimited" }
                                ]
                                delegate: Rectangle {
                                    required property var modelData
                                    readonly property bool sel: (root.cfg.torrent_max_upload_kbps !== undefined ? root.cfg.torrent_max_upload_kbps : 500) === modelData.v
                                    height: 28; width: ulLbl.implicitWidth + 16; radius: Theme.radiusPill
                                    color: sel ? Theme.dubMuhnPace : Theme.bgElevated
                                    border.color: sel ? Theme.dubMuhnPace : Theme.border
                                    Text { id: ulLbl; anchors.centerIn: parent; text: modelData.l; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.updateSetting("torrent_max_upload_kbps", modelData.v) }
                                }
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Preferred Resolution"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Pick 720p or 480p if Pixeldrain free bandwidth limits feel tight."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        RowLayout {
                            spacing: 6
                            Repeater {
                                model: [1080, 720, 480]
                                delegate: Rectangle {
                                    required property var modelData
                                    readonly property bool sel: (root.cfg.preferred_resolution || 1080) === modelData
                                    height: 30; width: 64; radius: Theme.radiusPill
                                    color: sel ? Theme.accent : Theme.bgElevated
                                    border.color: sel ? Theme.accent : Theme.border
                                    Text { anchors.centerIn: parent; text: modelData + "p"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.DemiBold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.updateSetting("preferred_resolution", modelData) }
                                }
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Show Sub fallback when no Dub exists"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Falls back to One Pace Japanese audio + English subs if missing in both dub catalogs."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.show_sub_fallback
                            onToggled: (c) => controller.updateSetting("show_sub_fallback", c)
                        }
                    }
                }
            }

            // Storage & Auto-Delete
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: sec2.implicitHeight + 36
                radius: Theme.radiusMd
                color: Theme.surface
                border.color: Theme.border
                border.width: 1

                ColumnLayout {
                    id: sec2
                    anchors.fill: parent
                    anchors.margins: 18
                    spacing: 14

                    Text { text: "Streaming Cache & Auto-Delete"; font.family: Theme.fontFamily; font.pixelSize: 15; font.weight: Font.Bold; color: Theme.textPrimary }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Auto-delete finished episodes"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Removes cached video files after you finish watching and move on (unless pinned)."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.auto_delete_finished
                            onToggled: (c) => controller.updateSetting("auto_delete_finished", c)
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Pre-load next episode automatically"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Starts streaming the next episode silently once you pass 72% of the current one."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.preload_next_episode
                            onToggled: (c) => controller.updateSetting("preload_next_episode", c)
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Completion Threshold (" + Math.round((root.cfg.completion_threshold || 0.94) * 100) + "%)"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Marks an episode finished & eligible for auto-delete once playback reaches this percent."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        Slider {
                            id: threshSlider
                            Layout.preferredWidth: 168
                            from: 0.85
                            to: 0.99
                            stepSize: 0.01
                            value: root.cfg.completion_threshold || 0.94
                            onMoved: controller.updateSetting("completion_threshold", Math.round(value * 100) / 100)
                            background: Rectangle {
                                x: threshSlider.leftPadding
                                y: threshSlider.topPadding + threshSlider.availableHeight / 2 - height / 2
                                implicitWidth: 160
                                implicitHeight: 4
                                width: threshSlider.availableWidth
                                height: 4
                                radius: 2
                                color: "#32323D"
                                Rectangle {
                                    width: threshSlider.visualPosition * parent.width
                                    height: parent.height
                                    color: Theme.accent
                                    radius: 2
                                }
                            }
                            handle: Rectangle {
                                x: threshSlider.leftPadding + threshSlider.visualPosition * (threshSlider.availableWidth - width)
                                y: threshSlider.topPadding + threshSlider.availableHeight / 2 - height / 2
                                implicitWidth: 16
                                implicitHeight: 16
                                radius: 8
                                color: "#FFFFFF"
                                border.color: Theme.accent
                                border.width: 2
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Parallel Chunk Workers (" + (root.cfg.prefetch_workers || 2) + ")"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Higher values buffer faster while keeping 1-2 polite to Pixeldrain & Google Drive."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        RowLayout {
                            spacing: 6
                            Repeater {
                                model: [1, 2, 3]
                                delegate: Rectangle {
                                    required property var modelData
                                    readonly property bool sel: (root.cfg.prefetch_workers || 2) === modelData
                                    height: 30; width: 42; radius: Theme.radiusPill
                                    color: sel ? Theme.accent : Theme.bgElevated
                                    border.color: sel ? Theme.accent : Theme.border
                                    Text { anchors.centerIn: parent; text: "" + modelData; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.updateSetting("prefetch_workers", modelData) }
                                }
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 12
                        Text {
                            Layout.fillWidth: true
                            text: "Cache folder: " + (root.cfg.cache_dir || "")
                            font.family: Theme.fontFamily
                            font.pixelSize: 11
                            color: Theme.textMuted
                            elide: Text.ElideMiddle
                        }
                        Rectangle {
                            height: 30; width: 108; radius: 6
                            color: "#22EF4444"
                            border.color: Theme.danger
                            Text { anchors.centerIn: parent; text: "Clear Cache"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.Bold; color: Theme.danger }
                            MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.clearCache() }
                        }
                    }
                }
            }

            // Intro Skipping & Auto-Next
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: sec3.implicitHeight + 36
                radius: Theme.radiusMd
                color: Theme.surface
                border.color: Theme.border
                border.width: 1

                ColumnLayout {
                    id: sec3
                    anchors.fill: parent
                    anchors.margins: 18
                    spacing: 14

                    Text { text: "Intro Skipping & Auto-Next"; font.family: Theme.fontFamily; font.pixelSize: 15; font.weight: Font.Bold; color: Theme.textPrimary }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Auto-play next episode"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Shows a Netflix-style countdown card during credits and advances automatically."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.auto_next_enabled
                            onToggled: (c) => controller.updateSetting("auto_next_enabled", c)
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Auto-skip intros"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Automatically skips intros without pressing — uses marked/chapter timestamps when set, or jumps ahead by Quick Skip from the start (with Undo)."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.auto_skip_intro
                            onToggled: (c) => controller.updateSetting("auto_skip_intro", c)
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Show Next Episode card before end"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Off (recommended): shows once at the exact end (or at your marked Outro Start). On: triggers early before the end."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.outro_early_trigger_enabled
                            onToggled: (c) => controller.updateSetting("outro_early_trigger_enabled", c)
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Quick Skip Intro Jump (" + Math.round(root.cfg.quick_skip_seconds || 85) + "s)"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Used when pressing S or Skip Intro before custom arc timestamps are saved."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        RowLayout {
                            spacing: 6
                            Repeater {
                                model: [60, 85, 90, 105, 120]
                                delegate: Rectangle {
                                    required property var modelData
                                    readonly property bool sel: Math.round(root.cfg.quick_skip_seconds || 85) === modelData
                                    height: 30; width: 48; radius: Theme.radiusPill
                                    color: sel ? Theme.accent : Theme.bgElevated
                                    border.color: sel ? Theme.accent : Theme.border
                                    Text { anchors.centerIn: parent; text: modelData + "s"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.updateSetting("quick_skip_seconds", modelData) }
                                }
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Next Episode Countdown (" + Math.round(root.cfg.auto_next_countdown || 8) + "s)"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Seconds before auto-playing the next episode."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        RowLayout {
                            spacing: 6
                            Repeater {
                                model: [5, 8, 12, 15]
                                delegate: Rectangle {
                                    required property var modelData
                                    readonly property bool sel: Math.round(root.cfg.auto_next_countdown || 8) === modelData
                                    height: 30; width: 44; radius: Theme.radiusPill
                                    color: sel ? Theme.accent : Theme.bgElevated
                                    border.color: sel ? Theme.accent : Theme.border
                                    Text { anchors.centerIn: parent; text: modelData + "s"; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.updateSetting("auto_next_countdown", modelData) }
                                }
                            }
                        }
                    }
                }
            }

            // Subtitles
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: secSub.implicitHeight + 36
                radius: Theme.radiusMd
                color: Theme.surface
                border.color: Theme.border
                border.width: 1

                ColumnLayout {
                    id: secSub
                    anchors.fill: parent
                    anchors.margins: 18
                    spacing: 14

                    Text { text: "Subtitles"; font.family: Theme.fontFamily; font.pixelSize: 15; font.weight: Font.Bold; color: Theme.textPrimary }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Enable subtitles automatically"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Loads subtitles from One Pace's public subtitle repo (press C to toggle while watching)."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.subtitles_enabled
                            onToggled: (c) => controller.updateSetting("subtitles_enabled", c)
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Prefer English CC (dubtitles)"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Uses word-for-word English Dub closed captions when available, else standard English subs."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.subtitle_prefer_cc
                            onToggled: (c) => controller.updateSetting("subtitle_prefer_cc", c)
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Subtitle Size"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Adjust readability for windowed or fullscreen viewing."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        RowLayout {
                            spacing: 6
                            Repeater {
                                model: [{ l: "Small", sz: 22 }, { l: "Medium", sz: 28 }, { l: "Large", sz: 36 }, { l: "XL", sz: 44 }]
                                delegate: Rectangle {
                                    required property var modelData
                                    readonly property bool sel: (root.cfg.subtitle_size || 28) === modelData.sz
                                    height: 30; width: szLbl.implicitWidth + 20; radius: Theme.radiusPill
                                    color: sel ? Theme.accent : Theme.bgElevated
                                    border.color: sel ? Theme.accent : Theme.border
                                    Text { id: szLbl; anchors.centerIn: parent; text: modelData.l; font.family: Theme.fontFamily; font.pixelSize: 11; font.weight: Font.DemiBold; color: sel ? "#FFFFFF" : Theme.textSecondary }
                                    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: controller.updateSetting("subtitle_size", modelData.sz) }
                                }
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        ColumnLayout {
                            spacing: 2
                            Text { text: "Dark background box behind subtitles"; font.family: Theme.fontFamily; font.pixelSize: 13; font.weight: Font.DemiBold; color: Theme.textPrimary }
                            Text { text: "Off uses crisp outlined text; On adds a translucent dark backdrop pill."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }
                        }
                        Item { Layout.fillWidth: true }
                        ToggleSwitch {
                            checked: !!root.cfg.subtitle_bg_box
                            onToggled: (c) => controller.updateSetting("subtitle_bg_box", c)
                        }
                    }
                }
            }

            // Optional Pixeldrain API Key
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: sec4.implicitHeight + 36
                radius: Theme.radiusMd
                color: Theme.surface
                border.color: Theme.border
                border.width: 1

                ColumnLayout {
                    id: sec4
                    anchors.fill: parent
                    anchors.margins: 18
                    spacing: 10

                    Text { text: "Pixeldrain API Key (Optional)"; font.family: Theme.fontFamily; font.pixelSize: 15; font.weight: Font.Bold; color: Theme.textPrimary }
                    Text { text: "Only needed if you have a Pixeldrain Pro account to bypass free daily bandwidth limits."; font.family: Theme.fontFamily; font.pixelSize: 11; color: Theme.textMuted }

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 10
                        TextField {
                            id: pdKeyField
                            Layout.fillWidth: true
                            echoMode: TextInput.Password
                            placeholderText: "Leave blank for free streaming"
                            text: root.cfg.pixeldrain_api_key || ""
                            color: Theme.textPrimary
                            background: Rectangle { color: Theme.bgElevated; radius: 6; border.color: Theme.border }
                        }
                        Rectangle {
                            height: 36; width: 82; radius: 6
                            color: Theme.accent
                            Text { anchors.centerIn: parent; text: "Save"; font.family: Theme.fontFamily; font.pixelSize: 12; font.weight: Font.Bold; color: "#FFFFFF" }
                            MouseArea {
                                anchors.fill: parent; cursorShape: Qt.PointingHandCursor
                                onClicked: controller.updateSetting("pixeldrain_api_key", pdKeyField.text.trim())
                            }
                        }
                    }
                }
            }
        }
    }
}
