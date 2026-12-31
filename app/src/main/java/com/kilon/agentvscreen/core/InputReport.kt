package com.kilon.agentvscreen.core

import android.os.Parcel

/** What is known of an input after the call that sent it. */
internal enum class Delivery {
    /** Certain: no event of it left. Only then may it be sent again, or another way. */
    NOT_SENT,
    /** Every event was taken by the system. What the app made of it is another question. */
    SENT,
    /** Part of it, or the answer was lost: it may have acted. Never repeated; whoever asked has to look. */
    UNKNOWN,
}

/**
 * What came of one input (a gesture, a key, a text): [sent] of [of] events were taken, the slowest took [slowMs].
 * [dropped]: the system said of the last one that it was not delivered (or could not say in time that it was), which
 * tells where the next input should go, not that this one did nothing: the finger was already down.
 */
internal data class InputReport(
    val delivery: Delivery, val sent: Int = 0, val of: Int = 0, val slowMs: Long = 0L, val dropped: Boolean = false,
    /** Why the service could not be asked, or did not answer. */
    val error: Throwable? = null,
) {
    fun write(p: Parcel) { p.writeInt(delivery.ordinal); p.writeInt(sent); p.writeInt(of); p.writeLong(slowMs); p.writeInt(if (dropped) 1 else 0) }

    companion object {
        fun counted(sent: Int, of: Int, slowMs: Long, dropped: Boolean = false) = InputReport(
            when { sent == 0 -> Delivery.NOT_SENT; sent < of || dropped -> Delivery.UNKNOWN; else -> Delivery.SENT }, sent, of, slowMs, dropped)
        fun read(p: Parcel) = InputReport(Delivery.entries.getOrElse(p.readInt()) { Delivery.UNKNOWN }, p.readInt(), p.readInt(), p.readLong(), p.readInt() != 0)
        fun failed(e: Throwable) = InputReport(if ((e as? ServiceFault)?.sent == false) Delivery.NOT_SENT else Delivery.UNKNOWN, error = e)
    }
}

/**
 * A row of key events, sent one by one in the service. Before each new key it asks whether the agent may still act, and
 * whether there is time; a key that went down always comes up again, as cancelled when it was cut short, or the system
 * would go on repeating it.
 *
 * With the phone locked or its screen off some systems take seconds over every single key event (HyperOS: about 5 s,
 * #164). A text sent that way held the screen's input for two minutes. After one such event no further key goes down.
 */
internal class KeyRun<E>(
    private val now: () -> Long, private val until: Long, private val admits: () -> Boolean,
    /** Sends an event; the flag: wait until it is known to be queued. */
    private val send: (E, Boolean) -> Boolean,
    private val cancel: (E) -> Unit,
) {
    class Key<E>(val code: Int, val down: Boolean, val event: () -> E, val waitMs: Long = 0L)

    fun run(keys: List<Key<E>>, confirmLast: Boolean): InputReport {
        val held = LinkedHashMap<Int, E>()
        var sent = 0
        var slow = 0L
        var dropped = false
        try { for ((i, k) in keys.withIndex()) {
            if (k.waitMs > 0) Thread.sleep(k.waitMs)
            val fresh = k.down && k.code !in held
            if (!admits() || fresh && (slow >= STALL_MS || now() >= until)) break
            val e = k.event()
            val last = i == keys.lastIndex
            val t0 = now()
            val taken = try { send(e, confirmLast && last) } catch (_: Exception) { dropped = true; sent++; if (k.down) held[k.code] = e; break }
            slow = maxOf(slow, now() - t0)
            // Not taken: the first was never there; for the last one, asked to wait, it means "not known to have arrived".
            if (!taken) { if (last && confirmLast) { dropped = true; sent++; if (!k.down) held.remove(k.code) }; break }
            sent++
            if (k.down) held[k.code] = e else held.remove(k.code)
        } } finally { held.values.reversed().forEach(cancel) }
        return InputReport.counted(sent, keys.size, slow, dropped)
    }

    companion object {
        /** An event normally takes about a millisecond. */
        const val STALL_MS = 1_000L
    }
}
