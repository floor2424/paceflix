import QtQuick
import "."

Item {
    id: root
    property real position: 0       // seconds
    property real duration: 0       // seconds
    property var bufferedRanges: [] // [[startFrac, endFrac], ...]
    property var skipInfo: ({})
    signal seekRequested(real seconds)

    implicitHeight: 28
    readonly property bool active: mouse.containsMouse || mouse.pressed
    readonly property real progress: duration > 0 ? Math.max(0, Math.min(1, position / duration)) : 0
    readonly property real hoverFrac: mouse.containsMouse && width > 0 ? Math.max(0, Math.min(1, mouse.mouseX / width)) : 0

    // Hover timestamp pill
    Rectangle {
        id: tooltip
        visible: mouse.containsMouse && root.duration > 0
        x: Math.max(0, Math.min(root.width - width, mouse.mouseX - width / 2))
        y: -height - 6
        width: tipText.implicitWidth + 16
        height: 26
        radius: 6
        color: "#E6111115"
        border.color: "#44FFFFFF"
        border.width: 1

        Text {
            id: tipText
            anchors.centerIn: parent
            text: Theme.formatTime(root.hoverFrac * root.duration)
            font.family: Theme.fontFamily
            font.pixelSize: 12
            font.weight: Font.DemiBold
            color: Theme.textPrimary
        }
    }

    // Track container
    Item {
        id: track
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.verticalCenter: parent.verticalCenter
        height: root.active ? 8 : 5

        Behavior on height {
            NumberAnimation { duration: 120; easing.type: Easing.OutCubic }
        }

        // Base track
        Rectangle {
            anchors.fill: parent
            radius: height / 2
            color: "#4DFFFFFF"
        }

        // Downloaded sparse-file byte ranges (Netflix buffered bar!)
        Repeater {
            model: root.bufferedRanges || []
            delegate: Rectangle {
                required property var modelData
                x: Math.max(0, modelData[0]) * track.width
                width: Math.max(2, (Math.min(1, modelData[1]) - Math.max(0, modelData[0])) * track.width)
                height: track.height
                radius: height / 2
                color: "#73FFFFFF"
            }
        }

        // Intro highlight segment (subtle amber)
        Rectangle {
            visible: root.duration > 0 && root.skipInfo && root.skipInfo.hasIntro
            x: (root.skipInfo && root.skipInfo.introStart ? root.skipInfo.introStart / root.duration : 0) * track.width
            width: root.duration > 0 && root.skipInfo && root.skipInfo.hasIntro
                   ? Math.max(3, ((root.skipInfo.introEnd - root.skipInfo.introStart) / root.duration) * track.width)
                   : 0
            height: track.height
            radius: height / 2
            color: "#CCF59E0B"
        }

        // Outro marker tick
        Rectangle {
            visible: root.duration > 0 && root.skipInfo && root.skipInfo.hasOutro
            x: root.duration > 0 && root.skipInfo && root.skipInfo.hasOutro
               ? Math.min(track.width - 3, (root.skipInfo.outroStart / root.duration) * track.width)
               : 0
            width: 3
            height: track.height + 4
            anchors.verticalCenter: parent.verticalCenter
            radius: 1.5
            color: "#FFF59E0B"
        }

        // Red playback fill
        Rectangle {
            x: 0
            width: root.progress * track.width
            height: track.height
            radius: height / 2
            color: Theme.accent
        }

        // Scrubber knob
        Rectangle {
            width: root.active ? 16 : 12
            height: width
            radius: width / 2
            color: Theme.accent
            border.color: "#FFFFFF"
            border.width: root.active ? 2 : 0
            anchors.verticalCenter: parent.verticalCenter
            x: Math.max(0, Math.min(track.width - width, root.progress * track.width - width / 2))
            opacity: root.active ? 1.0 : 0.9

            Behavior on width {
                NumberAnimation { duration: 100 }
            }
        }
    }

    MouseArea {
        id: mouse
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor

        function emitSeek(mx) {
            if (root.duration <= 0 || root.width <= 0) return
            var frac = Math.max(0, Math.min(1, mx / root.width))
            root.seekRequested(frac * root.duration)
        }

        onPressed: (ev) => emitSeek(ev.x)
        onPositionChanged: (ev) => {
            if (pressed) emitSeek(ev.x)
        }
    }
}
