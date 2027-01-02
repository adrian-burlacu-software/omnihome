package dev.omalauncher.wayland

class TextInputManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_text_input_manager_v3"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.server.input.addTextInput(client.register(TextInput(client, args.newId(), version)))
        }
    }
}

// Wayland text-input-v3 sends the caret, not the bounds of the editor. A
// multiline document can be empty, and clients need not send a caret at all.
internal data class TextField(
    val hint: Int = 0,
    val purpose: Int = 0,
    val cursorY: Int? = null,
    val cursorHeight: Int = 0,
) {
    val terminal get() = purpose == 13

    fun acceptsTap(y: Float): Boolean {
        if (terminal || hint and 0x200 != 0 || cursorY == null || cursorHeight <= 0) return true
        // Allow a little padding around a single-line input field.
        return y >= cursorY - cursorHeight / 2f && y < cursorY + cursorHeight * 1.5f
    }

    fun shouldShowKeyboard(
        waitForTap: Boolean,
        pointerDown: Boolean,
        autoShowTerminal: Boolean,
        tapped: Boolean,
        tapY: Float?,
    ): Boolean {
        if (waitForTap || pointerDown) return false
        if (!tapped) return !terminal || autoShowTerminal
        return tapY == null || acceptsTap(tapY)
    }
}

/** One double-buffered text-input resource. Only enable/disable changes focus. */
internal class TextInputState {
    var field: TextField? = null
        private set
    private var pending: TextField? = null
    private var activation: Boolean? = null

    fun enable() {
        activation = true
        pending = TextField()
    }

    fun disable() {
        activation = false
        pending = null
    }

    fun content(hint: Int, purpose: Int) {
        pending = pending?.copy(hint = hint, purpose = purpose)
    }

    fun cursor(y: Int, height: Int) {
        pending = pending?.copy(cursorY = y, cursorHeight = height)
    }

    fun commit(): Boolean {
        val changed = activation != null && (pending != null || field != null)
        field = pending
        activation = null
        return changed
    }

    fun reset() {
        activation = null
        field = null
        pending = null
    }
}

class TextInput(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_text_input_v3"
    private val state = TextInputState()
    internal val field get() = state.field

    override fun request(opcode: Int, args: Args) {
        if (opcode == 0) return destroy()
        val seat = client.server.input
        if (seat.keyboardFocus?.client !== client) return
        when (opcode) {
            1 -> state.enable()
            2 -> state.disable()
            5 -> state.content(args.uint(), args.uint())
            6 -> {
                args.int() // x
                val y = args.int()
                args.int() // width
                state.cursor(y, args.int())
            }
            7 -> if (state.commit()) seat.textInputChanged(this)
        }
    }

    fun enter(surface: Surface) {
        state.reset()
        send(event(0).obj(surface.id))
    }

    fun leave(surface: Surface) {
        state.reset()
        send(event(1).obj(surface.id))
    }

    override fun onDestroy() {
        state.reset()
        client.server.input.textInputChanged(this)
    }
}
