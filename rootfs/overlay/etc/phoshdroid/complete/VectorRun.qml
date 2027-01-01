// A small offline Wayland game for exercising the same compositor as desktop apps.
import QtQuick
import QtCore

Window {
    id: game
    title: "Vector Run"
    visible: true
    visibility: Window.FullScreen
    color: "#090e21"
    property string phase: "start"
    property int score: 0
    property int lane: 1
    property real distance: 0
    property int wave: 0
    property int obstacle: 1
    property int gem: 0
    readonly property real horizon: height * 0.32
    readonly property real spread: Math.min(width * 0.50, height * 0.83)
    readonly property real scaleUnit: Math.max(0.68, Math.min(width / 440, height / 530, 1.85))
    readonly property real playerDepth: 0.78
    readonly property bool running: phase === "playing"
    onActiveChanged: if (!active && running) phase = "paused"

    Settings {
        id: saves
        location: StandardPaths.writableLocation(StandardPaths.GenericConfigLocation) + "/omdroid-vector-run.ini"
        property int best: 0
    }

    function play() {
        if (phase === "playing") {
            phase = "paused"
            return
        }
        if (phase !== "paused") {
            score = 0
            wave = 0
            lane = 1
            distance = 0
            obstacle = 1
            gem = 0
        }
        phase = "playing"
    }

    function step(dt) {
        const next = distance + Math.min(0.08, dt) * Math.min(1.65, 0.62 + 0.035 * wave)
        if (distance < playerDepth && next >= playerDepth) {
            if (lane === obstacle) {
                phase = "finished"
                if (score > saves.best) {
                    saves.best = score
                    saves.sync()
                }
                return
            }
            score += lane === gem ? 30 : 10
        }
        if (next >= 1) {
            wave++
            obstacle = Math.floor(Math.random() * 3)
            gem = (obstacle + 1 + Math.floor(Math.random() * 2)) % 3
        }
        distance = next % 1
    }

    function trackX(index, depth) {
        return width / 2 + (index - 1) * spread * (0.07 + 0.62 * depth)
    }
    function trackY(depth) { return horizon + (height - horizon) * depth }
    function steer(value) { lane = Math.max(0, Math.min(2, value)) }

    FrameAnimation {
        running: game.running
        onTriggered: game.step(frameTime)
    }

    // The static landscape is rasterized only on resize, including a live fold.
    Canvas {
        id: landscape
        anchors.fill: parent
        onWidthChanged: requestPaint()
        onHeightChanged: requestPaint()
        onPaint: {
            const ctx = getContext("2d")
            const w = width, h = height, mid = w / 2, line = game.horizon, half = game.spread
            const sky = ctx.createLinearGradient(0, 0, 0, h)
            sky.addColorStop(0, "#0a1028")
            sky.addColorStop(0.18, "#482471")
            sky.addColorStop(0.32, "#ef699b")
            sky.addColorStop(0.34, "#41215c")
            sky.addColorStop(1, "#0a1028")
            ctx.fillStyle = sky
            ctx.fillRect(0, 0, w, h)
            ctx.fillStyle = "#aaa0fd"
            for (let i = 1; i < 100; ++i)
                ctx.fillRect(w * ((i * 0.7549) % 1), (i * 193 % 149) / 150 * line, i % 3 + 1, 1.6)
            const r = Math.min(h * 0.128, w * 0.23)
            const sun = ctx.createLinearGradient(0, line - r * 1.76, 0, line)
            sun.addColorStop(0, "#fff293")
            sun.addColorStop(1, "#ff547a")
            ctx.fillStyle = sun
            for (let j = -10; j <= 9; j++) {
                let side = Math.sqrt(1 - Math.pow((j + 0.5) / 10, 2)) * r
                ctx.fillRect(mid - side, line - r * 0.71 + j * r * 0.1, side * 2, r * (j < -2 ? 0.105 : 0.067))
            }
            function stroke(x, y, u, v, color, size) {
                ctx.beginPath()
                ctx.moveTo(x, y)
                ctx.lineTo(u, v)
                ctx.strokeStyle = color
                ctx.lineWidth = size
                ctx.stroke()
            }
            for (let layer = 0; layer < 2; ++layer) {
                ctx.beginPath()
                ctx.moveTo(0, line)
                for (let i = 0; i <= 36; ++i) {
                    const y = (0.15 + Math.abs(Math.sin(i * 31 + layer * 6)) * 0.85)
                    ctx.lineTo(i * w / 36, line - y * Math.abs(i - 18) * line * (layer === 0 ? 0.028 : 0.017))
                }
                ctx.lineTo(w, line)
                ctx.fillStyle = layer === 0 ? "#522f77" : "#241839"
                ctx.fill()
            }
            for (let n = -10; n <= 10; n++)
                stroke(mid, line, mid + n * half * 0.38, h, "#613e94", 1.4)
            ctx.beginPath()
            ctx.moveTo(mid - half * 0.105, line)
            ctx.lineTo(mid + half * 0.105, line)
            ctx.lineTo(mid + half * 1.035, h)
            ctx.lineTo(mid - half * 1.035, h)
            ctx.fillStyle = "#101830"
            ctx.fill()
            for (const sign of [-1, 1]) {
                stroke(mid + sign * half * 0.035, line, mid + sign * half * 0.345, h, "#384478", 2)
                stroke(mid + sign * half * 0.105, line, mid + sign * half * 1.035, h, "#f27df1", 4)
            }
        }
    }

    Repeater {
        model: 11
        Rectangle {
            required property int index
            readonly property real depth: Math.pow(((index + game.distance * 4) % 11) / 11, 2)
            color: "#af94ff"
            opacity: 0.11 + depth * 0.25
            y: game.trackY(depth)
            width: game.width
            height: 1 + 2 * depth
        }
    }

    // An amber crystal and a coral barrier occupy distinct lanes on each wave.
    Repeater {
        model: 2
        Item {
            required property int index
            property bool barrier: index === 0
            visible: game.running && (barrier || game.distance < game.playerDepth || game.lane !== game.gem)
            x: game.trackX(barrier ? game.obstacle : game.gem, game.distance)
            y: game.trackY(game.distance)
            property real size: game.spread * (0.07 + 0.62 * game.distance)
            Rectangle {
                visible: barrier
                width: parent.size * 0.81
                height: parent.size * 0.34
                x: -width / 2
                y: -height
                color: "#e33563"
                border.color: "#ffabc0"
                border.width: 3
                radius: height * 0.12
                Row {
                    anchors.centerIn: parent
                    spacing: parent.width * 0.12
                    Repeater {
                        model: 4
                        Rectangle { width: parent.parent.width * 0.065; height: parent.parent.height * 0.62; color: "#54182e"; rotation: 28 }
                    }
                }
            }
            Rectangle {
                visible: !barrier
                width: parent.size * 0.24
                height: width
                x: -width / 2
                y: -height * 1.2
                rotation: 45
                color: "#ffb845"
                border.color: "#fffbb5"
                border.width: 3
                Rectangle { anchors.centerIn: parent; width: parent.width * 0.43; height: width; color: "#fff9b0" }
            }
        }
    }
    Canvas {
        id: ship
        width: game.spread * 0.32
        height: width * 0.94
        x: game.trackX(game.lane, game.playerDepth) - width / 2
        y: game.trackY(game.playerDepth) - height * 0.46
        Behavior on x { NumberAnimation { duration: 85; easing.type: Easing.OutQuad } }
        onWidthChanged: requestPaint()
        onPaint: {
            const ctx = getContext("2d")
            ctx.clearRect(0, 0, width, height)
            function triangle(a,b,c,d,e,f,color) {
                ctx.beginPath()
                ctx.moveTo(a * width, b * height)
                ctx.lineTo(c * width, d * height)
                ctx.lineTo(e * width, f * height)
                ctx.fillStyle = color
                ctx.fill()
            }
            triangle(.28,.51,.5,1,.72,.51,"#296cbc")
            triangle(.36,.51,.5,.85,.64,.51,"#9efbff")
            triangle(.5,.02,0,.67,.50,.5,"#94ffe4")
            triangle(.5,.02,1,.67,.50,.5,"#23cba9")
            triangle(.5,.2,.38,.45,.62,.45,"#131a41")
        }
    }

    Item {
        anchors.fill: parent
        focus: true
        Keys.onPressed: event => {
            if (event.isAutoRepeat) return
            if (event.key === Qt.Key_Escape) Qt.quit()
            else if ([Qt.Key_Space, Qt.Key_Return, Qt.Key_Enter, Qt.Key_P].includes(event.key)) game.play()
            else if (game.running && [Qt.Key_Left, Qt.Key_A].includes(event.key)) game.steer(game.lane - 1)
            else if (game.running && [Qt.Key_Right, Qt.Key_D].includes(event.key)) game.steer(game.lane + 1)
        }
        MouseArea {
            anchors.fill: parent
            onPressed: mouse => {
                if (!game.running) game.play()
                else game.steer(Math.floor(mouse.x * 3 / width))
            }
        }
    }
    component Caption: Text {
        color: "#effbff"
        font.family: "monospace"
        font.bold: true
        font.pixelSize: 15 * game.scaleUnit
        horizontalAlignment: Text.AlignHCenter
    }
    Rectangle {
        visible: !game.running
        anchors.centerIn: parent
        width: Math.min(game.width * 0.92, 410 * game.scaleUnit)
        height: message.height + 36 * game.scaleUnit
        color: "#f210172c"
        radius: 14 * game.scaleUnit
        border.color: "#766fac"
        Column {
            id: message
            anchors.centerIn: parent
            spacing: 7 * game.scaleUnit
            Caption {
                anchors.horizontalCenter: parent.horizontalCenter
                text: game.phase === "start" ? "VECTOR RUN" : game.phase === "paused" ? "PAUSED" : "RUN OVER"
                font.pixelSize: 34 * game.scaleUnit
                font.italic: true
            }
            Caption {
                anchors.horizontalCenter: parent.horizontalCenter
                text: game.phase === "finished" ? "SCORE  " + game.score : "Tap a lane or use ← →"
                color: "#c2c6ed"
            }
            Caption {
                anchors.horizontalCenter: parent.horizontalCenter
                text: game.phase === "start" ? "Tap or press Enter to race" : game.phase === "paused" ? "Tap to resume" : "Tap to race again"
                color: "#73fadc"
            }
        }
    }
    Column {
        x: 16 * game.scaleUnit
        y: 14 * game.scaleUnit
        Caption { text: ("000000" + game.score).slice(-6); font.pixelSize: 21 * game.scaleUnit }
        Caption { text: "BEST  " + saves.best; color: "#ffd392"; font.pixelSize: 12 * game.scaleUnit }
    }
    Row {
        anchors.right: parent.right
        anchors.top: parent.top
        anchors.margins: 10 * game.scaleUnit
        spacing: 8
        Repeater {
            model: ["II", "×"]
            Rectangle {
                required property string modelData
                required property int index
                visible: index !== 0 || game.running
                width: Math.max(44, 44 * game.scaleUnit)
                height: width
                radius: width / 2
                color: "#ca283152"
                Caption { anchors.centerIn: parent; text: parent.modelData; font.pixelSize: 23 * game.scaleUnit }
                MouseArea { anchors.fill: parent; onClicked: parent.index === 0 ? game.play() : Qt.quit() }
            }
        }
    }
}
