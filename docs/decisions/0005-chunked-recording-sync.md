# 0005 — Chunked call recording synced to the phone for stitching

| | |
|---|---|
| **Status** | Accepted |
| **Date** | 2026-10-30 |
| **Deciders** | Project maintainers |

## Context

Recordings should end up on the phone, not fill the desktop disk. A single long-lived `ffmpeg` output would either
leave a large file on the host or require an unbounded streaming protocol. Mobile players also handle "chained Ogg"
poorly: concatenating segment files leaves an EOS marker every 10 seconds, and many decoders stop at the first one.

The phone may disconnect mid-recording, and the desktop must not silently lose audio.

## Decision

- The daemon records with `ffmpeg -f segment -segment_time 10` into `/tmp/desx_recordings/<session>/`.
- A dispatcher detects completed segments (N+1 exists ⇒ N is complete), base64-encodes them, and broadcasts
  `discord_recording_chunk`.
- The phone persists each chunk in app cache, acknowledges it, and the daemon deletes the desktop copy.
- On stop, remaining segments are sent with `is_last` on the highest index.
- The phone stitches with `OggOpusStitcher`: keep the first `OpusHead`/`OpusTags`, drop later headers, unify the
  serial, continue page sequence numbers, offset granule positions, clear intermediate EOS flags, recompute CRCs, and
  write one file to `Recordings/desx/` through MediaStore.
- If the phone disconnects, the daemon stops the recording, keeps the segments on disk, and says so in the
  notification instead of claiming an upload.

## Consequences

**Positive**

- Desktop disk usage stays bounded during a call.
- The final file is a single continuous logical stream that players handle correctly.
- Phone storage is the destination, with no extra transfer step.

**Negative**

- Base64 inflates each segment by ~33% on the wire; a slow consumer can lag the 64-slot broadcast channel and miss
  chunks.
- The desktop copy is deleted on ack, before the phone proves it stitched successfully.
- Segment ordering and `is_last` are inferred from the file listing, so duplicates are possible on retry.

## Alternatives considered

- **Record on the desktop and copy the file at the end:** simpler protocol, but leaves a full recording on the host and
  needs a bulk transfer path. Rejected for the "phone owns the recording" goal.
- **Stream raw Opus over a second socket:** lower overhead, but a new transport and framing to design. Deferred.
- **Concatenate chunk files on the phone:** produces chained Ogg that many players truncate. Rejected.
