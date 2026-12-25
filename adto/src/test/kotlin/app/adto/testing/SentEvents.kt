package app.adto.testing

import app.adto.device.StateFile
import app.adto.internal.Json
import app.adto.internal.asObject

/** Every event the server got in this process, in order. */
internal val Harness.sentEvents: List<Map<String, Any?>>
    get() = transport.sentTo("/api/v1/events").flatMap { batch -> (batch.json["events"] as List<*>).map { it.asObject()!! } }

/** The events that wait on the phone, oldest first. */
internal val Harness.storedEvents: List<Map<String, Any?>>
    get() = storage.text(StateFile.EVENT_QUEUE).orEmpty().lines().filter { it.isNotEmpty() }.map { Json.readObject(it)!! }
