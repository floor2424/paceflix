import QtQuick

Item {
    id: root
    property string name: "play"
    property color color: "#FFFFFF"
    property int size: 18

    implicitWidth: size
    implicitHeight: size
    width: size
    height: size

    readonly property string hexStr: {
        var r = Math.round(root.color.r * 255).toString(16)
        var g = Math.round(root.color.g * 255).toString(16)
        var b = Math.round(root.color.b * 255).toString(16)
        if (r.length < 2) r = "0" + r
        if (g.length < 2) g = "0" + g
        if (b.length < 2) b = "0" + b
        return r + g + b
    }

    Image {
        anchors.fill: parent
        source: root.name ? ("image://icon/" + root.name + "/" + root.hexStr) : ""
        sourceSize.width: Math.max(24, root.size * 2)
        sourceSize.height: Math.max(24, root.size * 2)
        fillMode: Image.PreserveAspectFit
        smooth: true
    }
}
