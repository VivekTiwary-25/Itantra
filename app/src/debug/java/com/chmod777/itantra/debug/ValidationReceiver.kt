package com.chmod777.itantra.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DtnEvent
import com.chmod777.itantra.identity.ContactQrCodec
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.metrics.BenchmarkParams
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.service.Experiments
import com.chmod777.itantra.service.MeshService
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.service.SoundPlayer
import com.chmod777.itantra.session.SessionFaultInjection
import com.chmod777.itantra.transport.ble.longRangeSupport
import com.chmod777.itantra.live.LiveState
import com.chmod777.itantra.rules.ContactAlertSettings
import com.chmod777.itantra.rules.ContactSound
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.voice.Ears
import com.chmod777.itantra.voice.DictationSession
import com.chmod777.itantra.voice.LiveSession
import com.chmod777.itantra.voice.PhoneMicrophone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * DEBUG BUILDS ONLY. adb-driven control plane for physical two-phone validation.
 *
 * The laptop only issues commands here and reads results back. Application data
 * always travels phone ↔ phone over BLE; this receiver never forwards payloads.
 * Output: `files/validation/val.jsonl`, read with `run-as ... cat`.
 *
 * `adb shell am broadcast -n com.chmod777.itantra/.debug.ValidationReceiver --es cmd <cmd> [...]`
 */
class ValidationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ItantraNetwork.init(context)
        val cmd = intent.getStringExtra("cmd") ?: "state"
        // Work continues on the process scope (kept alive by the background service),
        // so long benchmarks never hold the broadcast past its deadline.
        NetworkingRuntime.scope.launch {
            try {
                run(context.applicationContext, cmd, intent)
            } catch (e: Exception) {
                write(context, "error", mapOf("cmd" to cmd, "cause" to "${e.javaClass.simpleName}: ${e.message}"))
            }
        }
    }

    private suspend fun run(context: Context, cmd: String, intent: Intent) {
        when (cmd) {
            "arm" -> arm(context)
            "capsule" -> {
                val code = ContactQrCodec.encode(NetworkingRuntime.identity.value!!.signedCapsule())
                File(dir(context), "capsule.txt").writeText(code)
                write(context, "capsule", mapOf("fingerprint" to NetworkingRuntime.identity.value!!.fingerprint))
            }
            "import" -> {
                val capsule = ContactQrCodec.decodeAndVerify(intent.getStringExtra("code")!!)
                val name = intent.getStringExtra("name") ?: capsule.displayNameHint
                NetworkingRuntime.database.upsert(TrustedContact.fromVerifiedCapsule(capsule, name, System.currentTimeMillis()))
                write(context, "imported", mapOf("name" to name, "fingerprint" to capsule.fingerprint))
            }
            "send" -> send(context, intent)
            "bench" -> bench(context, intent)
            "state" -> state(context)
            "sweep" -> write(context, "sweep", mapOf("removed" to NetworkingRuntime.dtn.sweep()))
            "stop" -> {
                ItantraNetwork.setOn(false)
                write(context, "stop_requested", emptyMap())
            }
            "start" -> {
                ItantraNetwork.setOn(true)
                write(context, "start_requested", emptyMap())
            }
            "drop_links" -> {
                val handles = NetworkingRuntime.session.value?.core?.sessionHandles().orEmpty()
                handles.forEach { it.close() }
                write(context, "links_dropped", mapOf("count" to handles.size))
            }
            // What headphones do to a phone when they connect: another service comes and goes in its list.
            "gatt_service" -> write(context, "gatt_service", mapOf("on" to intent.getBooleanExtra("on", true), "ok" to OtherGattService.set(context, intent.getBooleanExtra("on", true))))
            "watch_main" -> MainWatch.start()
            // --es switch long_range|high_power|name_hints --ez on true
            "experiment" -> {
                Experiments.all.first { it.name == intent.getStringExtra("switch") }.set(intent.getBooleanExtra("on", true))
                write(context, "experiment", mapOf("now" to Experiments.positions()))
            }
            // --es as NONE|CANNOT|IGNORES|BREAKS. After it, switch long range off and on.
            "long_range_fault" -> SessionFaultInjection.longRange = SessionFaultInjection.LongRangeFault.valueOf(intent.getStringExtra("as") ?: "NONE")
            "miss_service_changes" -> SessionFaultInjection.missServiceChanges = intent.getBooleanExtra("on", true)
            // As if those phones were out of range. Short IDs, with commas between. Empty: everybody is in range again.
            "out_of_range" -> {
                SessionFaultInjection.outOfRange = intent.getStringExtra("ids").orEmpty().split(',').filter { it.isNotBlank() }.toSet()
                NetworkingRuntime.session.value?.core?.sessionHandles().orEmpty().filter { it.peerShortIdHex in SessionFaultInjection.outOfRange }.forEach { it.close() }
            }
            "corrupt" -> {
                SessionFaultInjection.armCorruptNextFrame()
                write(context, "fault_armed", mapOf("kind" to "corrupt"))
            }
            "replay" -> {
                SessionFaultInjection.armReplayNextFrame()
                write(context, "fault_armed", mapOf("kind" to "replay"))
            }
            "sos_available" -> {
                val choice = intent.getStringExtra("as")?.let { SosReceiving.valueOf(it) }
                    ?: if (intent.getBooleanExtra("on", true)) SosReceiving.NORMAL else SosReceiving.OFF
                NetworkingRuntime.setReceiving(choice)
                write(context, "sos_available", mapOf("on" to (choice != SosReceiving.OFF), "as" to choice))
            }
            "sos_start" -> {
                val sos = NetworkingRuntime.sos
                sos.startSos(intent.getStringExtra("category")?.let { SosCategory.valueOf(it) }, intent.getStringExtra("lang") ?: "en")
                write(context, "sos_started", mapOf("t_ns" to SystemClock.elapsedRealtimeNanos()))
            }
            "sos_accept" -> {
                val sos = NetworkingRuntime.sos
                val offer = sos.incomingOffers.value.firstOrNull { it.isOpen } ?: error("no SOS offer")
                val decline = intent.getBooleanExtra("decline", false)
                val result = if (decline) sos.decline(offer.sosIdHex) else sos.accept(offer.sosIdHex)
                write(context, "sos_answered", mapOf("decline" to decline, "result" to result))
            }
            "sos_chat" -> {
                val sos = NetworkingRuntime.sos
                val id = sos.outgoing.value?.sosIdHex ?: sos.incomingOffers.value.firstOrNull { it.isOpen }?.sosIdHex ?: error("no SOS")
                sos.sendChat(id, intent.getStringExtra("text") ?: "ping", "en")
                write(context, "sos_chat_sent", emptyMap())
            }
            "sos_say" -> {
                NetworkingRuntime.sos.say(intent.getStringExtra("text") ?: "", intent.getStringExtra("lang") ?: "en", null)
                write(context, "sos_said", emptyMap())
            }
            "sos_here" -> {
                NetworkingRuntime.sos.markHelperHere()
                write(context, "sos_here", emptyMap())
            }
            "sos_block" -> write(context, "sos_blocked", mapOf("for_good" to NetworkingRuntime.blockSos(NetworkingRuntime.sos.incomingOffers.value.first { it.isOpen }.sosIdHex)))
            // Adding people without a camera: the code is read here and given to the other phone.
            "person_show" -> {
                NetworkingRuntime.people.startShowing()
                write(context, "person_code", mapOf("code" to NetworkingRuntime.people.code.value))
            }
            "person_hide" -> NetworkingRuntime.people.stopShowing()
            "person_scan" -> NetworkingRuntime.people.onScanned(intent.getStringExtra("code")!!)
            "person_look" -> if (intent.getBooleanExtra("on", true)) NetworkingRuntime.people.startLooking() else NetworkingRuntime.people.stopLooking()
            "person_ask" -> NetworkingRuntime.people.nearby.value.first().let { NetworkingRuntime.people.ask(it.shortIdHex) }
            "person_accept" -> NetworkingRuntime.people.requests.value.first().let { NetworkingRuntime.people.accept(it.id) }
            "person_undo" -> NetworkingRuntime.people.undoAdded()
            "person_block" -> NetworkingRuntime.blockContact(NetworkingRuntime.database.all().first { it.localName == intent.getStringExtra("name") }.nodeId.toHex())
            "person_unblock" -> NetworkingRuntime.database.blocked().forEach { NetworkingRuntime.unblock(it.id) }
            "person_block_sos" -> NetworkingRuntime.database.blocked().forEach { NetworkingRuntime.setBlocksSos(it.id, intent.getBooleanExtra("on", true)) }
            "live_call" -> onMain { LiveSession.start(idOf(intent.getStringExtra("name")!!), intent.getStringExtra("lang") ?: "en") }
            "live_join" -> onMain { LiveSession.join(intent.getStringExtra("lang") ?: "en") }
            "live_leave" -> onMain { LiveSession.leave() }
            "live_hold" -> onMain { LiveSession.setHoldToTalk(intent.getBooleanExtra("on", true)) }
            "live_say" -> onMain { LiveSession.say(intent.getStringExtra("text")!!, intent.getStringExtra("lang") ?: "en") }
            // The microphone hears this recording from now on, in the pace of a real one.
            "hear_file" -> Ears.newSource = intent.getStringExtra("path")?.let { path -> { RecordingAsMicrophone(File(path)) } } ?: ::PhoneMicrophone
            "sound_for" -> AlertCenter.settings.setForContact(
                idOf(intent.getStringExtra("name")!!),
                ContactAlertSettings(ContactSound.valueOf(intent.getStringExtra("sound") ?: "CHIME"), null, intent.getBooleanExtra("serious", false)),
            )
            "say_words" -> write(context, "queued", mapOf("ok" to ItantraNetwork.queueTrustedMessage(idOf(intent.getStringExtra("to")!!), intent.getStringExtra("text")!!, intent.getStringExtra("lang") ?: "en").isSuccess))
            "test_ring" -> AlertCenter.testRing()
            "person_seen" -> onMain { AlertCenter.onPersonSeen(idOf(intent.getStringExtra("name")!!)) }
            "hush" -> SoundPlayer.hushed = intent.getBooleanExtra("on", true)
            "pretend_start" -> PretendPhone.start(context)
            "pretend_say" -> PretendPhone.say(intent.getStringExtra("text")!!, intent.getStringExtra("lang") ?: "en")
            "pretend_sos" -> PretendPhone.askForHelp()
            "pretend_sos_end" -> PretendPhone.endSos()
            "pretend_stop" -> PretendPhone.stop(context)
            "rename" -> NetworkingRuntime.renameSelf(intent.getStringExtra("name")!!)
            "sos_cancel" -> {
                NetworkingRuntime.sos.cancelSos()
                write(context, "sos_cancelled", emptyMap())
            }
            else -> write(context, "unknown_cmd", mapOf("cmd" to cmd))
        }
    }

    private suspend fun onMain(work: () -> Unit) = withContext(Dispatchers.Main) { work() }
    /** By the name in this phone's list, or by the start of the ID. */
    private fun idOf(who: String) = NetworkingRuntime.database.all().first { it.localName == who || it.nodeId.toHex().startsWith(who) }.nodeId.toHex()

    /** Subscribes to DTN events so deliveries and state changes are timestamped on this phone's clock. */
    private fun arm(context: Context) {
        synchronized(Companion) {
            if (armed) {
                write(context, "armed", mapOf("already" to true))
                return
            }
            armed = true
        }
        NetworkingRuntime.scope.launch {
            NetworkingRuntime.dtn.events.collect { event ->
                val now = SystemClock.elapsedRealtimeNanos()
                when (event) {
                    is DtnEvent.MessageDelivered -> write(
                        context, "delivered",
                        mapOf(
                            "bundle" to event.message.bundleId.toHex(), "from" to event.from.localName,
                            "text_sha" to sha(event.message.text), "bytes" to event.message.text.toByteArray().size,
                            "tag" to event.message.text.substringBefore('|', "").take(24), "t_ns" to now,
                        ),
                    )
                    is DtnEvent.OutgoingStateChanged -> write(
                        context, "state_change", mapOf("bundle" to event.message.bundleId.toHex(), "state" to event.message.state.name, "t_ns" to now),
                    )
                    is DtnEvent.Rejected -> write(context, "dtn_rejected", mapOf("reason" to event.reason, "t_ns" to now))
                    is DtnEvent.BundleRemoved -> write(context, "bundle_removed", mapOf("key" to event.bundleKeyShort, "reason" to event.reason, "t_ns" to now))
                    else -> Unit
                }
            }
        }
        write(context, "armed", mapOf("already" to false))
    }

    /** Queues deterministic, tagged test messages. Text = `<tag>-<n>|` + filler to the requested size. */
    private suspend fun send(context: Context, intent: Intent) {
        val to = intent.getStringExtra("to")!!
        val contact = idOf(to)
        val count = intent.getIntExtra("count", 1)
        val size = intent.getIntExtra("size", 48)
        val tag = intent.getStringExtra("tag") ?: "VAL"
        val gap = intent.getIntExtra("gap_ms", 0).toLong()
        repeat(count) { index ->
            val id = "$tag-${"%03d".format(index + 1)}"
            val head = "$id|"
            val text = head + "x".repeat((size - head.length).coerceAtLeast(1))
            val result = ItantraNetwork.queueTrustedMessage(contact, text, "en")
            write(
                context, "queued",
                mapOf(
                    "id" to id, "bundle" to result.getOrNull(), "ok" to result.isSuccess, "error" to result.exceptionOrNull()?.message,
                    "text_sha" to sha(text), "bytes" to text.toByteArray().size, "t_ns" to SystemClock.elapsedRealtimeNanos(),
                ),
            )
            if (gap > 0) delay(gap)
        }
    }

    private suspend fun bench(context: Context, intent: Intent) {
        val session = NetworkingRuntime.session.value ?: error("the radio is off")
        val handle = session.core.sessionHandles().firstOrNull() ?: error("no secure session")
        val params = BenchmarkParams(
            trials = intent.getIntExtra("trials", 20),
            hops = intent.getIntExtra("hops", 1),
            payloadBytes = intent.getIntExtra("payload", 200),
            echoPayload = intent.getBooleanExtra("echo", true),
            timeoutMs = intent.getIntExtra("timeout_ms", 15_000).toLong(),
            gapMs = intent.getIntExtra("gap_ms", 200).toLong(),
        )
        val summary = session.benchmark.run(handle, params)
        write(
            context, "bench",
            mapOf(
                "label" to summary.label, "attempts" to summary.attempts, "successes" to summary.successes,
                "failures" to summary.failures.toString(), "rtt_min" to summary.rttMsMin, "rtt_med" to summary.rttMsMedian,
                "rtt_p90" to summary.rttMsP90, "rtt_max" to summary.rttMsMax, "csv" to summary.csvFile.absolutePath,
                "mtu" to handle.negotiatedMtu, "link" to handle.linkId,
            ),
        )
    }

    private fun state(context: Context) {
        val session = NetworkingRuntime.session.value
        write(
            context, "state",
            mapOf(
                "me" to NetworkingRuntime.identity.value?.nodeId?.toHex()?.take(12),
                "short_id" to session?.ble?.shortId?.toHex(),
                "linked" to session?.core?.sessionHandles()?.joinToString(";") { it.peerShortIdHex },
                "known" to NetworkingRuntime.database.all().joinToString(";") { it.nodeId.toHex().take(12) },
                "radio" to NetworkingRuntime.radioStatus.value,
                "receiving" to NetworkingRuntime.receiving.value,
                "status" to session?.ble?.status?.value?.toString(),
                "peers" to session?.ble?.peers?.value?.joinToString(";") { "${it.shortIdHex.take(8)}:${it.rssi}:linked=${it.linked}" },
                "sessions" to session?.core?.sessions?.value?.joinToString(";") { "${it.linkId}:${it.transportKind.label}:mtu=${it.negotiatedMtu}:hs=${"%.1f".format(it.handshakeMs)}" },
                "outgoing" to NetworkingRuntime.dtn.outgoingMessages().groupingBy { it.state.name }.eachCount().toString(),
                "delivered" to NetworkingRuntime.dtn.deliveredMessages().size,
                "bundles" to NetworkingRuntime.dtn.storedBundles().joinToString(";") { "${it.storageKey.take(8)}:${it.origin}:t=${it.copyTokens}" },
                "experiments" to Experiments.positions(),
                "can_long_range" to longRangeSupport(context),
                "phones" to session?.connectedPhones()?.joinToString(";") { "${it.linkId}:${it.facts.phy}:${it.facts.signalDbm}:${it.facts.messages?.run { "$sent/$arrived/$waiting" }}" },
                "contacts" to NetworkingRuntime.database.all().joinToString(";") { it.localName },
                "people" to NetworkingRuntime.database.all().joinToString(";") { "${it.localName}:${it.trustMethod}:tag=${it.blockTagHex != null}" },
                "blocked" to NetworkingRuntime.database.blocked().size,
                "requests" to NetworkingRuntime.people.requests.value.joinToString(";") { it.name },
                "nearby" to NetworkingRuntime.people.nearby.value.joinToString(";") { "${it.name}:${it.asked}" },
                "scan" to NetworkingRuntime.people.scanState.value,
                "real_apps" to NetworkingRuntime.people.realAppSessions.value.size,
                "live" to LiveSession.state.value.let { "${it::class.simpleName}" + if (it is LiveState.Open) ":reachable=${it.reachable}" else "" },
                "live_ended" to LiveSession.ended.value?.why,
                "live_mic" to LiveSession.speaking.value,
                "live_problem" to LiveSession.problem.value,
                "dictating" to DictationSession.listening,
                "words" to DictationSession.text.length,
                "sends_in" to DictationSession.sendsInMs(true),
                "hears_away" to MeshService.hearsInBackground,
                "last_text" to NetworkingRuntime.dtn.deliveredMessages().firstOrNull()?.text?.take(80),
                "unread" to NetworkingRuntime.dtn.deliveredMessages().count { it.innerMessageId.toHex() !in AlertCenter.read.ids.value },
                "sos_out" to NetworkingRuntime.sos.outgoing.value?.let { "${it.help}:asked=${it.askedCount}:${it.trust}:sas=${it.shortAuthString}:chat=${it.chat.size}:declined=${it.declinedCount}" },
                "sos_in" to NetworkingRuntime.sos.incomingOffers.value.joinToString(";") { "${it.phase}:${it.help}:${it.trust}:sas=${it.shortAuthString}:chat=${it.chat.size}" },
            ),
        )
    }

    companion object {
        @Volatile private var armed = false

        private fun dir(context: Context) = File(context.filesDir, "validation").also { it.mkdirs() }

        private fun sha(text: String) = Primitives.sha256(text.toByteArray()).copyOf(8).toHex()

        @Synchronized
        fun write(context: Context, event: String, fields: Map<String, Any?>) {
            val line = StringBuilder("{\"ev\":\"").append(event).append("\",\"wall_ms\":").append(System.currentTimeMillis())
            fields.forEach { (k, v) ->
                line.append(",\"").append(k).append("\":")
                when (v) {
                    null -> line.append("null")
                    is Number, is Boolean -> line.append(v)
                    else -> line.append('"').append(v.toString().replace("\\", "\\\\").replace("\"", "\\\"")).append('"')
                }
            }
            File(dir(context), "val.jsonl").appendText(line.append("}\n").toString())
        }
    }
}
