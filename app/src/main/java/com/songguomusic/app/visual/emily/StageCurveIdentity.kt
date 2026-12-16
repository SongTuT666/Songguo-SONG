package com.songguomusic.app.visual.emily

import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import org.json.JSONObject

// Identical field order and version namespace for the native and Emily paths.
// No raw URL or platform data appears in a filename, log, or curve payload.
internal fun stageRepresentation(song: Song): String = JSONObject().apply {
    put("duration", song.durationMs)
    put("requested", song.requestedPlaybackQuality?.name ?: "")
    put("resolved", song.resolvedPlaybackQuality?.name ?: "")
    put("trial", song.isTrial)
    put("platform", JSONObject(song.platformData.toSortedMap()))
}.toString()

internal fun stageOnlineScope(
    authority: EmilyAnalysisAuthority,
    mediaKey: String,
    uri: String,
    representation: String,
): String = VerifiedAnalysisMediaStore.hash(JSONObject().apply {
    put("authority", authority.epoch)
    put("key", mediaKey)
    put("uri", uri)
    put("representation", representation)
}.toString())

internal const val STAGE_MODEL_SHA256 = "dbc80bc031ec69ae3de3fa1461baa54bc4c02c16c6db43c48fe77b594781a453"

internal fun stageCurveKey(scope: String, key: String, representation: String, token: String) =
    VerifiedAnalysisMediaStore.hash("stage-v1-${STAGE_MODEL_SHA256.take(12)}\n$scope\n$key\n$representation\n$token")

