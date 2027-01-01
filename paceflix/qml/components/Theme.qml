pragma Singleton
import QtQuick

QtObject {
    readonly property color bg: "#08080A"
    readonly property color bgElevated: "#111114"
    readonly property color surface: "#16161B"
    readonly property color surfaceHover: "#202027"
    readonly property color surfaceActive: "#2B2B34"
    readonly property color border: "#24242E"
    readonly property color borderStrong: "#3A3A47"

    readonly property color accent: "#E50914"
    readonly property color accentHover: "#F61C28"
    readonly property color accentSoft: "#33E50914"

    readonly property color textPrimary: "#F7F7F9"
    readonly property color textSecondary: "#C4C7D0"
    readonly property color textMuted: "#868A96"

    readonly property color dubOnePace: "#10B981"
    readonly property color dubMuhnPace: "#3B82F6"
    readonly property color dubHybrid: "#8B5CF6"
    readonly property color subAmber: "#F59E0B"
    readonly property color danger: "#EF4444"

    readonly property string fontFamily: "Inter"
    readonly property string fontDisplay: "Inter Display"

    readonly property int radiusSm: 6
    readonly property int radiusMd: 10
    readonly property int radiusLg: 16
    readonly property int radiusHero: 18
    readonly property int radiusPill: 999

    function formatTime(sec) {
        var s = Math.max(0, Math.floor(sec || 0))
        var h = Math.floor(s / 3600)
        var m = Math.floor((s % 3600) / 60)
        var r = s % 60
        var mm = h > 0 ? (m < 10 ? "0" + m : "" + m) : "" + m
        var rr = r < 10 ? "0" + r : "" + r
        return h > 0 ? (h + ":" + mm + ":" + rr) : (mm + ":" + rr)
    }

    function formatBytes(b) {
        var val = Math.max(0, b || 0)
        var units = ["B", "KB", "MB", "GB", "TB"]
        var idx = 0
        while (val >= 1024 && idx < units.length - 1) {
            val /= 1024
            idx++
        }
        return idx <= 1 ? (Math.round(val) + " " + units[idx]) : (val.toFixed(1) + " " + units[idx])
    }

    function badgeColor(tag) {
        if (tag === "onepace") return dubOnePace
        if (tag === "muhn") return dubMuhnPace
        if (tag === "hybrid") return dubHybrid
        return subAmber
    }
}
