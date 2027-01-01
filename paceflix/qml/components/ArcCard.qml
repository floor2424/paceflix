import QtQuick
import QtQuick.Layouts
import QtQuick.Effects
import "."

Item {
    id: root
    property var arc: ({})
    signal clicked(string slug)

    readonly property bool hovered: hoverArea.containsMouse
    readonly property bool isGpu: GraphicsInfo.api !== GraphicsInfo.Software
    readonly property real frac: root.arc ? Math.max(0, Math.min(1, root.arc.progress_fraction || 0)) : 0
    readonly property bool isDone: frac >= 0.999
    readonly property string badgeText: {
        if (!root.arc) return ""
        var tag = root.arc.source_tag || ""
        if (tag === "muhn") return "Muhn Pace"
        if (tag === "hybrid") return "Dub + Muhn"
        if (tag === "onepace") {
            var d = root.arc.onepace_dub_count || 0
            var t = root.arc.onepace_count || 0
            return (t > 0 && d < t) ? ("Dub " + d + "/" + t) : "One Pace Dub"
        }
        return "Sub Only"
    }
    readonly property bool useRedPill: {
        if (!root.arc) return false
        var tag = root.arc.source_tag || ""
        return tag === "muhn" || tag === "hybrid" || (root.arc.in_progress_count || 0) > 0
    }

    width: 248
    height: 142

    scale: root.hovered ? 1.065 : 1.0
    z: root.hovered ? 25 : 1
    Behavior on scale {
        NumberAnimation { duration: 170; easing.type: Easing.OutCubic }
    }

    // Mask source for crisp GPU alpha-rounded corners (no corner bleed when zoomed over neighbors)
    Rectangle {
        id: cardMask
        anchors.fill: parent
        radius: 10
        visible: false
        layer.enabled: root.isGpu
    }

    Item {
        id: cardContent
        anchors.fill: parent
        layer.enabled: root.isGpu
        layer.effect: MultiEffect {
            maskEnabled: true
            maskSource: cardMask
            maskThresholdMin: 0.45
            maskSpreadAtMin: 0.55
        }

        // Solid dark base fallback while art downloads
        Rectangle {
            anchors.fill: parent
            color: "#15151C"
            gradient: Gradient {
                orientation: Gradient.Horizontal
                GradientStop { position: 0.0; color: "#1A1A23" }
                GradientStop { position: 1.0; color: "#2A151D" }
            }
            Text {
                visible: img.status !== Image.Ready
                anchors.centerIn: parent
                text: (root.arc && root.arc.title) ? root.arc.title.substring(0, 2).toUpperCase() : "OP"
                font.family: Theme.fontDisplay
                font.pixelSize: 28
                font.weight: Font.Black
                color: "#33FFFFFF"
            }
        }

        // Pure 16:9 edge-to-edge backdrop artwork with smooth fade-in
        Image {
            id: img
            anchors.fill: parent
            source: (root.arc && root.arc.backdrop_local) ? root.arc.backdrop_local : ""
            fillMode: Image.PreserveAspectCrop
            asynchronous: true
            cache: true
            smooth: true
            opacity: status === Image.Ready ? 1.0 : 0.0
            Behavior on opacity { NumberAnimation { duration: 320; easing.type: Easing.OutCubic } }
        }

        // Subtle cinematic vignette at bottom for legible title/pill
        Rectangle {
            anchors.fill: parent
            gradient: Gradient {
                GradientStop { position: 0.0; color: "#14000000" }
                GradientStop { position: 0.42; color: "#00000000" }
                GradientStop { position: 0.78; color: "#A8060608" }
                GradientStop { position: 1.0; color: "#EB060608" }
            }
        }

        // Subtle completed checkmark or cached dot in top-right
        Row {
            anchors.right: parent.right
            anchors.top: parent.top
            anchors.margins: 7
            spacing: 5
            Rectangle {
                visible: root.arc && (root.arc.downloaded_count || 0) > 0
                width: 20; height: 20; radius: 10
                color: "#CC10B981"
                Icon { anchors.centerIn: parent; name: "download"; size: 11; color: "#FFFFFF" }
            }
            Rectangle {
                visible: root.isDone
                width: 20; height: 20; radius: 10
                color: "#E6111114"
                border.color: Theme.dubOnePace
                border.width: 1
                Icon { anchors.centerIn: parent; name: "check"; size: 11; color: Theme.dubOnePace }
            }
        }

        // Arc Title + Hover details + Netflix pill badge overlaid directly on artwork
        ColumnLayout {
            anchors.left: parent.left
            anchors.right: parent.right
            anchors.bottom: parent.bottom
            anchors.leftMargin: 10
            anchors.rightMargin: 10
            anchors.bottomMargin: root.frac > 0 && !root.isDone ? 9 : 7
            spacing: 3

            Text {
                Layout.fillWidth: true
                text: {
                    if (!root.arc) return ""
                    var n = root.arc.episode_count || 0
                    var w = root.arc.watched_count || 0
                    var parts = []
                    if (w > 0) parts.push(w + "/" + n + " watched")
                    else parts.push(n + (n === 1 ? " ep" : " eps"))
                    if (root.arc.duration_label) parts.push(root.arc.duration_label)
                    return parts.join("  •  ")
                }
                opacity: root.hovered ? 1.0 : 0.0
                Layout.preferredHeight: root.hovered ? implicitHeight : 0
                Behavior on opacity { NumberAnimation { duration: 180; easing.type: Easing.OutCubic } }
                Behavior on Layout.preferredHeight { NumberAnimation { duration: 180; easing.type: Easing.OutCubic } }
                font.family: Theme.fontFamily
                font.pixelSize: 10
                font.weight: Font.Medium
                color: "#D8DAE0"
                elide: Text.ElideRight
            }

            RowLayout {
                Layout.fillWidth: true
                spacing: 6

                Text {
                    Layout.fillWidth: true
                    text: (root.arc && root.arc.title) ? root.arc.title : ""
                    font.family: Theme.fontDisplay
                    font.pixelSize: 14
                    font.weight: Font.Bold
                    color: "#FFFFFF"
                    style: Text.Outline
                    styleColor: "#99000000"
                    elide: Text.ElideRight
                }

                // Compact Netflix-style source pill
                Rectangle {
                    visible: root.badgeText.length > 0
                    height: 17
                    width: bTxt.implicitWidth + 10
                    radius: 3
                    color: root.useRedPill ? Theme.accent : (root.arc && root.arc.source_tag === "sub" ? Theme.subAmber : "#EBFFFFFF")
                    Text {
                        id: bTxt
                        anchors.centerIn: parent
                        text: root.badgeText
                        font.family: Theme.fontFamily
                        font.pixelSize: 9
                        font.weight: Font.Black
                        color: (root.useRedPill || (root.arc && root.arc.source_tag === "sub")) ? "#FFFFFF" : "#111113"
                    }
                }
            }
        }

        // Sleek bottom progress bar inside tile when partially watched
        Rectangle {
            visible: root.frac > 0 && !root.isDone
            anchors.left: parent.left
            anchors.right: parent.right
            anchors.bottom: parent.bottom
            height: 3
            color: "#55FFFFFF"
            Rectangle {
                height: parent.height
                width: parent.width * root.frac
                color: Theme.accent
            }
        }

        // Software fallback rounded corner cutouts when MultiEffect isn't active
        Canvas {
            anchors.fill: parent
            visible: !root.isGpu
            onPaint: {
                var ctx = getContext("2d")
                ctx.reset()
                var r = 10
                var w = width, h = height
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

    // Crisp glass rim border on hover (and super subtle edge at rest)
    Rectangle {
        anchors.fill: parent
        radius: 10
        color: "transparent"
        border.color: root.hovered ? "#AAFFFFFF" : "#18FFFFFF"
        border.width: root.hovered ? 1.5 : 1
        Behavior on border.color { ColorAnimation { duration: 170 } }
    }

    MouseArea {
        id: hoverArea
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor
        onClicked: {
            if (root.arc && root.arc.slug) {
                root.clicked(root.arc.slug)
            }
        }
    }
}
