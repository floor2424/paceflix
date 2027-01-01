import QtQuick

Item {
    id: root
    property var ranges: [] // [[startFrac, endFrac], ...]
    property color barColor: "#26262F"
    property color fillColor: "#10B981"
    property real radius: 3

    implicitHeight: 6
    clip: true

    Rectangle {
        anchors.fill: parent
        radius: root.radius
        color: root.barColor
    }

    Repeater {
        model: root.ranges || []
        delegate: Rectangle {
            required property var modelData
            x: Math.max(0, modelData[0]) * root.width
            width: Math.max(2, (Math.min(1, modelData[1]) - Math.max(0, modelData[0])) * root.width)
            height: root.height
            radius: Math.min(root.radius, height / 2)
            color: root.fillColor
        }
    }
}
