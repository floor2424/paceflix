import QtQuick
import "."

Item {
    id: root
    property bool checked: false
    signal toggled(bool checked)

    implicitWidth: 46
    implicitHeight: 26
    width: 46
    height: 26

    Rectangle {
        anchors.fill: parent
        radius: 13
        color: root.checked ? Theme.accent : "#2E2E38"
        border.color: root.checked ? Theme.accentHover : Theme.borderStrong
        border.width: 1
        Behavior on color { ColorAnimation { duration: 140 } }

        Rectangle {
            width: 20
            height: 20
            radius: 10
            y: 3
            x: root.checked ? (parent.width - width - 3) : 3
            color: "#FFFFFF"
            Behavior on x { NumberAnimation { duration: 140; easing.type: Easing.OutCubic } }
        }
    }

    MouseArea {
        anchors.fill: parent
        cursorShape: Qt.PointingHandCursor
        onClicked: root.toggled(!root.checked)
    }
}
